package io.github.wxmyyds.coldfront.service

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import io.github.wxmyyds.coldfront.ble.ConnectionRequests
import io.github.wxmyyds.coldfront.data.OTHER_MAC
import io.github.wxmyyds.coldfront.data.ProfileRepository
import io.github.wxmyyds.coldfront.data.TestPreferencesStore
import io.github.wxmyyds.coldfront.data.expectFailure
import io.github.wxmyyds.coldfront.data.profile
import io.github.wxmyyds.coldfront.data.profilePreferences
import io.github.wxmyyds.coldfront.data.serviceKey
import io.github.wxmyyds.coldfront.domain.CoolerDeviceType
import io.github.wxmyyds.coldfront.domain.CoolerLiveState
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoStartRequestTest {
    private val previous = profile(id = "previous")
    private val proposed = profile(id = "proposed", address = OTHER_MAC)
    private val requests = ConnectionRequests()

    private fun tileRequest() = AutoStartRequest(proposed.id, requests.version)

    private fun preferences(initialTarget: String? = previous.id) =
        profilePreferences(previous, proposed, service = initialTarget)

    @Test
    fun `newer connect during delivery rejects the tile request without touching storage`() = runTest {
        val store = TestPreferencesStore(preferences())
        val repository = ProfileRepository(store)
        val delivered = CompletableDeferred<AutoStartRequest>()
        val original = tileRequest()
        val handled = async { delivered.await().persistIfCurrent(repository, requests) }

        requests.begin(CoolerLiveState(), previous.macAddress, previous.deviceType)
        delivered.complete(original)

        assertNull(handled.await())
        assertTrue(store.commits.isEmpty())
        assertEquals(previous, repository.loadServiceProfile())
    }

    @Test
    fun `newer disconnect while waiting to enter the transaction prevents the write`() = runTest {
        val store = GatedStore(preferences(), waitBeforeTransform = true)
        val repository = ProfileRepository(store)
        val request = tileRequest()
        val handled = async { request.persistIfCurrent(repository, requests) }

        store.waiting.await()
        requests.invalidate()
        store.resume.complete(Unit)

        assertNull(handled.await())
        assertEquals(previous, repository.loadServiceProfile())
        assertEquals(listOf(previous.id), store.backing.commits.map { it[serviceKey] })
    }

    @Test
    fun `a transport request after admission only suppresses live activation`() = runTest {
        val store = GatedStore(preferences())
        val repository = ProfileRepository(store)
        val request = tileRequest()
        val handled = async { request.persistIfCurrent(repository, requests) }

        store.waiting.await()
        requests.invalidate()
        store.resume.complete(Unit)

        assertNull(handled.await())
        assertEquals(listOf(proposed.id), store.backing.commits.map { it[serviceKey] })
        val restarted = ProfileRepository(TestPreferencesStore(store.backing.snapshot))
        assertEquals(proposed, restarted.loadServiceProfile())
    }

    @Test
    fun `a newer opt-out clears the admitted auto target`() = runTest {
        val store = GatedStore(preferences())
        val repository = ProfileRepository(store)
        val request = tileRequest()
        val handled = async { request.persistIfCurrent(repository, requests) }
        store.waiting.await()

        requests.invalidate()
        val stopVersion = requests.version
        val optOut = async(start = CoroutineStart.UNDISPATCHED) {
            repository.clearServiceProfile { requests.isCurrent(stopVersion) }
        }
        store.resume.complete(Unit)

        assertNull(handled.await())
        optOut.await()
        assertEquals(listOf(proposed.id, null), store.backing.commits.map { it[serviceKey] })
        assertNull(repository.loadServiceProfile())
    }

    @Test
    fun `a stop superseded before admission leaves the newer auto target alone`() = runTest {
        val store = GatedStore(preferences(), waitBeforeTransform = true)
        val repository = ProfileRepository(store)
        val stopVersion = requests.version
        val optOut = async { repository.clearServiceProfile { requests.isCurrent(stopVersion) } }
        store.waiting.await()

        requests.invalidate()
        store.resume.complete(Unit)
        optOut.await()

        assertEquals(previous, repository.loadServiceProfile())
    }

    @Test
    fun `a queued deletion sees the confirmed target and is never undone`() = runTest {
        for (removed in listOf(previous, proposed)) {
            val store = GatedStore(preferences())
            val repository = ProfileRepository(store)
            val request = tileRequest()
            val handled = async { request.persistIfCurrent(repository, requests) }
            store.waiting.await()

            requests.invalidate()
            val deletion = async(start = CoroutineStart.UNDISPATCHED) { ProfileRepository(store).delete(removed.id) }
            val recoveryRead = async(start = CoroutineStart.UNDISPATCHED) {
                ProfileRepository(store).loadServiceProfile()
            }
            val deletionWaiting = !deletion.isCompleted
            val recoveryWaiting = !recoveryRead.isCompleted
            store.resume.complete(Unit)

            assertTrue(deletionWaiting)
            assertTrue(recoveryWaiting)
            assertNull(handled.await())
            assertEquals(removed, deletion.await())
            val expected = proposed.takeUnless { it == removed }
            assertEquals(expected, recoveryRead.await())
            assertEquals(expected, repository.loadServiceProfile())
        }
    }

    @Test
    fun `cancellation before the store commits leaves the previous target`() = runTest {
        val store = GatedStore(preferences())
        val repository = ProfileRepository(store)
        val request = tileRequest()
        val command = launch { request.persistIfCurrent(repository, requests) }
        store.waiting.await()

        command.cancel()
        store.resume.complete(Unit)
        command.join()

        assertTrue(command.isCancelled)
        assertEquals(previous, repository.loadServiceProfile())
        assertTrue(store.backing.commits.all { it[serviceKey] == previous.id })
    }

    @Test
    fun `a failed disk write preserves the previous recovery target`() = runTest {
        val failure = IOException("disk write failed")
        val backing = TestPreferencesStore(preferences())
        val store = object : DataStore<Preferences> by backing {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                backing.updateData { current ->
                    transform(current)
                    throw failure
                }
        }
        val repository = ProfileRepository(store)

        assertSame(failure, expectFailure<IOException> { tileRequest().persistIfCurrent(repository, requests) })
        assertTrue(backing.commits.isEmpty())
        assertEquals(previous, repository.loadServiceProfile())
    }

    @Test
    fun `an unsupported profile never replaces the previous recovery target`() = runTest {
        val unsupported = proposed.copy(deviceType = CoolerDeviceType.JACKET_2)
        val store = TestPreferencesStore(profilePreferences(previous, unsupported, service = previous.id))
        val repository = ProfileRepository(store)

        expectFailure<IOException> { tileRequest().persistIfCurrent(repository, requests) }
        assertTrue(store.commits.isEmpty())
        assertEquals(previous, repository.loadServiceProfile())
    }

    @Test
    fun `current request returns the committed profile without rereading storage`() = runTest {
        val backing = TestPreferencesStore(preferences())
        val store = object : DataStore<Preferences> by backing {
            override val data = flow<Preferences> { error("Activation must use the transaction snapshot") }
        }
        val repository = ProfileRepository(store)

        assertEquals(proposed, tileRequest().persistIfCurrent(repository, requests))
        assertEquals(listOf(proposed.id), backing.commits.map { it[serviceKey] })
    }

    private class GatedStore(
        initial: Preferences,
        val backing: TestPreferencesStore = TestPreferencesStore(initial),
        private val waitBeforeTransform: Boolean = false,
    ) : DataStore<Preferences> by backing {
        val waiting = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            backing.updateData { current ->
                if (waitBeforeTransform) waitOnce()
                transform(current).also { if (!waitBeforeTransform) waitOnce() }
            }

        private suspend fun waitOnce() {
            if (waiting.complete(Unit)) resume.await()
        }
    }
}
