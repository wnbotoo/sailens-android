package com.sailens.shell.guidance.screen

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class GuardAction { Enter, Unlock, Stop }

/** The first down decides the target. A second finger disqualifies unlock for the whole stream. */
internal class GuardPress(private val slop: Float, private val timeout: Long) {
    class Press(val action: GuardAction, val origin: Offset, val bounds: Rect, val at: Long)
    private val down = mutableSetOf<Long>()
    private val candidates = mutableMapOf<Long, Press>()
    private var multiple = false
    private var finished = false
    val winner get() = candidates.values.minByOrNull { it.at }
    val action get() = winner?.action

    fun down(id: Long, position: Offset, target: GuardAction?, bounds: Rect, now: Long) {
        if (finished || !down.add(id)) return
        if (down.size > 1) {
            multiple = true
            candidates.values.removeAll { it.action != GuardAction.Stop }
        }
        if (target == null || !bounds.contains(position) || (multiple && target != GuardAction.Stop)) return
        candidates[id] = Press(target, position, bounds, now)
    }

    fun move(id: Long, position: Offset) {
        val press = candidates[id] ?: return
        if (!press.bounds.contains(position) || (position - press.origin).getDistance() > slop) candidates.remove(id)
    }

    fun remaining(now: Long): Long? = winner?.let { timeout - (now - it.at) }
    fun progress(now: Long): Float = remaining(now)?.let { (1f - it.toFloat() / timeout).coerceIn(0f, 1f) } ?: 0f

    fun tick(now: Long): GuardAction? {
        val press = winner ?: return null
        if (now - press.at < timeout) return null
        return finish(press.action.takeUnless { it == GuardAction.Enter })
    }

    fun up(id: Long, now: Long): GuardAction? {
        down.remove(id)
        val press = candidates.remove(id) ?: return null
        val due = now - press.at >= timeout
        return if (due == (press.action != GuardAction.Enter)) finish(press.action) else null
    }

    fun cancel() { finish(null) }

    private fun finish(action: GuardAction?): GuardAction? {
        finished = true
        candidates.clear()
        return action
    }
}

internal class GuardTargets {
    var size by mutableStateOf(IntSize.Zero)
    var origin = Offset.Zero
    val bounds = mutableMapOf<GuardAction, Rect>()
    var progress by mutableStateOf<Pair<GuardAction, Float>?>(null)
}

/** Parent observes every pointer, even when the first is on the grip margin or in the scrolling detail. */
internal fun Modifier.guardPresses(
    targets: GuardTargets,
    enabled: Boolean,
    reader: Boolean,
    timeoutMs: Long,
    clock: () -> Long = SystemClock::uptimeMillis,
    activate: (GuardAction) -> Unit,
): Modifier = onSizeChanged { targets.size = it }.pointerInput(targets, enabled, reader, timeoutMs, targets.size) {
    if (!enabled || reader) return@pointerInput
    coroutineScope {
        var timer: Job? = null
        try {
            awaitEachGesture {
                val press = GuardPress(viewConfiguration.touchSlop, timeoutMs)
                var timed: GuardPress.Press? = null
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val now = clock()
                    for (change in event.changes) {
                        if (change.isConsumed) press.cancel()
                        val point = change.position + targets.origin
                        if (change.pressed && !change.previousPressed) {
                            val hit = targets.bounds.entries.firstOrNull { it.value.contains(point) }
                            press.down(change.id.value, point, hit?.key, hit?.value ?: Rect.Zero, now)
                        }
                        press.move(change.id.value, point)
                    }
                    for (change in event.changes) {
                        if (!change.pressed && change.previousPressed) {
                            press.up(change.id.value, now)?.let(activate)
                        }
                    }
                    // A second stop finger can take over with its own start time.
                    val winner = press.winner
                    if (winner === timed) continue
                    timed = winner
                    timer?.cancel()
                    targets.progress = null
                    if (winner != null) timer = launch {
                        while (true) {
                            val time = clock()
                            val left = press.remaining(time) ?: break
                            if (left <= 0) {
                                targets.progress = null
                                press.tick(time)?.let(activate)
                                break
                            }
                            val action = press.action ?: break
                            if (action != GuardAction.Enter) targets.progress = action to press.progress(time)
                            delay(minOf(left, 16L))
                        }
                    }
                } while (event.changes.any { it.pressed })
            }
        } finally {
            timer?.cancel()
            targets.progress = null
        }
    }
}

/** This node survives all three transitions. A cancelled stream must release a keyboard user too. */
internal fun Modifier.guardTail(session: TouchGuardSession): Modifier = pointerInput(session) {
    try {
        awaitEachGesture {
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val down = event.changes.any { it.pressed }
                if (session.pointers(down)) event.changes.forEach { it.consume() }
            } while (down)
        }
    } finally {
        session.pointers(false)
    }
}
