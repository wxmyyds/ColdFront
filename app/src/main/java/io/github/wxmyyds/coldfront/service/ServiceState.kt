package io.github.wxmyyds.coldfront.service

import io.github.wxmyyds.coldfront.ble.ConnectionRequests
import io.github.wxmyyds.coldfront.data.ProfileRepository
import io.github.wxmyyds.coldfront.domain.ConnectionState
import io.github.wxmyyds.coldfront.domain.CoolerLiveState
import io.github.wxmyyds.coldfront.domain.CoolerProfile
import io.github.wxmyyds.coldfront.ui.i18n.AppStrings
import kotlinx.coroutines.flow.Flow

/**
 * Queue service-target invalidations while a start command is still loading its target.
 * Commands are serialized, so validation runs afterward and rereads persisted intent. This avoids
 * stopping the service on the initial empty snapshot emitted before the first start.
 */
internal suspend fun Flow<CoolerProfile?>.collectTargetInvalidations(
    latestStartId: () -> Int,
    enqueueValidation: (Int) -> Unit,
) {
    collect { saved ->
        val startId = latestStartId()
        if (saved == null && startId > 0) enqueueValidation(startId)
    }
}

/** The version belongs to the tile click and survives Intent delivery and queueing. */
internal data class AutoStartRequest(val profileId: String, val connectionRequestVersion: Long) {
    suspend fun persistIfCurrent(profiles: ProfileRepository, requests: ConnectionRequests): CoolerProfile? =
        profiles.setServiceProfile(profileId) { requests.isCurrent(connectionRequestVersion) }
            ?.takeIf { requests.isCurrent(connectionRequestVersion) }
}

/** Capture the address and connection session before a UI or tile action can suspend. */
internal data class ManualControlTarget(val address: String, val sessionId: Long) {
    fun matches(state: CoolerLiveState): Boolean = state.isConnected &&
        sessionId == state.connectionSessionId && address.equals(state.deviceAddress, ignoreCase = true)

    companion object {
        fun from(state: CoolerLiveState): ManualControlTarget? =
            if (state.isConnected) state.deviceAddress?.let { ManualControlTarget(it, state.connectionSessionId) }
            else null
    }
}

/** Reject a tile action if the connection changed or points at another saved device. */
internal fun tileStartProfile(
    requested: CoolerLiveState,
    current: CoolerLiveState,
    active: CoolerProfile?,
): CoolerProfile? {
    if (active == null || !active.deviceType.supportsAutoMode) return null
    if (requested.connectionSessionId != current.connectionSessionId ||
        requested.connection != current.connection ||
        requested.deviceAddress != current.deviceAddress ||
        requested.deviceType != current.deviceType ||
        requested.smartOn != current.smartOn
    ) return null
    val running = current.connection in setOf(
        ConnectionState.CONNECTED, ConnectionState.CONNECTING, ConnectionState.DISCOVERING,
    )
    if (running && (!active.macAddress.equals(current.deviceAddress, ignoreCase = true) ||
            active.deviceType != current.deviceType)
    ) return null
    return active
}

/** Explicit activation and reconnect replace a quarantined GATT session, even if state is still CONNECTED. */
internal fun serviceNeedsConnection(profile: CoolerProfile, state: CoolerLiveState): Boolean =
    state.telemetryDegraded || !profile.matches(state) || state.connection !in setOf(
        ConnectionState.CONNECTED, ConnectionState.CONNECTING, ConnectionState.DISCOVERING,
    )

internal fun CoolerProfile.matches(state: CoolerLiveState): Boolean =
    macAddress.equals(state.deviceAddress, ignoreCase = true) && deviceType == state.deviceType

/** Every visible notification field, including actions, is part of deduplication. */
internal data class ServiceNotification(
    val text: String,
    val fanPercent: Int,
    val showReconnect: Boolean,
)

internal fun serviceNotification(
    state: CoolerLiveState,
    strings: AppStrings,
    activationFailed: Boolean,
): ServiceNotification = ServiceNotification(
    text = when {
        state.isConnected && activationFailed -> strings.serviceControlFailed
        state.isConnected && state.telemetryDegraded -> strings.telemetryDegradedTitle
        state.isConnected && state.smartOn -> strings.serviceAutoOn
        state.isConnected -> strings.serviceManual
        state.connection == ConnectionState.CONNECTING ||
            state.connection == ConnectionState.DISCOVERING -> strings.homeConnecting
        state.connection == ConnectionState.FAILED -> strings.homeConnectionFailed
        else -> strings.serviceReconnect
    },
    fanPercent = state.fanPercent,
    showReconnect = !state.isConnected || activationFailed || state.telemetryDegraded,
)
