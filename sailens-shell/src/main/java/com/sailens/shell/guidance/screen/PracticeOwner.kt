package com.sailens.shell.guidance.screen

import com.sailens.shell.guidance.screen.PracticeGate.Phase
import kotlinx.coroutines.Job

/** Completion can run on the release dispatcher. An old barrier must not mark a newer run idle. */
internal class PracticeOwner(private val gate: PracticeGate) {
    private var generation = 0L

    init {
        gate.publish(this, Phase.Idle)
    }

    @Synchronized
    fun publish(phase: Phase) {
        generation++
        gate.publish(this, phase)
    }

    @Synchronized
    fun cleaning(job: Job, next: Phase? = Phase.Idle, runs: GuidanceRunSequencer? = null) {
        publish(Phase.Cleaning)
        val token = generation
        fun drained() {
            synchronized(this) {
                if (token != generation) return
                // Once all work is over a departing owner can always unregister. For a
                // surviving owner, a failed cleanup must not make speech available.
                gate.publish(this, if (next != null && job.isCancelled) Phase.Failed else next)
            }
        }
        // A stop can be cancelled before it has joined the previous frame. A failing
        // analysis flow already owns the frame, so its own completion suffices.
        if (runs != null) runs.whenDrained(::drained) else job.invokeOnCompletion { drained() }
    }
}
