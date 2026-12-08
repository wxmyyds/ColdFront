package io.github.wxmyyds.coldfront.ble

import io.github.wxmyyds.coldfront.domain.CoolerBleConstants
import io.github.wxmyyds.coldfront.domain.CoolerDeviceType
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanAdvertisementsTest {
    private val family = CoolerBleConstants.ADVERTISING_SERVICE_UUID
    private val company = CoolerBleConstants.MSD_COMPANY_ID
    private val address = "D0:00:FF:40:15:ED"
    private val plusName = "REDMAGIC Cooler 6 pro+"
    private val plusNameOnly = ScanAdvertisement(address, plusName, -75)
    private val sharedMsd = ScanAdvertisement(
        address.lowercase(), null, -55, msd = mapOf(company to byteArrayOf(5, 6)),
    )
    private val familyService = ScanAdvertisement(address, null, -65, serviceUuids = listOf(family))

    @Test
    fun `name MSD and family service can arrive in either order for one address`() {
        val packets = listOf(plusNameOnly, sharedMsd, familyService)
        for (order in listOf(packets, packets.reversed())) {
            val scan = ScanAdvertisements()
            order.forEach { scan.accept(it) }
            assertPlus(scan, order.last().rssi)
        }
    }

    @Test
    fun `empty missing truncated and generic evidence cannot downgrade a known Plus`() {
        val scan = ScanAdvertisements()
        scan.accept(plusNameOnly.copy(msd = sharedMsd.msd, serviceUuids = listOf(family)))
        val weaker = listOf(
            sharedMsd,
            sharedMsd.copy(name = "REDMAGIC Cooler 6", rssi = -61),
            sharedMsd.copy(name = "REDMAGIC Cooler 6 Pro", rssi = -63),
            ScanAdvertisement(address, "", -68, msd = mapOf(company to byteArrayOf(5))),
            ScanAdvertisement(address, null, -70, serviceUuids = listOf(UUID(0L, 1L))),
            ScanAdvertisement(address, null, -81),
        )
        for (packet in weaker) {
            scan.accept(packet)
            assertPlus(scan, packet.rssi)
        }
    }

    @Test
    fun `ordinary 6 upgrades when Plus evidence arrives and new scans start without that evidence`() {
        val scan = ScanAdvertisements()
        scan.accept(sharedMsd)
        assertEquals(CoolerDeviceType.JACKET_6, scan.devices().single().deviceType)
        scan.accept(plusNameOnly)
        assertTrue(scan.devices().isEmpty())
        assertNull(scan.diagnostics().single().coolerType)
        scan.accept(familyService)
        assertPlus(scan, familyService.rssi)

        val next = ScanAdvertisements()
        next.accept(sharedMsd)
        assertEquals(CoolerDeviceType.JACKET_6, next.devices().single().deviceType)
        assertEquals(next.devices().single().deviceType, next.diagnostics().single().coolerType)
        assertNull(next.diagnostics().single().name)
        assertTrue(next.diagnostics().single().serviceUuids.isEmpty())
    }

    @Test
    fun `capacity bounds the shared rows and keeps identified coolers ahead of unknown advertisers`() {
        val scan = ScanAdvertisements(capacity = 2)
        scan.accept(plusNameOnly.copy(msd = sharedMsd.msd, serviceUuids = listOf(family)))
        scan.accept(ScanAdvertisement("D0:00:FF:40:15:01", null, -30))
        scan.accept(ScanAdvertisement("D0:00:FF:40:15:02", null, -40))
        assertEquals(listOf("D0:00:FF:40:15:01", address), scan.diagnostics().map { it.address })
        assertEquals(CoolerDeviceType.JACKET_6_PRO_PLUS, scan.devices().single().deviceType)
    }

    private fun assertPlus(scan: ScanAdvertisements, expectedRssi: Int) {
        val device = scan.devices().single()
        val diagnostic = scan.diagnostics().single()
        assertEquals(CoolerDeviceType.JACKET_6_PRO_PLUS, device.deviceType)
        assertFalse(device.matchedByName)
        assertEquals(plusName, device.bleName)
        assertEquals(expectedRssi, device.rssi)
        assertEquals(device.address, diagnostic.address)
        assertEquals(device.deviceType, diagnostic.coolerType)
        assertEquals(device.bleName, diagnostic.name)
        assertEquals(device.rssi, diagnostic.rssi)
        assertTrue((company to "05 06") in diagnostic.msd)
        assertTrue(family.toString() in diagnostic.serviceUuids)
    }
}
