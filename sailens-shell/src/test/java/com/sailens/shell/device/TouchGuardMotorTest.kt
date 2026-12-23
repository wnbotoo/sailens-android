package com.sailens.shell.device

import android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_FALL
import android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_RISE
import android.os.VibratorManager
import android.provider.Settings
import android.view.View
import com.sailens.shell.guidance.screen.GuardTrials
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TouchGuardMotorTest {
    @Test
    fun practiceAndAutomaticFeedbackRespectSystemViewMotorAndPairedSupport() {
        val context = RuntimeEnvironment.getApplication()
        val motor = shadowOf(context.getSystemService(VibratorManager::class.java)!!.defaultVibrator)
        val manager = HapticManager(context)
        val view = View(context)
        motor.setHasVibrator(true)
        view.isHapticFeedbackEnabled = true
        Settings.System.putInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1)
        motor.setSupportedPrimitives(listOf(PRIMITIVE_QUICK_RISE))
        assertFalse(manager.touchAvailable(view, paired = true))
        assertTrue(manager.touchAvailable(view, paired = false))
        motor.setSupportedPrimitives(listOf(PRIMITIVE_QUICK_RISE, PRIMITIVE_QUICK_FALL))
        assertTrue(manager.touchAvailable(view, paired = true))
        assertFalse("an unattached view", manager.touch(view, TouchEffect.Rise) { true })
        view.isHapticFeedbackEnabled = false
        assertFalse(manager.touchAvailable(view, paired = false))
        view.isHapticFeedbackEnabled = true
        Settings.System.putInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 0)
        assertFalse(manager.touchAvailable(view, paired = false))
        assertFalse(manager.touchAvailable(view, paired = true))
        Settings.System.putInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1)
        motor.setHasVibrator(false)
        assertFalse(manager.touchAvailable(view, paired = false))
    }

    @Test
    fun motorAndEligibilityAreRecheckedAfterPreparingAnEffect() {
        val context = RuntimeEnvironment.getApplication()
        val motor = shadowOf(context.getSystemService(VibratorManager::class.java)!!.defaultVibrator)
        motor.setHasVibrator(true)
        motor.setSupportedPrimitives(listOf(PRIMITIVE_QUICK_RISE, PRIMITIVE_QUICK_FALL))
        Settings.System.putInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1)
        val manager = HapticManager(context)
        var confirms = 0
        val view = object : View(context) {
            override fun hasWindowFocus() = true
            override fun isShown() = true
            override fun isAttachedToWindow() = true
            override fun performHapticFeedback(feedbackConstant: Int): Boolean {
                confirms++
                return true
            }
        }
        view.isHapticFeedbackEnabled = true
        var checks = 0
        assertFalse(manager.touch(view, TouchEffect.Rise) { ++checks == 1 })
        assertEquals(2, checks)
        assertNull(motor.vibrationAttributesFromLastVibration)
        assertTrue(manager.touch(view, TouchEffect.Confirm) { true })
        assertEquals(1, confirms)
        assertFalse(manager.touch(view, TouchEffect.Confirm) {
            manager.play(GuidanceHaptic.AHEAD)
            true
        })
        assertEquals(1, confirms)
        assertTrue(manager.busy())
    }

    @Test
    fun releaseNeverEnablesTheAutomaticExperiments() {
        for (stop in listOf(false, true)) for (pair in listOf(false, true)) {
            assertEquals(GuardTrials(), GuardTrials.configured(false, stop, pair))
            assertEquals(GuardTrials(stop, pair), GuardTrials.configured(true, stop, pair))
        }
    }
}
