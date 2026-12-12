package com.sailens.shell.guidance.screen

import org.junit.Assert.assertEquals
import org.junit.Test

class GuidanceToggleActionTest {
    @Test
    fun `running Guidance stops without asking any start checks`() {
        assertEquals(
            GuidanceToggleAction.Stop,
            guidanceToggleAction(
                isRunning = true,
                startGate = { error("capture gate queried during stop") },
                speechEnabled = { error("speech queried during stop") },
                hasVibrator = { error("vibrator queried during stop") },
                safetyNoticeConfirmed = { error("safety notice queried during stop") },
            ),
        )
    }

    @Test
    fun `a capture conflict takes priority over missing feedback and the safety notice`() {
        assertEquals(
            GuidanceToggleAction.Refuse("Finish exporting first."),
            guidanceToggleAction(
                isRunning = false,
                startGate = { "Finish exporting first." },
                speechEnabled = { error("speech queried after capture refusal") },
                hasVibrator = { error("vibrator queried after capture refusal") },
                safetyNoticeConfirmed = { error("safety notice queried after capture refusal") },
            ),
        )
    }

    @Test
    fun `speech off without a vibrator blocks even without a debug gate`() {
        assertEquals(
            GuidanceToggleAction.NoFeedback,
            guidanceToggleAction(
                isRunning = false,
                startGate = null,
                speechEnabled = { false },
                hasVibrator = { false },
                safetyNoticeConfirmed = { error("safety notice queried with no feedback") },
            ),
        )
    }

    @Test
    fun `speech or vibration permits the safety notice decision`() {
        for (speech in listOf(true, false)) {
            for (confirmed in listOf(false, true)) {
                assertEquals(
                    "speech=$speech, confirmed=$confirmed",
                    if (confirmed) GuidanceToggleAction.Start else GuidanceToggleAction.ShowSafetyNotice,
                    guidanceToggleAction(
                        isRunning = false,
                        startGate = { null },
                        speechEnabled = { speech },
                        hasVibrator = {
                            check(!speech) { "vibrator queried with speech enabled" }
                            true
                        },
                        safetyNoticeConfirmed = { confirmed },
                    ),
                )
            }
        }
    }
}
