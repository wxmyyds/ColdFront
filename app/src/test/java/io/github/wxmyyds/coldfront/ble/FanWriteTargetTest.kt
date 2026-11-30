package io.github.wxmyyds.coldfront.ble

import io.github.wxmyyds.coldfront.domain.CoolerDeviceType
import io.github.wxmyyds.coldfront.domain.CoolerLiveState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FanWriteTargetTest {
    private val state = CoolerLiveState(deviceType = CoolerDeviceType.JACKET_8_PRO, fanRaw = 40)

    @Test
    fun `repeated slider positions in the same gear do not replace the pending write`() {
        val pending = state.copy(pendingFanRaw = 76)
        for (raw in 75..78) assertNull(fanWriteTarget(pending, raw))
        assertEquals(80, fanWriteTarget(pending, 79))
    }

    @Test
    fun `reversing back to the reported speed supersedes an opposing pending write`() {
        assertEquals(40, fanWriteTarget(state.copy(pendingFanRaw = 80), 40))
    }

    @Test
    fun `cleared pending intent permits retry even if readback already equals the target`() {
        assertNull(fanWriteTarget(state.copy(pendingFanRaw = 40), 40))
        assertEquals(40, fanWriteTarget(state, 40))
        assertEquals(40, fanWriteTarget(state.copy(connectionSessionId = 2L), 40))
    }

    @Test
    fun `a new power limit supersedes a higher pending request then coalesces repeated drags`() {
        val limited = state.copy(fanLimit = 6, pendingFanRaw = 80)
        assertEquals(72, fanWriteTarget(limited, 80))
        for (raw in 72..80) assertNull(fanWriteTarget(limited.copy(pendingFanRaw = 72), raw))
        assertEquals(68, fanWriteTarget(limited.copy(pendingFanRaw = 72), 68))
    }

    @Test
    fun `deduplication respects every model gear grid and clamps out of range requests`() {
        for (type in CoolerDeviceType.entries) {
            val model = state.copy(deviceType = type)
            assertEquals(type.rawMin, fanWriteTarget(model, Int.MIN_VALUE))
            assertEquals(type.rawMax, fanWriteTarget(model, Int.MAX_VALUE))
            assertNull(fanWriteTarget(model.copy(pendingFanRaw = type.rawMax), Int.MAX_VALUE))
        }
        assertNull(fanWriteTarget(CoolerLiveState(), 80))
    }
}
