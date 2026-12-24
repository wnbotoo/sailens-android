package com.sailens.shell.guidance.screen

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.sailens.output.SpeechOwner
import com.sailens.shell.device.TouchEffect
import com.sailens.shell.guidance.screen.GuardAction.*
import com.sailens.shell.guidance.screen.PracticeGate.Phase
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test

class TouchGuardSessionTest {
    private var now = 0L
    private val session = TouchGuardSession { now }
    private val controls get() = session.current

    private fun enter(): LiveControls {
        session.permission(checkNotNull(controls.run), true)
        assertTrue(session.enter(controls))
        return controls
    }

    @Test
    fun oldActionsCannotUnlockStopOrRestartAnotherInstance() {
        session.started()
        val run = checkNotNull(controls.run)
        val first = enter()
        assertTrue(session.unlock(first))
        val second = enter()
        assertSame(run, second.run)
        assertFalse(session.unlock(first))
        assertFalse(session.stop(first, 300))
        assertTrue(session.stop(second, 300))
        assertEquals(GuardResult.Stopped, controls.result)
        assertFalse(session.stop(second, 300))
        assertFalse(session.canStart { true })
        now = 300
        assertTrue(session.canStart { true })
        session.started()
        val next = enter()
        assertFalse(session.stop(second, 300))
        assertFalse(session.permission(run, false))
        assertSame(next, controls)
    }

    @Test
    fun startingAlwaysNeedsCurrentPermissionIncludingAfterAStop() {
        assertFalse(session.canStart { false })
        assertTrue(session.canStart { true })
        session.started()
        assertTrue(session.stop(enter(), 300))
        now = 301
        assertFalse(session.canStart { false })
        assertTrue(session.canStart { true })
    }

    @Test
    fun onlyConfirmedLossOfTheCurrentRunsPermissionEndsIt() {
        session.started()
        val run = checkNotNull(controls.run)
        assertFalse(session.permission(run, false))
        assertFalse(session.enter(controls))
        val old = enter()
        assertTrue(session.permission(run, false))
        assertFalse(session.permission(run, false))
        assertEquals(GuardResult.Revoked, controls.result)
        assertFalse(session.stop(old, 300))
        assertNull(controls.run)
    }

    @Test
    fun permissionRecoveryBelongsToTheSessionEvenForAnUnguardedRun() {
        session.started()
        val run = checkNotNull(controls.run)
        session.permission(run, true)
        assertTrue(session.permission(run, false))
        val old = controls
        session.leave()
        assertFalse(session.currentLive(old))
        assertEquals(GuardResult.Revoked, controls.result)
        assertFalse(session.canStart { false })
        assertTrue(session.canStart { true })
        assertNull(controls.run)
        session.started()
        assertTrue(session.permission(checkNotNull(controls.run), false))
    }

    @Test
    fun backgroundKeepsProtectionFailureAndRealDepartureClearIt() {
        session.started()
        val old = enter()
        session.returned()
        assertSame(old.run, controls.run)
        assertTrue(controls.guarded && controls.returned)
        session.leave()
        assertFalse(controls.guarded)
        assertSame(old.run, controls.run)
        val last = enter()
        session.failed()
        assertFalse(session.unlock(last))
        assertFalse(session.stop(last, 300))
        assertEquals(GuardResult.Failed, controls.result)
        session.leave()
        assertNull(controls.result)
        assertNull(TouchGuardSession { now }.current.run)
    }

    @Test
    fun drainThroughFinalUpAndRequireAFreshDownAfterTheQuietWindow() {
        session.started()
        val protected = enter()
        assertFalse(session.pointers(true))
        session.stop(protected, 300)
        now = 2000
        assertTrue(session.pointers(true))
        assertFalse(session.canStart { true })
        assertTrue(session.pointers(false))
        now = 2299
        assertTrue(session.pointers(true))
        now = 2500
        assertTrue(session.pointers(false))
        assertFalse(session.canStart { true })
        now = 2800
        assertTrue(session.canStart { true })
        assertFalse(session.pointers(true))
    }

    private val bounds = Rect(0f, 0f, 100f, 100f)
    private val point = bounds.center
    private fun press(action: GuardAction?) = GuardPress(10f, 800).apply { down(1, point, action, bounds, 0) }

    @Test
    fun tapAndHoldHaveOppositeThresholdsAndFireOnlyOnce() {
        assertEquals(Enter, press(Enter).up(1, 799))
        assertNull(press(Enter).up(1, 800))
        for (action in listOf(Stop, Unlock)) {
            assertNull(press(action).up(1, 799))
            val hold = press(action)
            assertEquals(.5f, hold.progress(400))
            assertNull(hold.tick(799))
            assertEquals(action, hold.tick(800))
            assertNull(hold.tick(805))
            assertNull(hold.up(1, 900))
            assertEquals(action, press(action).up(1, 801))
        }
    }

    @Test
    fun lateEntryDragDepartureAndCancelLoseTheCandidate() {
        assertNull(press(null).tick(801))
        val hold = press(Stop)
        hold.move(1, Offset(61f, 50f))
        hold.move(1, point)
        assertNull(hold.tick(800))
        val edge = GuardPress(10f, 800)
        edge.down(1, Offset(1f, 1f), Unlock, bounds, 0)
        edge.move(1, Offset(-1f, 1f))
        assertNull(edge.tick(800))
        assertNull(press(Unlock).apply { cancel() }.tick(800))
    }

    @Test
    fun multipleContactsCanOnlyStopAndAnAddedContactDoesNotResetStop() {
        for (first in listOf(null, Unlock)) {
            val hold = press(first)
            hold.down(2, point, Stop, bounds, 200)
            hold.down(3, point, Unlock, bounds, 700)
            assertNull(hold.tick(800))
            assertEquals(Stop, hold.tick(1000))
        }
        val hold = press(Unlock)
        hold.down(2, point, null, bounds, 100)
        hold.up(2, 110)
        assertNull(hold.tick(900))
    }

    @Test
    fun tinyMovesKeepTheWinnerAndAnotherStopFingerKeepsItsOwnDeadline() {
        val hold = press(Stop)
        val first = hold.winner
        repeat(100) { hold.move(1, point + Offset((it % 4).toFloat(), 0f)) }
        assertSame(first, hold.winner)
        hold.down(2, point, Stop, bounds, 350)
        assertSame(first, hold.winner)
        hold.move(1, Offset.Zero)
        assertNotSame(first, hold.winner)
        assertNull(hold.tick(800))
        assertEquals(Stop, hold.tick(1150))
    }

    @Test
    fun retiringOwnersCannotStrandPracticeOrOverrideANewerPhase() {
        for (cancel in listOf(false, true)) {
            val gate = PracticeGate()
            val old = PracticeOwner(gate)
            val current = PracticeOwner(gate)
            val release = Job()
            old.cleaning(release, next = null)
            assertFalse(gate.available.value)
            if (cancel) release.cancel() else release.completeExceptionally(IllegalStateException())
            assertTrue(gate.maySpeak)
            val reset = Job()
            current.cleaning(reset)
            reset.completeExceptionally(IllegalStateException())
            assertTrue(gate.available.value)
            assertFalse(gate.maySpeak)
            val stale = Job()
            current.cleaning(stale)
            current.publish(Phase.Running)
            stale.cancel()
            assertFalse(gate.available.value)
        }
    }

    @Test
    fun onlyKnownIdleOwnersAllowPracticeEvenAcrossOverlappingCleanups() {
        var withdrawals = 0
        val gate = PracticeGate { withdrawals++ }
        assertFalse(gate.available.value)
        val owner = PracticeOwner(gate)
        assertTrue(gate.maySpeak)
        owner.publish(Phase.Starting)
        assertFalse(gate.available.value)
        owner.publish(Phase.Running)
        assertFalse(gate.available.value)
        val cleanup = Job()
        owner.cleaning(cleanup)
        assertFalse(gate.available.value)
        owner.publish(Phase.Starting)
        cleanup.complete()
        assertFalse(gate.available.value)
        val failed = Job()
        owner.cleaning(failed, Phase.Failed)
        failed.complete()
        assertTrue(gate.available.value)
        assertFalse(gate.maySpeak)
        val other = PracticeOwner(gate)
        other.publish(Phase.Running)
        assertFalse(gate.available.value)
        assertEquals(5, withdrawals)
    }

    @Test
    fun optionalSpeechIsNeverSavedForLaterOrWithdrawnUnderAnotherOwner() {
        var ready = false
        val other = SpeechOwner("other")
        val queue = mutableListOf(other)
        val voice = GuardVoice({ ready }, queue::contains, { _, owner -> queue += owner }, { queue.remove(it) })
        assertFalse(voice.offer("skipped", false))
        ready = true
        assertEquals(listOf(other), queue)
        assertTrue(voice.offer("listen", true))
        val instructions = queue.last()
        assertFalse(voice.offer("again", true))
        voice.endPractice()
        assertEquals(listOf(other), queue)
        assertTrue(voice.offer("stopped", false))
        assertNotSame(instructions, queue.last())
        voice.endPractice()
        assertEquals(2, queue.size)
        voice.endAll()
        assertEquals(listOf(other), queue)
        assertFalse(GuardTrials().allows(TouchEffect.Confirm))
        assertFalse(GuardTrials().allows(TouchEffect.Rise))
        assertTrue(GuardTrials(pair = true).allows(TouchEffect.Fall))
        for (effect in TouchEffect.entries) {
            assertFalse(GuardTrials(true, true).allows(effect, vibrationEnabled = false))
            assertTrue(GuardTrials(true, true).allows(effect, vibrationEnabled = true))
        }
    }
}
