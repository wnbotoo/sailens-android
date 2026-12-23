package com.sailens.shell.guidance.screen

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.*
import com.sailens.guidance.model.common.EventCategory
import com.sailens.guidance.model.common.EventPriority
import com.sailens.guidance.model.scene.SceneEvent
import com.sailens.shell.guidance.overlay.SceneOverlayMode
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.sailens.guidance.safety.DegradeReason
import com.sailens.output.SpeechEngineState
import com.sailens.shell.guidance.safety.GuidanceSafetyState
import com.sailens.shell.guidance.safety.HoldCause
import com.sailens.shell.guidance.safety.PromptHoldView
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "en-w720dp-h900dp")
class TouchGuardUiTest {
    @get:Rule val rule = createComposeRule()
    private val calls = mutableListOf<GuardAction>()
    private val controls = LiveControls(Any(), guarded = true)
    private var state by mutableStateOf(SceneAnalysisUiState(isRunning = true))
    private var interactive by mutableStateOf(true)
    private val stop = "Hold to stop guidance"
    private val unlock = "Hold to turn off touch guard"

    @Composable
    private fun Panel() {
        val configuration = LocalViewConfiguration.current
        val timeout = remember { object : ViewConfiguration by configuration {
            override val longPressTimeoutMillis = 800L
        } }
        CompositionLocalProvider(LocalViewConfiguration provides timeout) {
            val focus = remember { FocusRequester() }
            GuardPanel(controls, state, interactive, { calls += it }, focus, clock = { rule.mainClock.currentTime })
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }

    @Test
    fun completedBackUnlocksOnceAndCancelledBackDoesNothing() {
        var guarded by mutableStateOf(true)
        var ordinaryBack = 0
        lateinit var back: OnBackPressedDispatcher
        rule.setContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            BackHandler { ordinaryBack++ }
            if (guarded) {
                GuardPanel(controls, state, true, {
                    assertEquals(GuardAction.Unlock, it)
                    calls += it
                    guarded = false
                }, remember { FocusRequester() })
            }
        }
        rule.runOnIdle {
            back.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackCancelled()
            assertTrue(calls.isEmpty())
            back.onBackPressed()
        }
        rule.runOnIdle {
            assertEquals(listOf(GuardAction.Unlock), calls)
            back.onBackPressed()
            assertEquals(1, ordinaryBack)
        }
    }

    @Test
    fun changingWindowGeometryCancelsThePendingStop() {
        var wide by mutableStateOf(false)
        rule.setContent {
            Box(Modifier.size(if (wide) 540.dp else 320.dp, if (wide) 240.dp else 540.dp)) { Panel() }
        }
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText(stop).performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(300)
        wide = true
        rule.mainClock.advanceTimeBy(900)
        rule.onRoot().performTouchInput { up() }
        rule.runOnIdle { assertTrue(calls.isEmpty()) }
    }

    @Test
    fun semanticOrderKeyboardActivationAndSeparateFaultLines() {
        state = state.copy(
            speechEngineState = SpeechEngineState.UNAVAILABLE,
            promptHold = PromptHoldView(HoldCause.PERCEPTION_STALLED, true),
        )
        rule.setContent { Panel() }
        val title = rule.onNodeWithText("Touch guard is on")
        title.assertHasNoClickAction().assertIsFocused()
        listOf(title, rule.onNodeWithText(stop), rule.onNodeWithText(unlock)).forEachIndexed { i, node ->
            node.assert(SemanticsMatcher.expectValue(SemanticsProperties.TraversalIndex, i.toFloat()))
        }
        rule.onNodeWithText("Prompts are paused. Stop for now.").assertExists()
        rule.onNodeWithText("Voice unavailable.", substring = true).assertExists()
        rule.onNodeWithText(stop).performSemanticsAction(SemanticsActions.OnClick)
        rule.onNodeWithText(unlock).performSemanticsAction(SemanticsActions.RequestFocus)
        rule.onNodeWithText(unlock).performKeyInput { pressKey(Key.Enter) }
        rule.runOnIdle {
            assertEquals(listOf(GuardAction.Stop, GuardAction.Unlock), calls)
            state = state.copy(isScreenReaderActive = true, promptHold = PromptHoldView(HoldCause.LIFECYCLE, false))
        }
        rule.onNodeWithText("Checking the view. Prompts are still paused.").assertExists()
        rule.onNodeWithText("Stop guidance").assertHasClickAction()
        rule.onNodeWithText("Turn off touch guard").assertHasClickAction()
        rule.runOnIdle {
            state = state.copy(promptHold = null, safetyState = GuidanceSafetyState.Degraded(
                setOf(DegradeReason.GROUND_UNRECOGNIZED), emptySet(),
            ))
        }
        rule.onNodeWithText("Ground not recognized.", substring = true).assertExists()
    }

    @Test
    fun ordinaryShortTapsAreInertAndAHoldFiresBeforeUp() {
        rule.setContent { Panel() }
        rule.onNodeWithText(unlock).performTouchInput { click() }
        val target = rule.onNodeWithText(stop)
        target.performTouchInput { click() }
        rule.runOnIdle { assertTrue(calls.isEmpty()) }
        rule.mainClock.autoAdvance = false
        target.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(400)
        rule.runOnIdle { assertTrue(calls.isEmpty()) }
        rule.mainClock.advanceTimeBy(450)
        rule.runOnIdle { assertEquals(listOf(GuardAction.Stop), calls) }
        target.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(1000)
        assertEquals(1, calls.size)
    }

    @Test
    fun palmOnMarginStillAllowsStopAndTwoFingersCannotUnlock() {
        rule.setContent { Panel() }
        val root = rule.onRoot()
        val top = rule.onNodeWithText(unlock).fetchSemanticsNode().boundsInRoot.center
        val bottom = rule.onNodeWithText(stop).fetchSemanticsNode().boundsInRoot.center
        rule.mainClock.autoAdvance = false
        root.performTouchInput {
            down(0, Offset(2f, centerY))
            down(1, top)
        }
        rule.mainClock.advanceTimeBy(900)
        rule.runOnIdle { assertTrue(calls.isEmpty()) }
        root.performTouchInput { down(2, bottom) }
        rule.mainClock.advanceTimeBy(900)
        rule.runOnIdle { assertEquals(listOf(GuardAction.Stop), calls) }
        root.performTouchInput { cancel() }
    }

    @Test
    fun cancellationAndModeChangeAbandonPendingActions() {
        rule.setContent { Panel() }
        val target = rule.onNodeWithText(stop)
        rule.mainClock.autoAdvance = false
        target.performTouchInput { down(center); cancel() }
        rule.mainClock.advanceTimeBy(900)
        target.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(300)
        interactive = false
        rule.mainClock.advanceTimeBy(900)
        target.performTouchInput { up() }
        interactive = true
        rule.mainClock.advanceTimeBy(50)
        target.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(200)
        state = state.copy(isScreenReaderActive = true)
        rule.mainClock.advanceTimeBy(900)
        rule.onRoot().performTouchInput { up() }
        rule.runOnIdle { assertTrue(calls.isEmpty()) }
    }

    @Test
    fun entryTakesAShortPressAndStandardActivationOnly() {
        var enters = 0
        rule.setContent { GuardEntry(false, remember { FocusRequester() }, { rule.mainClock.currentTime }) { enters++ } }
        val entry = rule.onNodeWithText("Turn on touch guard")
        entry.performTouchInput { click() }
        entry.performSemanticsAction(SemanticsActions.OnClick)
        rule.mainClock.autoAdvance = false
        entry.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(2000)
        entry.performTouchInput { up() }
        rule.runOnIdle { assertEquals(2, enters) }
    }

    @Test
    fun retryBoundsStayOutsideTheFormerStopButtonAfterResizingAndScrolling() {
        var landscape by mutableStateOf(false)
        var scale by mutableFloatStateOf(1f)
        var result by mutableStateOf<GuardResult?>(null)
        var starts = 0
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                Box(Modifier.size(if (landscape) 560.dp else 300.dp, if (landscape) 240.dp else 520.dp)) {
                    if (result == null) Panel()
                    else GuardStandby(checkNotNull(result), false, { starts++ }, remember { FocusRequester() },
                        remember { FocusRequester() }, {}, null)
                }
            }
        }
        for (wide in listOf(false, true)) for (font in listOf(1f, 2f)) {
            rule.runOnIdle { result = null; landscape = wide; scale = font }
            val former = rule.onNodeWithText(stop).fetchSemanticsNode().boundsInRoot
            rule.onNodeWithText(unlock).assertHeightIsAtLeast(64.dp)
            rule.onNodeWithText(stop).assertHeightIsAtLeast(80.dp)
            for (reason in listOf(GuardResult.Stopped, GuardResult.Failed)) {
                rule.runOnIdle { result = reason }
                val start = rule.onNodeWithText("Start guidance")
                assertTrue(start.fetchSemanticsNode().boundsInRoot.bottom <= former.top)
                rule.onRoot().performTouchInput { click(former.center); longClick(former.center) }
                rule.mainClock.advanceTimeBy(5000)
                rule.onRoot().performTouchInput { swipeUp(); click(former.center) }
                assertTrue(start.fetchSemanticsNode().boundsInRoot.bottom <= former.top)
                rule.runOnIdle { assertEquals(0, starts) }
            }
        }
        rule.onNodeWithText("Start guidance").performTouchInput { click() }
        rule.runOnIdle { assertEquals(1, starts) }
    }

    @Test
    fun blockingSurvivesTouchAndRetainedSemantics() {
        val guard = TouchGuardSession { 0 }
        guard.started()
        val old = guard.current
        guard.permission(checkNotNull(old.run), true)
        var count = 0
        rule.setContent {
            val current = guard.state.collectAsState().value
            val live = LiveActions(!current.guarded) { guard.currentLive(current) }
            Box {
                LiveUnderlay(live) {
                    val click = { if (live.allowed()) count++ }
                    Column {
                        HomeTopBar(Modifier, true, true, SpeechEngineState.READY, false, click, click)
                        PrimaryStatusView(
                            state.copy(lastAnnouncedEvent = SceneEvent(
                                timestamp = 1, category = EventCategory.OBSTACLE, priority = EventPriority.HIGH,
                                messageKey = "event_obstacle_center_person", expiresAt = 1000, dedupeKey = "person",
                            )), click, Modifier.height(180.dp),
                        )
                        OverlayModeChips(listOf(SceneOverlayMode.OFF), SceneOverlayMode.OFF) { click() }
                    }
                }
                if (current.guarded) Panel()
            }
        }
        val replay = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNode()
        val custom = replay.config[SemanticsActions.CustomActions].single().action
        val oldNodes = listOf("Settings", "Describe scene", "Off").map {
            rule.onNodeWithText(it).fetchSemanticsNode()
        } + replay
        val handlers = oldNodes.map { it.config[SemanticsActions.OnClick].action!! to it.boundsInRoot.center }
        rule.runOnIdle { assertTrue(guard.enter(old)) }
        rule.waitForIdle()
        for ((action, point) in handlers) {
            rule.runOnIdle { action() }
            rule.onRoot().performTouchInput { click(point) }
        }
        rule.runOnIdle { custom() }
        rule.onNodeWithText("Settings", useUnmergedTree = true).assert(
            hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled)),
        )
        rule.onRoot().performKeyInput { pressKey(Key.Tab); pressKey(Key.Enter) }
        rule.runOnIdle { assertEquals(0, count) }
    }
}
