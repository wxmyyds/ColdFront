package io.github.wxmyyds.coldfront.ble

import io.github.wxmyyds.coldfront.domain.CoolerBleConstants
import io.github.wxmyyds.coldfront.domain.CoolerLiveState

/** Normalize before deduplicating so clamped and snapped slider requests share one pending write. */
internal fun fanWriteTarget(state: CoolerLiveState, raw: Int): Int? {
    val type = state.deviceType ?: return null
    val clamped = raw.coerceIn(type.rawMin, type.rawMax)
    val limited = state.fanRawLimit?.let { minOf(clamped, it) } ?: clamped
    val target = CoolerBleConstants.snapToGearRaw(limited, type)
    // Only coalesce an outstanding intent. Read-back is not an outstanding write: retries after a
    // failure must remain possible, as must reversing a pending request back to the reported value.
    return target.takeUnless { it == state.pendingFanRaw }
}
