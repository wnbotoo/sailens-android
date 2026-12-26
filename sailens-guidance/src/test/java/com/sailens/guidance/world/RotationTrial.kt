package com.sailens.guidance.world

import com.sailens.core.geometry.NormalizedRect
import com.sailens.guidance.geometry.CameraGeometry
import com.sailens.guidance.motion.MotionState
import com.sailens.guidance.motion.MotionTracker
import com.sailens.guidance.motion.OrientationQuality
import kotlin.math.*

/**
 * Only the synthetic rig can issue a segment. It certifies a single unchanged lens centre,
 * calibration and sensor reference throughout, with no hidden turns or changes after exposure.
 * Every interruption terminates the segment even if the camera returns to its old pose.
 */
internal class OpticalSweep {
    var valid = true
        private set
    fun terminate() { valid = false }
}

internal class TurnSample(
    val at: Long,
    val delivered: Long,
    val gravityAt: Long,
    val vector: FloatArray,
    val sweep: OpticalSweep?,
    val relativeErrorDegrees: Double?,
)

internal data class TurnPose(
    val frame: LocalGroundFrame,
    val motion: MotionState,
    val sweep: OpticalSweep,
    val bound: Double,
)

/** A spatial sidecar. The original observer owns the only transaction, time and admission decisions. */
internal class RotationTrial {
    private val tracker = MotionTracker()
    private data class Original(val seq: Long, val epoch: Long, val pose: TurnPose, val box: NormalizedRect)
    private var original: Original? = null
    private var target: WorldFrameReference? = null
    private var live: OpticalSweep? = null
    var projection: RotatedRays.Result? = null
        private set
    var reason = "idle"
        private set

    fun measure(geometry: CameraGeometry, e: Exposure): TurnPose? {
        val sample = e.attitude ?: return null
        val sweep = sample.sweep ?: return null
        val error = sample.relativeErrorDegrees ?: return null
        val q = sample.vector
        if (!sweep.valid || error !in 0.0..1.0 || e.forward != 0f ||
            sample.at != e.c || sample.gravityAt != e.c || sample.delivered !in e.c..e.r ||
            geometry.frameTimeNanos != e.c || geometry.gravityAgeNanos != 0L ||
            q.size != 4 || q.any { !it.isFinite() } || abs(q.sumOf { it.toDouble() * it } - 1.0) > 1e-5
        ) return null
        val frame = (LocalGroundFrame.resolve(geometry) as? LocalGroundFrame.Result.Resolved)?.frame ?: return null
        val down = -frame.up
        // Device-to-world quaternion. The reaction to gravity is the world up axis
        // in device coordinates. Compare all three components in upright camera axes.
        val x = q[0].toDouble()
        val y = q[1].toDouble()
        val z = q[2].toDouble()
        val w = q[3].toDouble()
        if (abs(down.x + 2 * (x*z - y*w)) > 1e-5 || abs(down.y - 2 * (y*z + x*w)) > 1e-5 ||
            abs(down.z - (1 - 2 * (x*x + y*y))) > 1e-5
        ) return null
        tracker.onGameRotationVector(sample.at, q)
        val pose = tracker.state(e.c, isStationary = false)
        if (pose.orientationQuality != OrientationQuality.OK || !pose.headingRad.isFinite()) return null
        return TurnPose(frame, pose, sweep, Math.toRadians(error))
    }

    fun accepted(gate: SingleGapObserver, made: Made, v: Scan, now: Long, permitted: Boolean) {
        val frame = v.frame ?: return
        val pose = made.pose ?: return
        if (made.publication.sequence != frame.sequence || pose.frame.frameTimeNanos != frame.captureNanos ||
            frame.run != made.publication.run.id || !permitted || !pose.sweep.valid
        ) return
        if (gate.pending && gate.sourceSequence == frame.sequence && gate.origin == frame.captureNanos) {
            original = Original(frame.sequence, gate.epoch, pose, made.raw.single().boundingBox)
            projection = null
            target = null
            reason = "armed"
            return
        }
        if (!gate.active(frame, now, permitted)) return
        val seed = original ?: return
        if (seed.seq != gate.sourceSequence || seed.epoch != gate.epoch ||
            seed.pose.frame.frameTimeNanos != gate.origin
        ) return
        target = frame
        projection = null
        original = null
        live = pose.sweep
        val from = seed.pose
        val a = from.frame.geometry
        val b = pose.frame.geometry
        if (from.sweep !== pose.sweep || a.phone != b.phone || a.intrinsics != b.intrinsics) {
            reason = "reference-changed"
            gate.interrupt(now, reason)
            return
        }
        val turn = pose.motion.headingRad.toDouble() - from.motion.headingRad.toDouble()
        val delta = atan2(sin(turn), cos(turn))
        val error = maxOf(from.bound, pose.bound)
        if (abs(delta) + error >= PI - 1e-6) {
            reason = "ambiguous"
            gate.interrupt(now, reason)
            return
        }
        projection = RotatedRays.project(seed.box, from.frame, pose.frame, delta, error)
        reason = if (checkNotNull(projection).mask.isEmpty) "outside" else "projected"
    }

    /** Called after the temporal guard on each read, including expiry and reentrant callbacks. */
    fun layer(gate: SingleGapObserver, frame: WorldFrameReference?, now: Long, active: Boolean): RotatedRays.Result? {
        if (gate.origin == 0L) {
            original = null
            target = null
            projection = null
        }
        if (!active) return null
        if (frame != target || live?.valid != true || projection == null) {
            gate.interrupt(now, "rotation-withdrawn")
            projection = null
            return null
        }
        return projection
    }
}
