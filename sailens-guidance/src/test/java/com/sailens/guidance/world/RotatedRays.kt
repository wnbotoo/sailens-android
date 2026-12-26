package com.sailens.guidance.world

import com.sailens.core.geometry.NormalizedRect
import com.sailens.guidance.geometry.CameraIntrinsics
import java.util.BitSet
import kotlin.math.*

/**
 * A detector rectangle is a bundle of rays, not a rigid patch of ground. Intersect
 * its four half-spaces and the current frustum on the current nominal ground plane.
 * This also handles rays crossing the camera horizon without dividing by their z.
 */
internal object RotatedRays {
    data class Point(val right: Double, val forward: Double)
    data class Result(val mask: BitSet, val centre: Pair<Double, Double>?, val delta: Double)

    // Rounding allowance in metres for the synthetic Float pose and Double clipping.
    private const val PAD = 0.00001

    fun project(
        box: NormalizedRect,
        from: LocalGroundFrame,
        to: LocalGroundFrame,
        delta: Double,
        uncertainty: Double,
    ): Result {
        val lens = checkNotNull(from.geometry.intrinsics)
        require(lens == to.geometry.intrinsics && from.geometry.phone == to.geometry.phone)
        require(delta.isFinite() && abs(delta) < PI && uncertainty in 0.0..Math.toRadians(1.0))
        require(box.x >= 0 && box.y >= 0 && box.width > 0 && box.height > 0 &&
            box.maxX <= 1 && box.maxY <= 1)
        val c = cos(delta)
        val s = sin(delta)
        // The new ground axes expressed in the old camera coordinates.
        val right = from.right * c - from.forward * s
        val forward = from.forward * c + from.right * s
        val height = to.geometry.phone.heightMeters.toDouble()
        val maxDistance = sqrt(6.0 * 6.0 + 2.0 * 2.0 + height * height)
        // For every rotation in the uncertainty ball the ray endpoint moves by
        // at most the chord length. Inflate each old half-space by that distance.
        val slack = PAD + 2 * sin(uncertainty / 2) * maxDistance
        var poly = listOf(Point(-2.0, 0.0), Point(2.0, 0.0), Point(2.0, 6.0), Point(-2.0, 6.0))
        for (plane in planes(lens, box)) {
            poly = clip(poly, plane.dot(right), plane.dot(forward), plane.dot(from.origin) + slack)
        }
        for (plane in planes(lens, null)) {
            poly = clip(poly, plane.dot(to.right), plane.dot(to.forward), plane.dot(to.origin) + PAD)
        }
        val mask = rasterize(poly)
        val centre = imageCentre(box, lens, from, to, right, forward)
        return Result(mask, centre, delta)
    }

    private fun planes(k: CameraIntrinsics, rect: NormalizedRect?): List<CameraVector> {
        val l = rect?.let { max(0.0, it.x - BOX_ROUNDING) } ?: 0.0
        val r = rect?.let { min(1.0, it.x.toDouble() + it.width + BOX_ROUNDING) } ?: 1.0
        val t = rect?.let { max(0.0, it.y - BOX_ROUNDING) } ?: 0.0
        val b = rect?.let { min(1.0, it.y.toDouble() + it.height + BOX_ROUNDING) } ?: 1.0
        return listOf(
            CameraVector(1.0, 0.0, (k.cx - l * k.width) / k.fx),
            CameraVector(-1.0, 0.0, (r * k.width - k.cx) / k.fx),
            CameraVector(0.0, 1.0, (k.cy - t * k.height) / k.fy),
            CameraVector(0.0, -1.0, (b * k.height - k.cy) / k.fy),
            CameraVector(0.0, 0.0, 1.0),
        ).map { it * (1.0 / sqrt(it.dot(it))) }
    }

    /** Diagnostic only. This single ray never selects any cell. */
    private fun imageCentre(box: NormalizedRect, k: CameraIntrinsics, old: LocalGroundFrame,
        new: LocalGroundFrame, right: CameraVector, forward: CameraVector): Pair<Double, Double>? {
        val u = (box.x.toDouble() + box.width / 2.0) * k.width
        val v = (box.y.toDouble() + box.height / 2.0) * k.height
        val ray = CameraVector((u - k.cx) / k.fx, (v - k.cy) / k.fy, 1.0)
        val fresh = new.right * right.dot(ray) + new.forward * forward.dot(ray) + new.up * old.up.dot(ray)
        if (fresh.z <= 1e-8) return null
        return k.cx + k.fx * fresh.x / fresh.z to k.cy + k.fy * fresh.y / fresh.z
    }

    // Clip a convex polygon against a*x + b*y + c >= 0. Keep edge/point contacts.
    private fun clip(input: List<Point>, a: Double, b: Double, c: Double): List<Point> {
        if (input.isEmpty()) return input
        val output = ArrayList<Point>(input.size + 1)
        var p = input.last()
        var before = a * p.right + b * p.forward + c
        for (q in input) {
            val after = a * q.right + b * q.forward + c
            if ((before < 0) != (after < 0)) {
                val fraction = before / (before - after)
                output += Point(p.right + fraction * (q.right - p.right),
                    p.forward + fraction * (q.forward - p.forward))
            }
            if (after >= 0) output += q
            p = q
            before = after
        }
        return output
    }

    /** In a closed row strip the projection of a convex polygon onto the right axis is an interval. */
    internal fun rasterize(poly: List<Point>): BitSet {
        val bits = BitSet(2400)
        if (poly.isEmpty()) return bits
        for (row in 0 until LocalGroundGrid.ROWS) {
            val strip = clip(clip(poly, 0.0, 1.0, -LocalGroundGrid.forwardEdge(row)),
                0.0, -1.0, LocalGroundGrid.forwardEdge(row + 1))
            if (strip.isEmpty()) continue
            val left = Math.nextDown(strip.minOf { it.right })
            val right = Math.nextUp(strip.maxOf { it.right })
            for (col in 0 until LocalGroundGrid.COLUMNS) {
                if (LocalGroundGrid.rightEdge(col) <= right && LocalGroundGrid.rightEdge(col + 1) >= left) {
                    bits.set(row * LocalGroundGrid.COLUMNS + col)
                }
            }
        }
        return bits
    }
}
