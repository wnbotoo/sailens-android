package com.sailens.guidance.world

import com.sailens.core.geometry.NormalizedRect
import com.sailens.guidance.geometry.CameraGeometry
import com.sailens.guidance.geometry.CameraIntrinsics
import com.sailens.guidance.geometry.GeometryQuality
import com.sailens.guidance.geometry.HeightSource
import com.sailens.guidance.geometry.IntrinsicsSource
import com.sailens.guidance.geometry.PhoneGeometrySettings
import com.sailens.guidance.geometry.TimeBasis
import com.sailens.guidance.geometry.Vec3
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.util.BitSet
import kotlin.math.*

/** Portrait camera, right-positive heading and down-positive pitch. No target truth goes into the sensor tape. */
class RotationCompensationTest {
    private fun quaternion(deg: Double, pitch: Double): FloatArray {
        val heading = Math.toRadians(deg) / 2
        val tilt = Math.toRadians(90.0 - pitch) / 2
        return floatArrayOf((cos(heading) * sin(tilt)).toFloat(), (-sin(heading) * sin(tilt)).toFloat(),
            (-sin(heading) * cos(tilt)).toFloat(), (cos(heading) * cos(tilt)).toFloat())
    }

    private fun sample(e: Exposure, sweep: OpticalSweep?, heading: Double, pitch: Double = 25.0,
        error: Double? = 0.0, shift: Long = 0L, arrival: Long = MS, gravity: Long = 0L,
        vector: FloatArray = quaternion(heading, pitch)) = e.copy(
            pitchDown = pitch.toFloat(),
            attitude = TurnSample(e.c + shift, e.c + arrival, e.c + gravity, vector, sweep, error),
        )

    private fun start(sweep: OpticalSweep, heading: Double = 0.0) =
        listOf(sample(lead, sweep, heading), sample(pulse, sweep, heading))

    private fun FixedRig.none() = check('1' !in audit.bits)

    private data class Sweep(
        val id: String,
        val end: Double,
        val pitch: Double = 25.0,
        val start: Double = 0.0,
        val error: Double = 0.0,
        val spacing: Long = 50,
    )

    private fun write(test: Sweep, result: RotatedRays.Result, raw: NormalizedRect) {
        val dir = System.getenv("SAILENS_GAP_LEDGER") ?: return
        Files.newBufferedWriter(File(dir, "turn-" + test.id + ".pose").toPath(), CREATE_NEW).use {
            it.appendLine("start\tend\tpitch\terror\tstep\tmeasured\tu\tv\tcount\tleft\ttop\twidth\theight")
            it.appendLine(listOf(test.start, test.end, test.pitch, test.error, test.spacing,
                Math.toDegrees(result.delta), result.centre?.first, result.centre?.second,
                result.mask.cardinality(), raw.x.toDouble(), raw.y.toDouble(), raw.width.toDouble(),
                raw.height.toDouble()).joinToString("\t"))
        }
    }

    private suspend fun compare(test: Sweep): BitSet {
        val sweep = OpticalSweep()
        val input = start(sweep, test.start) + listOf(
            sample(emptyAt(test.spacing), sweep, test.end, test.pitch, test.error),
            sample(emptyAt(2 * test.spacing), sweep, test.end, test.pitch, test.error),
        )
        val trial = RotationTrial()
        val name = "turn-" + test.id
        val expected = BitSet(2400)
        suspend fun next(rig: FixedRig, b: Scan, verify: (Boolean) -> Unit): Scan {
            val at = input[3].at
            val cutoff = ZERO + 150 * MS
            val queries = listOf(minOf(at, cutoff) - 1, cutoff, cutoff + 1).filter { it < at }
            fun query(moment: Long) {
                rig.advance(moment)
                check(b == rig.scan())
                verify(moment < cutoff)
            }
            queries.filter { it < input[3].r }.forEach(::query)
            val pending = checkNotNull(rig.build(3))
            queries.filter { it >= input[3].r }.forEach(::query)
            val after = rig.submit(pending, at)
            rig.none()
            check(after.surface(TARGET))
            rig.advance(maxOf(at, cutoff) + 1)
            check(after == rig.scan())
            rig.none()
            return after
        }
        val experiment = FixedRig(name, input, rotation = trial).use { rig ->
            val a = rig.seed()
            val raw = a.images.getValue(TARGET).single().box
            check(rig.observer!!.pending)
            val b = rig.gap()
            val result = checkNotNull(trial.projection) { "$name failed: " + rig.observer.reason }
            val heading = Math.toRadians(test.end - test.start)
            check(abs(result.delta - atan2(sin(heading), cos(heading))) < 1e-6)
            expected.or(result.mask)
            write(test, result, raw)
            check(rig.observer.origin == ZERO)
            check(b.surface(TARGET) && b.images.isEmpty() && b.risks.isEmpty())
            fun verify(on: Boolean) {
                for (i in 0 until 2400) {
                    val bit = on && expected[i]
                    check((rig.audit.bits[i] == '1') == bit)
                    check(rig.audit.surfaces[i] == if (bit) 'U' else b.cells[i])
                }
            }
            verify(true)
            if (abs(test.end) in 45.0..90.0 && test.start == 0.0) check(expected.isEmpty)
            if (abs(test.end) <= 15.0) {
                val x = .05 * cos(heading) - 3.15 * sin(heading)
                val z = 3.15 * cos(heading) + .05 * sin(heading)
                check(expected[checkNotNull(LocalGroundGrid.indexOf(z, x))])
                val centre = checkNotNull(result.centre)
                if (abs(test.end) == 15.0) {
                    check((centre.first - 360.0) * test.end < 0 && !expected[TARGET])
                }
                if (test.end == 0.0 && test.pitch != 25.0) {
                    check((centre.second - 1280 * raw.centerY) * (test.pitch - 25.0) < 0)
                }
            }
            val after = next(rig, b, ::verify)
            listOf(a, b, after).map { it.copy(frame = null) }
        }
        // Re-run the identical camera and model tape with no temporal observer installed.
        FixedRig("off-" + test.id, input, ttlMs = null, rotation = RotationTrial()).use { rig ->
            val a = rig.seed()
            val b = rig.gap()
            val raw = listOf(a, b, next(rig, b) { rig.none() })
            check(raw.map { it.copy(frame = null) } == experiment)
            rig.none()
        }
        return expected
    }

    @Test
    fun fullCellComparisonUnderKnownTurns() = runBlocking<Unit> {
        val level = compare(Sweep("zero", 0.0))
        for (angle in listOf(-90, -45, -25, -15, -5, 5, 15, 25, 45, 90)) {
            val mask = compare(Sweep("yaw$angle", angle.toDouble()))
            if (abs(angle) == 25) check(mask.cardinality() in 1 until level.cardinality())
        }
        for (pitch in listOf(15, 35)) {
            check(compare(Sweep("pitch$pitch", 0.0, pitch.toDouble())) == level)
            compare(Sweep("combined$pitch", if (pitch == 15) 15.0 else -15.0, pitch.toDouble()))
        }
        for (sign in listOf(-1, 1)) {
            val wrapped = compare(Sweep("wrap$sign", -179.0 * sign, start = 179.0 * sign))
            check(wrapped == compare(Sweep("short$sign", 2.0 * sign)))
        }
        compare(Sweep("slow", 15.0, spacing = 100))
        for (angle in listOf(5, 15, 25)) {
            val nominal = compare(Sweep("nominal$angle", angle.toDouble()))
            val narrow = compare(Sweep("small$angle", angle.toDouble(), error = .25))
            val wide = compare(Sweep("wide$angle", angle.toDouble(), error = 1.0))
            check((0 until 2400).all { (!nominal[it] || narrow[it]) && (!narrow[it] || wide[it]) })
            check(wide.cardinality() > nominal.cardinality())
        }
    }

    @Test
    fun noRefreshAtExpiryAndNoSecondEmpty() = runBlocking<Unit> {
        for (delta in listOf(-1L, 0L, 1L, -90 * MS)) {
            val sweep = OpticalSweep()
            val empty = emptyAt(50).copy(lag = 100 * MS + delta)
            val input = start(sweep) + sample(empty, sweep, 15.0)
            FixedRig("deadline-turn-$delta", input, rotation = RotationTrial()).use { rig ->
                rig.seed()
                rig.gap()
                check(('1' in rig.audit.bits) == (delta < 0))
                for (n in -1L..1L) {
                    if (n < delta) continue
                    rig.advance(ZERO + 150 * MS + n)
                    repeat(2) {
                        check(rig.scan().surface(TARGET))
                        check(('1' in rig.audit.bits) == (n < 0))
                    }
                }
            }
        }
        for (batch in listOf(Batch.PERSON, Batch.CAR, Batch.EMPTY, Batch.FAIL, Batch.LOST, Batch.BENCH)) {
            val sweep = OpticalSweep()
            val input = start(sweep) + sample(emptyAt(50), sweep, 15.0) +
                sample(Exposure(batch, 70 * MS), sweep, 15.0)
            FixedRig("successor-turn-$batch", input, rotation = RotationTrial()).use { rig ->
                rig.seed()
                rig.gap()
                check('1' in rig.audit.bits)
                val m = rig.build(3)
                val v = if (m == null) rig.scan() else rig.submit(m, input[3].at)
                rig.none()
                if (batch in listOf(Batch.PERSON, Batch.CAR, Batch.BENCH)) check(v.image(TARGET))
            }
        }
    }

    @Test
    fun unverifiedPoseOrPathNeverFallsBackToTheOldBitmap() = runBlocking<Unit> {
        for (bad in listOf("missing", "nan", "gravity", "vertical", "mismatch", "reference", "translated",
            "ambiguous", "expired-pose", "future", "not-arrived", "bad-bound", "unbounded", "gap",
            "frozen", "missing-proof", "leave-return", "revoke", "hold", "post-motion", "post-hide", "over-limit", "invalid-norm", "out-of-order")) {
            val sweep = OpticalSweep()
            val e = emptyAt(50)
            val b = when (bad) {
                "missing" -> sample(e, null, 15.0)
                "nan" -> sample(e, sweep, Double.NaN)
                "gravity" -> sample(e, sweep, 15.0, gravity = -MS)
                "vertical" -> sample(e, sweep, 15.0, pitch = 89.0)
                "mismatch" -> sample(e, sweep, 15.0, vector = quaternion(15.0, 10.0))
                "reference" -> sample(e, OpticalSweep(), 15.0)
                "translated" -> sample(e.copy(forward = .03f), sweep, 15.0)
                "ambiguous" -> sample(e, sweep, 180.0)
                "expired-pose" -> sample(e, sweep, 15.0, shift = -60 * MS)
                "future" -> sample(e, sweep, 15.0, shift = MS)
                "not-arrived" -> sample(e, sweep, 15.0, arrival = 12 * MS)
                "over-limit" -> sample(e, sweep, 15.0, error = 1.01)
                "invalid-norm" -> sample(e, sweep, 15.0, vector = FloatArray(4))
                "out-of-order" -> sample(e, sweep, 15.0, shift = -51 * MS)
                "bad-bound" -> sample(e, sweep, 15.0, error = Double.POSITIVE_INFINITY)
                "unbounded" -> sample(e, sweep, 15.0, error = null)
                "gap" -> sample(e.copy(sourceGap = 1), sweep, 15.0)
                "frozen" -> sample(e.copy(batch = Batch.FROZEN), sweep, 15.0)
                "missing-proof" -> sample(e.copy(wrongProof = true), sweep, 15.0)
                else -> sample(e, sweep, 15.0)
            }
            val input = start(sweep) + b
            FixedRig("invalid-turn-$bad", input, rotation = RotationTrial()).use { rig ->
                rig.seed()
                check(rig.observer!!.pending)
                if (bad == "leave-return") {
                    rig.mountSample(ZERO + 20 * MS, x = .01)
                    sweep.terminate()
                    rig.mountSample(ZERO + 35 * MS)
                }
                val m = rig.build(2)!!
                if (bad == "revoke") rig.revoke(ZERO + 55 * MS)
                if (bad == "hold") rig.safety(true, true)
                rig.submit(m, b.at)
                if (bad.startsWith("post-")) {
                    check('1' in rig.audit.bits)
                    rig.advance(ZERO + 65 * MS)
                    if (bad == "post-motion") sweep.terminate() else rig.hideAndReturn()
                    rig.scan()
                }
                rig.none()
                check(!rig.observer.pending)
                rig.advance(ZERO + 70 * MS)
                rig.scan()
                rig.none()
            }
        }
    }

    @Test
    fun closedEdgesAndPointsAreNotRoundedToTheNearestCell() {
        val shared = RotatedRays.rasterize(listOf(RotatedRays.Point(0.0, 3.0)))
        check((0 until 2400).filter { shared[it] } == listOf(1179, 1180, 1219, 1220))
        for (f in listOf(0.0, 6.0)) {
            check(RotatedRays.rasterize(listOf(RotatedRays.Point(2.0, f))).cardinality() == 1)
        }
        check(RotatedRays.rasterize(listOf(RotatedRays.Point(2.001, 3.0))).isEmpty)
        check(RotatedRays.rasterize(listOf(RotatedRays.Point(0.0, -0.1))).isEmpty)
    }

    @Test
    fun twistAboutOpticalAxisMovesTheImageButKeepsGroundRays() {
        // The scene renderer does not support roll. Exercise that axis at the geometric boundary only.
        fun frame(roll: Double): LocalGroundFrame {
            val p = Math.toRadians(25.0)
            val gravity = Vec3((sin(roll)*cos(p)).toFloat(), (cos(roll)*cos(p)).toFloat(), sin(p).toFloat())
            val k = CameraIntrinsics(899.25f, 899.25f, 360f, 640f, 720, 1280, IntrinsicsSource.CALIBRATION)
            val g = CameraGeometry(ZERO, TimeBasis.CAMERA_REALTIME, k, gravity, 0L,
                PhoneGeometrySettings(1.3f, HeightSource.PRESET), GeometryQuality.Ok)
            return (LocalGroundFrame.resolve(g) as LocalGroundFrame.Result.Resolved).frame
        }
        val raw = NormalizedRect(.35f, .36f, .30f, .12f)
        val original = frame(0.0)
        val unturned = RotatedRays.project(raw, original, original, 0.0, 0.0)
        for (angle in listOf(-30.0, 30.0, 90.0)) {
            val roll = Math.toRadians(angle)
            val turned = RotatedRays.project(raw, original, frame(roll), 0.0, 0.0)
            check(turned.mask == unturned.mask && !turned.mask.isEmpty)
            val p = checkNotNull(turned.centre)
            check(abs(p.first - (360.0 + (raw.centerY - .5) * 1280 * sin(roll))) < .001)
            check(abs(p.second - (640.0 + (raw.centerY - .5) * 1280 * cos(roll))) < .001)
        }
    }
}
