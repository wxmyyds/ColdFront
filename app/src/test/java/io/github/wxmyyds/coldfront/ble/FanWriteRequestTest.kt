package io.github.wxmyyds.coldfront.ble

import io.github.wxmyyds.coldfront.domain.ConnectionState
import io.github.wxmyyds.coldfront.domain.CoolerBleConstants
import io.github.wxmyyds.coldfront.domain.CoolerCapabilities
import io.github.wxmyyds.coldfront.domain.CoolerDeviceType
import io.github.wxmyyds.coldfront.domain.CoolerLiveState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FanWriteRequestTest {
    private val limited = CoolerLiveState(
        connection = ConnectionState.CONNECTED,
        deviceType = CoolerDeviceType.JACKET_8_PRO,
        fanRaw = 80,
        fanLimit = 4,
        capabilities = CoolerCapabilities(fanControl = true),
        confirmedConfiguration = setOf(CoolerBleConstants.FAN_SPEED_CHARACTERISTIC_UUID),
    )

    @Test
    fun `debounced clamp is decided after waiting for GATT`() = runTest {
        val cases = listOf(
            Triple(limited.copy(smartOn = true), false, null),
            Triple(limited, true, null),
            Triple(limited.copy(fanLimit = 8), false, null),
            Triple(limited.copy(fanLimit = 2), false, 52),
            Triple(limited.copy(fanRaw = 52), false, null),
        )
        for ((atDispatch, modeEnabling, expected) in cases) {
            val queue = GattOperationQueue(onTimeout = { error("Unexpected timeout") })
            val owner = Any()
            val otherTarget = Any()
            val fan = Any()
            val read = GattOperationQueue.Kind.READ
            val write = GattOperationQueue.Kind.WRITE
            val busy = async { queue.execute(owner, otherTarget, read, 1000, { true }) { true } }
            runCurrent()

            var state = limited
            var enabling = false
            var payload: Int? = null
            var sent: Int? = null
            val request = FanWriteRequest.Limit(manualTarget = null)
            assertEquals(64, request.effectiveRaw(state, enabling))
            val clamping = async {
                delay(150)
                queue.execute(owner, fan, write, 1000, { true }, canStart = {
                    payload = request.effectiveRaw(state, enabling)
                    payload != null
                }) {
                    sent = payload
                    true
                }
            }
            advanceTimeBy(150)
            runCurrent()
            assertNull(sent)
            state = atDispatch
            enabling = modeEnabling
            assertTrue(queue.complete(owner, otherTarget, read, GattOperationQueue.Result(true)))
            assertTrue(busy.await().success)
            runCurrent()
            assertEquals(expected, sent)
            if (expected != null) {
                assertTrue(queue.complete(owner, fan, write, GattOperationQueue.Result(true)))
            }
            assertEquals(expected != null, clamping.await().success)
        }
    }

    @Test
    fun `manual request respects latest limit and yields to Smart`() {
        val request = FanWriteRequest.Manual(80)
        assertEquals(64, request.effectiveRaw(limited, modeEnabling = false))
        assertEquals(52, request.effectiveRaw(limited.copy(fanLimit = 2), modeEnabling = false))
        assertEquals(80, request.effectiveRaw(limited.copy(fanLimit = 8), modeEnabling = false))
        assertNull(request.effectiveRaw(limited.copy(smartOn = true), modeEnabling = false))
    }
}
