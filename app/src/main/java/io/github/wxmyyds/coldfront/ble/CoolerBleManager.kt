package io.github.wxmyyds.coldfront.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattConnectionSettings
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.util.size
import io.github.wxmyyds.coldfront.ble.ModeCommandCoordinator.Mode
import io.github.wxmyyds.coldfront.domain.CoolerBleConstants
import io.github.wxmyyds.coldfront.domain.CoolerCapabilities
import io.github.wxmyyds.coldfront.domain.CoolerDevice
import io.github.wxmyyds.coldfront.domain.CoolerDeviceType
import io.github.wxmyyds.coldfront.domain.CoolerLiveState
import io.github.wxmyyds.coldfront.domain.CoolerTelemetryReducer
import io.github.wxmyyds.coldfront.domain.ConnectionFailure
import io.github.wxmyyds.coldfront.domain.ConnectionStage
import io.github.wxmyyds.coldfront.domain.ConnectionState
import io.github.wxmyyds.coldfront.domain.HallMode
import io.github.wxmyyds.coldfront.domain.Jacket6ProProtocol
import io.github.wxmyyds.coldfront.domain.LightEffect
import io.github.wxmyyds.coldfront.domain.RGBConfig
import io.github.wxmyyds.coldfront.domain.RgbWriteState
import io.github.wxmyyds.coldfront.domain.RgbWriteStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private const val TAG = "CoolerBleManager"
private val CCC_DESCRIPTOR_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
private const val OP_TIMEOUT_MS = 2500L
private const val READ_TIMEOUT_MS = 2500L
private const val CONNECTION_SCAN_TIMEOUT_MS = 15000L
private const val CONNECT_TIMEOUT_MS = 15000L
private const val DISCOVERY_TIMEOUT_MS = 10000L
/** 灯效未知时重试读取的最小间隔。通道能否安全复用由队列回调状态决定，与该间隔无关。 */
private const val LIGHT_READ_RETRY_MS = 4000L
/** 设备返回未知灯效时，下发默认灯效命令的最小间隔，避免反复写入。 */
private const val LIGHT_DEFAULT_MIN_INTERVAL_MS = 3000L
/** 每次连接下发默认灯效命令的次数上限。 */
private const val MAX_LIGHT_DEFAULT_ATTEMPTS = 3

/**
 * Main-confined BLE owner. Public fire-and-forget methods dispatch to Main.immediate;
 * all Android callbacks (including legacy Binder callbacks) are posted to the main Handler.
 * CONNECTED means required startup commands and supported initialization attempts have completed.
 */
@SuppressLint("MissingPermission")
class CoolerBleManager(private val context: Context) : BackgroundLinkLossStore {
    // The scope survives release so the manager can be reused; release resets transport and state.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val bluetoothAdapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private class Session(val id: Long, address: String, scope: CoroutineScope) {
        val startedAtMs = SystemClock.elapsedRealtime()
        val deviceResolver = ScannedDeviceResolver<BluetoothDevice>(address)
        var stage = ConnectionStage.SCANNING
        var lastOperation: String? = null
        var gatt: BluetoothGatt? = null
        val characteristics = mutableMapOf<UUID, BluetoothGattCharacteristic>()
        val generations = mutableMapOf<Control, Long>()
        val modeCommands = ModeCommandCoordinator(scope)
        var initJob: Job? = null
        var timeoutJob: Job? = null
        var pollJob: Job? = null
        var rssiJob: Job? = null
        var discoveryRequested = false
        var initializing = false
        val controls = MutableStateFlow(0)
        val telemetryChanges = MutableStateFlow(0L)
        // Readable configuration characteristics are read once after connection.
        // A failed or unparsed read must not prevent CONNECTED.
        var requiredConfiguration = emptySet<UUID>()
        var temperatureWatchStartedAtMs = 0L
        var lastTempUpdateMs: Long? = null
        var lastTemperatureRecoveryAttemptMs: Long? = null
        var lastLightReadMs: Long? = null
        var lastLightDefaultMs = 0L
        var lightDefaultAttempts = 0
    }

    private enum class Control { FAN, COOLING, SMART, BOOST, PROTECTION, RGB }
    private class ScanSession(
        val scanner: BluetoothLeScanner,
        val callback: ScanCallback,
        val connection: Session?,
    )
    private var session: Session? = null
    private var scanSession: ScanSession? = null
    private var nextSessionId = SystemClock.elapsedRealtimeNanos()
    private var nextRgbRequestId = 0L
    private var pendingRgb: RgbWriteState? = null
    internal val connectionRequests = ConnectionRequests()

    private val operations = GattOperationQueue(
        onTimeout = { owner ->
            session?.takeIf { it.gatt === owner }?.let {
                fail(it, "GATT callback timeout: ${it.lastOperation}")
            }
        },
        onQuarantined = { owner ->
            // Preserve the queue boundary and report the loss instead of showing stale telemetry.
            session?.takeIf { it.gatt === owner && ready(it) }?.let {
                _state.update { state -> state.copy(telemetryDegraded = true) }
            }
        },
        onDiagnostic = { owner, target, kind, message ->
            session?.takeIf { it.gatt === owner }?.let { s ->
                val targetName = when (target) {
                    is BluetoothGattCharacteristic -> "service=${target.service?.uuid} characteristic=${target.uuid}"
                    is BluetoothGattDescriptor -> "service=${target.characteristic.service?.uuid} " +
                        "characteristic=${target.characteristic.uuid} descriptor=${target.uuid}"
                    else -> "remote-rssi"
                }
                s.lastOperation = "$kind $targetName"
                Log.d(TAG, "session=${s.id} stage=${s.stage} ${s.lastOperation} $message")
            }
        },
    )

    private val _state = MutableStateFlow(CoolerLiveState())
    val state: StateFlow<CoolerLiveState> = _state.asStateFlow()
    private val _rgbWriteState = MutableStateFlow<RgbWriteState?>(null)
    val rgbWriteState: StateFlow<RgbWriteState?> = _rgbWriteState.asStateFlow()
    private val _discoveredDevices = MutableStateFlow<List<CoolerDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<CoolerDevice>> = _discoveredDevices.asStateFlow()
    private val _rawDevices = MutableStateFlow<List<BleScanDiagnostic>>(emptyList())
    val rawDevices: StateFlow<List<BleScanDiagnostic>> = _rawDevices.asStateFlow()
    private val _scanState = MutableStateFlow(
        ScanState(
            permissionGranted = BlePermissionManager.hasScanPermission(context),
            locationServiceEnabled = BlePermissionManager.isLocationServiceEnabled(context),
            bluetoothOn = isBluetoothEnabled,
        )
    )
    val scanState: StateFlow<ScanState> = _scanState.asStateFlow()

    private fun onMain(block: () -> Unit) { scope.launch { block() } }
    private fun owns(s: Session): Boolean = session === s
    private fun ready(s: Session): Boolean = owns(s) && _state.value.isConnected
    val isBluetoothEnabled: Boolean
        get() = runCatching { bluetoothAdapter?.isEnabled == true }.getOrDefault(false)

    fun refreshScanConditions() = onMain { refreshScanConditionsInternal() }

    private fun refreshScanConditionsInternal() {
        _scanState.update {
            it.copy(
                permissionGranted = BlePermissionManager.hasScanPermission(context),
                locationServiceEnabled = BlePermissionManager.isLocationServiceEnabled(context),
                bluetoothOn = isBluetoothEnabled,
            )
        }
    }

    fun startScan() = onMain {
        if (session?.let { !ready(it) } == true) return@onMain
        startScanInternal()
    }

    /** Browsing and connection resolution share one scanner and the same callback ownership. */
    private fun startScanInternal(connection: Session? = null) {
        refreshScanConditionsInternal()
        if (scanSession != null) return
        if (!_scanState.value.permissionGranted || !isBluetoothEnabled) {
            if (connection != null) fail(connection, "Scanning requires permission and an enabled adapter")
            return
        }
        val scanner = runCatching { bluetoothAdapter?.bluetoothLeScanner }.getOrNull()
        if (scanner == null) {
            _scanState.update { it.failed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR) }
            if (connection != null) fail(connection, "Bluetooth scanner unavailable")
            return
        }
        lateinit var scan: ScanSession
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handler.post { acceptScanResult(scan, result) }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                // Some Android batch parsers reconstruct devices without their address type.
                // Connection resolution only consumes ordinary, immediate scan callbacks.
                if (scan.connection != null) return
                val snapshot = results.toList()
                handler.post { snapshot.forEach { acceptScanResult(scan, it) } }
            }

            override fun onScanFailed(errorCode: Int) {
                handler.post {
                    if (scanSession !== scan) return@post
                    failScan(errorCode)
                }
            }
        }
        scan = ScanSession(scanner, callback, connection)
        scanSession = scan
        if (connection == null) {
            _discoveredDevices.value = emptyList()
            _rawDevices.value = emptyList()
        }
        _scanState.update { it.copy(scanning = true, errorCode = null) }
        try {
            // Match the target in software: a MAC-only hardware filter can itself assume PUBLIC.
            scanner.startScan(null, ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).setReportDelay(0).build(), callback)
        } catch (e: Exception) {
            Log.e(TAG, "startScan failed", e)
            failScan(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        }
    }

    /** UI lifecycle cleanup only stops browsing, never a pending connection's address resolution. */
    fun stopScan() = onMain {
        if (scanSession?.connection == null) stopScanInternal()
    }

    private fun failScan(errorCode: Int) {
        val connection = scanSession?.connection
        stopScanInternal()
        _scanState.update { it.failed(errorCode) }
        if (connection != null) fail(connection, "Connection scan failed: $errorCode")
    }

    private fun stopScanInternal() {
        val old = scanSession
        scanSession = null // Invalidate queued callbacks before touching the platform.
        _scanState.update { it.copy(scanning = false) }
        if (old != null) runCatching { old.scanner.stopScan(old.callback) }
            .onFailure { Log.w(TAG, "stopScan failed", it) }
    }

    private fun acceptScanResult(scan: ScanSession, result: ScanResult) {
        if (scanSession !== scan) return
        // The scan permission may have been revoked after scanning began.
        try {
            val connection = scan.connection
            if (connection != null) {
                connection.deviceResolver.accept(result.device.address, result.device, { owns(connection) }) { device ->
                    stopScanInternal()
                    connectScannedDevice(connection, device)
                }
                return
            }
            recordRaw(result)
            val device = identify(result) ?: return
            _discoveredDevices.update { list ->
                if (list.any { it.address == device.address }) {
                    list.map { if (it.address == device.address) device else it }
                } else list + device
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Scan permission revoked", e)
            failScan(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
            refreshScanConditionsInternal()
        }
    }

    private fun recordRaw(result: ScanResult) {
        val record = result.scanRecord ?: return
        val msdSparse = record.manufacturerSpecificData
        val msd = buildList {
            for (i in 0 until msdSparse.size) {
                add(msdSparse.keyAt(i) to (msdSparse.valueAt(i)?.toHex() ?: ""))
            }
        }
        val payload = msdSparse.get(CoolerBleConstants.MSD_COMPANY_ID)
        val coolerType = if (payload != null && payload.size > 1) {
            CoolerDeviceType.fromMsdType(
                payload[0].toInt() and 0xFF,
                payload[1].toInt() and 0xFF,
                entryName(record.deviceName, result.device),
            )
        } else null
        val entry = BleScanDiagnostic(
            address = result.device.address,
            name = record.deviceName ?: result.device.safeName(),
            rssi = result.rssi,
            msd = msd,
            serviceUuids = record.serviceUuids?.map { it.toString() } ?: emptyList(),
            serviceData = record.serviceData?.entries?.map { (k, v) -> k.uuid.toString() to (v?.toHex() ?: "") }
                ?: emptyList(),
            coolerType = coolerType,
        )
        if (msd.isNotEmpty() || entry.serviceUuids.isNotEmpty() || entry.serviceData.isNotEmpty()) {
            Log.d("BleDiag", "${entry.address} name=${entry.name} rssi=${entry.rssi} " +
                "msd=${entry.msd} uuids=${entry.serviceUuids} svcData=${entry.serviceData}")
        }
        _rawDevices.update { list ->
            (list.filterNot { it.address == entry.address } + entry).sortedByDescending { it.rssi }.take(120)
        }
    }

    private fun identify(result: ScanResult): CoolerDevice? {
        val device = result.device
        val record = result.scanRecord
        val name = record?.deviceName ?: device.safeName()
        val msd = record?.manufacturerSpecificData?.get(CoolerBleConstants.MSD_COMPANY_ID)
        val serviceUuids = record?.serviceUuids?.map { it.uuid }.orEmpty()
        val msdType = if (msd != null && msd.size > CoolerBleConstants.MSD_INDEX_SUB_TYPE) {
            CoolerDeviceType.fromMsdType(
                msd[CoolerBleConstants.MSD_INDEX_MAIN_TYPE].toInt() and 0xFF,
                msd[CoolerBleConstants.MSD_INDEX_SUB_TYPE].toInt() and 0xFF,
                name,
            )
        } else null
        val type = msdType ?: CoolerDeviceType.fromBleName(name) ?: return null
        // The official 6-family scanner requires both the MSD type and the 4a41 family UUID.
        // Keep legacy and name-only fallback devices out of this path.
        if (type.usesJacket6ProFamilyProtocol &&
            !Jacket6ProProtocol.isAdvertisement(
                msd?.getOrNull(CoolerBleConstants.MSD_INDEX_MAIN_TYPE)?.toInt()?.and(0xFF) ?: -1,
                msd?.getOrNull(CoolerBleConstants.MSD_INDEX_SUB_TYPE)?.toInt()?.and(0xFF) ?: -1,
                serviceUuids,
            )
        ) return null
        return CoolerDevice(device.address, name, type, result.rssi, matchedByName = msdType == null)
    }

    private fun entryName(advertised: String?, device: BluetoothDevice): String? =
        advertised ?: device.safeName()

    // All entry points use the same permission, address, adapter, and exception handling.
    fun connect(device: CoolerDevice) = onMain {
        // connectInternal is always Main-confined, so clearing here cannot race resume.
        lastLinkLoss = null
        connectInternal(device.address, device.deviceType, device.displayName)
    }

    fun connectRaw(entry: BleScanDiagnostic, type: CoolerDeviceType) = onMain {
        // connectInternal is always Main-confined, so clearing here cannot race resume.
        lastLinkLoss = null
        connectInternal(entry.address, type, entry.name)
    }

    fun connectByAddress(macAddress: String, type: CoolerDeviceType) = onMain {
        // connectInternal is always Main-confined, so clearing here cannot race resume.
        lastLinkLoss = null
        connectInternal(macAddress, type, null)
    }

    private fun connectInternal(address: String, type: CoolerDeviceType, name: String?) {
        val normalizedAddress = address.trim().uppercase(java.util.Locale.ROOT)
        if (!connectionRequests.begin(_state.value, normalizedAddress, type)) {
            Log.d(TAG, "Reusing session=${session?.id} for $normalizedAddress")
            return
        }
        stopScanInternal()
        disconnectInternal()
        val s = Session(++nextSessionId, normalizedAddress, scope)
        session = s
        _state.value = CoolerLiveState(
            connection = ConnectionState.CONNECTING,
            connectionSessionId = s.id,
            deviceType = type,
            deviceName = name ?: type.deviceName,
            deviceAddress = normalizedAddress,
        )
        Log.i(TAG, "session=${s.id} stage=${s.stage} connecting address=$normalizedAddress type=$type")
        if (!BlePermissionManager.hasConnectPermission(context) || !BlePermissionManager.hasScanPermission(context) ||
            !isBluetoothEnabled || !BluetoothAdapter.checkBluetoothAddress(normalizedAddress)
        ) {
            fail(s, "Missing scan/connect permission, disabled adapter or invalid address")
            return
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.R && !BlePermissionManager.isLocationServiceEnabled(context)) {
            fail(s, "Location service required for BLE scanning")
            return
        }
        // Resolve every entry point through a fresh advertisement. getRemoteDevice(String)
        // assumes PUBLIC on Android 16 and loses the RANDOM identity of this cooler.
        armTimeout(s, CONNECTION_SCAN_TIMEOUT_MS, "Device not found in connection scan")
        startScanInternal(s)
    }

    private fun connectScannedDevice(s: Session, device: BluetoothDevice) {
        if (!owns(s)) return
        s.stage = ConnectionStage.CONNECTING
        Log.i(TAG, "session=${s.id} connecting scanned device=${device.address}")
        try {
            _state.update { it.copy(deviceName = device.safeName() ?: it.deviceName) }
            s.gatt = openGatt(device, callbackFor(s))
            if (s.gatt == null) {
                fail(s, "connectGatt returned null")
                return
            }
            armTimeout(s, CONNECT_TIMEOUT_MS, "Connection timed out")
        } catch (e: Exception) {
            Log.e(TAG, "connectGatt failed", e)
            fail(s, "Could not open GATT")
        }
    }

    private fun openGatt(device: BluetoothDevice, callback: BluetoothGattCallback): BluetoothGatt? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
            openGattWithSettings(device, callback)
        } else {
            @Suppress("DEPRECATION")
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        }

    @RequiresApi(Build.VERSION_CODES.CINNAMON_BUN)
    private fun openGattWithSettings(device: BluetoothDevice, callback: BluetoothGattCallback): BluetoothGatt? {
        val settings = BluetoothGattConnectionSettings.Builder()
            .setTransport(BluetoothDevice.TRANSPORT_LE).setAutoConnectEnabled(false).build()
        return device.connectGatt(settings, context.mainExecutor, callback)
    }

    private class LinkLoss(val address: String?, val type: CoolerDeviceType?)
    private var lastLinkLoss: LinkLoss? = null
    override var foregroundStarted: Boolean = false

    fun hasRunningSession(): Boolean = session != null

    override fun consumeLinkLoss(): BackgroundLinkLoss? {
        val loss = lastLinkLoss ?: return null
        lastLinkLoss = null
        return BackgroundLinkLoss(loss.address, loss.type)
    }

    fun disconnect() = onMain {
        connectionRequests.invalidate()
        lastLinkLoss = null
        disconnectInternal()
        _state.value = CoolerLiveState(connection = ConnectionState.DISCONNECTED)
    }

    /** Consume without dialing: used when a newer explicit intent supersedes a stale loss. */
    override fun clearLinkLoss() {
        lastLinkLoss = null
    }

    private fun disconnectInternal() {
        val old = session
        session = null // Must precede waiter completion, cancellation, disconnect and close.
        pendingRgb = null
        _rgbWriteState.value = null
        if (old == null) return
        if (scanSession?.connection === old) stopScanInternal()
        old.modeCommands.close()
        val oldGatt = old.gatt
        old.gatt = null
        if (oldGatt != null) operations.abort(oldGatt)
        old.initJob?.cancel()
        old.timeoutJob?.cancel()
        old.pollJob?.cancel()
        old.rssiJob?.cancel()
        if (oldGatt != null) {
            runCatching { oldGatt.disconnect() }.onFailure { Log.w(TAG, "disconnect failed", it) }
            runCatching { oldGatt.close() }.onFailure { Log.w(TAG, "close failed", it) }
        }
    }

    private fun fail(s: Session, reason: String) {
        if (session !== s) return
        Log.w(TAG, "session=${s.id} stage=${s.stage} elapsedMs=${SystemClock.elapsedRealtime() - s.startedAtMs} " +
            "operation=${s.lastOperation} reason=$reason")
        val previous = _state.value
        disconnectInternal()
        _state.value = CoolerLiveState(
            connection = ConnectionState.FAILED,
            connectionFailure = ConnectionFailure(s.stage, reason),
            connectionSessionId = previous.connectionSessionId,
            deviceType = previous.deviceType,
            deviceName = previous.deviceName,
            deviceAddress = previous.deviceAddress,
        )
    }

    private fun armTimeout(s: Session, timeoutMs: Long, reason: String) {
        s.timeoutJob?.cancel()
        s.timeoutJob = scope.launch {
            delay(timeoutMs)
            if (owns(s)) fail(s, reason)
        }
    }

    // Always post, including on Main, because connectGatt may invoke the callback before it returns a GATT.
    private fun dispatch(s: Session, g: BluetoothGatt, block: () -> Unit) {
        handler.post { if (owns(s) && s.gatt === g) block() }
    }

    private fun callbackFor(s: Session) = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) = dispatch(s, g) {
            Log.d(TAG, "session=${s.id} stage=${s.stage} connectionCallback status=$status newState=$newState")
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val previous = _state.value
                if (previous.isConnected) {
                    val address = previous.deviceAddress
                    val type = previous.deviceType
                    disconnectInternal()
                    _state.value = CoolerLiveState(connection = ConnectionState.DISCONNECTED)
                    lastLinkLoss = LinkLoss(address, type)
                } else if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail(s, "Connection callback failed: $status")
                } else {
                    fail(s, "Disconnected before initialization completed")
                }
                return@dispatch
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail(s, "Connection callback failed: $status")
                return@dispatch
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    if (_state.value.connection != ConnectionState.CONNECTING) return@dispatch
                    s.stage = ConnectionStage.DISCOVERING
                    _state.update { it.copy(connection = ConnectionState.DISCOVERING) }
                    armTimeout(s, DISCOVERY_TIMEOUT_MS, "Service discovery timed out")
                    s.discoveryRequested = true
                    if (!runCatching { g.discoverServices() }.getOrDefault(false)) {
                        fail(s, "Service discovery rejected")
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = dispatch(s, g) {
            Log.d(TAG, "session=${s.id} stage=${s.stage} servicesCallback status=$status")
            if (!s.discoveryRequested || s.initializing || _state.value.connection != ConnectionState.DISCOVERING) return@dispatch
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail(s, "Service discovery failed: $status")
                return@dispatch
            }
            try {
                // 6-family models bind normal registers from the main service only.
                // Other models keep UUID-wide discovery for firmware variants.
                val type = _state.value.deviceType
                val is6Family = type?.usesJacket6ProFamilyProtocol == true
                val mainService = g.getService(CoolerBleConstants.MAIN_SERVICE_UUID)
                if (is6Family && mainService == null) {
                    fail(s, "Missing 6 Pro main service")
                    return@dispatch
                }
                val orderedServices = if (is6Family) {
                    listOfNotNull(mainService)
                } else {
                    g.services.sortedBy {
                        if (it.uuid == CoolerBleConstants.MAIN_SERVICE_UUID) 0 else 1
                    }
                }
                for (service in orderedServices) for (ch in service.characteristics) {
                    if (is6Family &&
                        ch.uuid in Jacket6ProProtocol.UNSUPPORTED_CHARACTERISTICS
                    ) continue
                    s.characteristics.putIfAbsent(ch.uuid, ch)
                }
                val required = if (is6Family) {
                    Jacket6ProProtocol.REQUIRED_CHARACTERISTICS
                } else setOf(
                    CoolerBleConstants.FAN_SPEED_CHARACTERISTIC_UUID,
                    CoolerBleConstants.COOLING_SWITCH_UUID,
                )
                if (required.any { s.characteristics[it] == null }) {
                    fail(s, "Missing required cooler characteristics: $required")
                    return@dispatch
                }
                val capabilities = CoolerCapabilities.fromCharacteristics(
                    available = s.characteristics.keys,
                    writable = s.characteristics.values.filter(::writable).map { it.uuid }.toSet(),
                )
                _state.update { it.copy(capabilities = capabilities) }
                s.requiredConfiguration = configurationUuids
                    .filter { s.characteristics[it]?.let(::readable) == true }
                    .toSet()
                s.initializing = true
                s.stage = ConnectionStage.INITIALIZING
                // Setup is a finite sequence of individually bounded operations. A fixed total
                // deadline must not interrupt a later operation that is still within its budget.
                s.timeoutJob?.cancel()
                s.initJob = scope.launch {
                    try {
                        initialize(s)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Initialization failed", e)
                        fail(s, "Initialization exception")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Could not inspect services", e)
                fail(s, "Invalid services")
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) = dispatch(s, g) {
            operations.complete(g, characteristic, GattOperationQueue.Kind.WRITE, GattOperationQueue.Result(status == BluetoothGatt.GATT_SUCCESS, status = status))
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) = dispatch(s, g) {
            operations.complete(g, descriptor, GattOperationQueue.Kind.DESCRIPTOR, GattOperationQueue.Result(status == BluetoothGatt.GATT_SUCCESS, status = status))
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) = dispatch(s, g) {
            val success = status == BluetoothGatt.GATT_SUCCESS
            if (operations.complete(g, g, GattOperationQueue.Kind.RSSI, GattOperationQueue.Result(success, rssi = rssi, status = status))) {
                _state.update { it.copy(rssi = rssi.takeIf { success }) }
            }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            readCallback(s, g, characteristic, value.copyOf(), status)
        }

        @Deprecated("Legacy Android callback")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            // Copy Binder-owned mutable bytes before posting.
            readCallback(s, g, characteristic, characteristic.value?.copyOf() ?: byteArrayOf(), status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            notificationCallback(s, g, characteristic, value.copyOf())
        }

        @Deprecated("Legacy Android callback")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            notificationCallback(s, g, characteristic, characteristic.value?.copyOf() ?: byteArrayOf())
        }
    }

    private fun readCallback(s: Session, g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) = dispatch(s, g) {
        val success = status == BluetoothGatt.GATT_SUCCESS
        if (operations.complete(g, ch, GattOperationQueue.Kind.READ, GattOperationQueue.Result(success, value, status = status)) && success) {
            handleData(s, ch.uuid, value)
        }
    }

    private fun notificationCallback(s: Session, g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) = dispatch(s, g) {
        if (s.characteristics[ch.uuid] === ch) handleData(s, ch.uuid, value)
    }

    private val telemetryUuids = listOf(
        CoolerBleConstants.COOLING_SWITCH_UUID,
        CoolerBleConstants.FAN_SPEED_CHARACTERISTIC_UUID,
        CoolerBleConstants.TEMPERATURE_NOTIFICATION_UUID,
        CoolerBleConstants.STATUS_UUID,
        CoolerBleConstants.RPM_UUID,
        CoolerBleConstants.POWER_UUID,
        CoolerBleConstants.PROTECTION_UUID,
        CoolerBleConstants.AUTO_MODE_CONTROL_UUID,
        CoolerBleConstants.BOOST_CONTROL_UUID,
        CoolerBleConstants.LIGHT_CONTROL_UUID,
    )

    private suspend fun initialize(s: Session) {
        val initialized = initializeConnection(
            subscriptions = telemetryUuids.mapNotNull { s.characteristics[it] },
            configuration = s.requiredConfiguration.mapNotNull { s.characteristics[it] },
            isCurrent = { owns(s) },
            subscribe = { enableNotification(s, it) },
            // Initial reads leave configuration unknown on failure. A timed-out read lane remains
            // blocked until its old callback drains; the poller waits for that availability event.
            read = { readIfReadable(s, it, poisonOnTimeout = false, quarantineOnTimeout = false) },
            onSubscriptionUnavailable = { Log.w(TAG, "session=${s.id} Subscription rejected: ${it.uuid}") },
            onConfigurationUnavailable = { Log.w(TAG, "session=${s.id} Initial read unavailable: ${it.uuid}") },
        )
        if (!initialized) return
        s.timeoutJob?.cancel()
        s.stage = ConnectionStage.CONNECTED
        Log.i(TAG, "session=${s.id} stage=${s.stage} elapsedMs=${SystemClock.elapsedRealtime() - s.startedAtMs}")
        val beforeConnected = _state.value
        _state.update {
            it.copy(
                connection = ConnectionState.CONNECTED,
                // A startup timeout occurred before onQuarantined could publish the warning.
                telemetryDegraded = it.telemetryDegraded || s.gatt?.let(operations::hasTimedOut) == true,
            )
        }
        if (!ready(s)) return
        if (powerLimitNeedsEnforcement(beforeConnected, _state.value)) enforcePowerLimit()
        val rgb = pendingRgb
        pendingRgb = null
        if (rgb != null) applyRgb(s, rgb)
        if (!ready(s)) return
        startPollLoop(s)
    }

    private fun readable(ch: BluetoothGattCharacteristic): Boolean =
        ch.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0

    private fun writable(ch: BluetoothGattCharacteristic): Boolean =
        ch.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0

    private suspend fun enqueueWrite(
        s: Session,
        ch: BluetoothGattCharacteristic,
        value: ByteArray,
        beforeWrite: () -> Unit = {},
        fresh: () -> Boolean = { true },
        poisonOnTimeout: Boolean = true,
        quarantineOnTimeout: Boolean = true,
    ): Boolean {
        val g = s.gatt ?: return false
        if (!writable(ch)) return false
        return operations.execute(g, ch, GattOperationQueue.Kind.WRITE, OP_TIMEOUT_MS,
            isCurrent = { owns(s) && s.characteristics[ch.uuid] === ch && fresh() },
            start = {
                beforeWrite()
                @Suppress("DEPRECATION")
                ch.value = value
                ch.writeType = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                } else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                g.writeCharacteristic(ch)
            },
            poisonOnTimeout = poisonOnTimeout,
            quarantineOnTimeout = quarantineOnTimeout,
        ).success
    }

    /**
     * 官方灯效回读返回非空数据，且首字节不是已知模式 1、2、3、4 或 6 时，发送默认命令 `n0.a()`。
     * 写入按间隔限流，并限制每次连接的次数。写入超时不会结束会话；旧回调排空后才能重试。
     */
    private fun maybeSendDefaultLight(s: Session) {
        if (!ready(s)) return
        val ch = s.characteristics[CoolerBleConstants.LIGHT_CONTROL_UUID] ?: return
        if (!writable(ch)) return
        if (_rgbWriteState.value?.status == RgbWriteStatus.WRITING) return
        if (s.lightDefaultAttempts >= MAX_LIGHT_DEFAULT_ATTEMPTS) return
        val now = SystemClock.elapsedRealtime()
        if (now - s.lastLightDefaultMs < LIGHT_DEFAULT_MIN_INTERVAL_MS) return
        s.lastLightDefaultMs = now
        s.lightDefaultAttempts++
        val rgbGeneration = s.generations[Control.RGB] ?: 0L
        scope.launch {
            if (!owns(s) || (s.generations[Control.RGB] ?: 0L) != rgbGeneration) return@launch
            val command = command(Control.RGB, CoolerBleConstants.LIGHT_CONTROL_UUID) ?: return@launch
            executeCommand(
                command,
                CoolerBleConstants.defaultLightCommand(),
                readBackAfterWrite = false,
                writePoisonOnTimeout = false,
                writeQuarantineOnTimeout = false,
            )
        }
    }

    /** read 能力缺失时跳过，不算读取失败。只有匹配的回调才能提交数据。
     * [poisonOnTimeout] 默认用于 setup 和控制读取：缺少回调会阻止初始化完成，因此超时会使会话失败。
     */
    private suspend fun readIfReadable(
        s: Session,
        ch: BluetoothGattCharacteristic,
        fresh: () -> Boolean = { true },
        poisonOnTimeout: Boolean = true,
        quarantineOnTimeout: Boolean = true,
        beforeRead: () -> Unit = {},
    ): Boolean {
        val g = s.gatt ?: return false
        if (!owns(s) || !fresh()) return false
        // READ 权限缺失时跳过，不视为读取失败；调用方只会在特征可能可读时请求读取。
        if (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ == 0) return true
        return operations.execute(g, ch, GattOperationQueue.Kind.READ, READ_TIMEOUT_MS,
            isCurrent = { owns(s) && s.characteristics[ch.uuid] === ch && fresh() },
            start = { beforeRead(); g.readCharacteristic(ch) },
            poisonOnTimeout = poisonOnTimeout,
            quarantineOnTimeout = quarantineOnTimeout,
        ).success
    }

    private suspend fun enableNotification(
        s: Session,
        ch: BluetoothGattCharacteristic,
        poisonOnTimeout: Boolean = true,
        fresh: () -> Boolean = { true },
        beforeSubscribe: () -> Unit = {},
    ): Boolean {
        val g = s.gatt ?: return false
        if (!owns(s)) return false
        val notify = ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
        val indicate = ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
        if (!notify && !indicate) return true
        val descriptor = ch.getDescriptor(CCC_DESCRIPTOR_UUID) ?: return false
        return operations.execute(g, descriptor, GattOperationQueue.Kind.DESCRIPTOR, SUBSCRIPTION_TIMEOUT_MS,
            isCurrent = { owns(s) && s.characteristics[ch.uuid] === ch && fresh() },
            start = {
                beforeSubscribe()
                if (!g.setCharacteristicNotification(ch, true)) false else {
                    @Suppress("DEPRECATION")
                    descriptor.value = if (indicate) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                        else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(descriptor)
                }
            },
            poisonOnTimeout = poisonOnTimeout,
        ).success
    }

    private fun canPollRead(s: Session, ch: BluetoothGattCharacteristic): Boolean {
        val g = s.gatt ?: return false
        return ready(s) && s.controls.value == 0 && readable(ch) &&
            operations.isAvailable(g, ch, GattOperationQueue.Kind.READ) &&
            (ch.uuid != CoolerBleConstants.LIGHT_CONTROL_UUID || _state.value.rgb == null)
    }

    private fun canRecoverSubscription(s: Session, ch: BluetoothGattCharacteristic): Boolean {
        val g = s.gatt ?: return false
        if (!ready(s) || s.controls.value != 0 ||
            ch.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) == 0
        ) return false
        val descriptor = ch.getDescriptor(CCC_DESCRIPTOR_UUID) ?: return false
        return operations.isAvailable(g, descriptor, GattOperationQueue.Kind.DESCRIPTOR)
    }

    private fun temperatureStale(s: Session): Boolean =
        SystemClock.elapsedRealtime() - (s.lastTempUpdateMs ?: s.temperatureWatchStartedAtMs) >= 6000L

    private fun startPollLoop(s: Session) {
        if (!ready(s)) return
        // This is the grace period for the first report, not a fabricated temperature value.
        s.temperatureWatchStartedAtMs = SystemClock.elapsedRealtime()
        val targets = telemetryUuids.mapNotNull { s.characteristics[it] }
        val temperatures = listOf(CoolerBleConstants.TEMPERATURE_NOTIFICATION_UUID, CoolerBleConstants.STATUS_UUID)
            .mapNotNull { s.characteristics[it] }
        s.pollJob = scope.launch {
            runTelemetrySchedule(
                controls = s.controls,
                availabilityChanges = operations.availabilityChanges,
                reportChanges = s.telemetryChanges,
                isCurrent = { ready(s) },
                nowMs = SystemClock::elapsedRealtime,
                nextReadableAt = {
                    // READ-only and READ+Notify characteristics use the same sampling policy.
                    targets.filter { canPollRead(s, it) }.minOfOrNull { ch ->
                        if (ch.uuid == CoolerBleConstants.LIGHT_CONTROL_UUID) {
                            s.lastLightReadMs?.plus(LIGHT_READ_RETRY_MS) ?: 0L
                        } else 0L
                    }
                },
                nextRecoveryAt = {
                    if (temperatures.any { canPollRead(s, it) || canRecoverSubscription(s, it) }) {
                        temperatureRecoveryAt(s.temperatureWatchStartedAtMs, s.lastTempUpdateMs,
                            s.lastTemperatureRecoveryAttemptMs)
                    } else null
                },
                poll = { readDue, recoveryDue ->
                    pollTelemetryOnce(s, targets, temperatures, readDue, recoveryDue)
                },
            )
        }
        s.rssiJob = scope.launch {
            // RSSI is sampled on a best-effort two-second schedule, independently of configuration reads.
            runRssiSchedule(
                availabilityChanges = operations.availabilityChanges,
                isCurrent = { ready(s) },
                isAvailable = {
                    s.gatt?.let { operations.isAvailable(it, it, GattOperationQueue.Kind.RSSI) } == true
                },
                nowMs = SystemClock::elapsedRealtime,
                sample = {
                    val g = s.gatt
                    if (g != null && ready(s)) {
                        val result = operations.execute(g, g, GattOperationQueue.Kind.RSSI, READ_TIMEOUT_MS,
                            isCurrent = { ready(s) && operations.isAvailable(g, g, GattOperationQueue.Kind.RSSI) },
                            start = { g.readRemoteRssi() }, poisonOnTimeout = false)
                        if (ready(s) && !result.success) _state.update { it.copy(rssi = null) }
                    }
                },
            )
        }
    }

    /** Run due work only. Blocked lanes wait for a queue event; light reads wait for their deadline. */
    private suspend fun pollTelemetryOnce(
        s: Session,
        targets: List<BluetoothGattCharacteristic>,
        temperatures: List<BluetoothGattCharacteristic>,
        readDue: Boolean,
        recoveryDue: Boolean,
    ): TelemetryPollResult = pollTelemetry(
        targets = if (readDue) targets else emptyList(),
        temperatureTargets = if (recoveryDue) temperatures else emptyList(),
        isCurrent = { ready(s) && s.controls.value == 0 },
        isReadable = { ch ->
            canPollRead(s, ch) && (ch.uuid != CoolerBleConstants.LIGHT_CONTROL_UUID ||
                s.lastLightReadMs?.let { SystemClock.elapsedRealtime() - it >= LIGHT_READ_RETRY_MS } != false)
        },
        read = { ch, recovery ->
            var started = false
            val light = ch.uuid == CoolerBleConstants.LIGHT_CONTROL_UUID
            val success = readIfReadable(s, ch,
                // A queued passive read may be superseded, but an accepted read is never cancelled to
                // make room for control. Check freshness before dispatch.
                fresh = { canPollRead(s, ch) && (!recovery || temperatureStale(s)) },
                poisonOnTimeout = false, quarantineOnTimeout = !light,
                beforeRead = {
                    started = true
                    if (light) s.lastLightReadMs = SystemClock.elapsedRealtime()
                },
            )
            if (started && ready(s) && s.controls.value == 0 &&
                (!light || _state.value.rgb == null) && (!recovery || temperatureStale(s))
            ) {
                success
            } else null
        },
        temperatureStale = { temperatureStale(s) },
        isSubscribable = { canRecoverSubscription(s, it) },
        subscribe = { ch ->
            var started = false
            val success = enableNotification(s, ch, poisonOnTimeout = false,
                fresh = { canRecoverSubscription(s, ch) && temperatureStale(s) },
                beforeSubscribe = { started = true })
            if (started) success else null
        },
        onTemperatureRecoveryAttempt = {
            s.lastTemperatureRecoveryAttemptMs = SystemClock.elapsedRealtime()
        },
    )

    private fun handleData(s: Session, uuid: UUID, value: ByteArray) {
        if (!owns(s)) return
        val previous = _state.value
        val update = CoolerTelemetryReducer.reduce(previous, uuid, value)
        if (update?.temperatureReported == true) s.lastTempUpdateMs = SystemClock.elapsedRealtime()
        val committed = confirmedConfigurationState(previous, uuid, update)
        _state.value = committed
        if (uuid == CoolerBleConstants.LIGHT_CONTROL_UUID && update == null &&
            value.isNotEmpty() && LightEffect.fromCode(value[0]) == null
        ) {
            maybeSendDefaultLight(s)
        }
        if (update?.temperatureReported == true || uuid == CoolerBleConstants.LIGHT_CONTROL_UUID) {
            // Even an unchanged temperature report extends the watchdog deadline.
            s.telemetryChanges.value++
        }
        // Keep quiet for repeated limits, but preserve a limit received before readiness.
        if (powerLimitNeedsEnforcement(previous, committed)) enforcePowerLimit()
    }

    /**
     * 官方 Jacket8ProActivityV3.N4:设备上报的供电功率限档降到"不限档"以下时,把当前档位压回
     * 限档并下发(官方 `LimitedSeekBar.setProgress(限档)` → 回调 → `viewModel.y1(e(限档))`,即真正
     * 写 0x1012),同时自动关闭破坏神(`CustomSwitchView.c()` → 0x1017=0)。
     *
     * 与官方的一处差异:智能温控开启时只关破坏神,不写风扇转速——此时档位由设备固件自己调节,
     * 再写 0x1012 只会和固件抢控制权(官方也没有在 UI 上展示这条档位限制)。
     */
    private fun enforcePowerLimit() {
        val state = _state.value
        val maxRaw = state.fanRawLimit ?: return
        val s = session ?: return
        scope.launch {
            // A charger limit is safety policy, not a newer user mode request. Serialize it with mode
            // transitions, including an accepted ON that telemetry has not reported yet.
            s.modeCommands.enforceOff(
                mode = Mode.BOOST,
                isCurrent = { ready(s) && _state.value.powerLimited },
                reportedOn = { _state.value.boostOn },
                writeOff = { safetyFresh ->
                    modeCommand(Mode.BOOST)?.let {
                        executeCommand(it, byteArrayOf(0), additionalFresh = safetyFresh)
                    }
                },
            )
        }
        val type = state.deviceType ?: return
        // Prefer a pending drag target to the read-back value, as with fanGear. If the user reaches
        // an over-limit value before the limit report arrives, comparing only read-back would miss it.
        val intendedRaw = state.pendingFanRaw
            ?: state.pendingFanPercent?.let { CoolerBleConstants.percentageToRaw(it, type) }
            ?: state.fanRaw ?: return
        if (intendedRaw <= maxRaw) return
        // BOOST was disabled above, although its read-back has not arrived. Evaluate the manual-level
        // gate as if BOOST were off; otherwise the limit event could return here and be lost.
        if (!state.copy(boostOn = false).manualLevelEnabled) return
        Log.i(TAG, "Power limit ${state.fanLimit} clamps fan raw $intendedRaw -> $maxRaw")
        // Do not call the public setFanSpeed here. It would recheck manualLevelEnabled while boostOn
        // still reads true, swallow this one-time clamp, and provide no later edge to retry it.
        // The manual gate was already evaluated above. This path only clamps and writes; onMain
        // is needed because enforcePowerLimit may run from a Binder thread.
        val percent = CoolerBleConstants.rawToPercentage(maxRaw, type)
        onMain { writeFanSpeed(percent, enforceManual = false) }
    }

    private class Command(
        val session: Session,
        val characteristic: BluetoothGattCharacteristic,
        val control: Control,
        val generation: Long,
    )

    private fun command(control: Control, uuid: UUID): Command? {
        val s = session ?: return null
        if (!ready(s)) return null
        if (uuid in configurationUuids && !_state.value.hasConfirmedConfiguration(uuid)) return null
        val ch = s.characteristics[uuid]?.takeIf(::writable) ?: return null
        val generation = (s.generations[control] ?: 0) + 1
        s.generations[control] = generation
        return Command(s, ch, control, generation)
    }

    private fun fresh(command: Command): Boolean = ready(command.session) &&
        command.session.generations[command.control] == command.generation

    /** No optimistic state: a failed write leaves the last reported/acknowledged value intact. */
    private suspend fun executeCommand(
        command: Command,
        value: ByteArray,
        debounceMs: Long = 0,
        additionalFresh: () -> Boolean = { true },
        beforeWrite: () -> Unit = {},
        readBackAfterWrite: Boolean = true,
        writePoisonOnTimeout: Boolean = true,
        writeQuarantineOnTimeout: Boolean = true,
    ): Boolean {
        val s = command.session
        val compositeFresh = { fresh(command) && additionalFresh() }
        s.controls.value++
        try {
            if (debounceMs > 0) delay(debounceMs)
            return executeFreshCommand(
                compositeFresh = compositeFresh,
                write = {
                    enqueueWrite(
                        s,
                        command.characteristic,
                        value,
                        beforeWrite = beforeWrite,
                        fresh = it,
                        poisonOnTimeout = writePoisonOnTimeout,
                        quarantineOnTimeout = writeQuarantineOnTimeout,
                    )
                },
                readBack = {
                    if (readBackAfterWrite) {
                        // A GATT write callback confirms delivery only. Read-back remains the configuration source,
                        // and a read-back failure must not end the session.
                        readIfReadable(s, command.characteristic, fresh = it, poisonOnTimeout = false,
                            quarantineOnTimeout = command.characteristic.uuid != CoolerBleConstants.LIGHT_CONTROL_UUID)
                    }
                },
            )
        } finally {
            s.controls.value--
        }
    }

    fun setFanSpeed(percent: Int) = onMain { writeFanSpeed(percent, enforceManual = true) }

    fun setFanGear(gear: Int) = onMain {
        if (!_state.value.manualLevelEnabled) return@onMain
        val type = _state.value.deviceType ?: return@onMain
        val selectedGear = gear.coerceAtMost(_state.value.fanGearLimit ?: type.fanGearCount)
        writeFanRaw(CoolerBleConstants.gearToRaw(selectedGear, type))
    }

    fun setFanRaw(raw: Int) = onMain {
        if (!_state.value.manualLevelEnabled) return@onMain
        writeFanRaw(raw)
    }

    /**
     * 发写风扇百分比(已按限档钳制)。[enforceManual] 为 true 时沿用手动档位闸门(UI/调用方入口);
     * 为 false 时仅限 enforcePowerLimit 调用——它在调用前已用"破坏神关闭后"的口径评估过闸门,
     * 这里再查快照会因回读未到而误杀那次一次性的压档。
     */
    private fun writeFanSpeed(percent: Int, enforceManual: Boolean) {
        if (enforceManual && !_state.value.manualLevelEnabled) return
        val type = _state.value.deviceType ?: return
        // Convert the power limit to a percentage before clamping. Integer conversion rounds down,
        // so converting the clamped percentage back to raw cannot exceed the limit.
        val maxPercent = _state.value.fanRawLimit
            ?.let { CoolerBleConstants.rawToPercentage(it, type) } ?: 100
        val clamped = percent.coerceIn(0, maxPercent)
        writeFanRaw(CoolerBleConstants.percentageToRaw(clamped, type))
    }

    private fun writeFanRaw(raw: Int) {
        val command = command(Control.FAN, CoolerBleConstants.FAN_SPEED_CHARACTERISTIC_UUID) ?: return
        val type = _state.value.deviceType ?: return
        val clampedRaw = raw.coerceIn(type.rawMin, type.rawMax)
        val limitedRaw = _state.value.fanRawLimit?.let { minOf(clampedRaw, it) } ?: clampedRaw
        val effectiveRaw = CoolerBleConstants.snapToGearRaw(limitedRaw, type)
        val percent = CoolerBleConstants.rawToPercentage(effectiveRaw, type)
        _state.update { it.copy(pendingFanPercent = percent, pendingFanRaw = effectiveRaw) }
        scope.launch {
            try {
                val payload = if (type.usesJacket6ProFamilyProtocol) {
                    Jacket6ProProtocol.fanCommand(effectiveRaw)
                } else byteArrayOf(effectiveRaw.toByte())
                executeCommand(command, payload, 150)
            } finally {
                if (fresh(command)) _state.update {
                    it.copy(pendingFanPercent = null, pendingFanRaw = null)
                }
            }
        }
    }

    fun setHallMode(mode: HallMode) = onMain {
        if (_state.value.deviceType?.usesJacket6ProFamilyProtocol != true) return@onMain
        val command = command(Control.COOLING, Jacket6ProProtocol.HALL_UUID) ?: return@onMain
        scope.launch { executeCommand(command, Jacket6ProProtocol.hallCommand(mode)) }
    }

    fun setCooling(on: Boolean) = onMain {
        val command = command(Control.COOLING, CoolerBleConstants.COOLING_SWITCH_UUID) ?: return@onMain
        val value = if (on) CoolerBleConstants.COOLING_SWITCH_ON else CoolerBleConstants.COOLING_SWITCH_OFF
        scope.launch { executeCommand(command, byteArrayOf(value)) }
    }

    fun setSmart(on: Boolean) = onMain { startSmart(on) }

    /**
     * True only for a successful GATT callback in the same ready session, with the latest
     * Smart/Boost intent still fresh after read-back. This does not assert firmware state.
     * Caller cancellation stops waiting, never cancels the manager-owned command/accepted write.
     */
    suspend fun setSmartAndAwait(on: Boolean): Boolean = withContext(Dispatchers.Main.immediate) {
        startSmart(on)?.await() ?: false
    }

    private fun modeCommand(mode: Mode): Command? = when (mode) {
        Mode.SMART -> command(Control.SMART, CoolerBleConstants.AUTO_MODE_CONTROL_UUID)
        Mode.BOOST -> command(Control.BOOST, CoolerBleConstants.BOOST_CONTROL_UUID)
    }

    private fun startSmart(on: Boolean) = startMode(Mode.SMART, on)

    private fun startMode(mode: Mode, on: Boolean) = modeCommand(mode)?.let { target ->
        val coordinator = target.session.modeCommands
        // Register before launching work. A queued ON can already threaten mutual exclusion even when
        // the last reported state is OFF, for example when tile requests arrive concurrently.
        val request = coordinator.request(mode, on)
        scope.async {
            coordinator.execute(
                request = request,
                isCurrent = {
                    fresh(target) && (mode != Mode.BOOST || !on || !_state.value.powerLimited)
                },
                reportedOn = { if (it == Mode.SMART) _state.value.smartOn else _state.value.boostOn },
                write = { writeMode, writeOn, ticketFresh ->
                    // The attached OFF keeps per-control freshness but must not register a new mode ticket;
                    // both writes belong to the original request.
                    val command = if (writeMode == mode) target else modeCommand(writeMode)
                    val value = if (_state.value.deviceType?.usesJacket6ProFamilyProtocol == true) {
                        if (writeMode == Mode.SMART) Jacket6ProProtocol.autoCommand(writeOn)
                        else Jacket6ProProtocol.overClockingCommand(writeOn)
                    } else if (writeMode == Mode.SMART) {
                        byteArrayOf(if (writeOn) CoolerBleConstants.AUTO_MODE_ON else CoolerBleConstants.AUTO_MODE_OFF)
                    } else {
                        byteArrayOf(if (writeOn) 1 else 0)
                    }
                    command?.let { executeCommand(it, value, additionalFresh = ticketFresh) }
                },
            )
        }
    }

    fun setBoost(on: Boolean) = onMain {
        // Official Jacket8ProActivityV3.u5 rejects a BOOST request when the power limit is below
        // the unrestricted level.
        if (on && _state.value.powerLimited) {
            Log.i(TAG, "Boost on refused: charger power limited (limit=${_state.value.fanLimit})")
            return@onMain
        }
        // The same power gate is rechecked inside queued write/read freshness in startMode.
        startMode(Mode.BOOST, on)
    }

    fun setOvercoldProtection(on: Boolean) = onMain {
        if (_state.value.deviceType?.usesJacket6ProFamilyProtocol == true) return@onMain
        val command = command(Control.PROTECTION, CoolerBleConstants.PROTECTION_UUID) ?: return@onMain
        val value = byteArrayOf(
            if (on) CoolerBleConstants.PROTECTION_FLAG_ON else CoolerBleConstants.PROTECTION_FLAG_OFF,
            0, CoolerBleConstants.PROTECTION_HIGH_DEFAULT, CoolerBleConstants.PROTECTION_LOW_DEFAULT,
        )
        scope.launch { executeCommand(command, value) }
    }

    fun setRGB(config: RGBConfig) = onMain {
        val request = RgbWriteState(++nextRgbRequestId, config, RgbWriteStatus.WRITING)
        _rgbWriteState.value = request
        when (_state.value.connection) {
            ConnectionState.CONNECTING, ConnectionState.DISCOVERING -> pendingRgb = request
            ConnectionState.CONNECTED -> session?.let { applyRgb(it, request) }
            else -> _rgbWriteState.update { it?.completed(request.requestId, false) }
        }
    }

    private fun applyRgb(s: Session, request: RgbWriteState) {
        if (!ready(s) || _rgbWriteState.value?.requestId != request.requestId) return
        val command = command(Control.RGB, CoolerBleConstants.LIGHT_CONTROL_UUID)
        if (command == null) {
            _rgbWriteState.update { it?.completed(request.requestId, false) }
            return
        }
        scope.launch {
            val ok = executeCommand(command, request.config.toCommand(), 200, beforeWrite = {
                // Capture at platform dispatch, after queue/debounce waits but before any
                // post-write notification (including one arriving during the callback gap).
                _rgbWriteState.update { current ->
                    if (current?.requestId == request.requestId) {
                        current.copy(readbackRevisionAtWrite = _state.value.rgbRevision)
                    } else current
                }
            })
            if (!fresh(command) || _rgbWriteState.value?.requestId != request.requestId) return@launch
            _rgbWriteState.update { it?.completed(request.requestId, ok) }
        }
    }

    private fun BluetoothDevice.safeName(): String? = try { name } catch (_: SecurityException) { null }

    /** Reset transport and published state without destroying the reusable process scope. */
    fun release() = onMain {
        connectionRequests.invalidate()
        stopScanInternal()
        disconnectInternal()
        _state.value = CoolerLiveState(connection = ConnectionState.DISCONNECTED)
    }
}
