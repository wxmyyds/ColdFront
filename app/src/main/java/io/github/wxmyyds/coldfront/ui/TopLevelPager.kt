package io.github.wxmyyds.coldfront.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.wxmyyds.coldfront.data.AppSettings

/** The pager owns tab gestures and composes pages as they approach the viewport. */
@Composable
internal fun TopLevelPager(
    vm: CoolerViewModel,
    settings: AppSettings,
    isActive: Boolean,
    pagerState: PagerState,
    onOpenScan: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    HorizontalPager(
        state = pagerState,
        modifier = Modifier.fillMaxSize(),
        userScrollEnabled = isActive,
    ) { index ->
        val isPageActive = isActive && pagerState.settledPage == index && !pagerState.isScrollInProgress
        when (index) {
            0 -> HomeScreen(vm, isPageActive = isPageActive, onAddDevice = onOpenScan)
            1 -> DevicesScreen(vm, isPageActive = isPageActive, onAddDevice = onOpenScan)
            2 -> RGBControlScreen(vm, isPageActive = isPageActive, onConnect = onOpenScan)
            3 -> SettingsScreen(vm, settings, onAbout = onOpenAbout)
        }
    }
}
