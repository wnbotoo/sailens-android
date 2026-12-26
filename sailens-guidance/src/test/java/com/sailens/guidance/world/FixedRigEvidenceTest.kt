package com.sailens.guidance.world

import com.sailens.core.mask.BinaryMask
import com.sailens.guidance.depth.geometry.*
import com.sailens.guidance.geometry.*
import com.sailens.guidance.safety.CapabilityStatus
import com.sailens.vision.depth.DepthKind
import com.sailens.vision.depth.MeasurementKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FixedRigEvidenceTest {
    private val key = MeasurementKey(2, 4)

    // Stress a valid fit with incompatible cell values. The key never advances with the main frames.
    private fun reading(kind: String, at: Long): DepthReading {
        if (kind == "off") return DepthReading.NOT_CONFIGURED
        val measured = ZERO - 8 * MS
        val intrinsics = CameraIntrinsics(899.25f, 899.25f, 360f, 640f, 720, 1280, IntrinsicsSource.CALIBRATION)
        val phone = PhoneGeometrySettings(1.3f, HeightSource.PRESET)
        val view = DepthViewGeometry(intrinsics, Vec3(0f, 1f, 0f), 1, 1, phone, TimeBasis.CAMERA_REALTIME, GeometryQuality.Ok)
        val observation = GroundObservation(measured, GroundFitValidity.VALID,
            BinaryMask(1, 1).apply { set(0, 0, true) }, BinaryMask(1, 1), BinaryMask(1, 1), 1f, 0f, 1f, true, 1f)
        val status = when (kind) {
            "stale" -> CapabilityStatus.Unavailable(setOf("stale"))
            "degraded" -> CapabilityStatus.Degraded(setOf("motion"))
            else -> CapabilityStatus.Available
        }
        val depth = DepthKind.METRIC_DEPTH
        val readAt = if (kind == "offset") at - 1 else at
        val distance = if (kind == "near") .12f else 8f
        return DepthReading(status, depth, scaleBasisOf(depth), ObservationId(1, 4),
            DepthReadingTimes(measured, measured, key, readAt, readAt - measured, 200 * MS),
            view, observation, DepthCells(DepthUnit.METERS, 1, 1, floatArrayOf(distance), floatArrayOf(0f), floatArrayOf(1f)))
    }

    @Test
    fun depthDoesNotGrantOrCancelAHistoryBit() = runBlocking<Unit> {
        for (moving in listOf(false, true)) {
            val input = listOf(lead, pulse, emptyAt(50).copy(forward = if (moving) .03f else 0f), emptyAt(100))
            val variants = listOf("off", "stale", "degraded", "near", "far", "offset").map { kind ->
                FixedRig("depth-$moving-$kind", input, depth = { seq ->
                    if (seq == 1L) DepthReading.NOT_CONFIGURED else reading(kind, input[seq.toInt() - 1].c)
                }).use { rig ->
                    rig.frame(0)
                    (1..3).map { i ->
                        if (moving && i == 2) rig.invalidate(ZERO + 30 * MS, "translation")
                        val m = rig.build(i)!!
                        val rejection = m.publication.built!!.depth
                        when (kind) {
                            "stale" -> check(DepthRejection.UNAVAILABLE in rejection.reasons)
                            "degraded" -> check(DepthRejection.DEGRADED in rejection.reasons)
                            "off" -> check(DepthRejection.NOT_CONFIGURED in rejection.reasons)
                            else -> {
                                check(rejection.key == key && rejection.fit == GroundFitValidity.VALID)
                                check(DepthRejection.SUPPORT_UNPROVEN in rejection.reasons)
                                check(DepthRejection.TRANSLATION_UNKNOWN in rejection.reasons)
                                check((DepthRejection.TIME_UNPROVEN in rejection.reasons) == (kind == "offset"))
                            }
                        }
                        val raw = rig.submit(m, input[i].at)
                        check(('1' in rig.audit.bits) == (i == 2 && !moving))
                        Triple(raw.copy(frame = null), rig.audit.bits, rig.audit.surfaces)
                    }
                }
            }
            variants.forEach { assertEquals(variants.first(), it) }
        }
    }

    @Test
    fun anIncorrectReceiptOrClockCannotResurrectAnOldSeed() = runBlocking<Unit> {
        for (fault in listOf("zero", "future", "basis", "sample", "gap", "same-sample", "hold")) {
            val input = listOf(lead, pulse, emptyAt(50), emptyAt(80))
            FixedRig("invalid-$fault", input).use { rig ->
                rig.seed()
                val m = rig.build(2)!!
                val p = m.publication
                val receipt = when (fault) {
                    "zero" -> 0L
                    "future" -> input[2].at + 1
                    else -> p.receipt
                }
                val basis = if (fault == "basis") TimeBasis.SOURCE_RECEIPT else p.timeBasis
                val invalid = WorldPublication(p.run, p.sequence, p.capture, receipt, basis, p.grant, p.built)
                val number = when (fault) {
                    "sample" -> null
                    "same-sample" -> 102L
                    "gap" -> 104L
                    else -> m.source.sample
                }
                if (fault == "hold") rig.safety(true)
                val v = rig.submit(m.copy(publication = invalid, source = m.source.copy(sample = number)), input[2].at)
                if (fault in setOf("zero", "future", "basis")) check(v.unavailable == UnavailableReason.NO_FRAME)
                check('1' !in rig.audit.bits && !rig.observer!!.pending)
                rig.safety(false)
                rig.frame(3)
                check('1' !in rig.audit.bits)
            }
        }
    }

    @Test
    fun exactStorageAndStaleCallsStayBounded() {
        val run = java.util.UUID.randomUUID()
        val o = SingleGapObserver(run, 150 * MS)
        val arrays = o.javaClass.declaredFields.filter { it.type == LongArray::class.java }
        val buffers = arrays.map { it.isAccessible = true; it.get(o) as LongArray }
        check(buffers.map { it.size } == listOf(38, 38))
        repeat(10000) { i ->
            val ticket = o.begin(run, i + 1L, ZERO + i)!!
            o.cancel(ticket, ZERO + i, "loss")
        }
        check(arrays.indices.all { arrays[it].get(o) === buffers[it] })
        check(o.begin(java.util.UUID.randomUUID(), 10001, ZERO + 10000) == null)
        check(o.begin(run, 10000, ZERO + 10000) == null)
        o.close()
        check(o.begin(run, 10001, ZERO + 10000) == null)
    }
}
