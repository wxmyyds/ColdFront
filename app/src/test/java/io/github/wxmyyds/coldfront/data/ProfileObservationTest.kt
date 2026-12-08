package io.github.wxmyyds.coldfront.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import io.github.wxmyyds.coldfront.domain.ConnectionState
import io.github.wxmyyds.coldfront.domain.CoolerLiveState
import io.github.wxmyyds.coldfront.domain.CoolerProfile
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileObservationTest {
    @Test
    fun `dedupe and deletion emit list and default changes in the same snapshot`() = runTest {
        val duplicate = profile(id = "duplicate")
        val active = profile(id = "active")
        val other = profile(id = "other", address = OTHER_MAC)
        val backing = TestPreferencesStore(profilePreferences(
            duplicate, active, other, active = active.id, default = duplicate.id,
        ))
        val store = CountingStore(backing)
        val repository = ProfileRepository(store, UnconfinedTestDispatcher(testScheduler))
        val values = mutableListOf<ProfileSnapshot>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            repository.observeProfileSnapshot { throw it }.toList(values)
        }
        val recorded = repository.recordConnection(CoolerLiveState(
            connection = ConnectionState.CONNECTED,
            deviceType = active.deviceType,
            deviceAddress = active.macAddress,
        ))!!
        runCurrent()
        repository.delete(recorded.id)
        runCurrent()

        assertEquals(listOf(
            ProfileSnapshot(listOf(duplicate, active, other), duplicate, profilesLoaded = true),
            ProfileSnapshot(listOf(recorded, other), recorded, profilesLoaded = true),
            ProfileSnapshot(listOf(other), null, profilesLoaded = true),
        ), values)
        assertEquals(1, store.collections)
        assertEquals(3, store.snapshots)
    }

    @Test
    fun `corrupt document waits for repair and clearing default retains the last valid list`() = runTest {
        val saved = profile()
        val corrupt = mutablePreferencesOf(profilesKey to "[", defaultKey to saved.id)
        val backing = TestPreferencesStore(corrupt)
        val store = CountingStore(backing)
        val repository = ProfileRepository(store, UnconfinedTestDispatcher(testScheduler))
        val errors = mutableListOf<IOException>()
        val values = mutableListOf<ProfileSnapshot>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            repository.observeProfileSnapshot(errors::add).toList(values)
        }
        assertEquals(1, errors.size)
        assertTrue(values.isEmpty())
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(1, store.collections)
        assertEquals(1, store.snapshots)
        assertTrue(backing.commits.isEmpty())
        assertEquals("[", backing.snapshot[profilesKey])

        val valid = ProfileSnapshot(listOf(saved), saved, profilesLoaded = true)
        backing.updateData { profilePreferences(saved, default = saved.id) }
        runCurrent()
        backing.updateData { corrupt }
        runCurrent()
        backing.updateData { mutablePreferencesOf(profilesKey to "{", defaultKey to saved.id) }
        runCurrent()
        assertEquals(2, errors.size)
        assertEquals(listOf(valid), values)

        repository.setDefaultProfile(null)
        runCurrent()
        assertEquals(listOf(valid, valid.copy(defaultProfile = null)), values)
        assertEquals("{", backing.snapshot[profilesKey])
        assertEquals(2, errors.size)

        backing.updateData { profilePreferences() }
        runCurrent()
        assertEquals(ProfileSnapshot(emptyList(), null, profilesLoaded = true), values.last())
        assertEquals(1, store.collections)
    }

    @Test
    fun `clearing default before the first successful decode publishes OFF with list still loading`() = runTest {
        val backing = TestPreferencesStore(mutablePreferencesOf(profilesKey to "[", defaultKey to "saved"))
        val repository = ProfileRepository(backing, UnconfinedTestDispatcher(testScheduler))
        val errors = mutableListOf<IOException>()
        val values = mutableListOf<ProfileSnapshot>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            repository.observeProfileSnapshot(errors::add).toList(values)
        }
        assertTrue(values.isEmpty())
        repository.setDefaultProfile(null)
        runCurrent()
        assertEquals(listOf(ProfileSnapshot(emptyList(), null, profilesLoaded = false)), values)
        assertEquals("[", backing.snapshot[profilesKey])
        assertEquals(1, errors.size)

        backing.updateData { profilePreferences() }
        runCurrent()
        assertEquals(ProfileSnapshot(emptyList(), null, profilesLoaded = true), values.last())
    }

    @Test
    fun `retrying DataStore IO retains the valid list when the next document is corrupt`() = runTest {
        val saved = profile()
        val diskFailure = IOException("disk read failed")
        var attempts = 0
        val store = object : DataStore<Preferences> by TestPreferencesStore() {
            override val data: Flow<Preferences> = flow {
                if (++attempts == 1) {
                    emit(profilePreferences(saved, default = saved.id))
                    throw diskFailure
                }
                emit(mutablePreferencesOf(profilesKey to "["))
            }
        }
        val errors = mutableListOf<IOException>()
        val values = mutableListOf<ProfileSnapshot>()
        ProfileRepository(store).observeProfileSnapshot(errors::add).toList(values)
        val valid = ProfileSnapshot(listOf(saved), saved, profilesLoaded = true)
        assertEquals(listOf(valid, valid.copy(defaultProfile = null)), values)
        assertEquals(2, errors.size)
        assertSame(diskFailure, errors.first())
    }

    @Test
    fun `service observer retains the target on corruption and clears the reference immediately`() = runTest {
        val saved = profile()
        val backing = TestPreferencesStore(profilePreferences(saved, service = saved.id))
        val store = CountingStore(backing)
        val repository = ProfileRepository(store, UnconfinedTestDispatcher(testScheduler))
        val errors = mutableListOf<IOException>()
        val values = mutableListOf<CoolerProfile?>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            repository.observeServiceProfile(errors::add).retryStorageReads {
                throw AssertionError("Decode errors must not trigger read retries", it)
            }.toList(values)
        }
        val corrupt = mutablePreferencesOf(profilesKey to "[", serviceKey to saved.id)
        backing.updateData { corrupt }
        runCurrent()
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(listOf(saved), values)
        assertEquals(1, errors.size)
        assertEquals(1, store.collections)
        assertEquals(2, store.snapshots)

        repository.setServiceProfile(null)
        runCurrent()
        assertEquals(listOf(saved, null), values)
        assertEquals("[", backing.snapshot[profilesKey])
        assertEquals(1, errors.size)

        backing.updateData { corrupt }
        runCurrent()
        assertEquals(2, errors.size)
        assertEquals(listOf(saved, null), values)
        backing.updateData { profilePreferences(saved, service = saved.id) }
        runCurrent()
        assertEquals(listOf(saved, null, saved), values)
        backing.updateData { corrupt }
        runCurrent()
        assertEquals(3, errors.size)
        assertEquals(listOf(saved, null, saved), values)
        assertEquals(1, store.collections)
    }

    @Test
    fun `recovering observers propagate cancellation and programming errors`() = runTest {
        for (failure in listOf(CancellationException("cancel"), IllegalStateException("bug"))) {
            val repository = ProfileRepository(object : DataStore<Preferences> {
                override val data: Flow<Preferences> = flow { throw failure }
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                    error("No write expected")
            })
            val reported = mutableListOf<IOException>()
            for (observation in observations(repository, reported::add)) {
                assertSame(failure, expectFailure<Exception> { observation.first() })
            }
            assertTrue(reported.isEmpty())
        }
    }

    @Test
    fun `observer callbacks are per collection and downstream IO exceptions are never retried`() = runTest {
        val saved = profile()
        val backing = TestPreferencesStore(mutablePreferencesOf(
            profilesKey to "[", defaultKey to saved.id, serviceKey to saved.id,
        ))
        val repository = ProfileRepository(backing, UnconfinedTestDispatcher(testScheduler))
        val errors = mutableListOf<IOException>()
        for (observation in observations(repository, errors::add)) {
            val values = mutableListOf<Any?>()
            val first = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { observation.toList(values) }
            val second = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { observation.toList(values) }
            assertTrue(values.isEmpty())
            first.cancel()
            second.cancel()
        }
        assertEquals(4, errors.size)

        backing.updateData { profilePreferences(saved, service = saved.id, default = saved.id) }
        val downstreamFailure = IOException("consumer failed")
        errors.clear()
        for (observation in observations(repository, errors::add)) {
            assertSame(downstreamFailure, expectFailure<IOException> {
                observation.collect { throw downstreamFailure }
            })
        }
        assertTrue(errors.isEmpty())
    }

    private fun observations(
        repository: ProfileRepository,
        reportError: (IOException) -> Unit,
    ): List<Flow<Any?>> = listOf(
        repository.observeProfileSnapshot(reportError),
        repository.observeServiceProfile(reportError),
    )

    private class CountingStore(private val backing: TestPreferencesStore) : DataStore<Preferences> by backing {
        var collections = 0
        var snapshots = 0
        override val data: Flow<Preferences> = flow {
            collections++
            backing.data.collect {
                snapshots++
                emit(it)
            }
        }
    }
}
