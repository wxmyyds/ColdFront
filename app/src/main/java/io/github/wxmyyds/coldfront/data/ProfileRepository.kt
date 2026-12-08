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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val Context.profileDataStore by preferencesDataStore(name = "cooler_profiles")

// Serialize changes to the service reference across repository instances so deletion and
// deduplication operate on the confirmed target, not on a prepared start.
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
            if (prefs[KEY_PREPARED_SERVICE] == id) prefs.remove(KEY_PREPARED_SERVICE)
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

    /** Only confirmed starts can be recovered. An interrupted prepared write is never read back. */
    suspend fun setServiceProfile(id: String?, isCurrent: () -> Boolean = { true }): CoolerProfile? =
        serviceProfileMutations.withLock {
            if (!isCurrent()) return@withLock null
            if (id == null) {
                dataStore.edit { prefs ->
                    prefs.remove(KEY_SERVICE)
                    prefs.remove(KEY_PREPARED_SERVICE)
                }
                return@withLock null
            }

            var prepared: CoolerProfile? = null
            dataStore.edit { prefs ->
                prepared = ProfileJson.parse(prefs[KEY_PROFILES]).profiles.firstOrNull {
                    it.id == id && it.deviceType.supportsAutoMode
                } ?: throw IOException("Service profile does not exist or is unsupported: $id")
                prefs[KEY_PREPARED_SERVICE] = id
            }
            // Admit on the requesting dispatcher only after preparation has reached disk.
            // Once admitted, the next transaction is the durable commit, not provisional work.
            if (!isCurrent()) return@withLock null
            dataStore.edit { prefs ->
                check(prefs[KEY_PREPARED_SERVICE] == id)
                prefs[KEY_SERVICE] = id
                prefs.remove(KEY_PREPARED_SERVICE)
            }
            prepared.takeIf { isCurrent() }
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
        private val KEY_PREPARED_SERVICE = stringPreferencesKey("prepared_service_profile_id")
        private val KEY_DEFAULT = stringPreferencesKey("default_profile_id")
    }
}
