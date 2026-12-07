package io.github.wxmyyds.coldfront.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.wxmyyds.coldfront.R
import io.github.wxmyyds.coldfront.domain.ConnectionState
import io.github.wxmyyds.coldfront.domain.CoolerProfile
import io.github.wxmyyds.coldfront.ui.component.AppMotion
import io.github.wxmyyds.coldfront.ui.component.PageScaffold
import io.github.wxmyyds.coldfront.ui.component.SegmentedRowGap
import io.github.wxmyyds.coldfront.ui.component.segmentedRowShapes
import io.github.wxmyyds.coldfront.ui.i18n.AppStrings
import io.github.wxmyyds.coldfront.ui.i18n.LocalStrings
import io.github.wxmyyds.coldfront.ui.theme.EmphasizedTypography
import io.github.wxmyyds.coldfront.ui.theme.optionContainerColor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private enum class SavedDevicesContent { Loading, Empty, List }

private data class SavedDeviceConnection(val phase: ConnectionState, val address: String?)

/** 设备页：保存的设备使用分组形状，添加设备使用 Extended FAB。 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
fun DevicesScreen(vm: CoolerViewModel, isPageActive: Boolean, onAddDevice: () -> Unit) {
    val strings = LocalStrings.current
    val snapshot by vm.profileSnapshot.collectAsStateWithLifecycle()
    val profiles = snapshot?.profiles.orEmpty()
    val profilesLoaded = snapshot?.profilesLoaded == true
    val connections = remember(vm) {
        vm.liveState.map { SavedDeviceConnection(it.connection, it.deviceAddress) }.distinctUntilChanged()
    }
    val initial = vm.liveState.value
    val connection by connections.collectAsStateWithLifecycle(SavedDeviceConnection(initial.connection, initial.deviceAddress))
    var profileToDelete by remember { mutableStateOf<CoolerProfile?>(null) }
    val listState = rememberLazyListState()
    val motionScheme = MaterialTheme.motionScheme
    PageScaffold(
        title = strings.devicesTitle,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                text = { Text(strings.devicesAdd) },
                icon = { Icon(painterResource(R.drawable.materialsymbols_ic_add_rounded_filled), contentDescription = null) },
                onClick = onAddDevice,
            )
        },
    ) { inner ->
        AnimatedContent(
            targetState = when {
                !profilesLoaded -> SavedDevicesContent.Loading
                profiles.isEmpty() -> SavedDevicesContent.Empty
                else -> SavedDevicesContent.List
            },
            transitionSpec = {
                AppMotion.contentChange(motionScheme).using(
                    SizeTransform(clip = false) { _, _ ->
                        motionScheme.defaultSpatialSpec<IntSize>()
                    },
                )
            },
            label = "savedDevicesContent",
        ) { content ->
            when (content) {
                SavedDevicesContent.Loading -> Box(
                    modifier = Modifier.fillMaxSize().padding(inner),
                    contentAlignment = Alignment.Center,
                ) {
                    LoadingIndicator()
                }
                SavedDevicesContent.Empty -> EmptyState(strings, Modifier.padding(inner))
                SavedDevicesContent.List -> LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(inner)
                        .padding(horizontal = 16.dp),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(SegmentedRowGap),
                    contentPadding = PaddingValues(
                        top = 8.dp,
                        bottom = FabClearance,
                    ),
                ) {
                    itemsIndexed(profiles, key = { _, profile -> profile.id }) { index, profile ->
                        SavedDeviceCard(
                            strings = strings,
                            profile = profile,
                            index = index,
                            count = profiles.size,
                            phase = connection.phase.takeIf { profile.macAddress.equals(connection.address, ignoreCase = true) },
                            onConnect = { vm.connectProfile(profile) },
                            onDelete = { profileToDelete = profile },
                        )
                    }
                }
            }
        }
    }

    profileToDelete?.takeIf { isPageActive }?.let { profile ->
        AlertDialog(
            onDismissRequest = { profileToDelete = null },
            title = { Text(strings.devicesDelete) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // 显示规范名称，而不是保存的原始广播名称。
                    Text(profile.deviceType.deviceName)
                    Text(profile.macAddress)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    profileToDelete = null
                    vm.deleteProfile(profile.id)
                }) { Text(strings.delete) }
            },
            dismissButton = {
                TextButton(onClick = { profileToDelete = null }) { Text(strings.cancel) }
            },
        )
    }
}

/**
 * 已保存设备卡：保留分组形状的非交互 Surface。
 * 操作独立放在信息下方，不与设备名称、地址争抢行宽。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class) // LoadingIndicator 在 alpha28 仍为实验 API
@Composable
private fun SavedDeviceCard(
    strings: AppStrings,
    profile: CoolerProfile,
    index: Int,
    count: Int,
    phase: ConnectionState?,
    onConnect: () -> Unit,
    onDelete: () -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    val connected = phase == ConnectionState.CONNECTED
    val failed = phase == ConnectionState.FAILED
    val connecting = phase == ConnectionState.CONNECTING || phase == ConnectionState.DISCOVERING

    Surface(
        shape = segmentedRowShapes(index = index, count = count).shape,
        color = optionContainerColor(MaterialTheme.colorScheme),
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                CoolerArt(
                    profile.deviceType,
                    modifier = Modifier.size(40.dp),
                    iconTint = if (connected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    // 卡片标题使用规范名称；profile.name 可能仍是原始广播名称。
                    profile.deviceType.deviceName,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            Text(
                (profile.deviceType.aliases.firstOrNull() ?: profile.deviceType.deviceName) +
                    " · " + profile.macAddress,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (profile.lastConnectedAtMs > 0) {
                val lastSeen = remember(locale, profile.lastConnectedAtMs) {
                    SimpleDateFormat("yyyy-MM-dd HH:mm", locale).format(Date(profile.lastConnectedAtMs))
                }
                Text(
                    strings.devicesLastSeen.format(lastSeen),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (failed) {
                Text(
                    strings.homeConnectionFailed,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDelete) {
                    Icon(
                        painterResource(R.drawable.materialsymbols_ic_delete_rounded_filled),
                        contentDescription = strings.devicesDelete,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                when {
                    connected -> Text(
                        strings.devicesConnected,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge,
                    )
                    connecting -> LoadingIndicator(Modifier.size(24.dp))
                    else -> FilledTonalButton(
                        onClick = onConnect,
                        shapes = ButtonDefaults.shapes(),
                    ) { Text(strings.devicesConnect) }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(strings: AppStrings, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 32.dp, top = 32.dp, end = 32.dp, bottom = FabClearance),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = optionContainerColor(MaterialTheme.colorScheme),
        ) {
            Box(
                modifier = Modifier.size(112.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.materialsymbols_ic_ac_unit_rounded_filled),
                    contentDescription = null,
                    modifier = Modifier.size(56.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(
            strings.devicesEmpty,
            style = EmphasizedTypography.headlineSmall,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            strings.devicesEmptyHint,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // 空列表的主操作由 Scaffold 中的 Extended FAB 提供。
    }
}

/** 为 Extended FAB 预留底部空间。 */
private val FabClearance = 96.dp
