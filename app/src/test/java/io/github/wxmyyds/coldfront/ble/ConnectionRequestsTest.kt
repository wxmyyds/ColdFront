package io.github.wxmyyds.coldfront.ble

import io.github.wxmyyds.coldfront.domain.ConnectionState
import io.github.wxmyyds.coldfront.domain.CoolerDeviceType
import io.github.wxmyyds.coldfront.domain.CoolerLiveState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionRequestsTest {
    private val address = "AA:BB:CC:DD:EE:FF"
    private val type = CoolerDeviceType.JACKET_8_PRO
    private val state = CoolerLiveState(
        deviceAddress = address, deviceType = type, connectionSessionId = 1L,
    )

    @Test
    fun `duplicate requests reuse connecting discovering and healthy connected sessions`() {
        for (phase in listOf(ConnectionState.CONNECTING, ConnectionState.DISCOVERING, ConnectionState.CONNECTED)) {
            val requests = ConnectionRequests()
            val oldVersion = requests.version
            assertFalse(requests.begin(state.copy(connection = phase), address.lowercase(), type))
            // A duplicate user click still supersedes suspended background work.
            assertFalse(requests.isCurrent(oldVersion))
        }
    }

    @Test
    fun `failed disconnected degraded or different target requests open a new session`() {
        val requests = ConnectionRequests()
        for (phase in listOf(ConnectionState.FAILED, ConnectionState.DISCONNECTED)) {
            assertTrue(requests.begin(state.copy(connection = phase), address, type))
        }
        val connected = state.copy(connection = ConnectionState.CONNECTED)
        assertTrue(requests.begin(connected.copy(telemetryDegraded = true), address, type))
        assertTrue(requests.begin(connected, "11:22:33:44:55:66", type))
        assertTrue(requests.begin(connected, address, CoolerDeviceType.JACKET_6_PRO))
    }

    @Test
    fun `an automatic restore cannot preempt an earlier explicit intent`() {
        val requests = ConnectionRequests()
        assertTrue(requests.canRestoreAutomatically())
        requests.begin(state, address, type)
        assertFalse(requests.canRestoreAutomatically())
    }

    @Test
    fun `sticky restore keeps the confirmed service intent until superseded`() {
        val requests = ConnectionRequests()
        requests.invalidate()
        val version = requests.version
        requests.confirmServiceOwner(version)
        assertTrue(requests.begin(state, address, type, userIntent = false))
        assertTrue(requests.isCurrent(version))
        assertTrue(requests.canRestoreAutomatically())
        requests.invalidate()
        assertFalse(requests.canRestoreAutomatically())
    }

    @Test
    fun `manual connection followed by failure or disconnect supersedes a suspended profile read`() = runTest {
        for (disconnect in listOf(false, true)) {
            val requests = ConnectionRequests()
            val readComplete = CompletableDeferred<Unit>()
            var backgroundDialed = false
            val background = launch {
                val requestVersion = requests.version
                readComplete.await()
                if (requests.isCurrent(requestVersion)) backgroundDialed = true
            }
            runCurrent()
            assertTrue(requests.begin(state, address, type))
            // A failed transport does not change intent history. Explicit disconnect advances it.
            if (disconnect) requests.invalidate()
            readComplete.complete(Unit)
            background.join()
            assertFalse(backgroundDialed)
        }
    }
}
