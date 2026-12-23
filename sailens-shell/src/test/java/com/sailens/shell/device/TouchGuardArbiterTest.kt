package com.sailens.shell.device

import org.junit.Assert.*
import org.junit.Test

class TouchGuardArbiterTest {
    private var now = 0L
    private val motor = HapticArbiter({ true }, { now })
    private val owner = Any()

    @Test
    fun touchesNeverClaimTimeOrDisturbAReservationAndQueuedNavigation() {
        val calls = mutableListOf<String>()
        assertTrue(motor.touch(owner) { true })
        assertTrue(motor.tryClaim(5, 100) { calls += "navigation"; true })
        motor.endPractice(owner) { fail("cancelled navigation") }
        assertFalse(motor.touch { error("navigation active") })
        assertFalse(motor.claimOrReserve(4, 80) { calls += "fault at $now" })
        now = 100
        assertFalse(motor.touch { error("reserved") })
        assertTrue(motor.startReservedIfFree())
        assertEquals(NavigationClaim.QUEUED, motor.claimOrQueueNavigation(3, 50, 400, {
            calls += "queued at $now"
            false
        }) { calls += "accepted $it" })
        now = 180
        assertFalse(motor.touch { error("waiting") })
        assertFalse(motor.startReservedIfFree())
        assertTrue(motor.touch { true })
        assertEquals(listOf("navigation", "fault at 100", "queued at 180", "accepted false"), calls)
    }

    @Test
    fun pendingAlertsAreVisibleBeforeCancellationAndPracticeCannotCancelAReplacement() {
        motor.claimUnconditionally(100)
        assertFalse(motor.touch { error("alarm") })
        assertTrue(motor.busy())
        motor.stop()
        assertFalse(motor.busy())
        assertFalse(motor.touch { false })
        assertTrue(motor.touch(owner) { true })
        var cancelled = 0
        motor.endPractice(Any()) { cancelled++ }
        motor.endPractice(owner) { cancelled++ }
        motor.endPractice(owner) { cancelled++ }
        assertEquals(1, cancelled)
    }
}
