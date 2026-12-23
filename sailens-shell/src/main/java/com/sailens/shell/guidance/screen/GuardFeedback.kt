package com.sailens.shell.guidance.screen

import android.view.View
import com.sailens.output.AccessibilityStatusProvider
import com.sailens.output.SpeechManager
import com.sailens.output.SpeechOwner
import com.sailens.shell.BuildConfig
import com.sailens.shell.device.HapticManager
import com.sailens.shell.device.TouchEffect
import com.sailens.shell.guidance.settings.GuidanceSettingsStore

internal data class GuardTrials(val stop: Boolean = false, val pair: Boolean = false) {
    companion object {
        fun configured(debug: Boolean, stop: Boolean, pair: Boolean): GuardTrials =
            GuardTrials(debug && stop, debug && pair)
    }

    fun allows(effect: TouchEffect, vibrationEnabled: Boolean = true): Boolean =
        vibrationEnabled && if (effect == TouchEffect.Confirm) stop else pair
}

/** All submissions and withdrawals run on main, before another session may offer a prompt. */
internal class GuardVoice(
    private val ready: () -> Boolean,
    private val queued: (SpeechOwner) -> Boolean,
    private val speak: (String, SpeechOwner) -> Unit,
    private val withdraw: (SpeechOwner) -> Unit,
) {
    private val instructions = SpeechOwner("guard instructions")
    private val stopped = SpeechOwner("guard stopped")

    fun offer(text: String, practice: Boolean): Boolean {
        if (!ready() || queued(instructions) || queued(stopped)) return false
        speak(text, if (practice) instructions else stopped)
        return true
    }

    fun endPractice() = withdraw(instructions)
    fun endStop() = withdraw(stopped)
    fun endAll() {
        endPractice()
        endStop()
    }
}

/** Application-scoped output ports. The foreground view is only borrowed during a synchronous call. */
class GuardFeedback internal constructor(
    private val motor: HapticManager,
    private val speech: SpeechManager,
    private val settings: GuidanceSettingsStore,
    private val reader: AccessibilityStatusProvider,
    private val describing: () -> Boolean,
) {
    private val trials = GuardTrials.configured(
        BuildConfig.DEBUG, BuildConfig.GUARD_STOP_CONFIRMATION, BuildConfig.GUARD_PAIRED_HAPTICS,
    )
    internal val practiceOnly: Boolean get() = !trials.stop && !trials.pair
    private val voice = GuardVoice(
        ready = { canSpeak() },
        queued = speech::hasQueued,
        speak = { text, owner -> speech.speakSystemNotice(text, owner) },
        withdraw = speech::withdraw,
    )
    private var practice: Any? = null
    internal val gate = PracticeGate {
        practice?.let(::leavePractice)
        voice.endAll()
    }

    internal fun canSpeak(): Boolean = gate.maySpeak && settings.settings.value.speechEnabled &&
        !reader.isScreenReaderActive.value && speech.isReady && !describing() && !motor.busy()

    internal fun silence() = voice.endAll()
    internal fun endStop() = voice.endStop()

    internal fun automatic(
        view: View, effect: TouchEffect, permitted: () -> Boolean = { true }, eligible: () -> Boolean,
    ) {
        if (!trials.allows(effect) || !permitted()) return
        motor.touch(view, effect) { eligible() && trials.allows(effect, settings.settings.value.hapticsEnabled) }
    }

    internal fun stopped(view: View, text: String, eligible: () -> Boolean) {
        if (!trials.stop || !eligible() || !gate.available.value || !view.hasWindowFocus() ||
            !view.isAttachedToWindow || !view.isShown || motor.busy()
        ) return
        automatic(view, TouchEffect.Confirm) { eligible() && gate.available.value }
        if (eligible()) voice.offer(text, practice = false)
    }

    internal fun supported(view: View, paired: Boolean) = motor.touchAvailable(view, paired)

    internal fun enterPractice(owner: Any) {
        if (gate.available.value) practice = owner
    }

    internal fun leavePractice(owner: Any) {
        if (practice !== owner) return
        practice = null
        voice.endPractice()
        motor.endPractice(owner)
    }

    internal fun listen(owner: Any, text: String): Boolean =
        practice === owner && gate.available.value && voice.offer(text, practice = true)

    internal fun tryEffect(owner: Any, view: View, effect: TouchEffect): Boolean =
        motor.touch(view, effect, owner) { practice === owner && gate.available.value }
}
