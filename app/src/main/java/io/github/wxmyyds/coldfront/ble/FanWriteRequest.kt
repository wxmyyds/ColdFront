package io.github.wxmyyds.coldfront.ble

import io.github.wxmyyds.coldfront.domain.CoolerBleConstants
import io.github.wxmyyds.coldfront.domain.CoolerLiveState

/** Keep the requested value separate from the raw value allowed when GATT can send it. */
internal sealed interface FanWriteRequest {
    val manualTarget: Int?

    data class Manual(override val manualTarget: Int) : FanWriteRequest
    data class Limit(override val manualTarget: Int?) : FanWriteRequest

    fun effectiveRaw(state: CoolerLiveState, modeEnabling: Boolean): Int? {
        if (modeEnabling) return null
        val type = state.deviceType ?: return null
        val limit = state.fanRawLimit
        val requested = when (this) {
            is Manual -> {
                if (!state.manualLevelEnabled) return null
                manualTarget
            }
            is Limit -> {
                // The caller waits for Boost OFF before requesting the clamp. Its read-back may lag.
                if (limit == null || !state.copy(boostOn = false).manualLevelEnabled) return null
                val intended = manualTarget ?: state.fanRaw ?: return null
                if (intended <= limit) return null
                limit
            }
        }
        val clamped = requested.coerceIn(type.rawMin, type.rawMax)
        return CoolerBleConstants.snapToGearRaw(limit?.let { minOf(clamped, it) } ?: clamped, type)
    }
}
