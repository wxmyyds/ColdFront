package io.github.wxmyyds.coldfront.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

@Composable
internal fun rememberTopLevelPagerState(pageCount: Int): TopLevelPagerState = rememberSaveable(
    pageCount,
    saver = Saver(
        save = { it.selectedTab },
        restore = { TopLevelPagerState(pageCount, it) },
    ),
) { TopLevelPagerState(pageCount, 0) }

/** A single pager owns both gestures and tab clicks. Slots are transient; tab IDs are stable. */
internal class TopLevelPagerState(pageCount: Int, initialTab: Int) {
    private val canonicalOrder = List(pageCount) { it }
    private var order by mutableStateOf(canonicalOrder)
    private var slide by mutableStateOf<TabSlide?>(null)
    // The item provider reads the slot order in measurement, not from a prior composition.
    val pager = PagerState(currentPage = initialTab) { order.size }
    val selectedTab: Int get() = slide?.to ?: tabAt(pager.targetPage)

    fun tabAt(slot: Int): Int = order[slot]

    fun isSettled(tab: Int): Boolean =
        slide == null && !pager.isScrollInProgress && tabAt(pager.settledPage) == tab

    suspend fun select(tab: Int) = with(pager) {
        if (slide?.to == tab || (!isScrollInProgress && currentPage == tab && currentPageOffsetFraction == 0f)) return@with
        scroll(MutatePriority.PreventUserInput) {
            val move = TabSlide(currentPage, tab)
            if (move.from == move.to) {
                if (currentPageOffsetFraction != 0f) updateCurrentPage(tab)
                return@scroll
            }
            val remapped = move.destinationSlot != move.to
            slide = move
            if (remapped) order = move.order(canonicalOrder.size)
            var completed = false
            try {
                updateTargetPage(move.destinationSlot)
                // Rebind keys when remapping; an aligned adjacent slide needs no initial snap.
                if (remapped || currentPageOffsetFraction != 0f) updateCurrentPage(move.from)
                val distance = (move.destinationSlot - move.from) * layoutInfo.pageSize.toFloat()
                var consumed = 0f
                animate(0f, distance, animationSpec = tween(300, easing = FastOutSlowInEasing)) { value, _ ->
                    consumed += scrollBy(value - consumed)
                }
                completed = true
            } finally {
                if (slide === move) {
                    val settledTab = if (completed) move.to else tabAt(currentPage)
                    // Restore and remeasure together; never draw the old slot with canonical content.
                    if (remapped) order = canonicalOrder
                    if (remapped || currentPage != settledTab || currentPageOffsetFraction != 0f) {
                        updateCurrentPage(settledTab)
                    }
                    updateTargetPage(settledTab)
                    slide = null
                }
            }
        }
    }

    /** Keep the intended tab under the detail transition, even if clicked mid-scroll. */
    suspend fun finishScroll() = with(pager) {
        if (!isScrollInProgress) return@with
        val tab = selectedTab
        scroll(MutatePriority.PreventUserInput) {
            updateCurrentPage(tab)
            updateTargetPage(tab)
        }
    }
}
