package io.github.wxmyyds.coldfront.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.wxmyyds.coldfront.domain.CoolerLiveState
import io.github.wxmyyds.coldfront.domain.CoolerProfile
import java.io.IOException
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val Context.profileDataStore by preferencesDataStore(name = "cooler_profiles")

// Serialize changes to the service reference across repository instances so deletion and
// deduplication operate on the final target, including when a start needs a compensating write.
private val serviceProfileMutations = Mutex()

/** One UI publication of the profile list and its startup default. */
data class ProfileSnapshot(
    val profiles: List<CoolerProfile>,
    val defaultProfile: CoolerProfile?,
    // An absent default key is readable even before the first successful document decode.
    val profilesLoaded: Boolean,
)

/** Profile mutations and their references are committed in one DataStore transaction. */
class ProfileRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    constructor(context: Context) : this(context.applicationContext.profileDataStore)

    /**
     * A broken document retains the last valid list and selection. Clearing the independent
     * default key is visible even during corruption. Read retries retain the same snapshot state.
     */
    fun observeProfileSnapshot(reportError: (IOException) -> Unit): Flow<ProfileSnapshot> = flow {
        var last: ProfileSnapshot? = null
        var decodeErrorReported = false
        dataStore.data.retryStorageReads(reportError).collect { prefs ->
            val defaultId = prefs[KEY_DEFAULT]
            val profiles = try {
                decodeProfiles(prefs)
            } catch (failure: IOException) {
                if (!decodeErrorReported) {
                    decodeErrorReported = true
                    reportError(failure)
                }
                if (defaultId == null) {
                    val snapshot = last?.copy(defaultProfile = null)
                        ?: ProfileSnapshot(emptyList(), defaultProfile = null, profilesLoaded = false)
                    last = snapshot
                    emit(snapshot)
                }
                return@collect
            }
            decodeErrorReported = false
            val snapshot = ProfileSnapshot(profiles, profiles.firstOrNull { it.id == defaultId }, profilesLoaded = true)
            last = snapshot
            emit(snapshot)
        }
    }.distinctUntilChanged()

    /** Explicit service intent only. Decode failures retain it; clearing the reference emits OFF. */
    fun observeServiceProfile(reportError: (IOException) -> Unit): Flow<CoolerProfile?> =
        dataStore.data.decodeStorageSnapshots(reportError) { prefs ->
            referencedProfile(prefs, KEY_SERVICE)
        }.distinctUntilChanged()

    /**
     * Call once per successful connection session, regardless of normal/raw/saved connection path.
     * Invalid or not-yet-connected states do not access storage. Existing user settings survive;
     * active identity wins a duplicate merge, otherwise the oldest known identity is retained.
     */
    suspend fun recordConnection(state: CoolerLiveState): CoolerProfile? = serviceProfileMutations.withLock {
        if (!state.isConnected) return@withLock null
        val type = state.deviceType ?: return@withLock null
        val address = normalizeMacAddress(state.deviceAddress) ?: return@withLock null
        var recorded: CoolerProfile? = null
        dataStore.edit { prefs ->
            val document = ProfileJson.parse(prefs[KEY_PROFILES])
            val matches = document.entries.filter { it.profile?.macAddress == address }
            val retained = matches.firstOrNull { it.profile?.id == prefs[KEY_ACTIVE] }
                ?: matches.minByOrNull { it.profile!!.createdAtMs }
            val now = System.currentTimeMillis()
            val profile = retained?.profile?.copy(
                deviceType = type,
                macAddress = address,
                lastConnectedAtMs = now,
            ) ?: CoolerProfile(
                name = state.deviceName?.takeIf { it.isNotBlank() } ?: type.deviceName,
                deviceType = type,
                macAddress = address,
                createdAtMs = now,
                lastConnectedAtMs = now,
            )
            val entries = buildList {
                document.entries.forEach { entry ->
                    when {
                        entry === retained -> add(ProfileJson.connectedEntry(entry, profile))
                        entry.profile?.macAddress != address -> add(entry)
                        // Only decoded, same-MAC duplicates are removed. Opaque rows survive.
                    }
                }
                if (retained == null) add(ProfileJson.newEntry(profile))
            }
            prefs[KEY_PROFILES] = ProfileJson.Document(entries).toJson()
            prefs[KEY_ACTIVE] = profile.id
            // An already opted-in duplicate refers to this same device; retain that intent.
            val serviceId = prefs[KEY_SERVICE]
            if (serviceId != null && matches.any { it.profile?.id == serviceId }) {
                prefs[KEY_SERVICE] = profile.id
            }
            val defaultId = prefs[KEY_DEFAULT]
            if (defaultId != null && matches.any { it.profile?.id == defaultId }) {
                prefs[KEY_DEFAULT] = profile.id
            }
            recorded = profile
        }
        recorded
    }

    suspend fun delete(id: String): CoolerProfile? = serviceProfileMutations.withLock {
        var removed: CoolerProfile? = null
        dataStore.edit { prefs ->
            val document = ProfileJson.parse(prefs[KEY_PROFILES])
            removed = document.profiles.firstOrNull { it.id == id }
            prefs[KEY_PROFILES] = ProfileJson.Document(
                document.entries.filterNot { it.profile?.id == id },
            ).toJson()
            if (prefs[KEY_ACTIVE] == id) prefs.remove(KEY_ACTIVE)
            if (prefs[KEY_SERVICE] == id) prefs.remove(KEY_SERVICE)
            if (prefs[KEY_DEFAULT] == id) prefs.remove(KEY_DEFAULT)
        }
        removed
    }

    /** Read both the selected ID and the profile array from exactly one preferences snapshot. */
    suspend fun loadActiveProfile(): CoolerProfile? = referencedProfile(dataStore.data.first(), KEY_ACTIVE)

    /** Missing or deleted service targets are OFF. Wait for any in-flight start to settle. */
    suspend fun loadServiceProfile(): CoolerProfile? = serviceProfileMutations.withLock {
        referencedProfile(dataStore.data.first(), KEY_SERVICE)
    }

    /** Missing, deleted or unsupported startup targets are OFF, not a last-connected fallback. */
    suspend fun loadDefaultProfile(): CoolerProfile? = referencedProfile(dataStore.data.first(), KEY_DEFAULT)

    /**
     * Validate and persist the startup default atomically. Disabling remains possible even if the
     * profile JSON is corrupt: clearing this independent key never overwrites that document.
     */
    suspend fun setDefaultProfile(id: String?) {
        dataStore.edit { prefs ->
            if (id == null) {
                prefs.remove(KEY_DEFAULT)
            } else {
                val profiles = ProfileJson.parse(prefs[KEY_PROFILES]).profiles
                if (profiles.none { it.id == id }) {
                    throw IOException("Default profile does not exist or is unsupported: $id")
                }
                prefs[KEY_DEFAULT] = id
            }
        }
    }

    /** A stale start leaves the previous service target intact. Clearing does not parse profiles. */
    suspend fun setServiceProfile(id: String?, isCurrent: () -> Boolean = { true }): CoolerProfile? =
        serviceProfileMutations.withLock {
            if (!isCurrent()) return@withLock null
            if (id == null) {
                dataStore.edit { it.remove(KEY_SERVICE) }
                return@withLock null
            }

            val requester = currentCoroutineContext()
            val dispatcher = requester[ContinuationInterceptor] ?: EmptyCoroutineContext
            // Wait for the commit outcome even if the service is destroyed while DataStore writes.
            // Carry failures as values across this coroutine boundary to preserve the original exception.
            val outcome = withContext(NonCancellable) {
                runCatching {
                    var previousId: String? = null
                    var profile: CoolerProfile? = null
                    dataStore.edit { prefs ->
                        // ConnectionRequests is Main-confined. Check on the caller's dispatcher
                        // after any wait for DataStore to invoke this transform.
                        if (!withContext(dispatcher) { requester.isActive && isCurrent() }) return@edit
                        profile = ProfileJson.parse(prefs[KEY_PROFILES]).profiles.firstOrNull {
                            it.id == id && it.deviceType.supportsAutoMode
                        } ?: throw IOException("Service profile does not exist or is unsupported: $id")
                        previousId = prefs[KEY_SERVICE]
                        prefs[KEY_SERVICE] = id
                    }
                    if (profile != null && (!requester.isActive || !isCurrent())) {
                        if (previousId != id) undoServiceProfileWrite(id, previousId)
                        profile = null
                    }
                    profile
                }
            }
            val profile = outcome.getOrThrow()
            requester.ensureActive()
            profile
        }

    private suspend fun undoServiceProfileWrite(id: String, previousId: String?) {
        try {
            dataStore.edit { prefs ->
                if (prefs[KEY_SERVICE] != id) return@edit
                if (previousId == null) prefs.remove(KEY_SERVICE)
                else prefs[KEY_SERVICE] = previousId
            }
        } catch (cause: IOException) {
            throw IOException("Cannot undo superseded service profile: $id", cause)
        }
    }

    private suspend fun referencedProfile(prefs: Preferences, key: Preferences.Key<String>): CoolerProfile? {
        val id = prefs[key] ?: return null
        return decodeProfiles(prefs).firstOrNull { it.id == id }
    }

    // DataStore reads asynchronously, but consumers decode snapshots in their own context.
    private suspend fun decodeProfiles(prefs: Preferences): List<CoolerProfile> =
        withContext(decodeDispatcher) { ProfileJson.parse(prefs[KEY_PROFILES]).profiles }

    companion object {
        private val KEY_PROFILES = stringPreferencesKey("profiles_json")
        private val KEY_ACTIVE = stringPreferencesKey("active_profile_id")
        private val KEY_SERVICE = stringPreferencesKey("service_profile_id")
        private val KEY_DEFAULT = stringPreferencesKey("default_profile_id")
    }
}
