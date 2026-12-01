package io.github.wxmyyds.coldfront.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.rememberLifecycleOwner
import io.github.wxmyyds.coldfront.data.AppSettings

// Tab selection uses the same motion regardless of navigation bar or rail.
internal const val TOP_LEVEL_PAGE_DURATION_MS = 300
internal val TopLevelPageAnimation = tween<Float>(
    TOP_LEVEL_PAGE_DURATION_MS,
    easing = FastOutSlowInEasing,
)

/** PagerState owns both tab selection and swipes; detail routes do not change the selected tab. */
@Composable
internal fun TopLevelPager(
    vm: CoolerViewModel,
    settings: AppSettings,
    isActive: Boolean,
    pagerState: PagerState,
    onOpenScan: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    PrimaryPagePager(pagerState = pagerState, isActive = isActive) { index, pageActive ->
        when (index) {
            0 -> HomeScreen(vm, onAddDevice = onOpenScan)
            1 -> DevicesScreen(vm, onAddDevice = onOpenScan)
            2 -> RGBControlScreen(vm, isPageActive = pageActive, onConnect = onOpenScan)
            3 -> SettingsScreen(vm, settings, onAbout = onOpenAbout)
        }
    }
}

/** Lazy page composition and page lifecycles are owned together. */
@Composable
internal fun PrimaryPagePager(
    pagerState: PagerState,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (index: Int, isPageActive: Boolean) -> Unit,
) {
    // A detail route owns its transition. Finish any tab motion underneath it so returning to Main
    // does not replay an interrupted tab animation.
    LaunchedEffect(isActive) {
        if (!isActive) pagerState.scrollToPage(pagerState.targetPage)
    }

    HorizontalPager(
        state = pagerState,
        modifier = modifier.fillMaxSize(),
        beyondViewportPageCount = 0,
        userScrollEnabled = isActive,
        key = { it },
    ) { index ->
        // Pager retains rememberSaveable state for disposed pages. Prefetched/outgoing pages must
        // not collect telemetry or run lifecycle-driven effects once another page has settled.
        val pageActive = isActive && pagerState.settledPage == index
        val lifecycleOwner = rememberLifecycleOwner(
            maxLifecycle = if (pageActive) Lifecycle.State.RESUMED else Lifecycle.State.CREATED,
            parent = LocalLifecycleOwner.current,
        )
        CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
            content(index, pageActive)
        }
    }
}
