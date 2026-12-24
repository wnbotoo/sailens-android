package com.sailens.shell.guidance.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.sailens.core.runtime.MlRuntimeInfo
import com.sailens.guidance.model.scene.SceneDebugInfo
import com.sailens.output.SpeechEngineState
import com.sailens.shell.R
import com.sailens.shell.design.theme.SailensTheme
import com.sailens.shell.guidance.overlay.SceneOverlayMode
import com.sailens.shell.guidance.safety.GuidanceSafetyState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Exercise the actual layout and hit testing without camera permission, capture services or models. */
@RunWith(RobolectricTestRunner::class)
// Real glyph widths matter here. Legacy text measurement can fit both actions into a tiny pane.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "en-w960dp-h1000dp-mdpi")
class LiveContentTest {
    @get:Rule val rule = createComposeRule()

    private var state by mutableStateOf(SceneAnalysisUiState())
    private var width by mutableStateOf(363)
    private var height by mutableStateOf(736)
    private val clicks = mutableListOf<String>()
    private var previewStarts = 0

    private fun show(fontScale: Float = 1f, withDescribe: Boolean = false) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                SailensTheme {
                    LiveContent(
                        state = state,
                        compactHeight = height < 480,
                        entryFocus = remember { FocusRequester() },
                        onEnter = if (state.isRunning) ({ clicks += "guard" }) else null,
                        onToggleClick = { clicks += "toggle" },
                        startButtonFocus = remember { FocusRequester() },
                        onOpenSettings = { clicks += "settings" },
                        onOpenDescribe = if (withDescribe) ({ clicks += "describe" }) else null,
                        onReplay = {},
                        onOverlayModeChange = {},
                        modifier = Modifier.size(width.dp, height.dp).testTag("window"),
                        marker = {},
                        preview = {
                            DisposableEffect(Unit) {
                                previewStarts++
                                onDispose {}
                            }
                            Box(Modifier.fillMaxSize().testTag("preview"))
                        },
                    )
                }
            }
        }
    }

    private fun text(id: Int, unmerged: Boolean = false) =
        rule.onNodeWithText(RuntimeEnvironment.getApplication().getString(id), useUnmergedTree = unmerged)
    private fun SemanticsNodeInteraction.bounds() = assertIsDisplayed().fetchSemanticsNode().boundsInRoot
    private fun SemanticsNodeInteraction.tap() = performTouchInput { click() }

    private fun checkLayout(headline: Int, withDescribe: Boolean = false): Rect {
        val window = rule.onNodeWithTag("window").bounds()
        val preview = rule.onNodeWithTag("preview").bounds()
        val settings = text(R.string.btn_settings).bounds()
        val toggle = text(if (state.isRunning) R.string.btn_stop_guidance else R.string.btn_start_guidance).bounds()
        val status = text(headline).bounds()
        text(headline, unmerged = true).assertIsDisplayed()
        assertTrue("Clipped status: $status", status.height >= 48f)
        assertEquals(preview.width, preview.height * 16 / 9, 1.5f)
        val controls = listOfNotNull(
            settings, toggle,
            if (state.isRunning) text(R.string.guard_enter).bounds() else null,
            if (withDescribe) text(R.string.btn_open_describe).bounds() else null,
        )
        for (target in controls) {
            assertTrue("Clipped control: $target", target.height >= 48f && target.width >= 48f)
        }
        val regions = controls + status + preview
        for ((i, region) in regions.withIndex()) {
            assertEquals("Outside window", region, region.intersect(window))
            for (other in regions.drop(i + 1)) {
                assertFalse("Overlapping regions: $region and $other", region.overlaps(other))
            }
        }
        return toggle
    }

    @Test
    @Config(qualifiers = "zh-rCN-w960dp-h1000dp-mdpi")
    fun fullDiagnosticsCannotCoverTheEntryOrScrollStopAway() {
        state = SceneAnalysisUiState(showDiagnostics = true, enabledOverlayModes = SceneOverlayMode.entries.toSet())
        show()
        checkLayout(R.string.status_idle_title)
        text(R.string.btn_settings).tap()
        text(R.string.btn_start_guidance).tap()
        rule.runOnIdle { state = state.copy(isRunning = true, safetyState = GuidanceSafetyState.Initializing) }
        val stop = checkLayout(R.string.status_starting_title)
        rule.runOnIdle {
            state = state.copy(safetyState = GuidanceSafetyState.Guiding, latestSceneDebugInfo = diagnostics())
        }
        assertEquals(stop, checkLayout(R.string.status_clear_title))
        text(R.string.title_live_pipeline_debug).performScrollTo().assertIsDisplayed()
        rule.runOnIdle { state = state.copy(latestSceneDebugInfo = diagnostics().copy(totalPipelineMs = 37)) }
        assertEquals(stop, checkLayout(R.string.status_clear_title))
        text(R.string.guard_enter).tap()
        text(R.string.btn_stop_guidance).tap()
        rule.runOnIdle {
            assertEquals(listOf("settings", "toggle", "guard", "toggle"), clicks)
            state = SceneAnalysisUiState(showDiagnostics = true)
        }
        checkLayout(R.string.status_idle_title)
    }

    @Test
    fun previewStaysInsideItsPaneAcrossWideAndShortWindows() {
        show()
        for ((w, h) in listOf(800 to 500, 800 to 480, 800 to 470, 360 to 500, 363 to 736)) {
            rule.runOnIdle {
                width = w
                height = h
                state = SceneAnalysisUiState()
                clicks.clear()
            }
            checkLayout(R.string.status_idle_title)
            text(R.string.btn_settings).tap()
            rule.runOnIdle { state = state.copy(isRunning = true, safetyState = GuidanceSafetyState.Guiding) }
            checkLayout(R.string.status_clear_title)
            text(R.string.guard_enter).tap()
            text(R.string.btn_stop_guidance).tap()
            rule.runOnIdle { assertEquals(listOf("settings", "guard", "toggle"), clicks) }
        }
        rule.runOnIdle { assertEquals(1, previewStarts) }
    }

    @Test
    fun enlargedTextKeepsControlsReachableInBothColumnsAndNarrowSplitWindows() {
        state = SceneAnalysisUiState(
            isRunning = true, safetyState = GuidanceSafetyState.Guiding, showDiagnostics = true,
            latestSceneDebugInfo = diagnostics(), enabledOverlayModes = SceneOverlayMode.entries.toSet(),
        )
        show(fontScale = 1.5f)
        for ((w, h) in listOf(800 to 420, 360 to 440, 320 to 562)) {
            rule.runOnIdle {
                width = w
                height = h
            }
            checkLayout(R.string.status_clear_title)
            text(R.string.btn_settings).tap()
            text(R.string.guard_enter).tap()
            text(R.string.btn_stop_guidance).tap()
            rule.runOnIdle {
                assertEquals(listOf("settings", "guard", "toggle"), clicks)
                clicks.clear()
            }
        }
    }

    @Test
    fun headerActionsAtLargeFont() = checkHeaderActions(1.5f)

    @Test
    fun headerActionsAtDoubleFont() = checkHeaderActions(2f)

    private fun checkHeaderActions(scale: Float) {
        state = SceneAnalysisUiState(
            isRunning = true, safetyState = GuidanceSafetyState.Guiding,
            speechEngineState = SpeechEngineState.UNAVAILABLE, showDiagnostics = true,
            latestSceneDebugInfo = diagnostics(), enabledOverlayModes = SceneOverlayMode.entries.toSet(),
        )
        show(fontScale = scale, withDescribe = true)
        for ((w, h) in listOf(479 to 420, 480 to 420, 360 to 440, 320 to 562)) {
            rule.runOnIdle {
                width = w
                height = h
            }
            val stop = checkLayout(R.string.status_speech_unavailable_title, withDescribe = true)
            val preview = rule.onNodeWithTag("preview").bounds()
            assertEquals("Pane arrangement at $w dp", w == 480, preview.right <= stop.left)
            for (id in listOf(R.string.btn_open_describe, R.string.btn_settings, R.string.status_speech_unavailable)) {
                val label = text(id, unmerged = true).assertIsDisplayed().fetchSemanticsNode()
                val name = RuntimeEnvironment.getApplication().getString(id)
                assertEquals("$name width at $w dp", label.size.width.toFloat(), label.boundsInRoot.width, 0.5f)
                assertEquals("$name height at $w dp", label.size.height.toFloat(), label.boundsInRoot.height, 0.5f)
            }
            text(R.string.btn_open_describe).tap()
            text(R.string.btn_settings).tap()
            text(R.string.guard_enter).tap()
            text(R.string.btn_stop_guidance).tap()
            rule.runOnIdle {
                assertEquals(listOf("describe", "settings", "guard", "toggle"), clicks)
                clicks.clear()
            }
        }
    }

    private fun diagnostics() = SceneDebugInfo(
        semanticProvider = "test",
        obstacleProvider = "test",
        perceptionProfile = "test",
        semanticRuntimeInfo = MlRuntimeInfo(),
        obstacleRuntimeInfo = MlRuntimeInfo(),
        passableRatio = 0f,
        navigationPassableRatio = 0f,
        navigationPassableDelta = 0f,
        obstacleRatio = 0f,
        roadRatio = 0f,
        roadRatioDelta = 0f,
        bottomCoverage = 0f,
        bottomMaxRunWidthRatio = 0f,
        blockageConfidence = 0f,
        blockageConfidenceDelta = 0f,
        blockageReason = "test",
        occludedPassableRatio = 0f,
        verticalReachRatio = 0f,
        verticalReachDelta = 0f,
        floodReachRatio = 0f,
        floodReachDelta = 0f,
        widthRetentionP25 = 0f,
        widthRetentionP25Delta = 0f,
        validLayers = 0,
        totalLayers = 0,
        dominantClasses = emptyList(),
        processFrameMs = 0L,
        inferenceMs = 0L,
        analyzeSceneMs = 0L,
        decideEventsMs = 0L,
        totalPipelineMs = 0L,
        droppedFramesSinceLast = 0,
        recentAvgTotalPipelineMs = 0.0,
        recentP95TotalPipelineMs = 0L,
        recentDroppedFrameRate = 0.0,
        isRuntimeOverBudget = false,
        trackedObstacleCount = 0,
        rawObstacleDetectionCount = 0,
        obstacleCountDelta = 0,
        rawObstacleDetectionCountDelta = 0,
    )
}
