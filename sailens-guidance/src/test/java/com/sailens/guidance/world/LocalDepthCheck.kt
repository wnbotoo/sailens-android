package com.sailens.guidance.world

import com.sailens.guidance.depth.geometry.*
import com.sailens.guidance.geometry.*
import com.sailens.guidance.safety.CapabilityStatus
import com.sailens.vision.depth.*
import kotlin.math.cos
import kotlin.math.sin

/** A diagnostic on one existing snapshot. Neither the fit nor any of these votes certifies identity. */
internal object LocalDepthCheck {
    val view = DepthViewGeometry(
        CameraIntrinsics(899.25f, 899.25f, 360f, 640f, 720, 1280, IntrinsicsSource.CALIBRATION),
        Vec3(0f, cos(Math.toRadians(25.0)).toFloat(), sin(Math.toRadians(25.0)).toFloat()),
        90, 160, PhoneGeometrySettings(1.3f, HeightSource.PRESET), TimeBasis.CAMERA_REALTIME, GeometryQuality.Ok,
    )

    // Each independent scene starts a new simulated depth session with one run.
    private val id = ObservationId(1, 1)
    private val key = MeasurementKey(id.generation, id.runId)

    fun fit(values: FloatArray, capture: Long): DepthReading {
        require(values.all(Float::isFinite))
        val transform = DepthInputTransform.create(720, 1280, 288, 512, ResizePolicy.PAD_KEEP_ASPECT)
        val map = DisparityMap(288, 512, values, transform, DepthTimes.ofFrame(capture))
        val observation = GroundFitter().fit(map, view.intrinsics, view.gravityDown, 90, 160, capture)
        return DepthReading(
            CapabilityStatus.Available, map.kind, ScaleBasis.ASSUMED_PHONE_HEIGHT, id,
            DepthReadingTimes(capture, capture, key, capture, 0, 666 * MS),
            view, observation, DepthCells.of(map, observation, view),
        )
    }

    data class Packet(val source: WorldFrameReference, val ready: Long, val reading: DepthReading)
    data class Vote(
        val reason: String, val above: Int = 0, val ground: Int = 0, val below: Int = 0,
        val centreHeight: Float? = null,
    )

    fun inspect(packet: Packet?, frame: WorldFrameReference, query: Long, u: Int, v: Int): Vote {
        if (packet == null) return Vote("missing")
        val c = frame.captureNanos
        if (packet.source != frame || packet.ready !in c..query) return Vote("unavailable")
        val r = packet.reading
        val t = r.times ?: return Vote("no-time")
        if (r.observationId != id || t.measurementKey != key) return Vote("identity")
        val fit = r.observation ?: return Vote("missing-fit")
        if (t.measurementTimeNanos != c || t.viewTimeNanos != c || t.readAtNanos != c ||
            t.ageNanos != 0L || t.maxAgeNanos <= 0 || fit.frameTimeNanos != c
        ) return Vote("time")
        if (r.status != CapabilityStatus.Available || r.kind != DepthKind.RELATIVE_DISPARITY ||
            r.scaleBasis != ScaleBasis.ASSUMED_PHONE_HEIGHT || r.view != view
        ) return Vote("format")
        if (!fit.isValid || !fit.planeAgreesWithGravity) return Vote("fit")
        val cells = r.cells ?: return Vote("missing-grid")
        if (cells.width != view.gridWidth || cells.height != view.gridHeight ||
            cells.unit != DepthUnit.PHONE_HEIGHTS || !cells.hasHeights
        ) return Vote("grid")
        if (u !in 0 until 720 || v !in 0 until 1280) return Vote("outside")
        val cx = u / 8
        val cy = v / 8
        var above = 0
        var ground = 0
        var below = 0
        for (x in listOf(cx - 5, cx, cx + 5)) for (y in listOf(cy - 3, cy, cy + 3)) {
            if (x !in 0 until cells.width || y !in 0 until cells.height) return Vote("outside")
            val z = cells.opticalDepth(x, y)
            if (cells.coverage(x, y) != 1f || !z.isFinite() || z <= 0f ||
                !cells.heightAboveGround(x, y).isFinite()
            ) return Vote("coverage")
            if (fit.aboveGroundMask.get(x, y)) above++
            if (fit.groundMask.get(x, y)) ground++
            if (fit.belowGroundMask.get(x, y)) below++
        }
        val result = when {
            above >= 8 && fit.aboveGroundMask.get(cx, cy) && ground + below == 0 -> "raised"
            ground >= 8 && fit.groundMask.get(cx, cy) && above + below == 0 -> "plane"
            else -> "ambiguous"
        }
        return Vote(result, above, ground, below, cells.heightAboveGround(cx, cy))
    }
}
