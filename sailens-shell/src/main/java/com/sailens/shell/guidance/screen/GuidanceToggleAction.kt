package com.sailens.shell.guidance.screen

import com.sailens.shell.app.GuidanceStartGate

/** What pressing the Guidance start/stop control does. */
internal sealed interface GuidanceToggleAction {
    data object Stop : GuidanceToggleAction
    data object Start : GuidanceToggleAction

    /** Guidance does not start; the reason is shown to the person. */
    data class Refuse(val reason: String) : GuidanceToggleAction

    data object NoFeedback : GuidanceToggleAction

    /**
     * The person has not confirmed the current safety notice: it is shown instead, and Guidance does
     * not start. Its button starts Guidance; leaving it any other way does not.
     */
    data object ShowSafetyNotice : GuidanceToggleAction
}

/**
 * A running session stops immediately. A start needs to pass the capture gate (if bound),
 * have a way to alert the user, and have the current safety notice confirmed.
 */
internal fun guidanceToggleAction(
    isRunning: Boolean,
    startGate: GuidanceStartGate?,
    speechEnabled: () -> Boolean,
    hasVibrator: () -> Boolean,
    safetyNoticeConfirmed: () -> Boolean,
): GuidanceToggleAction {
    if (isRunning) return GuidanceToggleAction.Stop
    val blocked = startGate?.startBlockedReason()
    if (blocked != null) return GuidanceToggleAction.Refuse(blocked)
    val speech = speechEnabled()
    val vibration = hasVibrator()
    // Fault haptics are enabled when speech is off, independent of navigation haptics.
    if (!speech && !vibration) return GuidanceToggleAction.NoFeedback
    return if (safetyNoticeConfirmed()) GuidanceToggleAction.Start else GuidanceToggleAction.ShowSafetyNotice
}
