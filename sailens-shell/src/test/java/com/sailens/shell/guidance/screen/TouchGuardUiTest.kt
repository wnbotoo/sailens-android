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
import com.sailens.shell.R
import com.sailens.shell.settings.PracticeActions
import com.sailens.shell.device.TouchEffect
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

    @Test
    fun compactCardKeepsHoldInstructionsWithSpeechFailure() {
        state = state.copy(
            isSpeechEnabled = true, speechEngineState = SpeechEngineState.UNAVAILABLE,
            promptHold = PromptHoldView(HoldCause.TOO_DARK, true),
        )
        rule.setContent { PrimaryStatusView(state, {}, Modifier.size(340.dp, 220.dp), compactHeight = true) }
        fun checkInstruction(instruction: String) {
            rule.onNodeWithText("Voice could not start", useUnmergedTree = true).assertIsDisplayed()
            rule.onNodeWithText(instruction, useUnmergedTree = true).assertIsDisplayed()
            rule.onNodeWithContentDescription("$instruction Voice could not start", substring = true).assertExists()
        }
        checkInstruction("Prompts are paused. Stop for now.")
        rule.runOnIdle { state = state.copy(promptHold = PromptHoldView(HoldCause.TOO_DARK, false)) }
        checkInstruction("Prompts resume once the view is steady.")
    }

    @Test
    fun guardScrollFollowsStopChangesNotFrames() = checkWarningScroll {
        Box(Modifier.size(260.dp, 180.dp)) { Panel() }
    }

    @Test
    fun cardScrollFollowsStopChangesNotFrames() = checkWarningScroll {
        PrimaryStatusView(state, {}, Modifier.size(200.dp, 68.dp), showLabel = false)
    }

    private fun checkWarningScroll(content: @Composable () -> Unit) {
        rule.setContent(content)
        val scroll = rule.onNode(hasScrollAction(), useUnmergedTree = true)
        fun position() = scroll.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        fun scrollDown() {
            scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 2000f) }
            rule.waitForIdle()
            assertTrue(position() > 0f)
        }
        scrollDown()
        rule.runOnIdle { state = state.copy(promptHold = PromptHoldView(HoldCause.TOO_DARK, true)) }
        assertEquals(0f, position())
        rule.onNodeWithText("Too dark to see", useUnmergedTree = true).assertIsDisplayed()
        scrollDown()
        val previous = position()
        rule.runOnIdle { state = state.copy(maskSourceAgeMs = 100L) }
        assertEquals(previous, position())
        rule.runOnIdle { state = state.copy(promptHold = PromptHoldView(HoldCause.STALE_FRAME, true)) }
        assertEquals(0f, position())
        rule.onNodeWithText("Camera image is too old", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(calls.isEmpty())
    }

    @Composable
    private fun Panel(clock: () -> Long = { rule.mainClock.currentTime }) {
        val configuration = LocalViewConfiguration.current
        val timeout = remember { object : ViewConfiguration by configuration {
            override val longPressTimeoutMillis = 800L
        } }
        CompositionLocalProvider(LocalViewConfiguration provides timeout) {
            val focus = remember { FocusRequester() }
            GuardPanel(controls, state, interactive, { calls += it }, focus, clock = clock)
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }

    @Test
    fun returnedControlsOwnBothHoldsAndCancelTheOldPress() {
        val session = showReturningPanel()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText(stop).performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(150)
        rule.runOnIdle { session.returned() }
        rule.mainClock.advanceTimeBy(1200)
        rule.onRoot().performTouchInput { up() }
        rule.runOnIdle { assertTrue(calls.isEmpty()) }
        for ((label, action) in listOf(unlock to GuardAction.Unlock, stop to GuardAction.Stop)) {
            rule.runOnIdle { session.returned() }
            rule.mainClock.advanceTimeBy(100)
            val button = rule.onNodeWithText(label)
            button.performTouchInput { down(center) }
            rule.mainClock.advanceTimeBy(1200)
            rule.runOnIdle { assertEquals(listOf(action), calls) }
            button.performTouchInput { up() }
            rule.runOnIdle {
                assertEquals(listOf(action), calls)
                calls.clear()
            }
        }
    }

    @Test
    fun returnedControlsOwnSemanticsAndKeyboardEvenAfterLosingFocus() {
        val session = showReturningPanel()
        val staleClick = rule.onNodeWithText(stop).fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action!!
        rule.runOnIdle { interactive = false }
        rule.runOnIdle { session.returned() }
        rule.runOnIdle { interactive = true }
        rule.runOnIdle { staleClick() }
        rule.onNodeWithText(stop).performSemanticsAction(SemanticsActions.OnClick)
        rule.runOnIdle { session.returned() }
        rule.onNodeWithText(unlock).performSemanticsAction(SemanticsActions.RequestFocus)
        rule.onNodeWithText(unlock).performKeyInput { pressKey(Key.Enter) }
        rule.runOnIdle { assertEquals(listOf(GuardAction.Stop, GuardAction.Unlock), calls) }
    }

    private fun showReturningPanel(): TouchGuardSession {
        val session = TouchGuardSession { rule.mainClock.currentTime }
        session.started()
        session.permission(checkNotNull(session.current.run), true)
        assertTrue(session.enter(session.current))
        rule.setContent {
            val expected = session.state.collectAsState().value
            // Local function references can compare equal across different captured controls.
            fun activate(action: GuardAction) {
                if (session.current === expected) calls += action
            }
            GuardPanel(expected, state, interactive, ::activate, remember { FocusRequester() }) {
                rule.mainClock.currentTime
            }
        }
        return session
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
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Touch guard")).assertExists()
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
    fun continuedMovementDoesNotRestartTheTimerAndANewWinnerMustFinishItsOwnHold() {
        var now = 0L
        rule.setContent { Panel { now } }
        val target = rule.onNodeWithText(stop)
        rule.mainClock.autoAdvance = false
        target.performTouchInput { down(0, center) }
        repeat(20) { i ->
            now += 16
            rule.mainClock.advanceTimeBy(16)
            target.performTouchInput { moveTo(0, center + Offset((i % 3).toFloat(), 0f)) }
        }
        target.performTouchInput { down(1, center + Offset(8f, 0f)) }
        now = 480
        rule.mainClock.advanceTimeBy(160)
        target.performTouchInput { up(0) }
        now = 1119
        rule.mainClock.advanceTimeBy(32)
        rule.runOnIdle { assertTrue(calls.isEmpty()) }
        now = 1120
        rule.mainClock.advanceTimeBy(32)
        rule.runOnIdle { assertEquals(listOf(GuardAction.Stop), calls) }
        target.performTouchInput { up(1) }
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
                        remember { FocusRequester() }, {}, null, permissionLabel = null)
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
    fun revocationShowsOneExplanationAndSettingsUntilAManualRestartIsPossible() {
        var granted by mutableStateOf(false)
        var settings = 0
        var starts = 0
        rule.setContent {
            GuardStandby(
                GuardResult.Revoked, false, if (granted) ({ starts++ }) else ({ settings++ }),
                remember { FocusRequester() }, remember { FocusRequester() }, {}, null,
                if (granted) null else R.string.guard_camera_settings,
            )
        }
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Camera access needed")).assertExists()
        rule.onAllNodesWithText("Guidance stopped. Allow camera access, then start guidance again.").assertCountEquals(1)
        rule.onNodeWithText("Start guidance").assertDoesNotExist()
        rule.onNodeWithText("Open app settings").performSemanticsAction(SemanticsActions.OnClick)
        rule.runOnIdle {
            assertEquals(1, settings)
            granted = true
        }
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Guidance stopped")).assertExists()
        rule.onNodeWithText("Open app settings").assertDoesNotExist()
        rule.runOnIdle { assertEquals(0, starts) }
        rule.onNodeWithText("Start guidance").performTouchInput { click() }
        rule.runOnIdle { assertEquals(1, starts) }
    }

    @Test
    fun practiceRecognizesGesturesWithoutAMotorAndReportsOnlyAcceptedActions() {
        var idle by mutableStateOf(true)
        var eligible = true
        var reader by mutableStateOf(false)
        rule.setContent {
            PracticeActions(
                idle, reader, paired = false, confirm = false, eligible = { eligible },
                clock = { rule.mainClock.currentTime },
            ) {
                error("Unsupported effect reached the motor")
            }
        }
        val recognized = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Practice actions recognized: 1")
        val enter = rule.onNodeWithText("Turn on touch guard")
        enter.performTouchInput { click() }
        enter.assert(recognized)
        rule.onNodeWithText(unlock).performTouchInput { click() }.assert(!recognized)
        rule.mainClock.autoAdvance = false
        for (label in listOf(unlock, stop)) {
            val button = rule.onNodeWithText(label)
            button.performTouchInput { down(center) }
            rule.mainClock.advanceTimeBy(1200)
            button.assert(recognized)
            button.performTouchInput { up() }
        }
        rule.mainClock.autoAdvance = true
        rule.runOnIdle { reader = true }
        enter.performSemanticsAction(SemanticsActions.OnClick)
        enter.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Practice actions recognized: 2"))
        rule.runOnIdle { eligible = false }
        rule.onNodeWithText("Stop guidance").performSemanticsAction(SemanticsActions.OnClick).assert(recognized)
        rule.runOnIdle { idle = false }
        enter.assertIsNotEnabled().assert(!recognized)
    }

    @Test
    fun practiceRequiresPairedSupportOnlyForRiseAndFall() {
        val effects = mutableListOf<TouchEffect>()
        rule.setContent {
            PracticeActions(true, true, paired = false, confirm = true, eligible = { true }) {
                effects += it
                false
            }
        }
        for (label in listOf("Turn on touch guard", "Turn off touch guard", "Stop guidance")) {
            rule.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)
        }
        rule.onNodeWithText("Haptic confirmation is currently unavailable on this device.").assertExists()
        rule.runOnIdle { assertEquals(listOf(TouchEffect.Confirm), effects) }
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
