package io.github.wxmyyds.coldfront.ble

import io.github.wxmyyds.coldfront.domain.CoolerBleConstants
import io.github.wxmyyds.coldfront.domain.CoolerLiveState
import io.github.wxmyyds.coldfront.domain.CoolerTelemetryReducer
import java.util.UUID

internal val configurationUuids = listOf(
    CoolerBleConstants.COOLING_SWITCH_UUID,
    CoolerBleConstants.FAN_SPEED_CHARACTERISTIC_UUID,
    CoolerBleConstants.LIGHT_CONTROL_UUID,
    CoolerBleConstants.AUTO_MODE_CONTROL_UUID,
    CoolerBleConstants.BOOST_CONTROL_UUID,
    CoolerBleConstants.PROTECTION_UUID,
)

/** Commit the logical control reported by the reducer, regardless of the transport UUID. */
internal fun confirmedConfigurationState(
    previous: CoolerLiveState,
    transportUuid: UUID,
    update: CoolerTelemetryReducer.Update?,
): CoolerLiveState {
    if (update == null) {
        // Even an undecodable direct light read keeps the existing manual recovery access.
        return if (transportUuid == CoolerBleConstants.LIGHT_CONTROL_UUID) {
            previous.copy(confirmedConfiguration = previous.confirmedConfiguration + transportUuid)
        } else previous
    }
    val uuid = update.configurationUuid ?: return update.state
    val parsedRgb = uuid == CoolerBleConstants.LIGHT_CONTROL_UUID && !update.unknownLightMode
    return update.state.copy(
        confirmedConfiguration = previous.confirmedConfiguration + uuid,
        rgbRevision = previous.rgbRevision + if (parsedRgb) 1L else 0L,
    )
}

private val powerLimitConfiguration = setOf(
    CoolerBleConstants.COOLING_SWITCH_UUID,
    CoolerBleConstants.FAN_SPEED_CHARACTERISTIC_UUID,
    CoolerBleConstants.AUTO_MODE_CONTROL_UUID,
    CoolerBleConstants.BOOST_CONTROL_UUID,
)

/** Reapply a limit received during discovery once the connection can enforce it. */
internal fun powerLimitNeedsEnforcement(previous: CoolerLiveState, current: CoolerLiveState): Boolean =
    current.isConnected && current.powerLimited && (
        previous.fanLimit != current.fanLimit || !previous.isConnected ||
            (!previous.boostOn && current.boostOn) || (previous.smartOn && !current.smartOn) ||
            (current.confirmedConfiguration - previous.confirmedConfiguration).any { it in powerLimitConfiguration }
        )
