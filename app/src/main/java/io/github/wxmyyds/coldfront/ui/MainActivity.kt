package io.github.wxmyyds.coldfront.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawn
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import io.github.wxmyyds.coldfront.R
import io.github.wxmyyds.coldfront.ble.BlePermissionManager
import io.github.wxmyyds.coldfront.data.AppLanguage
import io.github.wxmyyds.coldfront.data.AppSettings
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.nav.core.NavCornerClipMode
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavController
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import io.github.wxmyyds.coldfront.ui.i18n.LocalStrings
import io.github.wxmyyds.coldfront.ui.i18n.rememberStrings
import io.github.wxmyyds.coldfront.ui.theme.RedmagicCoolerTheme
import io.github.wxmyyds.coldfront.ui.theme.rememberAppTheme
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val vm: CoolerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.enableEdgeToEdge(window)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // 保持导航栏透明，让 edge-to-edge 内容延伸到系统栏。
            window.isNavigationBarContrastEnforced = false
        }
        setContent {
            AppContent(vm)
        }
    }

    @Composable
    private fun AppContent(vm: CoolerViewModel) {
        // 同一快照同时提供设置和加载状态，避免不同 StateFlow 读到不同版本。
        val settings by vm.settings.collectAsState()
        val readySettings = settings
        // 首次读取完成前，只有错误提示使用系统语言。
        val strings = rememberStrings(readySettings?.appLanguage ?: AppLanguage.SYSTEM)
        val latestStrings by rememberUpdatedState(strings)
        val context = LocalContext.current
        // 在加载门控前安装监听，这样首次读取失败也能显示错误。
        LaunchedEffect(vm) {
            vm.errors.collect {
                Toast.makeText(context, latestStrings.storageOperationFailed, Toast.LENGTH_LONG).show()
            }
        }
        if (readySettings == null) {
            val failed by vm.settingsReadFailed.collectAsStateWithLifecycle()
            StartupPlaceholder(if (failed) strings.storageOperationFailed else null)
            return
        }
        val dark = when (readySettings.darkMode) {
            "light" -> false
            "dark" -> true
            else -> androidx.compose.foundation.isSystemInDarkTheme()
        }
        val theme by rememberAppTheme(dark, readySettings.dynamicColor, readySettings.palette)
        val readyTheme = theme
        if (readyTheme == null) {
            StartupPlaceholder()
            return
        }
        val drawn = rememberFirstDrawn()
        CompositionLocalProvider(LocalStrings provides strings) {
            RedmagicCoolerTheme(readyTheme) {
                SystemBarAppearance(readyTheme.dark)
                StartupActions(vm, drawn)
                AppNav(vm, readySettings, drawn)
                ReportDrawn()
            }
        }
    }

    /** 设置未知时用系统明暗对应的中性底色；只为真实界面生成主题色板。 */
    @Composable
    private fun StartupPlaceholder(message: String? = null) {
        val dark = androidx.compose.foundation.isSystemInDarkTheme()
        val background = if (dark) Color(0xFF171717) else Color(0xFFF0F0F0)
        Box(Modifier.fillMaxSize().background(background).padding(24.dp), contentAlignment = Alignment.Center) {
            if (message != null) Text(message, color = if (dark) Color.White else Color.Black)
        }
    }

    @Composable
    private fun SystemBarAppearance(dark: Boolean) {
        DisposableEffect(dark) {
        // 保持 edge-to-edge 布局和透明系统栏，只按主题调整系统栏图标对比度。
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            val previousStatus = controller.isAppearanceLightStatusBars
            val previousNavigation = controller.isAppearanceLightNavigationBars
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
            onDispose {
                controller.isAppearanceLightStatusBars = previousStatus
                controller.isAppearanceLightNavigationBars = previousNavigation
            }
        }
    }

    @Composable
    private fun rememberFirstDrawn(): Boolean {
        var drawn by remember { mutableStateOf(false) }
        DisposableEffect(fullyDrawnReporter) {
            val callback: () -> Unit = { drawn = true }
            fullyDrawnReporter.addOnReportDrawnListener(callback)
            onDispose { fullyDrawnReporter.removeOnReportDrawnListener(callback) }
        }
        return drawn
    }

    @Composable
    private fun StartupActions(vm: CoolerViewModel, drawn: Boolean) {
        var requested by rememberSaveable { mutableStateOf(false) }
        var resolved by rememberSaveable { mutableStateOf(false) }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            resolved = true
        }
        LaunchedEffect(drawn, resolved) {
            if (!drawn) return@LaunchedEffect
            lifecycle.withResumed<Unit> {
                if (BlePermissionManager.hasScanPermission(this@MainActivity) &&
                    BlePermissionManager.hasConnectPermission(this@MainActivity)
                ) vm.connectStartupDefault()
                if (!resolved && !requested) {
                    val permissions = buildList {
                        addAll(BlePermissionManager.scanPermissionsToRequest().toList())
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }.toTypedArray()
                    if (permissions.all { ContextCompat.checkSelfPermission(this@MainActivity, it) == PackageManager.PERMISSION_GRANTED }) {
                        resolved = true
                    } else {
                        requested = true
                        // Request location permissions together, including when upgrading coarse to fine.
                        launcher.launch(permissions)
                    }
                }
            }
        }
    }
}

/**
 * Destinations owned by miuix-nav. [Main] hosts the four tabs; everything else is a detail page
 * drawn above it. Data objects keep `rememberSaveable` stable across process death.
 */
@Serializable
private sealed interface AppRoute : NavKey {
    @Serializable
    data object Main : AppRoute

    @Serializable
    data object Scan : AppRoute

    @Serializable
    data object About : AppRoute
}

/**
 * The four primary tabs, inside the top-level destination.
 *
 * [WindowInsets.navigationBars] is consumed here rather than by an outer layout: the bar that draws
 * over that inset is now a sibling of this content inside MAIN, so the two belong to one page and
 * must reserve the inset between them - the content pads away from it and the bar sits on top of it.
 */
@Composable
private fun MainPage(
    vm: CoolerViewModel,
    settings: AppSettings,
    isActive: Boolean,
    precomposeNeighbors: Boolean,
    tabs: TopLevelPagerState,
    onOpenScan: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val contentInsets = WindowInsets.navigationBars
    // windowInsetsPadding, not padding(insets): WindowInsets is not a PaddingValues, and converting
    // it first would bake the values in at composition rather than per-layout pass.
    Box(
        Modifier.fillMaxSize()
            .windowInsetsPadding(contentInsets)
            .consumeWindowInsets(contentInsets),
    ) {
        TopLevelPager(
            vm = vm,
            settings = settings,
            isActive = isActive,
            precomposeNeighbors = precomposeNeighbors,
            tabs = tabs,
            onOpenScan = onOpenScan,
            onOpenAbout = onOpenAbout,
        )
    }
}

/** 底部导航/Rail 的 tab 项：图标按选中态 composable 绘制，支持选中/未选中两套图标。 */
private data class TabItem(
    val icon: @Composable (selected: Boolean) -> Unit,
    val label: @Composable () -> String,
)

@Composable
private fun AppNav(vm: CoolerViewModel, settings: AppSettings, drawn: Boolean) {
    val nav = rememberNavController<AppRoute>(AppRoute.Main)
    val strings = LocalStrings.current
    val current = nav.backStack.lastOrNull()

    // 连接成功后离开扫描页，避免连接完成后仍停留在列表。
    // 即使生命周期跳过重连中间态，也要把会话纳入判断。
    val connectionKey by vm.navigationKey.collectAsStateWithLifecycle()
    val predictiveBack = settings.predictiveBack
    // 与恢复后的观察值比较；同一会话保持扫描页，新连接才返回主页。
    var lastConnectionKey by rememberSaveable(stateSaver = ConnectionNavigationKeySaver) {
        mutableStateOf(connectionKey)
    }
    LaunchedEffect(connectionKey) {
        if (shouldLeaveScanOnConnection(
                previous = lastConnectionKey,
                current = connectionKey,
                isScanDestination = current == AppRoute.Scan,
            )
        ) {
            nav.popUntil { it == AppRoute.Main }
        }
        lastConnectionKey = connectionKey
    }

    val items: List<TabItem> = remember(strings) {
        listOf(
            TabItem(
                {
                    Icon(
                        painterResource(if (it) R.drawable.materialsymbols_ic_home_rounded_filled else R.drawable.materialsymbols_ic_home_rounded),
                        contentDescription = null,
                    )
                },
            ) { strings.navHome },
            TabItem(
                {
                    Icon(
                        painterResource(if (it) R.drawable.materialsymbols_ic_devices_other_rounded_filled else R.drawable.materialsymbols_ic_devices_other_rounded),
                        contentDescription = null,
                    )
                },
            ) { strings.navDevices },
            TabItem(
                {
                    Icon(
                        painterResource(if (it) R.drawable.materialsymbols_ic_palette_rounded_filled else R.drawable.materialsymbols_ic_palette_rounded),
                        contentDescription = null,
                    )
                },
            ) { strings.navRgb },
            // 设置 tab 使用选中态填充图标，未选中时使用轮廓图标。
            TabItem(
                {
                    Icon(
                        painterResource(if (it) R.drawable.materialsymbols_ic_settings_rounded_filled else R.drawable.materialsymbols_ic_settings_rounded),
                        contentDescription = null,
                    )
                },
            ) { strings.navSettings },
        )
    }
    // Save the logical tab above NavDisplay; temporary slots must never be restored.
    val tabs = rememberTopLevelPagerState(items.size)
    val pageScope = rememberCoroutineScope()
    val navigateToTab: (Int) -> Unit = { index ->
        pageScope.launch { tabs.select(index) }
    }
    val open: (AppRoute) -> Unit = { route ->
        pageScope.launch {
            if (nav.backStack.lastOrNull() != AppRoute.Main) return@launch
            tabs.finishScroll()
            if (nav.backStack.lastOrNull() == AppRoute.Main) nav.push(route)
        }
    }

    // 使用现有布局 API，并让同一个 NavDisplay 在窗口调整时保持在原位置。
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp
        val topLevelIsCurrent = current == null || current == AppRoute.Main
        val cornerRadius = rememberScreenCornerRadius()
        val chrome = @Composable {
            if (!useRail) {
                    NavigationBar(
                        modifier = Modifier.semantics { isTraversalGroup = true },
                        containerColor = MaterialTheme.colorScheme.background,
                        tonalElevation = 0.dp,
                        windowInsets = WindowInsets.navigationBars.union(
                            WindowInsets(left = 0.dp, top = 0.dp, right = 0.dp, bottom = 12.dp),
                        ),
                    ) {
                        items.forEachIndexed { index, item ->
                            val itemSelected = tabs.selectedTab == index
                            NavigationBarItem(
                                selected = itemSelected,
                                onClick = { navigateToTab(index) },
                                // Label 和可选择语义会一起播报一次目标名称。
                                icon = { item.icon(itemSelected) },
                                label = { Text(item.label()) },
                            )
                        }
                    }
            } else {
                NavigationRail(
                    modifier = Modifier
                        .fillMaxHeight()
                        .semantics { isTraversalGroup = true },
                    containerColor = MaterialTheme.colorScheme.background,
                ) {
                    // 只滚动 Rail 内容，系统栏和旁侧页面保持固定。
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        // 与 NavigationRail 的默认内部间距保持一致。
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items.forEachIndexed { index, item ->
                            val itemSelected = tabs.selectedTab == index
                            NavigationRailItem(
                                selected = itemSelected,
                                onClick = { navigateToTab(index) },
                                icon = { item.icon(itemSelected) },
                                label = { Text(item.label()) },
                            )
                        }
                    }
                }
            }
        }
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                NavDisplay(
                    navController = nav,
                    modifier = Modifier.widthIn(max = 840.dp).fillMaxSize()
                        .semantics { isTraversalGroup = true },
                    transition = NavTransitions.MiuixDefault,
                    effects = NavDisplayEffects(
                        cornerClipRadius = cornerRadius,
                        cornerClipMode = NavCornerClipMode.Leading,
                        dimAmount = 0.5f,
                    ),
                ) {
                    entry<AppRoute.Main> {
                        val page = @Composable {
                            MainPage(
                                vm = vm,
                                settings = settings,
                                isActive = topLevelIsCurrent,
                                precomposeNeighbors = drawn,
                                tabs = tabs,
                                onOpenScan = { open(AppRoute.Scan) },
                                onOpenAbout = { open(AppRoute.About) },
                            )
                        }
                        if (useRail) {
                            Row(Modifier.fillMaxSize()) {
                                Box(Modifier.weight(1f).fillMaxHeight()) { page() }
                                chrome()
                            }
                        } else {
                            Column(Modifier.fillMaxSize()) {
                                Box(Modifier.weight(1f).fillMaxWidth()) { page() }
                                chrome()
                            }
                        }
                    }
                    entry<AppRoute.Scan> {
                        if (!predictiveBack) BackHandler { nav.pop() }
                        AddDeviceScreen(vm, onBack = { nav.pop() })
                    }
                    entry<AppRoute.About> {
                        if (!predictiveBack) BackHandler { nav.pop() }
                        AboutScreen(onBack = { nav.pop() })
                    }
                }
            }
        }
    }
}
