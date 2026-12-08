package io.github.wxmyyds.coldfront.ui

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.viewModelScope
import io.github.wxmyyds.coldfront.ble.BackgroundResume
import io.github.wxmyyds.coldfront.ble.BleManagerHolder
import io.github.wxmyyds.coldfront.ble.BleScanDiagnostic
import io.github.wxmyyds.coldfront.data.AppSettings
import io.github.wxmyyds.coldfront.data.ProfileRepository
import io.github.wxmyyds.coldfront.data.ProfileSnapshot
import io.github.wxmyyds.coldfront.data.SettingsRepository
import io.github.wxmyyds.coldfront.domain.CoolerDevice
import io.github.wxmyyds.coldfront.domain.CoolerDeviceType
import io.github.wxmyyds.coldfront.domain.CoolerLiveState
import io.github.wxmyyds.coldfront.domain.CoolerProfile
import io.github.wxmyyds.coldfront.domain.HallMode
import io.github.wxmyyds.coldfront.domain.RGBConfig
import io.github.wxmyyds.coldfront.service.CoolerService
import io.github.wxmyyds.coldfront.service.ManualControlTarget
import java.io.IOException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** UI 状态桥接；传输生命周期和成功连接记录由各自的所有者管理。 */
class CoolerViewModel(app: Application) : AndroidViewModel(app) {
    private val ble = BleManagerHolder.acquire(app, this)
    private val startupRequestVersion = ble.connectionRequests.version
    private var startupAttempted = false
    private val profileRepo = ProfileRepository(app)
    private val settingsRepo = SettingsRepository(app)
    private val storageErrors = Channel<Unit>(Channel.CONFLATED)
    private val profileMutations = ProfileMutationCoordinator(
        scope = viewModelScope,
        record = { profileRepo.recordConnection(it) },
        delete = profileRepo::delete,
    )
    val errors: Flow<Unit> = storageErrors.receiveAsFlow()

    val liveState = ble.state
    internal val navigationKey = liveState.navigationKeys()
        .stateIn(viewModelScope, SharingStarted.Eagerly, connectionNavigationKey(liveState.value))
    internal val savedDeviceConnection by lazy(LazyThreadSafetyMode.NONE) {
        liveState.map(::savedDeviceConnection)
            .stateIn(viewModelScope, SharingStarted.Eagerly, savedDeviceConnection(liveState.value))
    }
    internal val rgbDeviceState by lazy(LazyThreadSafetyMode.NONE) {
        liveState.map { it.rgbDeviceState() }
            .stateIn(viewModelScope, SharingStarted.Eagerly, liveState.value.rgbDeviceState())
    }
    val rgbWriteState = ble.rgbWriteState
    val discoveredDevices = ble.discoveredDevices
    val rawDevices = ble.rawDevices
    val scanState = ble.scanState

    // 短暂读取失败时保留上次有效值并重试，不用默认值覆盖已存数据，也不终止持续收集的 StateFlow。
    private fun <T> Flow<T>.uiState(initial: T): StateFlow<T> =
        storageStateIn(viewModelScope, initial, ::reportStorageError)

    // null 表示还无法确定启动默认设备。列表有独立的就绪标记，随整个快照一起发布。
    val profileSnapshot: StateFlow<ProfileSnapshot?> by lazy(LazyThreadSafetyMode.NONE) {
        profileRepo.observeProfileSnapshot(::reportStorageError)
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    }
    private val backgroundResume = BackgroundResume(
        lifecycle = ProcessLifecycleOwner.get().lifecycle,
        scope = viewModelScope,
        store = ble,
        hasRunningSession = ble::hasRunningSession,
        connect = ble::connectByAddress,
    )
    // null 表示尚未成功读盘；设置值和加载状态一起更新。
    val settings: StateFlow<AppSettings?> = settingsRepo.settings.uiState<AppSettings?>(null)

    /** Called once the activity has drawn and any startup permission request has finished. */
    internal fun connectStartupDefault() {
        if (startupAttempted) return
        startupAttempted = true
        if (!ble.connectionRequests.isCurrent(startupRequestVersion) || ble.hasRunningSession()) return
        viewModelScope.launch {
            // Read once, and abandon startup if any newer connection/disconnect intent arrived.
            // A manual attempt that has already failed still supersedes this older request.
            val profile = try {
                profileRepo.loadDefaultProfile()
            } catch (e: IOException) {
                reportStorageError(e)
                return@launch
            }
            if (!ble.connectionRequests.isCurrent(startupRequestVersion)) return@launch
            val target = startupConnectTarget(profile, ble.hasRunningSession()) ?: return@launch
            ble.connectByAddress(target.macAddress, target.deviceType)
        }
    }

    init {
        backgroundResume.attach()
        viewModelScope.launch {
            liveState.filter { it.isConnected }
                .distinctUntilChangedBy { it.connectionSessionId }
                .collect { state ->
                    // 所有连接入口都在成功后记录；失败不会新建档案，重新连接时保留已有元数据。
                    try {
                        profileMutations.recordConnection(state)
                    } catch (e: IOException) {
                        reportStorageError(e)
                    }
                }
        }
    }

    private fun reportStorageError(error: IOException) {
        Log.e("CoolerViewModel", "Storage operation failed", error)
        storageErrors.trySend(Unit)
    }

    private fun saveSetting(action: suspend () -> Unit) = viewModelScope.launch {
        try {
            action()
        } catch (e: IOException) {
            reportStorageError(e)
        }
    }

    fun setDynamicColor(enabled: Boolean) = saveSetting { settingsRepo.setDynamicColor(enabled) }
    fun setDarkMode(mode: String) = saveSetting { settingsRepo.setDarkMode(mode) }
    fun setPalette(palette: String) = saveSetting { settingsRepo.setPalette(palette) }
    fun setPredictiveBack(enabled: Boolean) = saveSetting { settingsRepo.setPredictiveBack(enabled) }
    fun setAppLanguage(language: String) = saveSetting { settingsRepo.setAppLanguage(language) }
    fun setDefaultDevice(profileId: String?) = saveSetting { profileRepo.setDefaultProfile(profileId) }

    fun refreshBluetoothState() = ble.refreshScanConditions()

    fun startScan() = ble.startScan()
    fun stopScan() = ble.stopScan()
    fun connectRaw(entry: BleScanDiagnostic, type: CoolerDeviceType) = ble.connectRaw(entry, type)
    fun connect(device: CoolerDevice) = ble.connect(device)
    fun connectProfile(profile: CoolerProfile) = ble.connectByAddress(profile.macAddress, profile.deviceType)
    fun reconnectTelemetry(requested: CoolerLiveState) {
        val target = telemetryReconnectTarget(requested, liveState.value) ?: return
        ble.connectByAddress(target.address, target.type)
    }
    fun setFanSpeed(percent: Int) = ble.setFanSpeed(percent)
    fun setFanGear(gear: Int) = ble.setFanGear(gear)
    fun setFanRaw(raw: Int) = ble.setFanRaw(raw)
    fun setHallMode(mode: HallMode) = ble.setHallMode(mode)
    fun setCooling(on: Boolean) = ble.setCooling(on)
    fun setSmart(on: Boolean) {
        if (on) {
            ble.setSmart(true)
            return
        }
        stopAuto(switchToManual = true)
    }

    // 取消同一设备的后台恢复；BLE 负责互斥模式写入。
    private fun stopAuto(switchToManual: Boolean) {
        val requested = ManualControlTarget.from(liveState.value) ?: return
        saveSetting {
            val target = profileRepo.loadServiceProfile()
            if (!requested.matches(liveState.value)) return@saveSetting
            if (target != null && target.macAddress.equals(requested.address, ignoreCase = true)) {
                // Service 负责后台退出，并在发送时再次校验会话。
                if (switchToManual) CoolerService.switchToManual(getApplication(), requested)
                else CoolerService.stopForTarget(getApplication(), requested)
            } else if (switchToManual) {
                ble.setSmart(false)
            }
        }
    }

    fun setBoost(on: Boolean) {
        if (on && !liveState.value.powerLimited) stopAuto(switchToManual = false)
        // 不在这里排队延迟的 Smart OFF，避免覆盖 Boost 切换。
        ble.setBoost(on)
    }
    fun setOvercoldProtection(on: Boolean) = ble.setOvercoldProtection(on)
    fun setRGB(config: RGBConfig) = ble.setRGB(config)
    fun deleteProfile(id: String) = saveSetting {
        val deletion = profileMutations.deleteProfile(id) { liveState.value }
        val removed = deletion.profile
        val state = deletion.state
        if (removed != null && removed.macAddress.equals(state.deviceAddress, ignoreCase = true)) {
            if (!state.isConnected && liveState.value.connectionSessionId == state.connectionSessionId) {
                ble.disconnect()
            }
        }
    }

    override fun onCleared() {
        profileMutations.close()
        backgroundResume.detach()
        BleManagerHolder.release(this)
        storageErrors.close()
    }
}
