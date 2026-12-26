package com.sailens.guidance.world

import com.sailens.core.geometry.NormalizedRect
import com.sailens.guidance.depth.geometry.DepthReading
import com.sailens.guidance.geometry.GroundFitValidity
import com.sailens.guidance.world.LocalDepthCheck.Packet
import com.sailens.guidance.world.LocalDepthCheck.Vote
import com.sailens.vision.depth.MeasurementKey
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.MessageDigest
import kotlin.math.*

class DepthHistoryTest {
    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private data class Observation(
        val visual: VisualCorrespondence.Result,
        val local: Vote,
        val fixed: Vote,
    ) {
        val supported get() = visual.decision == "consistent" && local.reason == "raised"
    }

    // An optical-axis depth converted to affine disparity. The isolated patch is too
    // small to count as regional support. None of these maps is a model prediction.
    private fun analytical(shape: String): FloatArray {
        val angle = Math.toRadians(25.0)
        return FloatArray(288 * 512) { i ->
            val u = (i % 288 + .5) * 2.5
            val v = (i / 288 + .5) * 2.5
            val y = (v - 640) / 899.25
            val q = sin(angle) + y * cos(angle)
            val front = 3.0 / (cos(angle) - y * sin(angle))
            val onFace = abs(.10 + (u - 360) / 899.25 * front) <= .4 && q * front in .8..1.3
            val solid = when (shape) {
                "plane" -> false
                "spot" -> abs(u - 332) < 8 && abs(v - 532) < 8
                else -> onFace
            }
            (0.15 + if (solid) 1 / front else max(q / 1.3, .04)).toFloat()
        }
    }

    private fun fault(mode: String, p: Packet, a: WorldFrameReference): Packet? {
        val r = p.reading
        val t = checkNotNull(r.times)
        val fit = checkNotNull(r.observation)
        return when (mode) {
            "absent" -> null
            "late" -> p.copy(ready = p.ready + 1)
            "wrong-frame" -> p.copy(source = a)
            "future" -> p.copy(reading = r.copy(times = t.copy(measurementTimeNanos = p.ready + 1)))
            "old" -> p.copy(reading = r.copy(times = t.copy(measurementTimeNanos = a.captureNanos,
                ageNanos = p.source.captureNanos - a.captureNanos)))
            "reprojected" -> p.copy(reading = r.copy(times = t.copy(viewTimeNanos = a.captureNanos)))
            "replay" -> p.copy(reading = r.copy(times = t.copy(measurementKey = MeasurementKey(1, 0))))
            "session" -> p.copy(reading = r.copy(observationId = r.observationId!!.copy(generation = 2)))
            "view" -> p.copy(reading = r.copy(view = r.view!!.copy(gridWidth = 91)))
            "unavailable" -> p.copy(reading = r.copy(status = DepthReading.NOT_CONFIGURED.status))
            "failed" -> p.copy(reading = r.copy(observation = fit.copy(validity = GroundFitValidity.NO_SUPPORT)))
            "tilted" -> p.copy(reading = r.copy(observation = fit.copy(planeAgreesWithGravity = false)))
            "hole" -> {
                val cells = checkNotNull(r.cells)
                val coverage = cells.copyCoverage().also { it[66 * 90 + 41] = .88f }
                val partial = com.sailens.guidance.depth.geometry.DepthCells(cells.unit, cells.width, cells.height,
                    cells.copyOpticalDepth(), cells.copyHeightAboveGround(), coverage)
                p.copy(reading = r.copy(cells = partial))
            }
            else -> p
        }
    }

    private fun record(
        name: String, mode: String, case: PictureCase, seed: Int, first: Long, old: ByteArray, current: ByteArray,
        reading: DepthReading?, result: Observation?, calls: Int, active: Boolean, fitNs: Long, elapsed: Long,
    ) {
        val root = System.getenv("SAILENS_GAP_LEDGER") ?: return
        val fit = reading?.observation
        val v = result?.visual
        val patch = result?.local
        val fixed = result?.fixed
        Files.newBufferedWriter(File(root, "$name.joint").toPath(), CREATE_NEW).use {
            it.appendLine("case\tseed\tmode\tstep\tfirst\told\tcurrent\tsha\tfit\tgravity\ta\tt\tvisual\tdu\tdv" +
                "\tlocal\tabove\tground\tbelow\theight\tfixed\tfixedAbove\tfixedGround\tfixedHeight" +
                "\tsupport\tcalls\tactive\tfitNs\tcheckNs")
            it.appendLine(listOf(case.id, seed, mode, case.step, first - ZERO, old.contentHashCode(),
                current.contentHashCode(), sha(current), fit?.validity, fit?.planeAgreesWithGravity,
                fit?.disparityScale, fit?.disparityShift, v?.decision, v?.du, v?.dv, patch?.reason,
                patch?.above, patch?.ground, patch?.below, patch?.centreHeight, fixed?.reason, fixed?.above,
                fixed?.ground, fixed?.centreHeight, result?.supported, calls, active, fitNs, elapsed).joinToString("\t"))
        }
    }

    private suspend fun pair(
        case: PictureCase, seed: Int, mode: String, map: ((ByteArray) -> FloatArray)? = null,
    ): Observation? {
        val scene = TexturedScene(seed)
        val old = scene.buffer(scene.render(case, false))
        val current = scene.buffer(scene.render(case, true))
        val c = ZERO + case.step * MS
        val q = when (mode) {
            "last" -> ZERO + 150 * MS - 1
            "at" -> ZERO + 150 * MS
            "after" -> ZERO + 150 * MS + 1
            else -> c + 10 * MS
        }
        val tape = listOf(lead, pulse, emptyAt(case.step).copy(lag = q - c)) +
            if (mode == "next") listOf(emptyAt(2 * case.step)) else emptyList()
        val expected = mode in setOf("ready", "last", "next", "detach", "slow")
        val enabled = mode !in setOf("off", "reinstall", "at", "after")
        val values = if (!enabled) null else map?.invoke(current) ?: analytical(mode)
        val start = System.nanoTime()
        val depth = values?.let { LocalDepthCheck.fit(it, c) }
        val fitNs = System.nanoTime() - start
        var observed: Observation? = null
        var baseline: List<Scan>? = null
        var calls = 0
        var elapsed = 0L
        for (slot in listOf(false, true)) {
            val arm = if (slot) "slot" else "base"
            val name = "joint-$arm-$mode-$seed-" + case.id
            FixedRig(name, tape, ttlMs = if (slot) 150 else null, withHandheldSlot = slot,
                luma = { i -> when (i) { 1 -> old; 2 -> current; else -> null } },
            ).use { rig ->
                val hand = rig.handheld
                check(hand?.installed != true)
                lateinit var box: NormalizedRect
                if (mode != "off") hand?.install { a, b ->
                    calls++
                    val packet = fault(mode, Packet(b, q, checkNotNull(depth)), a)
                    if (mode == "throw") error("snapshot unavailable")
                    val before = System.nanoTime()
                    val visual = VisualCorrespondence().compare(old, current, box, case.floorCalibrated)
                    val local = if (visual.du == null || visual.dv == null) Vote("no-centre") else {
                        val x = ((box.x.toDouble() + box.width * .5) * 720).toInt() + visual.du
                        val y = ((box.y.toDouble() + box.height * .5) * 1280).toInt() + visual.dv
                        LocalDepthCheck.inspect(packet, b, q, x, y)
                    }
                    elapsed = System.nanoTime() - before
                    val result = Observation(visual, local, LocalDepthCheck.inspect(packet, b, q, 331, 534))
                    observed = result
                    if (mode == "unplug") hand.remove()
                    // Only the analytic controls supply an additional calibrated point correspondence.
                    if (map != null || mode == "no-prior" || !result.supported) null else HandheldTrial.Match(
                        a, b, q, ZERO + 150 * MS, .1, 3.0, 331.3411084, 534.0664101, true, true, .001,
                    )
                }
                val first = rig.seed()
                box = first.images.getValue(TARGET).single().box
                if (mode == "reinstall") {
                    hand?.remove()
                    hand?.install { _, _ -> calls++; null }
                }
                val second = rig.gap()
                val seen = listOf(first, second).map { it.copy(frame = null) }
                if (slot) check(seen == baseline) else baseline = seen
                val active = '1' in rig.audit.bits
                check(active == (slot && expected)) { "$name $active $observed " + rig.observer?.reason }
                if (active) check(rig.audit.bits.count { it == '1' } == 1 && rig.audit.bits[1578] == '1')
                if (slot) {
                    check((observed != null) == (enabled && mode != "throw")) { "$name callback failed" }
                    if (mode == "throw") check(hand?.installed == false)
                    record(name, mode, case, seed, q, old, current, depth, observed, calls, active, fitNs, elapsed)
                }
                if (mode == "detach") {
                    hand?.remove()
                    rig.scan()
                    check('1' !in rig.audit.bits)
                    hand?.install { _, _ -> calls++; null }
                }
                if (mode == "next") rig.frame(3)
                val persists = active && mode != "detach" && mode != "next"
                for (whenRead in listOf(q + 1, ZERO + 150 * MS - 1, ZERO + 150 * MS, ZERO + 150 * MS + 1)
                    .filter { it >= if (mode == "next") tape.last().at else q }.distinct().sorted()) {
                    rig.advance(whenRead)
                    rig.scan()
                    check(('1' in rig.audit.bits) == (persists && whenRead < ZERO + 150 * MS))
                }
                check(hand == null || hand.empty)
                check(calls == if (slot && enabled) 1 else 0)
            }
        }
        return observed
    }

    @Test
    fun independentPointAndAnalyticDepth() = runBlocking {
        for (mode in listOf("ready", "next", "last", "at", "after", "detach", "unplug", "off", "reinstall",
            "throw", "no-prior", "late", "wrong-frame", "absent", "future", "old", "reprojected",
            "replay", "session", "view", "unavailable", "failed", "tilted", "hole", "plane", "spot")) {
            val r = pair(PictureCase("x10"), 13, mode)
            when (mode) {
                "plane" -> check(r?.local?.reason == "plane")
                "spot" -> check(r?.local?.reason == "ambiguous")
                "hole" -> check(r?.local?.reason == "coverage")
                "no-prior", "unplug" -> check(r?.supported == true)
            }
        }
        pair(PictureCase("slow", step = 100), 13, "slow")
        for (id in listOf("removed", "occluded", "replace", "moved", "plain", "false")) {
            val r = checkNotNull(pair(PictureCase(id, change = id), 13, "conflict"))
            check(r.fixed.reason == "raised" && !r.supported)
        }
    }

    @Test
    fun prerecordedDisparities() = runBlocking {
        val path = System.getenv("SAILENS_DISPARITY_DIR")
        assumeTrue("Optional synthetic-frame host inference", path != null)
        val root = File(checkNotNull(path))
        val index = File(root, "index.tsv").readLines().drop(1).map { it.split('\t') }.associateBy { it.first() }
        check(index.size == 152)
        for (seed in listOf(13, 71, 137, 223)) {
            val results = mutableMapOf<String, Observation>()
            for (case in VisualHistoryTest().cases) {
                val key = "$seed-" + case.id
                val row = index.getValue(key)
                val result = pair(case, seed, "model") { current ->
                    check(sha(current) == row[1])
                    val bytes = File(root, "$key.f32").readBytes()
                    check(bytes.size == 288 * 512 * 4 && sha(bytes) == row[3])
                    val values = FloatArray(288 * 512)
                    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(values)
                    values
                }
                results[case.id] = checkNotNull(result)
            }
            check(index.getValue("$seed-x10").slice(1..3) == index.getValue("$seed-print").slice(1..3))
            check(results.getValue("x10") == results.getValue("print"))
        }
    }
}
