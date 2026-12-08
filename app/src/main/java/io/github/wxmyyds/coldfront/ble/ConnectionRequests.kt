package io.github.wxmyyds.coldfront.ble

import io.github.wxmyyds.coldfront.domain.ConnectionState
import io.github.wxmyyds.coldfront.domain.CoolerDeviceType
import io.github.wxmyyds.coldfront.domain.CoolerLiveState

/** Main-confined intent history. Transport failures do not erase a newer user's request. */
internal class ConnectionRequests {
    var version: Long = 0L
        private set

    fun invalidate() { version++ }

    fun isCurrent(requestVersion: Long): Boolean = version == requestVersion

    /** Automatic service restoration must not supersede any in-process user intent. */
    fun canRestoreAutomatically(): Boolean = version == 0L

    /** Record even a duplicate intent so suspended background work cannot override it. */
    fun begin(state: CoolerLiveState, address: String, type: CoolerDeviceType): Boolean {
        invalidate()
        val sameTarget = address.equals(state.deviceAddress, ignoreCase = true) && type == state.deviceType
        val reusable = when (state.connection) {
            ConnectionState.CONNECTING, ConnectionState.DISCOVERING -> true
            ConnectionState.CONNECTED -> !state.telemetryDegraded
            else -> false
        }
        return !sameTarget || !reusable
    }
}
