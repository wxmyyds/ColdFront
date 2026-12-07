package io.github.wxmyyds.coldfront.domain

import java.util.UUID

/** A null reduction means the payload carried neither a parsed value nor an unknown light mode. */
internal object CoolerTelemetryReducer {
    data class Update(
        val state: CoolerLiveState,
        val temperatureReported: Boolean = false,
        val configurationUuid: UUID? = null,
        val unknownLightMode: Boolean = false,
    )

    fun reduce(state: CoolerLiveState, uuid: UUID, value: ByteArray): Update? = when (uuid) {
        CoolerBleConstants.TEMPERATURE_NOTIFICATION_UUID -> if (state.deviceType?.usesJacket6ProFamilyProtocol == true) {
            temperatureWithoutCalibration(state, value)
        } else temperature(state, value)
        CoolerBleConstants.FAN_SPEED_CHARACTERISTIC_UUID -> (if (state.deviceType?.usesJacket6ProFamilyProtocol == true) {
            Jacket6ProProtocol.fanUpdate(state, value)
        } else state.deviceType?.let { type ->
            CoolerTelemetryParser.fanPercent(value, type)?.let {
                Update(state.copy(fanPercent = it, fanRaw = value[0].toInt() and 0xFF))
            }
        })?.copy(configurationUuid = uuid)
        CoolerBleConstants.LIGHT_CONTROL_UUID -> light(state, value)
        CoolerBleConstants.COOLING_SWITCH_UUID -> (if (state.deviceType?.usesJacket6ProFamilyProtocol == true) {
            value.firstOrNull()?.let { Jacket6ProProtocol.hallUpdate(state, it) }
        } else when (value.firstOrNull()) {
            CoolerBleConstants.COOLING_SWITCH_ON -> Update(state.copy(coolingOn = true).withFanMode())
            CoolerBleConstants.COOLING_SWITCH_OFF -> Update(state.copy(coolingOn = false).withFanMode())
            else -> null
        })?.copy(configurationUuid = uuid)
        CoolerBleConstants.STATUS_UUID -> if (state.deviceType?.usesJacket6ProFamilyProtocol == true) {
            Jacket6ProProtocol.statusUpdate(state, value)
        } else when (CoolerTelemetryParser.unsignedByte(value)) {
            // 1015 is always tagged. Unlike 1014, [04] alone is not a temperature sample.
            CoolerBleConstants.STATUS_TAG_TEMPERATURE -> if (value.size >= 2) temperature(state, value) else null
            CoolerBleConstants.STATUS_TAG_FAN_RPM ->
                CoolerTelemetryParser.bigEndianShort(value.copyOfRange(1, value.size))?.let {
                    Update(state.copy(fanRpm = it))
                }
            CoolerBleConstants.STATUS_TAG_FAN_POWER ->
                value.getOrNull(1)?.let { Update(state.copy(powerW = it.toInt() and 0xFF)) }
            // 官方 `b.smali` 的 tag `0x7` 分支中，byte1 是供电功率限档索引，范围为 0 到 8。
            CoolerBleConstants.STATUS_TAG_FAN_LIMIT ->
                value.getOrNull(1)?.let { Update(state.copy(fanLimit = it.toInt() and 0xFF)) }
            else -> null
        }
        CoolerBleConstants.RPM_UUID -> CoolerTelemetryParser.bigEndianShort(value)?.let {
            Update(state.copy(fanRpm = it))
        }
        CoolerBleConstants.POWER_UUID -> CoolerTelemetryParser.unsignedByte(value)?.let {
            Update(state.copy(powerW = it))
        }
        CoolerBleConstants.PROTECTION_UUID -> CoolerTelemetryParser.unsignedByte(value)?.let {
            Update(state.copy(overcoldOn = it and 0x04 != 0), configurationUuid = uuid)
        }
        CoolerBleConstants.BOOST_CONTROL_UUID -> booleanSwitch(value)?.let {
            Update(state.copy(boostOn = it), configurationUuid = uuid)
        }
        CoolerBleConstants.AUTO_MODE_CONTROL_UUID -> booleanSwitch(value)?.let {
            Update(state.copy(smartOn = it).withFanMode(), configurationUuid = uuid)
        }
        else -> null
    }

    private fun light(state: CoolerLiveState, value: ByteArray): Update? {
        val mode = value.firstOrNull() ?: return null
        val uuid = CoolerBleConstants.LIGHT_CONTROL_UUID
        if (LightEffect.fromCode(mode) == null) {
            return Update(state, configurationUuid = uuid, unknownLightMode = true)
        }
        return RGBConfig.fromNotification(value, state.rgb)?.let {
            Update(state.copy(rgb = it), configurationUuid = uuid)
        }
    }

    private fun booleanSwitch(value: ByteArray): Boolean? = when (CoolerTelemetryParser.unsignedByte(value)) {
        0 -> false
        1 -> true
        else -> null
    }

    private fun temperature(state: CoolerLiveState, value: ByteArray): Update? =
        CoolerTelemetryParser.temperature(value)?.let {
            Update(state.copy(temperatureC = it), temperatureReported = true)
        }

    private fun temperatureWithoutCalibration(state: CoolerLiveState, value: ByteArray): Update? =
        CoolerTelemetryParser.temperatureWithoutCalibration(value)?.let {
            Update(state.copy(temperatureC = it), temperatureReported = true)
        }
}

internal fun CoolerLiveState.withFanMode(): CoolerLiveState = copy(
    fanMode = if (!coolingOn) FanMode.OFF else if (smartOn) FanMode.AUTO else FanMode.MANUAL,
)
