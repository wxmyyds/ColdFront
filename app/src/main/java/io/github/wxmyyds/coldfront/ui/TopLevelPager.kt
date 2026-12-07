package io.github.wxmyyds.coldfront.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import io.github.wxmyyds.coldfront.data.AppSettings
import io.github.wxmyyds.coldfront.ui.component.topLevelDragReversed
import io.github.wxmyyds.coldfront.ui.component.topLevelPositionAfterDrag
import io.github.wxmyyds.coldfront.ui.component.topLevelTargetAfterDrag
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

// Tab selection and drag settling share this duration; detail motion belongs to miuix-nav.
private const val TOP_LEVEL_PAGE_DURATION_MS = 300

/** MAIN owns the selected tab; detail routes never select or animate a tab. */
@Composable
internal fun TopLevelPager(
    vm: CoolerViewModel,
    settings: AppSettings,
    isActive: Boolean,
    selectedPage: Int,
    onSelectPage: (Int) -> Unit,
    onOpenScan: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    PrimaryPageStrip(
        pageCount = 4,
        selectedPage = selectedPage,
        isActive = isActive,
        onSelectPage = onSelectPage,
    ) { index ->
        val isPageActive = isActive && selectedPage == index
        when (index) {
            0 -> HomeScreen(vm, isPageActive = isPageActive, onAddDevice = onOpenScan)
            1 -> DevicesScreen(vm, isPageActive = isPageActive, onAddDevice = onOpenScan)
            2 -> RGBControlScreen(
                vm,
                isPageActive = isPageActive,
                onConnect = onOpenScan,
            )
            3 -> SettingsScreen(vm, settings, onAbout = onOpenAbout)
        }
    }
}

/**
 * The strip animates tab changes, not detail navigation. On a detail route, the selected page is already
 * at offset zero, even if the route opened before the tab animation finished. NavHost handles the
 * return transition; keep the strip still so MAIN recomposition does not replay its animation.
 */
@Composable
internal fun PrimaryPageStrip(
    pageCount: Int,
    selectedPage: Int,
    isActive: Boolean,
    onSelectPage: (Int) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (Int) -> Unit,
) {
    val pagePosition = remember { Animatable(selectedPage.toFloat()) }
    val pageScope = rememberCoroutineScope()
    LaunchedEffect(selectedPage, isActive) {
        if (isActive) {
            pagePosition.animateTo(
                selectedPage.toFloat(),
                tween(TOP_LEVEL_PAGE_DURATION_MS, easing = FastOutSlowInEasing),
            )
        } else {
            pagePosition.snapTo(selectedPage.toFloat())
        }
    }

    BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
        val pageWidth = maxWidth
        val pageWidthPx = with(LocalDensity.current) { pageWidth.toPx() }
        Box(
            Modifier.fillMaxSize().draggable(
                enabled = isActive,
                orientation = Orientation.Horizontal,
                reverseDirection = topLevelDragReversed(LocalLayoutDirection.current),
                state = rememberDraggableState { delta ->
                    pageScope.launch {
                        pagePosition.snapTo(
                            topLevelPositionAfterDrag(
                                pagePosition.value, delta, pageWidthPx, pageCount - 1,
                            ),
                        )
                    }
                },
                onDragStopped = { velocity ->
                    val target = topLevelTargetAfterDrag(pagePosition.value, velocity, pageCount - 1)
                    if (target != selectedPage) {
                        onSelectPage(target)
                    } else {
                        // Since selectedPage did not change, LaunchedEffect will not restart.
                        pageScope.launch {
                            pagePosition.animateTo(
                                target.toFloat(),
                                tween(TOP_LEVEL_PAGE_DURATION_MS, easing = FastOutSlowInEasing),
                            )
                        }
                    }
                },
            ),
        ) {
            repeat(pageCount) { index ->
                Box(
                    Modifier.width(pageWidth).fillMaxHeight().offset {
                        // Use the selected page position immediately while inactive; do not wait for
                        // the effect to snap the animation state.
                        val position = if (isActive) pagePosition.value else selectedPage.toFloat()
                        IntOffset(((index - position) * pageWidthPx).roundToInt(), 0)
                    },
                ) { content(index) }
            }
        }
    }
}
