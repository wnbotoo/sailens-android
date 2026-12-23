package com.sailens.shell.sim

import com.sailens.shell.device.TouchEffect
import com.sailens.shell.guidance.screen.GuardTrials
import org.junit.Assert.*
import org.junit.Test

class TouchGuardInvarianceTest {
    @Test
    fun switchingWhileGuidingLeavesTheEntireDeliveryTimelineAlone() {
        for (script in listOf(SessionScenarios.stopAndRecoveryHaptics, SessionScenarios.faultHapticsOffWhileReserved)) {
            val baseline = SessionSimulator.run(script)
            for (trials in listOf(GuardTrials(), GuardTrials(true), GuardTrials(pair = true), GuardTrials(true, true))) {
                var entries = 0
                var touches = 0
                val result = SessionSimulator.run(script, beforeFrame = { index, mirror, motor ->
                    val guard = mirror.guard
                    val controls = guard.current
                    val run = controls.run
                    if (run != null && (index == 0 || trials != GuardTrials())) {
                        mirror.permissionChecked(run, true)
                        if (controls.guarded) assertTrue(guard.unlock(controls))
                        else {
                            assertTrue(guard.enter(controls))
                            entries++
                        }
                        val effect = if (controls.guarded) TouchEffect.Fall else TouchEffect.Rise
                        if (trials.allows(effect)) {
                            val clear = !motor.busy() && mirror.uiState.value.promptHold == null
                            assertEquals(clear, motor.touch {
                                if (mirror.uiState.value.promptHold != null) false else {
                                    touches++
                                    true
                                }
                            })
                        }
                    }
                }, onGuardStop = { mirror, motor ->
                    val guard = mirror.guard
                    val before = mirror.uiState.value
                    if (!guard.current.guarded) assertTrue(guard.enter(guard.current))
                    val quiet = !motor.busy() && before.promptHold == null && !before.wasInterrupted
                    mirror.stopRun(guard.current, 300)
                    assertFalse(mirror.uiState.value.isRunning)
                    val confirmed = mirror.takeStopConfirmation(guard.current)
                    assertEquals(quiet, confirmed)
                    if (confirmed && trials.stop && before.isHapticsEnabled) {
                        assertTrue(motor.touch { true })
                    }
                })
                assertTrue(entries > 0)
                assertEquals(trials.pair, touches > 0)
                assertEquals(baseline.lines, result.lines)
                assertEquals(baseline.delivered, result.delivered)
                assertEquals(baseline.ledger, result.ledger)
                assertEquals(baseline.observationFaults, result.observationFaults)
            }
        }
    }
}
