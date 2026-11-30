package io.github.wxmyyds.coldfront.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannedDeviceResolverTest {
    private val address = "D0:00:FF:40:15:ED"
    // As on Android 16, the same MAC alone cannot distinguish these platform device identities.
    private data class Device(val address: String, val addressType: Int)

    @Test
    fun `connect receives the original random address device without reconstruction`() {
        val resolver = ScannedDeviceResolver<Device>(address)
        val scanned = Device(address, addressType = 1)
        var connected: Device? = null
        assertTrue(resolver.accept(address.lowercase(), scanned, { true }) { connected = it })
        assertSame(scanned, connected)
        assertEquals(1, connected!!.addressType)
    }

    @Test
    fun `other advertisers cannot consume the target or open GATT`() {
        val resolver = ScannedDeviceResolver<Device>(address)
        assertFalse(resolver.accept("11:22:33:44:55:66", Device("11:22:33:44:55:66", 0), { true }) {
            error("Unrelated advertiser must not connect")
        })
        val scanned = Device(address, 1)
        assertTrue(resolver.accept(address, scanned, { true }) { assertSame(scanned, it) })
    }

    @Test
    fun `duplicate and batched target advertisements open only one GATT`() {
        val resolver = ScannedDeviceResolver<Device>(address)
        var opens = 0
        repeat(4) {
            resolver.accept(address, Device(address, 1), { true }) { opens++ }
        }
        assertEquals(1, opens)
    }

    @Test
    fun `results delivered after timeout disconnect or replacement cannot open GATT`() {
        val resolver = ScannedDeviceResolver<Device>(address)
        val scanned = Device(address, 1)
        assertFalse(resolver.accept(address, scanned, { false }) { error("Stale session must not connect") })
    }
}
