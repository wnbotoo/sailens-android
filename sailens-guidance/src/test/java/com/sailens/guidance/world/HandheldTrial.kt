package com.sailens.guidance.world

import com.sailens.core.geometry.NormalizedRect
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Removable test instrument. A laboratory correspondence is an additional, synchronous
 * measurement of one point, never inferred from the class, the empty batch or the IMU.
 * This fixture only models lateral motion at a fixed calibrated height and pitch.
 */
internal class HandheldTrial(private val gate: SingleGapObserver, private val clock: () -> Long) {
    data class Match(
        val original: WorldFrameReference,
        val current: WorldFrameReference,
        val delivered: Long,
        val until: Long,
        val rightMeters: Double?,
        val forwardRangeMeters: Double?,
        val measuredU: Double?,
        val measuredV: Double?,
        val samePoint: Boolean,
        val continuous: Boolean,
        val uncertaintyMeters: Double?,
    )

    class Connection(val measure: (WorldFrameReference, WorldFrameReference) -> Match?)
    private data class Seed(val frame: WorldFrameReference, val box: NormalizedRect)
    private data class Mark(val frame: WorldFrameReference, val cell: Int, val until: Long)

    private var source: Connection? = null
    private var seed: Seed? = null
    private var mark: Mark? = null
    val installed get() = source != null
    val empty get() = seed == null && mark == null && gate.origin == 0L

    fun install(measure: (WorldFrameReference, WorldFrameReference) -> Match?): Connection {
        discard("attach")
        return Connection(measure).also { source = it }
    }

    fun remove() {
        source = null
        discard("detach")
    }

    fun withdraw(connection: Connection) {
        if (source === connection) remove()
    }

    private fun discard(cause: String): Int? {
        seed = null
        mark = null
        gate.interrupt(clock(), cause)
        return null
    }

    fun tick() {
        if (gate.origin == 0L) {
            mark = null
            seed = null
        } else if (clock() >= (mark?.until ?: Long.MAX_VALUE)) {
            discard("proof-expired")
        }
    }

    fun read(phase: String, scan: Scan, active: Boolean, permitted: Boolean): Int? {
        tick()
        val connection = source ?: return null
        val frame = scan.frame ?: return null
        if (phase == "AFTER" && gate.pending && frame.sequence == gate.sourceSequence) {
            val box = scan.images.values.firstOrNull()?.singleOrNull()?.box ?: return discard("no-box")
            seed = Seed(frame, box)
            mark = null
        }
        if (!active) return null
        mark?.let { return if (it.frame == frame) it.cell else discard("different-result") }
        val old = seed ?: return discard("no-source")
        if (phase != "AFTER" || gate.origin != old.frame.captureNanos ||
            gate.sourceSequence != old.frame.sequence || frame.run != old.frame.run
        ) return discard("different-source")
        val epoch = gate.epoch
        val now = clock()
        val proof = try {
            connection.measure(old.frame, frame)
        } catch (_: Exception) {
            if (connection === source && epoch == gate.epoch) remove()
            return null
        }
        // A callback may have removed or replaced the instrument, even on the owner thread.
        if (connection !== source || gate.epoch != epoch || old !== seed) return null
        if (proof == null || proof.original != old.frame || proof.current != frame ||
            !proof.continuous || !proof.samePoint || proof.delivered !in frame.captureNanos..now ||
            now >= proof.until || now != clock() || !gate.active(frame, now, permitted)
        ) return discard("unconfirmed")
        val cell = alignedPoint(old.box, proof) ?: return discard("uncertain-point")
        if (!scan.surface(cell)) return discard("no-new-support")
        seed = null
        mark = Mark(frame, cell, proof.until)
        return cell
    }

    /**
     * A deliberately narrow positive control. Require an independently matched current ray
     * as well as the depth of the old centre ray and a bounded lateral displacement.
     * Every position in the admitted interval must select the same interior ground cell.
     */
    private fun alignedPoint(box: NormalizedRect, m: Match): Int? {
        val x = m.rightMeters ?: return null
        val z = m.forwardRangeMeters ?: return null
        val u = m.measuredU ?: return null
        val v = m.measuredV ?: return null
        val e = m.uncertaintyMeters ?: return null
        if (!x.isFinite() || !z.isFinite() || z <= 0 || !u.isFinite() || !v.isFinite() ||
            !e.isFinite() || e < 0.0 || u !in 0.0..720.0 || v !in 0.0..1280.0
        ) return null
        val c = cos(Math.toRadians(25.0))
        val s = sin(Math.toRadians(25.0))
        val k = 899.25
        val a = ((box.x.toDouble() + box.width / 2.0) * 720 - 360) / k
        val b = ((box.y.toDouble() + box.height / 2.0) * 1280 - 640) / k
        val depth = z / (c - s * b)
        val down = depth * (s + c * b)
        if (!depth.isFinite() || depth <= 0 || down <= 0 || down > 1.3) return null
        val right = a * depth - x
        val expected = 360 + k * right / depth
        val radius = k * e / depth + 1e-4
        if (abs(expected - u) > radius || abs(640 + k * b - v) > 1e-4 ||
            expected - radius <= 0 || expected + radius >= 720
        ) return null
        val f = z * 1.3 / down
        val r = right * 1.3 / down
        val cell = LocalGroundGrid.indexOf(f, r) ?: return null
        val bounds = checkNotNull(LocalGroundGrid.boundsAt(cell / 40, cell % 40))
        val margin = e * 1.3 / down + 1e-5
        if (r - margin <= bounds.minRight || r + margin >= bounds.maxRight ||
            f - 1e-5 <= bounds.minForward || f + 1e-5 >= bounds.maxForward
        ) return null
        return cell
    }
}
