package io.github.wxmyyds.coldfront.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TopLevelPagerTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var pager: PagerState
    private lateinit var selectPage: (Int) -> Unit
    private val active = mutableStateOf(true)
    private val telemetry = List(4) { MutableStateFlow(0) }
    private val composedPages = mutableSetOf<Int>()
    private val scrollStates = mutableMapOf<Int, ScrollState>()

    @Composable
    private fun TestPages(direction: LayoutDirection = LayoutDirection.Ltr) {
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            val state = rememberPagerState(pageCount = { 4 })
            val scope = rememberCoroutineScope()
            SideEffect {
                pager = state
                selectPage = { page ->
                    scope.launch { state.animateScrollToPage(page, animationSpec = TopLevelPageAnimation) }
                }
            }
            PrimaryPagePager(state, active.value, Modifier.testTag("pager")) { index, _ ->
                val sample by telemetry[index].collectAsStateWithLifecycle()
                var edits by rememberSaveable { mutableIntStateOf(0) }
                val scroll = rememberScrollState()
                SideEffect { scrollStates[index] = scroll }
                DisposableEffect(index) {
                    composedPages += index
                    onDispose { composedPages -= index }
                }
                Column(Modifier.fillMaxSize().verticalScroll(scroll).testTag("page-$index")) {
                    Button(onClick = { edits++ }, modifier = Modifier.testTag("edit-$index")) {
                        Text("Draft $edits", Modifier.testTag("draft-$index"))
                    }
                    Text("Sample $sample", Modifier.testTag("sample-$index"))
                    Spacer(Modifier.height(2000.dp))
                }
            }
        }
    }

    private fun select(index: Int) {
        compose.runOnIdle { selectPage(index) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(index, pager.settledPage) }
    }

    @Test
    fun startupCollectsOnlyTheSelectedPage() {
        compose.setContent { TestPages() }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(1, telemetry[0].subscriptionCount.value)
            for (index in 1..3) assertEquals(0, telemetry[index].subscriptionCount.value)
            assertFalse(composedPages.contains(3))
        }
        select(3)
        compose.runOnIdle {
            assertEquals(0, telemetry[0].subscriptionCount.value)
            assertEquals(1, telemetry[3].subscriptionCount.value)
        }
    }

    @Test
    fun switchingAwayAndBackPreservesDraftAndVerticalScroll() {
        compose.setContent { TestPages() }
        select(2)
        compose.onNodeWithTag("edit-2").performClick()
        compose.onNodeWithTag("page-2").performTouchInput { swipeUp() }
        compose.waitForIdle()
        var savedScroll = 0
        compose.runOnIdle {
            savedScroll = scrollStates.getValue(2).value
            assertTrue(savedScroll > 0)
        }
        select(0)
        select(2)
        compose.runOnIdle { assertEquals(savedScroll, scrollStates.getValue(2).value) }
        compose.onNodeWithTag("edit-2").performScrollTo()
        compose.onNodeWithTag("draft-2").assertTextEquals("Draft 1")
    }

    @Test
    fun detailRoutePausesCollectorsAndReturningResumesTheSamePage() {
        compose.setContent { TestPages() }
        select(2)
        compose.runOnIdle { active.value = false }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(2, pager.settledPage)
            telemetry.forEach { assertEquals(0, it.subscriptionCount.value) }
            telemetry[2].value = 42
            active.value = true
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(2, pager.settledPage) }
        compose.onNodeWithTag("sample-2").assertTextEquals("Sample 42")
    }

    @Test
    fun openingDetailDuringATabAnimationFinishesTheTargetWithoutReplayingOnReturn() {
        compose.setContent { TestPages() }
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { selectPage(3) }
        compose.mainClock.advanceTimeBy(80)
        compose.runOnIdle { active.value = false }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(3, pager.settledPage)
            assertFalse(pager.isScrollInProgress)
            active.value = true
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(3, pager.settledPage)
            assertEquals(0f, pager.currentPageOffsetFraction, 0f)
            assertFalse(pager.isScrollInProgress)
        }
    }

    @Test
    fun rapidTabSelectionsSettleOnTheLatestTarget() {
        compose.setContent { TestPages() }
        compose.runOnIdle {
            selectPage(2)
            selectPage(0)
            selectPage(3)
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(3, pager.settledPage) }
    }

    @Test
    fun swipingUsesTheCorrectDirectionInRtl() {
        compose.setContent { TestPages(LayoutDirection.Rtl) }
        compose.onNodeWithTag("pager").performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, pager.settledPage) }
        compose.onNodeWithTag("page-1").assertIsDisplayed()
        compose.onNodeWithTag("pager").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(0, pager.settledPage) }
    }

    @Test
    fun selectedTabAndDraftSurviveSavedStateRestoration() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { TestPages() }
        select(2)
        compose.onNodeWithTag("edit-2").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(2, pager.settledPage) }
        compose.onNodeWithTag("draft-2").assertTextEquals("Draft 1")
    }
}
