package com.sailens.shell.guidance.screen

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sailens.shell.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Device window and Back dispatch. No camera, models, speech or vibrator are required. */
@RunWith(AndroidJUnit4::class)
class TouchGuardWindowTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun systemBackUnlocksThenReachesTheOriginalHandler() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val guard = TouchGuardSession { 0 }
        guard.started()
        val run = checkNotNull(guard.current.run)
        guard.permission(run, true)
        assertTrue(guard.enter(guard.current))
        var ordinaryBack = 0
        rule.setContent {
            BackHandler { ordinaryBack++ }
            val controls = guard.state.collectAsState().value
            if (controls.guarded) {
                GuardPanel(controls, SceneAnalysisUiState(isRunning = true), true, { action ->
                    assertEquals(GuardAction.Unlock, action)
                    guard.unlock(controls)
                }, remember { FocusRequester() })
            }
        }
        rule.onNodeWithText(instrumentation.targetContext.getString(R.string.guard_hold_stop))
            .assertIsDisplayed().performTouchInput { click() }
        rule.runOnIdle { assertTrue(guard.current.guarded) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        rule.runOnIdle {
            assertFalse(guard.current.guarded)
            assertEquals(run, guard.current.run)
            assertEquals(0, ordinaryBack)
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        rule.runOnIdle { assertEquals(1, ordinaryBack) }
    }
}
