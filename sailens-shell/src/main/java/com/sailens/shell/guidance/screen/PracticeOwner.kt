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
    fun cleaning(job: Job, next: Phase? = Phase.Idle) {
        publish(Phase.Cleaning)
        val token = generation
        job.invokeOnCompletion { cause ->
            synchronized(this) {
                if (token == generation && cause == null) gate.publish(this, next)
            }
        }
    }
}
