package com.sailens.output

import android.content.Context
import android.content.ContextWrapper
import android.media.AudioAttributes
import android.os.VibrationAttributes
import android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_FALL
import android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_RISE
import android.os.VibratorManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class HapticPlayerTest {
    private val context = RuntimeEnvironment.getApplication()
    private val motor = shadowOf(context.getSystemService(VibratorManager::class.java)!!.defaultVibrator)
    private val player = HapticPlayer(context)
    private val timings = longArrayOf(0, 400)

    @Before
    fun enableMotor() {
        motor.setHasVibrator(true)
    }

    @Test
    @Config(sdk = [33])
    fun missingVibratorServiceMeansNoVibrator() {
        val withoutVibratorService = object : ContextWrapper(context) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.VIBRATOR_MANAGER_SERVICE) null else super.getSystemService(name)
        }
        assertFalse(HapticPlayer(withoutVibratorService).hasVibrator())
    }

    @Test
    @Config(sdk = [33])
    fun capabilityReadsMotorPresenceWithoutVibratingOrRequiringAmplitudeControl() {
        motor.setHasVibrator(false)
        assertFalse(player.hasVibrator())
        motor.setHasVibrator(true)
        motor.setHasAmplitudeControl(false)
        assertTrue(player.hasVibrator())
        assertNull(motor.vibrationAttributesFromLastVibration)
        assertTrue(player.play(timings, 128))
    }

    @Test
    @Config(sdk = [33])
    fun ordinaryVibrationUsesAccessibilityAttributes() {
        assertTrue(player.play(timings, 128))
        assertEquals(VibrationAttributes.USAGE_ACCESSIBILITY, lastRequest().usage)
    }

    @Test
    @Config(sdk = [33])
    fun backgroundVibrationUsesNotificationAttributes() {
        assertTrue(player.playBackgroundAlert(timings, 128))
        assertEquals(VibrationAttributes.USAGE_NOTIFICATION, lastRequest().usage)
    }

    @Test
    @Config(sdk = [32])
    fun ordinaryVibrationUsesLegacyAccessibilityAudioAttributes() {
        assertTrue(player.play(timings, 128))
        assertLegacyAccessibilityRequest()
    }

    @Test
    @Config(sdk = [32])
    fun backgroundVibrationUsesLegacyAccessibilityAudioAttributes() {
        assertTrue(player.playBackgroundAlert(timings, 128))
        assertLegacyAccessibilityRequest()
    }

    @Test
    @Config(sdk = [31, 32, 33, 37])
    fun touchRequiresTheRequestedPrimitiveOnTheMotor() {
        motor.setSupportedPrimitives(listOf(PRIMITIVE_QUICK_RISE))
        assertFalse(player.areAllPrimitivesSupported(PRIMITIVE_QUICK_RISE, PRIMITIVE_QUICK_FALL))
        assertNull(player.prepareTouchPrimitive(PRIMITIVE_QUICK_FALL))
        assertNull(player.prepareTouchPrimitive(PRIMITIVE_QUICK_RISE, PRIMITIVE_QUICK_FALL))
        motor.setHasVibrator(false)
        assertNull(player.prepareTouchPrimitive(PRIMITIVE_QUICK_RISE))
        assertNull(motor.vibrationAttributesFromLastVibration)
    }

    @Test
    @Config(sdk = [31, 32, 33, 37])
    fun supportedTouchUsesThePlatformSubmissionForThisSdk() {
        motor.setSupportedPrimitives(listOf(PRIMITIVE_QUICK_RISE, PRIMITIVE_QUICK_FALL))
        assertTrue(player.areAllPrimitivesSupported(PRIMITIVE_QUICK_RISE, PRIMITIVE_QUICK_FALL))
        val submit = checkNotNull(player.prepareTouchPrimitive(PRIMITIVE_QUICK_RISE))
        assertNull(motor.vibrationAttributesFromLastVibration)
        submit()
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            assertEquals(VibrationAttributes.USAGE_TOUCH, lastRequest().usage)
        }
    }

    private fun lastRequest(): VibrationAttributes = motor.vibrationAttributesFromLastVibration as VibrationAttributes

    private fun assertLegacyAccessibilityRequest() {
        val request = lastRequest()
        val audioUsage = ReflectionHelpers.callInstanceMethod<Int>(request, "getAudioUsage")
        assertEquals(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY, audioUsage)
        assertEquals(VibrationAttributes.USAGE_COMMUNICATION_REQUEST, request.usage)
    }
}
