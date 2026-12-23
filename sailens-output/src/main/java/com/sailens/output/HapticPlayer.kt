package com.sailens.output

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.CombinedVibration
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * The haptic primitive: plays a timing pattern and cancels it.
 *
 * Deliberately vocabulary-free. Which rhythm means "obstacle on your left" is a Guidance
 * decision, and that vocabulary stays in the shell's Guidance package (architecture.md §6.6).
 * What lives here is the part that is the same for any product: reaching the vibrator, coping
 * with motors that have no amplitude control, and selecting the platform vibration usage.
 */
public class HapticPlayer(context: Context) {

    private val vibratorManager = context.getSystemService(VibratorManager::class.java)
    private val vibrator: Vibrator? get() = vibratorManager?.defaultVibrator

    /** The default vibrator represents all the motors addressed by a parallel combined effect. */
    public fun areAllPrimitivesSupported(vararg primitiveIds: Int): Boolean {
        val device = vibrator ?: return false
        return device.hasVibrator() && primitiveIds.all { device.areAllPrimitivesSupported(it) }
    }

    /** Resolve the device and build the effect before atomic submission. Invoke immediately or discard. */
    public fun prepareTouchPrimitive(primitiveId: Int, vararg alsoRequired: Int): (() -> Unit)? {
        val manager = vibratorManager ?: return null
        val device = manager.defaultVibrator
        if (!device.hasVibrator() || !device.areAllPrimitivesSupported(primitiveId) ||
            alsoRequired.any { !device.areAllPrimitivesSupported(it) }
        ) return null
        val effect = VibrationEffect.startComposition().addPrimitive(primitiveId).compose()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val attributes = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
            return { device.vibrate(effect, attributes) }
        }
        val combined = CombinedVibration.createParallel(effect)
        val attributes = VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_TOUCH).build()
        return { manager.vibrate(combined, attributes) }
    }

    /** Whether the default vibrator can play rhythms, including motors without amplitude control. */
    public fun hasVibrator(): Boolean = vibrator?.hasVibrator() == true

    /**
     * @param timings alternating off/on durations; index 0 is the initial delay, so even indices
     *   do not vibrate.
     * @param amplitude 1..255, applied to the on segments when the motor supports it.
     * @return whether the vibrator was asked to play it: false on a device without one, where nothing is felt.
     */
    public fun play(timings: LongArray, amplitude: Int): Boolean = play(timings, amplitude, Usage.ACCESSIBILITY)

    /**
     * Requests the vibration for a background alert. The result reports submission to Android.
     * System vibration settings can suppress it.
     */
    public fun playBackgroundAlert(timings: LongArray, amplitude: Int): Boolean =
        play(timings, amplitude, Usage.BACKGROUND_ALERT)

    private fun play(timings: LongArray, amplitude: Int, usage: Usage): Boolean {
        val device = vibrator ?: return false
        if (!device.hasVibrator()) return false

        val effect = if (device.hasAmplitudeControl()) {
            val amplitudes = IntArray(timings.size) { index ->
                if (index % 2 == 0) 0 else amplitude
            }
            VibrationEffect.createWaveform(timings, amplitudes, NO_REPEAT)
        } else {
            // Amplitude tiers are meaningless on a motor without amplitude control; fall back to
            // the rhythm alone, which is where the information actually lives.
            VibrationEffect.createWaveform(timings, NO_REPEAT)
        }

        vibrate(device, effect, usage)
        return true
    }

    public fun cancel() {
        vibrator?.cancel()
    }

    private fun vibrate(device: Vibrator, effect: VibrationEffect, usage: Usage) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val vibrationUsage = when (usage) {
                Usage.ACCESSIBILITY -> VibrationAttributes.USAGE_ACCESSIBILITY
                Usage.BACKGROUND_ALERT -> VibrationAttributes.USAGE_NOTIFICATION
            }
            device.vibrate(effect, VibrationAttributes.createForUsage(vibrationUsage))
        } else {
            // Android 12 maps accessibility audio to a communication request, which is eligible
            // to vibrate in the background and in battery saver mode.
            @Suppress("DEPRECATION")
            device.vibrate(
                effect,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
        }
    }

    private enum class Usage { ACCESSIBILITY, BACKGROUND_ALERT }

    private companion object {
        const val NO_REPEAT = -1
    }
}
