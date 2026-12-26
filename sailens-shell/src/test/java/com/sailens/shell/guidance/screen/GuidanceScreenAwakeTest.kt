package com.sailens.shell.guidance.screen

import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GuidanceScreenAwakeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun stoppingOrLeavingTheScreenReleasesOnlyTheGuidanceFlag() {
        val window = compose.activity.window
        var running by mutableStateOf(false)
        var visible by mutableStateOf(true)
        compose.runOnUiThread { window.addFlags(FLAG_SECURE) }
        compose.setContent { if (visible) GuidanceScreenAwake(running) }
        compose.runOnIdle {
            assertFalse(window.keepsScreenOn())
            running = true
        }
        compose.runOnIdle {
            assertTrue(window.keepsScreenOn())
            running = false
        }
        compose.runOnIdle {
            assertFalse(window.keepsScreenOn())
            running = true
        }
        compose.runOnIdle {
            assertTrue(window.keepsScreenOn())
            visible = false
        }
        compose.runOnIdle {
            assertFalse(window.keepsScreenOn())
            assertTrue(window.attributes.flags and FLAG_SECURE != 0)
        }
    }

    @Test
    fun hostRequestIsPreservedAndOwnershipIsRecheckedOnReturn() {
        val window = compose.activity.window
        compose.runOnUiThread { window.addFlags(FLAG_KEEP_SCREEN_ON) }
        var running by mutableStateOf(true)
        compose.setContent { GuidanceScreenAwake(running) }
        val scenario = compose.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.onActivity {
            assertTrue(window.keepsScreenOn())
            window.clearFlags(FLAG_KEEP_SCREEN_ON)
        }
        scenario.moveToState(Lifecycle.State.RESUMED)
        compose.runOnIdle {
            assertTrue(window.keepsScreenOn())
            running = false
        }
        compose.runOnIdle { assertFalse(window.keepsScreenOn()) }
    }

    @Test
    fun recreationReleasesTheOldWindowAndResumesOnTheNewOne() {
        val original = compose.activity.window
        val scenario = compose.activityRule.scenario
        scenario.onActivity { it.setContent { GuidanceScreenAwake(true) } }
        compose.runOnIdle { assertTrue(original.keepsScreenOn()) }
        scenario.recreate()
        scenario.onActivity { it.setContent { GuidanceScreenAwake(true) } }
        val replacement = compose.activity.window
        compose.runOnIdle {
            assertFalse(original.keepsScreenOn())
            assertTrue(replacement.keepsScreenOn())
        }
    }

    private fun Window.keepsScreenOn() = attributes.flags and FLAG_KEEP_SCREEN_ON != 0
}
