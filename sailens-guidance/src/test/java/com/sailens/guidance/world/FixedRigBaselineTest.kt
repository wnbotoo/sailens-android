package com.sailens.guidance.world

import com.sailens.guidance.model.common.ObstacleCategory
import com.sailens.guidance.safety.BaselineQualification
import com.sailens.vision.taxonomy.CocoTaxonomy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal val lead = Exposure(Batch.EMPTY, -1200 * MS)
internal val pulse = Exposure(Batch.BENCH, 0)
internal fun emptyAt(ms: Long) = Exposure(Batch.EMPTY, ms * MS)

// Independent pinhole reference in upright, normalized coordinates. No simulator or grid projections.
private object BenchReference {
    private val a = Math.toRadians(25.0)
    private fun project(x: Double, y: Double, z: Double): Pair<Double, Double> {
        val depth = z * cos(a) + (1.3 - y) * sin(a)
        return (0.5 + 899.25 * x / depth / 720) to
            (0.5 + 899.25 * ((1.3 - y) * cos(a) - z * sin(a)) / depth / 1280)
    }

    private val corners = listOf(-0.4, 0.4).flatMap { x ->
        listOf(0.0, 0.5).flatMap { y -> listOf(3.0, 3.4).map { z -> project(x, y, z) } }
    }
    val left = corners.minOf { it.first }
    val right = corners.maxOf { it.first }
    val top = corners.minOf { it.second }
    val bottom = corners.maxOf { it.second }

    fun intersects(i: Int): Boolean {
        val x = (i % 40 - 20) / 10.0
        val z = (i / 40) / 10.0
        val quad = listOf(x, x + 0.1).flatMap { u -> listOf(z, z + 0.1).map { project(u, 0.0, it) } }
        return quad.minOf { it.first } <= right && quad.maxOf { it.first } >= left &&
            quad.minOf { it.second } <= bottom && quad.maxOf { it.second } >= top
    }

    // The first contact with the front face precedes the nominal ground point.
    fun occluded(x: Double, z: Double): Boolean {
        val t = 3.0 / z
        return t in 0.0..1.0 && abs(t * x) <= 0.4 && 1.3 * (1 - t) in 0.0..0.5
    }

    fun verify() {
        check(occluded(0.05, 3.15) && !occluded(0.95, 3.15))
        check(intersects(TARGET) && intersects(EDGE) && !intersects(CONTROL))
        check(project(0.45, 0.0, 3.15).first > right)
    }
}

internal fun checkSeed(m: Made, s: Scan) {
    check(m.baseline == BaselineQualification.Qualified && m.ran && m.currentSem && m.proof)
    val raw = m.raw.single()
    check(raw.classId == CocoTaxonomy.BENCH && raw.category == ObstacleCategory.STATIC_OBSTACLE)
    check(raw.confidence == 0.85f && raw.confidence >= standard.minObstacleConfidence)
    val b = raw.boundingBox
    assertEquals(BenchReference.left, b.x.toDouble(), 1e-6)
    assertEquals(BenchReference.top, b.y.toDouble(), 1e-6)
    assertEquals(BenchReference.right, (b.x + b.width).toDouble(), 1e-6)
    assertEquals(BenchReference.bottom, (b.y + b.height).toDouble(), 1e-6)
    check(m.tracks == 0 && s.contacts.isEmpty())
    check(s.risks.single() == UnlocalizedRiskEvidence(WorldRiskId.RawDetection(0), b, 0.85f, UnlocalizedReason.IMAGE_ONLY))
    check(s.frame == m.publication.built!!.snapshot!!.frame && s.surface(CONTROL))
    check(s.image(TARGET) && s.image(EDGE) && !s.image(CONTROL))
    check(!s.surface(TARGET) && !s.surface(EDGE))
    check(s.images.values.all { it.single() == ImageDetectionEvidence(0, b, 0.85f) })
    assertEquals((0 until 2400).filter(BenchReference::intersects).toSet(), s.images.keys)
}

internal fun checkEmpty(m: Made, s: Scan) {
    check(m.baseline == BaselineQualification.Qualified && m.ran && m.raw.isEmpty() && m.currentSem && m.proof)
    check(m.tracks == 0 && s.contacts.isEmpty() && s.images.isEmpty() && s.risks.isEmpty())
    check(s.frame == m.publication.built!!.snapshot!!.frame && s.surface(CONTROL))
    check(s.surface(TARGET) && s.surface(EDGE))
}

internal suspend fun FixedRig.seed(): Scan {
    val initial = frame(0)
    check(initial.surface(TARGET) && initial.surface(CONTROL) && initial.images.isEmpty())
    val m = checkNotNull(build(1))
    return submit(m, exposures[1].at).also { checkSeed(m, it) }
}

internal suspend fun FixedRig.gap(): Scan {
    val m = checkNotNull(build(2))
    return submit(m, exposures[2].at).also { checkEmpty(m, it) }
}

class FixedRigBaselineTest {
    @Test
    fun pairedObservationsExposeAnActualSurfaceGap() = runBlocking {
        BenchReference.verify()
        for (dt in listOf(50L, 100L)) {
            // Only the last response differs. Neither scenario receives a presence label.
            val prefix = listOf(lead, pulse, emptyAt(dt))
            val streams = listOf(Batch.BENCH, Batch.EMPTY).map { last ->
                val script = prefix + Exposure(last, 2 * dt * MS)
                FixedRig("pair-$dt-$last", script).use { rig ->
                    val a = rig.seed()
                    val b = rig.gap()
                    check(rig.scan() == b)
                    val boundary = if (dt == 50L) 100L else 150L
                    for (ns in -1L..1L) {
                        rig.advance(ZERO + boundary * MS + ns)
                        check(rig.scan() == b)
                    }
                    val third = checkNotNull(rig.build(3))
                    val c = rig.submit(third, script.last().at)
                    if (last == Batch.BENCH) checkSeed(third, c) else checkEmpty(third, c)
                    if (dt == 50L) {
                        for (ns in -1L..1L) {
                            rig.advance(ZERO + 150 * MS + ns)
                            check(rig.scan() == c)
                        }
                    }
                    listOf(a, b).map { it.copy(frame = null) }
                }
            }
            assertEquals(streams.first(), streams.last())
        }
    }
}
