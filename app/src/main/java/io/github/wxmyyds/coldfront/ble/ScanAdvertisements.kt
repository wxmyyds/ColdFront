package io.github.wxmyyds.coldfront.ble

import io.github.wxmyyds.coldfront.domain.CoolerBleConstants
import io.github.wxmyyds.coldfront.domain.CoolerDevice
import io.github.wxmyyds.coldfront.domain.CoolerDeviceType
import io.github.wxmyyds.coldfront.domain.Jacket6ProProtocol
import java.util.Locale
import java.util.UUID

internal data class ScanAdvertisement(
    val address: String,
    val name: String?,
    val rssi: Int,
    val msd: Map<Int, ByteArray> = emptyMap(),
    val serviceUuids: List<UUID> = emptyList(),
    val serviceData: Map<UUID, ByteArray> = emptyMap(),
) {
    private val modelMsd: ByteArray? get() = msd[CoolerBleConstants.MSD_COMPANY_ID]

    private fun msdByte(index: Int) = modelMsd?.getOrNull(index)?.toInt()?.and(0xFF) ?: -1

    // Keep model evidence across packets without accumulating a history of raw payloads.
    fun merge(next: ScanAdvertisement): ScanAdvertisement {
        val company = CoolerBleConstants.MSD_COMPANY_ID
        val previousModel = modelMsd
        val msd = next.msd.ifEmpty { msd }.let { latest ->
            if (previousModel != null && msdRank() > next.msdRank()) latest + (company to previousModel)
            else latest
        }
        val familyService = CoolerBleConstants.ADVERTISING_SERVICE_UUID
        val services = next.serviceUuids.ifEmpty { serviceUuids }.let { latest ->
            if (familyService in serviceUuids && familyService !in latest) latest + familyService
            else latest
        }
        return next.copy(
            address = address,
            name = if (nameRank(name) > nameRank(next.name)) name else next.name?.takeIf { it.isNotBlank() },
            msd = msd,
            serviceUuids = services,
            serviceData = next.serviceData.ifEmpty { serviceData },
        )
    }

    private fun msdRank(): Int {
        val main = msdByte(CoolerBleConstants.MSD_INDEX_MAIN_TYPE)
        val sub = msdByte(CoolerBleConstants.MSD_INDEX_SUB_TYPE)
        return when {
            CoolerDeviceType.fromMsdType(main, sub) != null -> 2
            sub >= 0 -> 1
            else -> 0
        }
    }

    private fun nameRank(name: String?): Int = when {
        CoolerDeviceType.JACKET_6_PRO_PLUS.matchesBleName(name) -> 4
        CoolerDeviceType.JACKET_6_PRO.matchesBleName(name) -> 3
        CoolerDeviceType.fromBleName(name) != null -> 2
        !name.isNullOrBlank() -> 1
        else -> 0
    }

    fun resolve(): CoolerDevice? {
        val main = msdByte(CoolerBleConstants.MSD_INDEX_MAIN_TYPE)
        val sub = msdByte(CoolerBleConstants.MSD_INDEX_SUB_TYPE)
        val msdType = CoolerDeviceType.fromMsdType(main, sub, name)
        val type = msdType ?: CoolerDeviceType.fromBleName(name) ?: return null
        // Pro variants require both the shared manufacturer code and the family service.
        if (type.usesJacket6ProFamilyProtocol && !Jacket6ProProtocol.isAdvertisement(main, sub, serviceUuids)) {
            return null
        }
        return CoolerDevice(address, name, type, rssi, matchedByName = msdType == null)
    }

    fun diagnostic(type: CoolerDeviceType?) = BleScanDiagnostic(
        address = address,
        name = name,
        rssi = rssi,
        msd = msd.map { (company, payload) -> company to payload.toHex() },
        serviceUuids = serviceUuids.map(UUID::toString),
        serviceData = serviceData.map { (uuid, payload) -> uuid.toString() to payload.toHex() },
        coolerType = type,
    )
}

/** One cache per browsing scan. Keep one merged record per address and prefer known coolers at capacity. */
internal class ScanAdvertisements(private val capacity: Int = 120) {
    private data class Entry(
        val advertisement: ScanAdvertisement,
        val cooler: CoolerDevice?,
        val diagnostic: BleScanDiagnostic,
    )

    private val entries = linkedMapOf<String, Entry>()

    fun accept(advertisement: ScanAdvertisement): BleScanDiagnostic {
        val key = advertisement.address.uppercase(Locale.ROOT)
        val merged = entries[key]?.advertisement?.merge(advertisement) ?: advertisement
        val cooler = merged.resolve()
        val diagnostic = merged.diagnostic(cooler?.deviceType)
        entries[key] = Entry(merged, cooler, diagnostic)
        if (entries.size > capacity) {
            val weakest = entries.minWithOrNull(compareBy<Map.Entry<String, Entry>>(
                { it.value.cooler != null }, { it.value.advertisement.rssi },
            ))
            entries.remove(requireNotNull(weakest).key)
        }
        return diagnostic
    }

    fun devices(): List<CoolerDevice> = entries.values.mapNotNull { it.cooler }

    fun diagnostics(): List<BleScanDiagnostic> = entries.values
        .map { it.diagnostic }
        .sortedByDescending { it.rssi }
}
