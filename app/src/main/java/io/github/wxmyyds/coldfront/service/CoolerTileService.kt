package io.github.wxmyyds.coldfront.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import android.widget.Toast
import io.github.wxmyyds.coldfront.ble.BleManagerHolder
import io.github.wxmyyds.coldfront.ble.BlePermissionManager
import io.github.wxmyyds.coldfront.data.AppLanguage
import io.github.wxmyyds.coldfront.data.ProfileRepository
import io.github.wxmyyds.coldfront.data.SettingsRepository
import io.github.wxmyyds.coldfront.ui.i18n.stringsFor
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

/** Quick Settings auto-mode toggle; its state follows the service, not an optimistic local flag. */
class CoolerTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // Tile callbacks and this scope are both confined to Main, as required by the holder.
    private val ble by lazy(LazyThreadSafetyMode.NONE) { BleManagerHolder.get(applicationContext) }
    private var listening: Job? = null
    private var click: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = scope.launch { ble.state.collect { refresh() } }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        if (click?.isActive == true) return
        click = scope.launch {
            try {
                if (!BlePermissionManager.hasConnectPermission(this@CoolerTileService)) {
                    showUnavailable()
                    return@launch
                }
                val current = ble.state.value
                ble.connectionRequests.invalidate()
                val requestVersion = ble.connectionRequests.version
                if (current.isConnected && current.smartOn) {
                    // This action advertises auto mode OFF, unlike notification Close.
                    val target = ManualControlTarget.from(current) ?: return@launch
                    CoolerService.switchToManual(this@CoolerTileService, target, requestVersion)
                } else {
                    val active = ProfileRepository(applicationContext).loadActiveProfile()
                    if (!ble.connectionRequests.isCurrent(requestVersion)) return@launch
                    // Storage access suspends, so verify the selected device and session after it returns.
                    val profile = tileStartProfile(current, ble.state.value, active)
                    if (profile == null) {
                        showUnavailable()
                        return@launch
                    }
                    CoolerService.startAuto(this@CoolerTileService, AutoStartRequest(profile.id, requestVersion))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("CoolerTile", "Tile action failed", e)
                showUnavailable()
            } finally {
                refresh()
            }
        }
    }

    private suspend fun showUnavailable() {
        val language = try {
            SettingsRepository(applicationContext).appLanguage.first()
        } catch (e: IOException) {
            Log.e("CoolerTile", "Notification language read failed", e)
            AppLanguage.SYSTEM
        }
        Toast.makeText(this, stringsFor(Locale.getDefault(), language).serviceUnavailable, Toast.LENGTH_LONG).show()
    }

    private fun refresh() {
        qsTile?.apply {
            state = when {
                !BlePermissionManager.hasConnectPermission(this@CoolerTileService) -> Tile.STATE_UNAVAILABLE
                ble.state.value.isConnected && ble.state.value.smartOn -> Tile.STATE_ACTIVE
                else -> Tile.STATE_INACTIVE
            }
            label = "ColdFront"
            updateTile()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
