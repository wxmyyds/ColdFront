package io.github.wxmyyds.coldfront.ble

data class ScanState(
    val scanning: Boolean = false,
    val permissionGranted: Boolean = false,
    val locationServiceEnabled: Boolean = true,
    val bluetoothOn: Boolean = false,
    val errorCode: Int? = null,
    val browsePreemption: Long = 0,
)

internal fun ScanState.canScan(locationRequired: Boolean): Boolean =
    permissionGranted && bluetoothOn && (!locationRequired || locationServiceEnabled)

internal fun ScanState.failed(errorCode: Int): ScanState = copy(
    scanning = false,
    errorCode = errorCode,
)
