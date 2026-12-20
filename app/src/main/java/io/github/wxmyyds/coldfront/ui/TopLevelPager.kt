package io.github.wxmyyds.coldfront.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.wxmyyds.coldfront.data.AppSettings

/** The pager owns tab gestures and precomposes its nearest neighbors after the first real frame. */
@Composable
internal fun TopLevelPager(
    vm: CoolerViewModel,
    settings: AppSettings,
    isActive: Boolean,
    precomposeNeighbors: Boolean,
    tabs: TopLevelPagerState,
    onOpenScan: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    HorizontalPager(
        state = tabs.pager,
        modifier = Modifier.fillMaxSize(),
        userScrollEnabled = isActive,
        beyondViewportPageCount = if (precomposeNeighbors) 1 else 0,
        key = tabs::tabAt,
    ) { slot ->
        val tab = tabs.tabAt(slot)
        val isPageActive = isActive && tabs.isSettled(tab)
        when (tab) {
            0 -> HomeScreen(vm, isPageActive = isPageActive, onAddDevice = onOpenScan)
            1 -> DevicesScreen(vm, isPageActive = isPageActive, onAddDevice = onOpenScan)
            2 -> RGBControlScreen(vm, isPageActive = isPageActive, onConnect = onOpenScan)
            3 -> SettingsScreen(vm, settings, onAbout = onOpenAbout)
        }
    }
}
