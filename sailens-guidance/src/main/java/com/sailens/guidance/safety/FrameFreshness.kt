package com.sailens.guidance.safety

import com.sailens.guidance.model.scene.SceneResult

/** Capture age uses the source's verified elapsed-realtime timestamp, separate from receipt time. */
object FrameFreshness {
    // Allow headroom for camera delivery and pipeline latency, while rejecting a view half a second old.
    // The same limit is applied at analysis entry and when a result reaches the output side.
    const val MAX_CAPTURE_AGE_NANOS = 500_000_000L

    val STALE_QUALIFICATION = GuidanceQualification(
        BaselineQualification.Unqualified(UnqualifiedReason.STALE_FRAME, emptySet()),
        emptyMap(),
    )

    fun ageNanos(capturedAtNanos: Long?, nowNanos: Long): Long? =
        capturedAtNanos?.takeIf { it in 1..nowNanos }?.let { nowNanos - it }

    fun isStale(ageNanos: Long?): Boolean = ageNanos != null && ageNanos > MAX_CAPTURE_AGE_NANOS
}

val BaselineQualification.isStaleFrame: Boolean
    get() = this is BaselineQualification.Unqualified && reason == UnqualifiedReason.STALE_FRAME

/** A result may expire in inference or in the queue between analysis and delivery. */
fun SceneResult.isStaleAt(nowNanos: Long): Boolean = qualification.baseline.isStaleFrame ||
    FrameFreshness.isStale(FrameFreshness.ageNanos(capturedElapsedRealtimeNanos, nowNanos))
