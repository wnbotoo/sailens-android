package com.sailens.guidance.delivery

import com.sailens.guidance.model.scene.SceneEvent
import com.sailens.guidance.model.trace.PromptDeliveryChannels
import com.sailens.guidance.model.trace.PromptOutcomeTrace
import com.sailens.guidance.model.trace.PromptRevokeReasons

/**
 * Which channels accepted a Guidance prompt, from [PromptDeliveryChannels]. Empty means it reached
 * no one. This is the evidence the trace records: the output *settings* cannot say whether a prompt
 * was heard or only felt.
 */
data class GuidanceDeliveryResult(val channels: List<String>) {
    val delivered: Boolean get() = channels.isNotEmpty()

    /**
     * Heard or felt, so worth replaying: anything but the status card alone. A hand-over to the
     * vision-fault alerts is not either: it confirms the cooldown, but is no evidence the user got
     * anything, so it must not replace the prompt a replay repeats.
     */
    val reachedUser: Boolean
        get() = channels.any { it != PromptDeliveryChannels.STATUS_CARD && it != PromptDeliveryChannels.VISION_ALERTS }

    companion object {
        val NOT_DELIVERED = GuidanceDeliveryResult(emptyList())
    }
}

/**
 * Offers one Guidance prompt to the output channels the user has enabled and reports which of
 * them actually accepted it.
 *
 * "Accepted by at least one" is what the cooldown is allowed to count (DecideEventsUseCase records
 * the prompt provisionally; a non-empty result confirms that record, an empty one revokes it, so the
 * prompt is offered again next frame). The answer therefore has to be honest:
 *
 * - **Screen reader active**: it is the spoken channel and always accepts. Vibration accompanies,
 *   and is listed only if the motor took it.
 * - **Own TTS, engine ready**: speech decides. [speak] is false when a prompt of equal or higher
 *   priority is still being spoken; then nothing vibrates either, because a rhythm felt without
 *   its words would still count as delivered and the words would never come. [speak] is also false
 *   when the engine has just failed (it is no longer ready afterwards): then this is the case below,
 *   because otherwise a dead engine that still counted as ready silenced the vibration as well.
 * - **Own TTS, engine not ready**: speech cannot deliver (the attempt still asks the engine to
 *   start). Vibration, if enabled, is the channel that remains, and counts on its own — the prompt
 *   was felt, not heard.
 * - **Speech off**: vibration decides; with vibration off too, the status card is the channel
 *   the user chose and the prompt counts as delivered.
 *
 * Pure, so the rule is testable without Android.
 */
internal inline fun deliverGuidanceEvent(
    speechEnabled: Boolean,
    screenReaderActive: Boolean,
    speechEngineReady: () -> Boolean,
    hapticsEnabled: Boolean,
    announceToScreenReader: () -> Unit,
    speak: () -> Boolean,
    vibrate: () -> Boolean,
): GuidanceDeliveryResult {
    if (speechEnabled && screenReaderActive) {
        announceToScreenReader()
        val vibrated = hapticsEnabled && vibrate()
        return GuidanceDeliveryResult(
            listOfNotNull(PromptDeliveryChannels.SCREEN_READER, PromptDeliveryChannels.HAPTICS.takeIf { vibrated })
        )
    }
    if (speechEnabled && speechEngineReady()) {
        if (speak()) {
            val vibrated = hapticsEnabled && vibrate()
            return GuidanceDeliveryResult(
                listOfNotNull(PromptDeliveryChannels.SPEECH, PromptDeliveryChannels.HAPTICS.takeIf { vibrated })
            )
        }
        // Refused by a working engine (outranked, expired): offered again next frame. Refused
        // because the engine just failed: fall through to the channel that remains.
        if (speechEngineReady()) return GuidanceDeliveryResult.NOT_DELIVERED
    } else if (speechEnabled) {
        speak() // not ready: refused, but asks the engine to start
    }
    if (hapticsEnabled) {
        return if (vibrate()) {
            GuidanceDeliveryResult(listOf(PromptDeliveryChannels.HAPTICS))
        } else {
            GuidanceDeliveryResult.NOT_DELIVERED
        }
    }
    return if (speechEnabled) {
        GuidanceDeliveryResult.NOT_DELIVERED
    } else {
        GuidanceDeliveryResult(listOf(PromptDeliveryChannels.STATUS_CARD))
    }
}

/**
 * Offers the frame's primary Guidance prompt, and keeps the cooldown honest either way.
 *
 * DecideEventsUseCase has already recorded the prompt in the cooldown, provisionally. Only a prompt
 * that reached the user may keep that record: a delivered prompt confirms it ([confirm]; from then on
 * it cannot be taken back), and every path that does not deliver revokes it, so the prompt is offered
 * again on a later frame while its condition still holds:
 *
 * 1. A description holds the floor and this prompt is to wait for it ([waitsForDescription], which is
 *    the shell's policy; see [GuidanceDescriptionPort]): the description is left alone and nothing is
 *    delivered.
 * 2. Otherwise the description gives way first ([preemptDescription]) — before the prompt is
 *    spoken, so no clause of it can be left in front of the prompt or behind it.
 * 3. No enabled output channel accepted it (see [deliverGuidanceEvent]: speech outranked or still
 *    starting, the motor refusing, ...): not delivered, revoked as [PromptRevokeReasons.OUTPUT_REFUSED].
 *
 * Before all three, a prompt [heldAfterStop] is not offered: revoked as [PromptRevokeReasons.SAFETY_HOLD], the
 * description neither asked nor cut off.
 *
 * Exactly one of [confirm] and [revoke] is called.
 *
 * A covered lens, low light or an unrecognised floor ([toldByVisionFaultAlerts]) is not offered at all:
 * [VisionFaultAlerts] says these states, with their own cadence, compensation and fallback, and
 * speaking the event as well would say it twice on entry. Its record is confirmed, so the cooldown
 * keeps throttling the event as before, and it is traced as [PromptDeliveryChannels.VISION_ALERTS].
 *
 * @param revoke called with the reason, one of [PromptRevokeReasons], so the trace can say why.
 * @return the channels that accepted it; empty when it was not delivered.
 */
internal inline fun offerGuidancePrompt(
    waitsForDescription: Boolean,
    toldByVisionFaultAlerts: Boolean,
    preemptDescription: () -> Unit,
    deliver: () -> GuidanceDeliveryResult,
    confirm: () -> Unit,
    revoke: (reason: String) -> Unit,
    heldAfterStop: Boolean = false,
): GuidanceDeliveryResult {
    if (toldByVisionFaultAlerts) {
        confirm()
        return GuidanceDeliveryResult(listOf(PromptDeliveryChannels.VISION_ALERTS))
    }
    if (heldAfterStop) {
        revoke(PromptRevokeReasons.SAFETY_HOLD)
        return GuidanceDeliveryResult.NOT_DELIVERED
    }
    if (waitsForDescription) {
        revoke(PromptRevokeReasons.WAITING_FOR_DESCRIPTION)
        return GuidanceDeliveryResult.NOT_DELIVERED
    }
    preemptDescription()
    val result = deliver()
    if (result.delivered) {
        confirm()
    } else {
        revoke(PromptRevokeReasons.OUTPUT_REFUSED)
    }
    return result
}

/** The output settings at the moment a prompt is offered; recorded as context, not as evidence. */
data class GuidanceOutputSettings(
    val speechEnabled: Boolean,
    val screenReaderActive: Boolean,
    val hapticsEnabled: Boolean,
)

/**
 * [offerGuidancePrompt] for [event], plus exactly one `prompt_outcome` trace record of what became of
 * it: delivered through which channels, or revoked and why.
 *
 * Labelling false alarms has to be done against what the user received, not against the frame's
 * candidates; this is where that record is made.
 *
 * @param now wall-clock milliseconds, the clock of the frame trace's `pipelineCompletedAt`.
 * @param heldAfterStop see [offerGuidancePrompt].
 * @param confirm makes the provisional cooldown record final.
 * @param revoke takes back the provisional cooldown record, for one of [PromptRevokeReasons].
 * @return which channels took the prompt; none when it was not delivered.
 */
internal inline fun offerAndTraceGuidancePrompt(
    event: SceneEvent,
    sourceSequenceNumber: Long,
    outputs: GuidanceOutputSettings,
    waitsForDescription: Boolean,
    now: () -> Long,
    preemptDescription: () -> Unit,
    deliver: () -> GuidanceDeliveryResult,
    confirm: () -> Unit,
    revoke: (reason: String) -> Unit,
    record: (PromptOutcomeTrace) -> Unit,
    heldAfterStop: Boolean = false,
    toldByVisionFaultAlerts: Boolean = event.isToldByVisionFaultAlerts(),
): GuidanceDeliveryResult {
    var revokeReason: String? = null
    val result = offerGuidancePrompt(
        heldAfterStop = heldAfterStop,
        waitsForDescription = waitsForDescription,
        toldByVisionFaultAlerts = toldByVisionFaultAlerts,
        preemptDescription = preemptDescription,
        deliver = deliver,
        confirm = confirm,
        revoke = { reason ->
            revokeReason = reason
            revoke(reason)
        },
    )
    val at = now()
    record(
        PromptOutcomeTrace(
            eventId = event.id.toString(),
            sourceSequenceNumber = sourceSequenceNumber,
            messageKey = event.messageKey,
            category = event.category.name.lowercase(),
            priority = event.priority.name.lowercase(),
            deliveredAt = at.takeIf { result.delivered },
            revokedAt = at.takeUnless { result.delivered },
            revokeReason = revokeReason,
            deliveredVia = result.channels,
            speechEnabled = outputs.speechEnabled,
            screenReaderActive = outputs.screenReaderActive,
            hapticsEnabled = outputs.hapticsEnabled,
        )
    )
    return result
}
