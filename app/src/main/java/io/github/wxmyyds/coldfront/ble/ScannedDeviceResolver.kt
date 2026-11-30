package io.github.wxmyyds.coldfront.ble

/** Consume one fresh scan result without reconstructing the platform device from its MAC. */
internal class ScannedDeviceResolver<T>(private val address: String) {
    private var resolved = false

    fun accept(candidateAddress: String, device: T, isCurrent: () -> Boolean, connect: (T) -> Unit): Boolean {
        if (resolved || !isCurrent() || !address.equals(candidateAddress, ignoreCase = true)) return false
        resolved = true
        connect(device)
        return true
    }
}
