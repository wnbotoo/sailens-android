package com.sailens.guidance.world

import kotlin.math.*

/** Renderer inputs belong to the experiment driver. None are passed to the patch matcher. */
internal data class PictureCase(
    val id: String,
    val x: Double = .10,
    val z: Double = 0.0,
    val yaw: Double = 0.0,
    val pitch: Double = 25.0,
    val change: String = "none",
    val step: Long = 50,
    val floorCalibrated: Boolean = true,
)

/** Inverse pinhole rendering of the horizontal surface, a distant wall and the bench front and top. */
internal class TexturedScene(private val seed: Int) {
    private class Texture(seed: Int) {
        private val values = IntArray(256 * 256).also {
            val rng = java.util.Random(seed.toLong())
            for (i in it.indices) it[i] = rng.nextInt(201) - 100
        }

        fun sample(x: Double, z: Double): Double {
            val ix = floor(x).toInt()
            val iz = floor(z).toInt()
            val u = x - ix
            val v = z - iz
            val a = (iz and 255) * 256
            val b = ((iz + 1) and 255) * 256
            val l = ix and 255
            val r = (ix + 1) and 255
            return (1 - v) * ((1 - u) * values[a+l] + u * values[a+r]) +
                v * ((1 - u) * values[b+l] + u * values[b+r])
        }
    }

    private val road = Texture(seed)
    private val panel = Texture(seed + 7001)
    private val other = Texture(seed + 4007)
    private val repeat = IntArray(48) { (67 * sin(it * PI / 12)).roundToInt() }

    // A flat anamorphic floor print designed for the second viewpoint. No solid object
    // remains. Evaluating its texture in floor coordinates demonstrates a single-view ambiguity.
    private fun printAt(x: Double, z: Double): Double? {
        if (z !in 3.0..5.6) return null
        val t = 3.0 / z
        val front = .10 + (x - .10)*t
        if (abs(front) <= .4 && 1.3*t in .8..1.3) return 122.0 + panel.sample(front*42,1.3*t*42)
        val topX = .10 + (x - .10)*(.8/1.3)
        val topZ = z*(.8/1.3)
        if (abs(topX) <= .4 && topZ in 3.0..3.4) return 135.0 + panel.sample(topX*42,topZ*42)
        return null
    }

    fun render(case: PictureCase, current: Boolean): ByteArray {
        val effect = case.change
        val pitch = Math.toRadians(if (current) case.pitch else 25.0)
        val ct = cos(pitch)
        val st = sin(pitch)
        val yaw = Math.toRadians(if (current) case.yaw else 0.0)
        val cy = cos(yaw)
        val sy = sin(yaw)
        val dx = if (current) case.x else 0.0
        val dz = if (current) case.z else 0.0
        val moved = if (current) when (effect) {
            "moved" -> .08
            "tiny" -> .002
            "out" -> 3.0
            else -> 0.0
        } else 0.0
        val face = if (current && effect == "replace") other else panel
        val printed = current && effect == "print"
        val absent = effect == "false" || current && effect == "removed" || printed
        val belt = if (current && effect == "belt") .10 else 0.0
        val rng = java.util.Random((seed + 31).toLong())
        val pixels = ByteArray(720 * 1280)
        for (v in 0 until 1280) {
            val ny = (v + .5 - 640) / 899.25
            val down = st + ny * ct
            val ahead = ct - ny * st
            val floorT = if (down > 0) 1.3 / down else Double.POSITIVE_INFINITY
            val topT = if (down > 0) .8 / down else Double.POSITIVE_INFINITY
            for (u in 0 until 720) {
                val nx = (u + .5 - 360) / 899.25
                val right = cy * nx + sy * ahead
                val forward = cy * ahead - sy * nx
                val frontT = (3 - dz) / forward
                val frontD = frontT * down
                val frontX = dx + right * frontT - moved
                val topZ = dz + topT * forward
                val topX = dx + right * topT - moved
                val onFace = !absent && frontD in .8..1.3 && abs(frontX) <= .4
                val onTop = !absent && topZ in 3.0..3.4 && abs(topX) <= .4
                var value = when {
                    current && effect == "occluded" && u in 235..440 && v in 450..630 -> 125.0
                    current && effect == "partial" && u in 266..320 && v in 461..630 -> 125.0
                    onFace && effect == "plain" -> 108.0
                    onFace && effect == "stripes" -> 121.0 + repeat[u % 48]
                    onFace -> 122.0 + face.sample(frontX * 42, frontD * 42)
                    onTop -> 135.0 + face.sample(topX * 42, topZ * 42)
                    floorT * forward + dz >= 8.0 -> {
                        val t = (8 - dz) / forward
                        118.0 + other.sample(22 * (dx + t * right), 22 * t * down)
                    }
                    effect == "blank" -> 126.0
                    effect == "tiles" -> 125.0 + repeat[u % 48] + repeat[v % 48] * .45
                    else -> {
                        val x = dx + floorT * right + belt
                        val z = dz + floorT * forward
                        val paint = if (printed) printAt(x,z) else null
                        paint ?: (118.0 + road.sample(x * 55, z * 35))
                    }
                }
                if (current) when (effect) {
                    "light" -> value = value * .80 + 40
                    "noise" -> value += rng.nextInt(25) - 12
                }
                pixels[v * 720 + u] = value.roundToInt().coerceIn(0, 255).toByte()
            }
        }
        if (!current || effect != "blur") return pixels
        val blurred = pixels.copyOf()
        for (row in 0 until 1280) {
            val base = row * 720
            var sum = (0..32).sumOf { pixels[base + it].toInt() and 255 }
            for (x in 16..703) {
                blurred[base + x] = (sum / 33).toByte()
                if (x < 703) sum += (pixels[base+x+17].toInt() and 255) - (pixels[base+x-16].toInt() and 255)
            }
        }
        return blurred
    }

    /** The simulated buffer is landscape, rotated clockwise by 90 degrees on delivery. */
    fun buffer(upright: ByteArray): ByteArray {
        val data = ByteArray(1280 * 720)
        for (v in 0 until 1280) for (u in 0 until 720) data[(719-u)*1280 + v] = upright[v*720 + u]
        return data
    }
}
