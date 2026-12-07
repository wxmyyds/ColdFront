package io.github.wxmyyds.coldfront.ui

import io.github.wxmyyds.coldfront.domain.CoolerDeviceType
import io.github.wxmyyds.coldfront.domain.CoolerLiveState
import io.github.wxmyyds.coldfront.domain.LightEffect
import io.github.wxmyyds.coldfront.domain.RGBConfig
import io.github.wxmyyds.coldfront.domain.RgbWriteState
import io.github.wxmyyds.coldfront.domain.RgbWriteStatus

/** Device fields needed by the RGB tab. Temperature, fan speed and RSSI are independent. */
internal data class RgbDeviceState(
    val deviceAddress: String?,
    val connectionSessionId: Long,
    val isConnected: Boolean,
    val deviceType: CoolerDeviceType?,
    val rgb: RGBConfig?,
    val rgbRevision: Long,
)

internal fun CoolerLiveState.rgbDeviceState() = RgbDeviceState(
    deviceAddress, connectionSessionId, isConnected, deviceType, rgb, rgbRevision,
)

/** Device state and the unsent draft stay separate. Only a matching write can clear the dirty flag. */
internal data class RgbEditorState(
    val address: String?,
    val sessionId: Long,
    val connected: Boolean,
    val config: RGBConfig,
    val dirty: Boolean = false,
    val submittedRequestId: Long? = null,
    val explicitApplyRequestId: Long? = null,
) {
    fun edit(config: RGBConfig): RgbEditorState = copy(
        config = config,
        dirty = true,
        submittedRequestId = null,
        explicitApplyRequestId = null,
    )

    fun submit(request: RgbWriteState, explicitApply: Boolean): RgbEditorState = copy(
        config = request.config,
        dirty = true,
        submittedRequestId = request.requestId,
        explicitApplyRequestId = request.requestId.takeIf { explicitApply },
    )

    fun currentWrite(write: RgbWriteState?): RgbWriteState? = write?.takeIf {
        connected && it.requestId == submittedRequestId && it.config == config
    }

    fun receive(device: RgbDeviceState, write: RgbWriteState?): RgbEditorState {
        // Check the saved connection identity as well as the values used as remember inputs:
        // navigation restoration may bring back a draft from another connection without exposing intermediate states.
        if (address != device.deviceAddress || sessionId != device.connectionSessionId ||
            connected != device.isConnected
        ) return fromDevice(device)
        val received = device.rgb ?: return this
        if (!connected) return this
        if (!dirty) {
            return if (received == config) this else copy(
                config = received,
                submittedRequestId = null,
                explicitApplyRequestId = null,
            )
        }
        val sent = currentWrite(write)?.takeIf { it.status == RgbWriteStatus.SENT }
        return if (sent != null && device.rgbRevision > sent.readbackRevisionAtWrite) {
            // A delivered write is not a new device value; a failed read leaves the previous snapshot.
            // The revision check also catches StateFlow conflating a matching report with a newer one.
            if (received == config) copy(dirty = false) else copy(
                config = received,
                dirty = false,
                submittedRequestId = null,
                explicitApplyRequestId = null,
            )
        } else this
    }

    companion object {
        fun fromDevice(device: RgbDeviceState) = RgbEditorState(
            address = device.deviceAddress,
            sessionId = device.connectionSessionId,
            connected = device.isConnected,
            config = device.rgb.takeIf { device.isConnected }
                ?: RGBConfig(LightEffect.ALWAYS_BRIGHT, 0, 80, 200),
        )
    }
}
