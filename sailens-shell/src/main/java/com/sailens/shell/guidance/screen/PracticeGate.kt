package com.sailens.shell.guidance.screen

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Every Live owner must be idle. An absent owner, including restored Settings, is unknown. */
internal class PracticeGate(private val withdraw: () -> Unit = {}) {
    internal enum class Phase { Idle, Starting, Running, Cleaning, Failed }

    private val owners = mutableMapOf<Any, Phase>()
    private val enabled = MutableStateFlow(false)
    val available = enabled.asStateFlow()
    val maySpeak: Boolean @Synchronized get() = enabled.value && Phase.Failed !in owners.values

    @Synchronized
    fun publish(owner: Any, phase: Phase?) {
        if (phase == null) owners.remove(owner) else owners[owner] = phase
        val idle = owners.isNotEmpty() && owners.values.all { it == Phase.Idle || it == Phase.Failed }
        val lostEligibility = enabled.value && !idle
        enabled.value = idle
        if (lostEligibility || phase == Phase.Starting || phase == Phase.Cleaning) withdraw()
    }
}
