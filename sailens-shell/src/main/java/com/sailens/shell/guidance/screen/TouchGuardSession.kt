package com.sailens.shell.guidance.screen

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class GuardResult { Stopped, Failed, Revoked }

/** Identity, rather than a saved counter, ties an action to exactly one rendering of the controls. */
internal class LiveControls(
    val run: Any? = null,
    val guarded: Boolean = false,
    val result: GuardResult? = null,
    val returned: Boolean = false,
)

/** Main-thread state owned by one Live entry. Nothing here can start a flow or release a prompt hold. */
internal class TouchGuardSession(private val clock: () -> Long) {
    private val controls = MutableStateFlow(LiveControls())
    val state = controls.asStateFlow()
    val current get() = state.value
    private var authorized = false
    private var fingersDown = false
    private var drain = false
    private var restartAfter = Long.MIN_VALUE
    private var quietMs = 0L

    fun started() {
        authorized = false
        quietMs = 0
        controls.value = LiveControls(run = Any())
    }

    fun currentLive(expected: LiveControls): Boolean = current === expected && !expected.guarded

    fun enter(expected: LiveControls): Boolean {
        if (!currentLive(expected) || expected.run == null || !authorized) return false
        replace(LiveControls(expected.run, guarded = true))
        return true
    }

    fun unlock(expected: LiveControls): Boolean {
        if (current !== expected || !expected.guarded) return false
        replace(LiveControls(expected.run))
        return true
    }

    fun returned() {
        if (current.guarded) replace(LiveControls(current.run, guarded = true, returned = true))
    }

    fun leaveRun() = replace(LiveControls())

    fun leave() = replace(LiveControls(current.run))

    fun failed() {
        replace(LiveControls(result = GuardResult.Failed.takeIf { current.guarded }))
    }

    /** A missing frame or a permission UI snapshot cannot end a run. Only a verified transition can. */
    fun permission(run: Any, granted: Boolean): Boolean {
        if (current.run !== run) return false
        if (granted) authorized = true
        if (!granted && authorized) {
            replace(LiveControls(result = GuardResult.Revoked))
            return true
        }
        return false
    }

    fun stop(expected: LiveControls, doubleTapMs: Long): Boolean {
        if (current !== expected || expected.run == null) return false
        quietMs = doubleTapMs
        restartAfter = clock() + quietMs
        replace(LiveControls(result = GuardResult.Stopped.takeIf { expected.guarded }))
        return true
    }

    private fun replace(next: LiveControls) {
        if (fingersDown) drain = true
        controls.value = next
    }

    fun canStart(): Boolean = !drain && clock() >= restartAfter

    /** Keep the original pointer stream off new controls, including a second down before the last up. */
    fun pointers(down: Boolean): Boolean {
        if (down && !fingersDown && clock() < restartAfter) drain = true
        fingersDown = down
        val consume = drain
        if (!down && drain) {
            if (quietMs > 0 && current.run == null) restartAfter = clock() + quietMs
            drain = false
        }
        return consume
    }
}
