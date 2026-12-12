package com.sailens.app

import android.content.Context
import android.content.ContextWrapper
import android.view.KeyEvent
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.espresso.action.ViewActions.pressKey
import androidx.test.espresso.matcher.RootMatchers.isDialog as isDialogRoot
import androidx.test.espresso.matcher.ViewMatchers.isRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sailens.camera.FrameSource
import com.sailens.core.frame.ImageFrame
import com.sailens.guidance.model.perception.ObstacleModelOutput
import com.sailens.guidance.model.perception.SegmentationOutput
import com.sailens.guidance.repository.ObstacleProvider
import com.sailens.guidance.repository.PerceptionRepository
import com.sailens.shell.R
import com.sailens.shell.app.GuidanceSpec
import com.sailens.shell.app.GuidanceStartGate
import com.sailens.shell.app.SailensAppSpec
import com.sailens.shell.app.SailensRoot
import com.sailens.shell.device.HapticManager
import com.sailens.shell.device.ScreenReaderAnnouncer
import com.sailens.shell.guidance.settings.GuidanceSettingsStore
import com.sailens.shell.safetynotice.SafetyNoticeStore
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.core.qualifier.named
import org.koin.dsl.module

@RunWith(AndroidJUnit4::class)
class GuidanceStartFeedbackTest {
    @get:Rule
    val compose = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private val koin = GlobalContext.get()
    private val settings = koin.get<GuidanceSettingsStore>()
    private val originalSpeechEnabled = settings.settings.value.speechEnabled
    private var confirmedVersion: Int? = null
    private var captureConflict: String? = null
    private var startRequests = 0

    private val inputs = module {
        single {
            HapticManager(object : ContextWrapper(app) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.VIBRATOR_MANAGER_SERVICE) null else super.getSystemService(name)
            })
        }
        single<SafetyNoticeStore> {
            object : SafetyNoticeStore {
                override fun confirmedVersion(): Int? = confirmedVersion
                override fun recordConfirmed(version: Int) { confirmedVersion = version }
            }
        }
        single<GuidanceStartGate> { GuidanceStartGate { captureConflict } }
        single<FrameSource> {
            object : FrameSource {
                override val frames: Flow<ImageFrame>
                    get() {
                        startRequests++
                        return flow { awaitCancellation() }
                    }
            }
        }
        single<PerceptionRepository> {
            object : PerceptionRepository {
                override val isInitialized = true
                override suspend fun initialize() = Unit
                override suspend fun release() = Unit
                override suspend fun segment(frame: ImageFrame): Result<SegmentationOutput> =
                    error("No camera frames are emitted in this test")
            }
        }
        single<ObstacleProvider>(named("realtimeObstacleProvider")) {
            object : ObstacleProvider {
                override val isInitialized = true
                override suspend fun initialize() = Unit
                override suspend fun detect(frame: ImageFrame) = ObstacleModelOutput(emptyList())
                override fun release() = Unit
            }
        }
    }

    @After
    fun restoreInputs() {
        compose.runOnIdle { settings.setSpeechEnabled(originalSpeechEnabled) }
        koin.unloadModules(listOf(inputs))
        koin.loadModules(listOf(appModule), allowOverride = true)
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    private fun show(speechEnabled: Boolean) {
        koin.loadModules(listOf(inputs), allowOverride = true)
        compose.runOnUiThread { settings.setSpeechEnabled(speechEnabled) }
        val size = WindowSizeClass.calculateFromSize(DpSize(400.dp, 800.dp))
        val spec = SailensAppSpec(guidance = GuidanceSpec(verifySemanticModel = { null }))
        compose.setContent { SailensRoot(size, spec, screenReaderAnnouncer = koin.get<ScreenReaderAnnouncer>()) }
    }

    @Test
    fun blockedStartShowsOneDialogAndBothCloseActionsReturnFocus() {
        show(speechEnabled = false)
        val clickStart = checkNotNull(startButton().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        compose.runOnIdle { repeat(2) { clickStart() } }
        compose.onAllNodes(isDialog()).assertCountEquals(1)
        startFeedbackExplanation().assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        inDialog(R.string.guidance_start_feedback_open_settings).assert(
            hasClickAction() and SemanticsMatcher.expectValue(SemanticsProperties.TraversalIndex, 1f),
        )
        inDialog(R.string.guidance_start_feedback_close).assert(
            hasClickAction() and SemanticsMatcher.expectValue(SemanticsProperties.TraversalIndex, 2f),
        ).performTouchInput { click() }
        startButton().assertIsDisplayed().assertIsFocused().performClick()
        Espresso.onView(isRoot()).inRoot(isDialogRoot()).perform(pressKey(KeyEvent.KEYCODE_BACK))
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        startButton().assertIsDisplayed().assertIsFocused()
        compose.runOnIdle {
            assertEquals(0, startRequests)
            assertNull(confirmedVersion)
        }
    }

    @Test
    fun settingsRepairWaitsForManualRetryAndRunningGuidanceCanAlwaysStop() {
        show(speechEnabled = true)
        startButton().performClick()
        inDialog(R.string.safety_notice_confirm).performClick()
        val stop = compose.onNodeWithText(app.getString(R.string.btn_stop_guidance))
        stop.performClick()
        compose.runOnIdle { settings.setSpeechEnabled(false) }
        startButton().performClick()
        inDialog(R.string.guidance_start_feedback_open_settings).performClick()
        compose.onNodeWithText(app.getString(R.string.title_settings)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.label_feedback_speech)).performClick()
        compose.onNodeWithContentDescription(app.getString(R.string.cd_navigate_back)).performClick()
        startButton().assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, startRequests) }

        startButton().performClick()
        stop.assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(2, startRequests)
            settings.setSpeechEnabled(false)
            captureConflict = "Capture is busy"
        }
        stop.performClick()
        startButton().assertIsDisplayed()
        startButton().performClick()
        // Capture refusal retains its existing Toast feedback, so it has no dialog.
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        compose.runOnIdle { assertEquals(2, startRequests) }
    }

    @Test
    fun feedbackChangeWhileNoticeIsOpenLeavesItUnconfirmed() {
        show(speechEnabled = true)
        startButton().performClick()
        val confirm = inDialog(R.string.safety_notice_confirm)
        confirm.assertIsDisplayed()
        compose.runOnIdle { settings.setSpeechEnabled(false) }
        confirm.performClick()
        startFeedbackExplanation().assertIsDisplayed()
        compose.onAllNodes(isDialog()).assertCountEquals(1)
        compose.runOnIdle {
            assertEquals(0, startRequests)
            assertNull(confirmedVersion)
        }

        inDialog(R.string.guidance_start_feedback_open_settings).performClick()
        compose.onNodeWithText(app.getString(R.string.label_feedback_speech)).performClick()
        compose.onNodeWithContentDescription(app.getString(R.string.cd_navigate_back)).performClick()
        startButton().assertIsDisplayed().performClick()
        confirm.assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, startRequests) }
    }

    private fun startButton() = compose.onNodeWithText(app.getString(R.string.btn_start_guidance))

    private fun inDialog(id: Int) = compose.onNode(hasText(app.getString(id)) and hasAnyAncestor(isDialog()))

    private fun startFeedbackExplanation(): SemanticsNodeInteraction {
        val title = app.getString(R.string.guidance_start_feedback_title)
        val body = app.getString(R.string.guidance_start_feedback_body)
        return compose.onNode(hasText("$title\n\n$body") and hasAnyAncestor(isDialog()))
    }
}
