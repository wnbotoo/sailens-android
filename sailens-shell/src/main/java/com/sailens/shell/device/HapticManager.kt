package com.sailens.shell.device

import android.content.Context
import android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_FALL
import android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_RISE
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.sailens.guidance.model.scene.SceneEvent
import com.sailens.guidance.processor.decision.SpeechScale
import com.sailens.output.HapticPlayer

/**
 * Guidance's haptic channel: turns navigation meaning into a rhythm from [GuidanceHaptic] and
 * hands it to the output primitive.
 *
 * Vibration is the only channel that needs neither the TTS engine nor the audio the user is
 * already listening to, so it carries two jobs: the full navigation vocabulary when speech is
 * off, and the fallback alarm when speech itself has failed.
 *
 * The vocabulary is the Guidance part and stays here; reaching the motor is mechanism and lives
 * in sailens-output (architecture.md §6.6).
 */
class HapticManager(context: Context) {

    private val player = HapticPlayer(context)
    private val arbiter = HapticArbiter(hasVibrator = player::hasVibrator, clock = SystemClock::elapsedRealtime)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val motorWait: MotorWait = MotorWait(
        arbiter,
        clock = SystemClock::elapsedRealtime,
        post = { delayMs -> mainHandler.postDelayed(motorFree, delayMs) },
        removePosted = { mainHandler.removeCallbacks(motorFree) },
    )
    private val motorFree: Runnable = Runnable { motorWait.onDue() }

    internal fun hasVibrator(): Boolean = player.hasVibrator()

    private fun touchEnabled(view: View): Boolean = view.isHapticFeedbackEnabled &&
        Settings.System.getInt(view.context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0

    internal fun touchAvailable(view: View, paired: Boolean): Boolean = runCatching {
        touchEnabled(view) && if (paired) player.areAllPrimitivesSupported(PRIMITIVE_QUICK_RISE, PRIMITIVE_QUICK_FALL)
        else player.hasVibrator()
    }.getOrDefault(false)

    internal fun busy(): Boolean = arbiter.busy()

    internal fun touch(view: View, effect: TouchEffect, owner: Any? = null, eligible: () -> Boolean): Boolean {
        if (arbiter.busy() || !eligible() || !view.isAttachedToWindow || !view.hasWindowFocus() || !view.isShown) return false
        // Query settings and device capabilities outside the motor lock. Do not retain the view
        // or queue the prepared request if another output took the motor in the meantime.
        val submit = runCatching {
            if (!touchEnabled(view)) return false
            when (effect) {
                TouchEffect.Rise -> player.prepareTouchPrimitive(PRIMITIVE_QUICK_RISE, PRIMITIVE_QUICK_FALL) ?: return false
                TouchEffect.Fall -> player.prepareTouchPrimitive(PRIMITIVE_QUICK_FALL, PRIMITIVE_QUICK_RISE) ?: return false
                TouchEffect.Confirm -> if (player.hasVibrator()) null else return false
            }
        }.getOrElse { return false }
        return arbiter.touch(owner) {
            if (!eligible() || !view.isAttachedToWindow || !view.hasWindowFocus() ||
                !view.isShown || !view.isHapticFeedbackEnabled
            ) return@touch false
            runCatching {
                if (submit == null) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                else {
                    submit()
                    true
                }
            }.getOrDefault(false)
        }
    }

    internal fun endPractice(owner: Any) = arbiter.endPractice(owner, player::cancel)

    /**
     * Plays the rhythm for [event], unless a pattern of equal or higher priority is still playing.
     * A new pattern cancels the one in progress, so without this a MEDIUM rhythm would cut a
     * CRITICAL one short -- and a rhythm cut short is a different symbol.
     *
     * @return whether the vibrator was asked to play the pattern.
     */
    fun trigger(event: SceneEvent): Boolean {
        val haptic = GuidanceHaptic.forEvent(event)
        val claimed = arbiter.tryClaim(SpeechScale.of(event), haptic.durationMs) {
            player.play(timings = haptic.timings, amplitude = GuidanceHaptic.amplitudeFor(event))
        }
        motorWait.reschedule()
        return claimed
    }

    /**
     * Plays the rhythm for [event] when vibration is its only channel. Refused by a protected pattern, an alarm
     * or a fault rhythm, it waits for the motor rather than for the next frame, whose distance from now has
     * nothing to do with how soon the motor is free.
     *
     * @param onQueuedResult for [NavigationClaim.QUEUED], on the main thread: whether it played. Not called after a stop.
     */
    fun triggerOrQueue(event: SceneEvent, onQueuedResult: (played: Boolean) -> Unit): NavigationClaim {
        val haptic = GuidanceHaptic.forEvent(event)
        val claim = arbiter.claimOrQueueNavigation(
            priority = SpeechScale.of(event),
            durationMs = haptic.durationMs,
            expiresAtMs = event.expiresAt,
            start = {
                player.play(timings = haptic.timings, amplitude = GuidanceHaptic.amplitudeFor(event))
            },
            onQueuedResult = onQueuedResult,
        )
        motorWait.reschedule()
        return claim
    }

    /**
     * Plays [haptic] for an alert that must be felt whole and must not wait for ever (the vision-fault
     * alerts, whose switches the caller has already applied). It does not cut a pattern of
     * equal or higher priority that is still playing: it reserves the motor instead, and starts the moment
     * that pattern ends, ahead of any rhythm asked for after it -- on the main thread, with or without new
     * frames. Once started nothing cuts it. One reservation at a time: a newer one replaces it.
     *
     * @param speechPriority on [SpeechScale], as the navigation rhythms it competes with.
     * @param onPlayed called on the main thread when it starts, which may be before this returns.
     */
    fun playOrReserve(haptic: GuidanceHaptic, speechPriority: Int, amplitude: Int, onPlayed: () -> Unit) {
        arbiter.claimOrReserve(speechPriority, haptic.durationMs) {
            player.play(timings = haptic.timings, amplitude = amplitude)
            onPlayed()
        }
        motorWait.reschedule()
    }

    /**
     * Guidance holds prompts after a stop: the navigation rhythm waiting for the motor goes, and is told it did not
     * play. What plays, and a reserved fault rhythm, are left alone.
     */
    fun dropQueuedNavigation() {
        arbiter.dropQueuedNavigation()
        motorWait.reschedule()
    }

    /** Drops a reserved rhythm that has not started. */
    fun cancelReservation() {
        arbiter.cancelReservation()
        motorWait.reschedule()
    }

    /**
     * Plays one symbol from the vocabulary unconditionally. The settings preview and the failure
     * alarms use this; a navigation rhythm arriving while an alarm plays does not cut it.
     *
     * @return whether the vibrator was asked to play it: false on a phone without one, where the motor is
     *   claimed all the same and nothing is felt.
     */
    fun play(haptic: GuidanceHaptic, amplitude: Int = DEFAULT_AMPLITUDE): Boolean =
        playAlarm(haptic, amplitude, player::play)

    /** Requests the interruption rhythm after the app has gone into the background. */
    fun requestInterruptionRhythm(): Boolean =
        playAlarm(GuidanceHaptic.INTERRUPTED, DEFAULT_AMPLITUDE, player::playBackgroundAlert)

    private fun playAlarm(haptic: GuidanceHaptic, amplitude: Int, request: (LongArray, Int) -> Boolean): Boolean {
        arbiter.claimUnconditionally(haptic.durationMs)
        val requested = request(haptic.timings, amplitude)
        motorWait.reschedule()
        return requested
    }

    /**
     * Navigation vibration was turned off: stops the navigation rhythm playing, if that is what plays. An
     * alarm or a fault rhythm that has started plays to its end -- the switch does not govern them -- and a
     * reserved one still starts when the motor is free.
     */
    fun cancelNavigation() {
        arbiter.dropQueuedNavigation()
        if (arbiter.releaseNavigation()) player.cancel()
        arbiter.startReservedIfFree()
        motorWait.reschedule()
    }

    /** Guidance stopped: stops whatever plays and drops a reserved rhythm. */
    fun cancel() {
        arbiter.stop()
        motorWait.reschedule()
        player.cancel()
    }

    private companion object {
        const val DEFAULT_AMPLITUDE = 205
    }
}

private val GuidanceHaptic.durationMs: Long get() = timings.sum()

/**
 * Keeps one timer running for as long as anything waits for the motor, so what waits starts with no new frame.
 * Starting one rhythm can leave another waiting behind it, and a claim can move the motor's free time earlier as well
 * as later, so the timer is set again after every change, not only when the motor turned out still busy.
 */
internal class MotorWait(
    private val arbiter: HapticArbiter,
    private val clock: () -> Long,
    private val post: (delayMs: Long) -> Unit,
    private val removePosted: () -> Unit,
) {
    fun reschedule() {
        removePosted()
        val freeAt = arbiter.reservationFreeAtMs() ?: return
        post((freeAt - clock()).coerceAtLeast(0))
    }

    fun onDue() {
        arbiter.startReservedIfFree()
        reschedule()
    }
}

/** What became of a navigation rhythm asked for by [HapticManager.triggerOrQueue]. */
enum class NavigationClaim { STARTED, QUEUED, REFUSED }

/**
 * Which vibration pattern owns the motor right now. Pure, so the rule is testable on the JVM:
 * a new pattern may interrupt only a strictly lower-priority one that is still playing.
 *
 * One pattern may also wait for the motor ([claimOrReserve]): it goes first the moment the motor is
 * free -- every claim checks for it before anything else -- and nothing cuts it once started. So the
 * longest it waits is what is playing now, plus the strictly higher patterns that interrupt that one
 * (at most one per priority level, and alarms), however often new rhythms are asked for.
 */
internal class HapticArbiter(private val hasVibrator: () -> Boolean, private val clock: () -> Long) {
    // A practice effect can be withdrawn only until another output takes the motor.
    private var practiceOwner: Any? = null

    @Synchronized
    fun busy(): Boolean = reserved != null || queuedNavigation != null ||
        (activePriority != null && clock() < activeUntilMs)

    /** Never claims time, drains a queue, reschedules a wakeup or reports a delivery. */
    @Synchronized
    fun touch(owner: Any? = null, submit: () -> Boolean): Boolean {
        if (busy() || !submit()) return false
        practiceOwner = owner
        return true
    }

    @Synchronized
    fun endPractice(owner: Any, cancel: () -> Unit) {
        if (practiceOwner !== owner) return
        practiceOwner = null
        if (!busy()) cancel()
    }

    private var activePriority: Int? = null
    private var activeUntilMs: Long = 0L
    private var reserved: Reservation? = null
    private var queuedNavigation: QueuedNavigation? = null

    private class Reservation(val durationMs: Long, val start: () -> Unit)

    private class QueuedNavigation(
        val priority: Int,
        val durationMs: Long,
        val expiresAtMs: Long,
        val start: () -> Boolean,
        val onResult: (played: Boolean) -> Unit,
    )

    /**
     * A navigation rhythm that is its prompt's only channel: as [tryClaim], except that held off by a protected
     * pattern it waits for the motor, behind the reservation. One waits at a time. A valid one of strictly
     * higher priority keeps its place and the new one is refused; otherwise the new one takes the place, and the
     * old one's result is that it did not play. Held off by another navigation rhythm it is refused, as ever.
     */
    @Synchronized
    fun claimOrQueueNavigation(
        priority: Int,
        durationMs: Long,
        expiresAtMs: Long,
        start: () -> Boolean,
        onQueuedResult: (played: Boolean) -> Unit,
    ): NavigationClaim {
        val now = clock()
        startReservedIfFree(now)
        val active = activePriority
        if (active != null && now < activeUntilMs && priority <= active) {
            if (active != Int.MAX_VALUE) return NavigationClaim.REFUSED
            val waiting = queuedNavigation
            if (waiting != null && now <= waiting.expiresAtMs && waiting.priority > priority) return NavigationClaim.REFUSED
            // Only queuing defers play's own hardware check. A missing motor cannot take a waiting place.
            if (!hasVibrator()) return NavigationClaim.REFUSED
            queuedNavigation = QueuedNavigation(priority, durationMs, expiresAtMs, start, onQueuedResult)
            waiting?.onResult?.invoke(false)
            return NavigationClaim.QUEUED
        }
        return if (startNavigation(priority, durationMs, now, start)) NavigationClaim.STARTED else NavigationClaim.REFUSED
    }

    @Synchronized
    fun dropQueuedNavigation() {
        val waiting = queuedNavigation ?: return
        queuedNavigation = null
        waiting.onResult(false)
    }

    @Synchronized
    fun tryClaim(priority: Int, durationMs: Long, start: () -> Boolean): Boolean {
        val now = clock()
        startReservedIfFree(now)
        val active = activePriority
        if (active != null && now < activeUntilMs && priority <= active) return false
        return startNavigation(priority, durationMs, now, start)
    }

    // A failed request neither delivers the prompt nor preempts the previous rhythm.
    private fun startNavigation(priority: Int, durationMs: Long, now: Long, start: () -> Boolean): Boolean {
        if (!start()) return false
        practiceOwner = null
        activePriority = priority
        activeUntilMs = now + durationMs
        return true
    }

    @Synchronized
    fun claimUnconditionally(durationMs: Long) {
        practiceOwner = null
        activePriority = Int.MAX_VALUE
        activeUntilMs = clock() + durationMs
    }

    /**
     * Starts [start] now unless a pattern of equal or higher priority is playing -- a strictly lower one is
     * interrupted, as by [tryClaim] -- and otherwise reserves the motor for it: it starts in
     * [startReservedIfFree] the moment the motor is free. Either way nothing cuts it once started. A newer
     * reservation replaces an older one.
     *
     * @return whether it started now.
     */
    @Synchronized
    fun claimOrReserve(priority: Int, durationMs: Long, start: () -> Unit): Boolean {
        val now = clock()
        startReservedIfFree(now)
        val active = activePriority
        if (active != null && now < activeUntilMs && priority <= active) {
            reserved = Reservation(durationMs, start)
            return false
        }
        reserved = null
        protect(now, durationMs)
        start()
        return true
    }

    /** Starts what waits for the motor if it is free: the reservation first. @return whether anything started. */
    @Synchronized
    fun startReservedIfFree(now: Long = clock()): Boolean {
        if (activePriority != null && now < activeUntilMs) return false
        reserved?.let { waiting ->
            reserved = null
            protect(now, waiting.durationMs)
            waiting.start()
            return true
        }
        val navigation = queuedNavigation ?: return false
        queuedNavigation = null
        if (now > navigation.expiresAtMs) {
            navigation.onResult(false)
            return false
        }
        val played = startNavigation(navigation.priority, navigation.durationMs, now, navigation.start)
        navigation.onResult(played)
        return played
    }

    /** When the motor will be free for what waits for it; null when nothing does. */
    @Synchronized
    fun reservationFreeAtMs(): Long? = if (reserved != null || queuedNavigation != null) activeUntilMs else null

    @Synchronized
    fun cancelReservation() {
        reserved = null
    }

    private fun protect(now: Long, durationMs: Long) {
        practiceOwner = null
        activePriority = Int.MAX_VALUE
        activeUntilMs = now + durationMs
    }

    @Synchronized
    fun clear() {
        activePriority = null
        activeUntilMs = 0L
    }

    /** Guidance stopped: what waits goes, and nobody is told, as its cooldown is being cleared. */
    @Synchronized
    fun stop() {
        practiceOwner = null
        reserved = null
        queuedNavigation = null
        clear()
    }

    /**
     * Navigation vibration was turned off. A protected pattern still playing (an alarm, or a reserved
     * pattern once started) is not navigation and keeps the motor; anything else is released.
     *
     * @return whether the motor should be stopped.
     */
    @Synchronized
    fun releaseNavigation(now: Long = clock()): Boolean {
        if (activePriority == Int.MAX_VALUE && now < activeUntilMs) return false
        clear()
        return true
    }
}

internal enum class TouchEffect { Rise, Fall, Confirm }
