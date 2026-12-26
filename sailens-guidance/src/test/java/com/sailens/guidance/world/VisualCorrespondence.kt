package com.sailens.guidance.world

import com.sailens.core.geometry.NormalizedRect
import kotlin.math.*

/** Only pixels, original detector rectangle and the calibrated, level laboratory floor enter here. */
internal class VisualCorrespondence {
    data class Motion(val right: Double, val forward: Double, val turn: Double, val count: Int)
    data class Result(
        val found: Int,
        val motion: Motion?,
        val tracked: Int,
        val consistent: Int,
        val du: Int?,
        val dv: Int?,
        val residual: Double?,
        val parallax: Double?,
        val decision: String,
    )

    private val cx = 360.0
    private val cy = 640.0
    private val f = 899.25
    private val c = cos(Math.toRadians(25.0))
    private val s = sin(Math.toRadians(25.0))
    private val patch = IntArray(49)
    private val scores = IntArray(81 * 41)
    private data class Track(val u: Int, val v: Int, val du: Int, val dv: Int)
    private data class Point(val x: Double, val z: Double)
    private data class Pairing(val a: Point, val b: Point)

    // Signed displacement of a unique, textured 7 by 7 sample patch. Work directly
    // in the rotated Y buffer. Remove the mean so a brightness change is not motion.
    private fun locate(a: ByteArray, b: ByteArray, u: Int, v: Int): Track? {
        if (u !in 9..710 || v !in 9..1270) return null
        var sum = 0
        var squares = 0
        var k = 0
        for (x in -9..9 step 3) {
            val base = (719-u-x) * 1280 + v
            for (y in -9..9 step 3) {
                val z = a[base+y].toInt() and 255
                patch[k++] = z
                sum += z
                squares += z*z
            }
        }
        val variance = squares - sum*sum/49
        if (variance < 49 * 18 * 18) return null
        fun cost(dx: Int, dy: Int): Int {
            if (u+dx !in 9..710 || v+dy !in 9..1270) return Int.MAX_VALUE
            var total = 0
            var squared = 0
            var j = 0
            for (x in -9..9 step 3) {
                val base = (719-u-dx-x)*1280 + v + dy
                for (y in -9..9 step 3) {
                    val d = (b[base+y].toInt() and 255) - patch[j++]
                    total += d
                    squared += d*d
                }
            }
            return squared - total*total/49
        }
        var best = Int.MAX_VALUE
        var xx = 0
        var yy = 0
        var index = 0
        for (dy in -60..60 step 3) for (dx in -120..120 step 3) {
            val score = cost(dx,dy)
            scores[index++] = score
            if (score < best) {
                best = score
                xx = dx
                yy = dy
            }
        }
        val x0 = xx
        val y0 = yy
        for (dx in x0-2..x0+2) for (dy in y0-2..y0+2) {
            val score = cost(dx,dy)
            if (score < best) {
                best = score
                xx = dx
                yy = dy
            }
        }
        if (best > .35 * variance || abs(xx) >= 120 || abs(yy) >= 60) return null
        index = 0
        for (dy in -60..60 step 3) for (dx in -120..120 step 3) {
            val score = scores[index++]
            if ((abs(dx-xx) > 8 || abs(dy-yy) > 8) && score <= 1.65 * best + 49) return null
        }
        return Track(u,v,xx,yy)
    }

    private fun match(a: ByteArray, b: ByteArray, u: Int, v: Int): Track? {
        val d = locate(a,b,u,v) ?: return null
        val back = locate(b,a,u+d.du,v+d.dv) ?: return null
        if (abs(d.du+back.du)>1 || abs(d.dv+back.dv)>1) return null
        return d
    }

    private fun ground(u: Double, v: Double): Point {
        val y = (v-cy)/f
        val scale = 1.3 / (s + c*y)
        return Point((u-cx)*scale/f, (c-s*y)*scale)
    }

    // Fit old = R * current + translation in horizontal metres.
    private fun fit(pairs: List<Pairing>): Motion {
        val n = pairs.size
        val ax = pairs.sumOf { it.a.x } / n
        val az = pairs.sumOf { it.a.z } / n
        val bx = pairs.sumOf { it.b.x } / n
        val bz = pairs.sumOf { it.b.z } / n
        var dot = 0.0
        var cross = 0.0
        for ((a,b) in pairs) {
            dot += (a.x-ax)*(b.x-bx) + (a.z-az)*(b.z-bz)
            cross += (a.x-ax)*(b.z-bz) - (a.z-az)*(b.x-bx)
        }
        val t = atan2(cross,dot)
        return Motion(ax - cos(t)*bx - sin(t)*bz, az + sin(t)*bx - cos(t)*bz, t, n)
    }

    private fun consensus(pairs: List<Pairing>): Motion? {
        if (pairs.size < 12) return null
        fun supported(m: Motion): List<Pairing> {
            val ct = cos(m.turn)
            val st = sin(m.turn)
            return pairs.filter { (a,b) ->
                val dx = a.x - (ct*b.x + st*b.z + m.right)
                val dz = a.z - (ct*b.z - st*b.x + m.forward)
                dx*dx + dz*dz <= .012*.012
            }
        }
        var best = emptyList<Pairing>()
        for (i in pairs.indices) for (j in 0 until i) {
            val a = pairs[i].a
            val b = pairs[j].a
            if (hypot(a.x-b.x, a.z-b.z) < .4) continue
            val votes = supported(fit(listOf(pairs[i],pairs[j])))
            if (votes.size > best.size) best = votes
        }
        if (best.size < 12) return null
        best = supported(fit(best))
        if (best.size < 12 || best.size * 4 < pairs.size * 3 ||
            best.minOf { it.a.x } > -.2 || best.maxOf { it.a.x } < .2 ||
            best.maxOf { it.a.z } - best.minOf { it.a.z } < .6
        ) return null
        return fit(best)
    }

    // Compare two hypotheses for the point: the front face standing on the lower
    // edge of the detection, and a texture lying on the floor along the same ray.
    private fun predict(d: Track, z: Double, motion: Motion): Point? {
        val ny = (d.v + .5 - cy) / f
        val scale = z / (c - s*ny)
        val x = (d.u + .5 - cx) * scale / f
        val down = (s + c*ny) * scale
        val ct = cos(motion.turn)
        val st = sin(motion.turn)
        val r = ct * (x-motion.right) - st * (z-motion.forward)
        val ahead = st * (x-motion.right) + ct * (z-motion.forward)
        val depth = c * ahead + s * down
        if (depth <= 0.0) return null
        return Point(cx + f*r/depth - d.u - .5, cy + f*(c*down - s*ahead)/depth - d.v - .5)
    }

    fun compare(old: ByteArray, current: ByteArray, box: NormalizedRect, floorKnown: Boolean): Result {
        require(old.size == 1280*720 && current.size == old.size)
        val background = mutableListOf<Pairing>()
        for (u in listOf(146,253,360,467,574)) for (v in listOf(738,835,951,1084)) {
            if (v - 70 <= (box.y + box.height) * 1280) continue
            val d = match(old,current,u,v) ?: continue
            background += Pairing(ground(u+.5,v+.5), ground(u+.5+d.du,v+.5+d.dv))
        }
        val motion = if (floorKnown) consensus(background) else null
        val front = ground(cx,(box.y.toDouble()+box.height)*1280).z
        var tracked = 0
        var votes = 0
        var centre: Track? = null
        var residual: Double? = null
        var parallax: Double? = null
        for (i in -1..1) for (j in -1..1) {
            val u = ((box.x.toDouble()+box.width*(.5+i*.23))*720).toInt()
            val v = ((box.y.toDouble()+box.height*(.5+j*.19))*1280).toInt()
            val d = match(old,current,u,v) ?: continue
            tracked++
            if (i == 0 && j == 0) centre = d
            if (motion == null) continue
            val a = predict(d,front,motion) ?: continue
            val b = predict(d,ground(u+.5,v+.5).z,motion) ?: continue
            val error = hypot(d.du-a.x,d.dv-a.z)
            if (error < 2.0) votes++
            if (i == 0 && j == 0) {
                residual = error
                parallax = hypot(a.x-b.x,a.z-b.z)
            }
        }
        val decision = when {
            !floorKnown -> "no-scale"
            motion == null -> "background"
            tracked < 8 || centre == null -> "appearance"
            votes < 8 || residual == null || residual >= 2.0 -> "inconsistent"
            parallax == null || parallax < 2.0 -> "weak-parallax"
            else -> "consistent"
        }
        return Result(background.size,motion,tracked,votes,centre?.du,centre?.dv,residual,parallax,decision)
    }
}
