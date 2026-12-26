package com.sailens.guidance.world

import com.sailens.core.geometry.NormalizedRect
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import kotlin.math.*

/** The source frame and one subsequent empty batch. Truth is logged only for offline scoring. */
class VisualHistoryTest {
    internal val cases = buildList {
        for (cm in listOf(-15,-10,-5,-3,-1,0,1,3,5,10,15)) add(PictureCase("x$cm",cm/100.0))
        add(PictureCase("slow",step=100))
        add(PictureCase("forward",0.0,z=.08))
        add(PictureCase("back",0.0,z=-.05))
        add(PictureCase("turn",0.0,yaw=3.0))
        add(PictureCase("mix",.05,z=.03,yaw=2.0))
        add(PictureCase("mix-left",-.05,z=.02,yaw=-2.0))
        val t = Math.toRadians(5.0)
        add(PictureCase("pivot",.3*sin(t),.3*(cos(t)-1),5.0))
        add(PictureCase("tilt",.05,pitch=29.0))
        add(PictureCase("wide",0.0,yaw=30.0))
        for (change in listOf("light","noise","blur","blank","tiles","plain","stripes",
            "removed","moved","tiny","out","false","occluded","partial","replace")) {
            add(PictureCase(change,change=change))
        }
        add(PictureCase("belt",0.0,change="belt"))
        add(PictureCase("no-scale",floorCalibrated=false))
        add(PictureCase("print",change="print"))
    }

    private data class Reading(val value: VisualCorrespondence.Result, val nanos: Long)

    // Use the same independent lateral jig for every instrumented control, including conflicts.
    // A visual mismatch can veto a measurement. A match cannot certify identity or scale on its own.
    private fun corroborate(
        from: WorldFrameReference,
        to: WorldFrameReference,
        box: NormalizedRect,
        r: VisualCorrespondence.Result,
        arrival: Long,
    ): HandheldTrial.Match? {
        val m = r.motion ?: return null
        if (r.decision != "consistent" || r.du == null || r.dv != 0 ||
            abs(m.right - .10) > .006 || abs(m.forward) > .006 || abs(m.turn) > .004
        ) return null
        return HandheldTrial.Match(
            from, to, arrival, to.captureNanos + 150 * MS,
            m.right, 3.0, (box.x.toDouble() + box.width/2.0)*720 + r.du,
            (box.y.toDouble() + box.height/2.0)*1280 + r.dv, true, true, .002 + abs(m.right-.10),
        )
    }

    private fun log(
        id: String, case: PictureCase, seed: Int, old: ByteArray, current: ByteArray,
        box: NormalizedRect, reading: Reading?, active: Boolean, first: Long, mode: String,
    ) {
        val root = System.getenv("SAILENS_GAP_LEDGER") ?: return
        val r = reading?.value
        val m = r?.motion
        Files.newBufferedWriter(File(root, "$id.vision").toPath(), CREATE_NEW).use {
            it.appendLine("case\tseed\tmode\tx\tz\tyaw\tpitch\tstep\tfirst\told\tcurrent\tleft\ttop\twidth\theight\tbg\tinliers\tdx\tdz\tangle\ttracked\tvotes\tdu\tdv\tresidual\tparallax\tdecision\twallNs\tactive")
            it.appendLine(listOf(case.id,seed,mode,case.x,case.z,case.yaw,case.pitch,case.step,first-ZERO,
                old.contentHashCode(),current.contentHashCode(),box.x.toDouble(),box.y.toDouble(),
                box.width.toDouble(),box.height.toDouble(),r?.found,m?.count,m?.right,m?.forward,
                m?.turn?.let(Math::toDegrees),r?.tracked,r?.consistent,r?.du,r?.dv,r?.residual,r?.parallax,
                r?.decision,reading?.nanos,active).joinToString("\t"))
        }
        if (seed == 13 && mode == "pixels" && case.id in listOf("x10","removed","occluded","moved","replace","plain","false","print")) {
            if (case.id == "x10") Files.write(File(root,"original.y").toPath(),old,CREATE_NEW)
            Files.write(File(root,case.id+".y").toPath(),current,CREATE_NEW)
        }
    }

    private suspend fun compare(case: PictureCase, seed: Int, mode: String = "pixels"): Reading? {
        val scene = TexturedScene(seed)
        val old = scene.buffer(scene.render(case,false))
        val current = scene.buffer(scene.render(case,true))
        val whenRead = when (mode) {
            "last" -> ZERO + 150*MS - 1
            "at" -> ZERO + 150*MS
            "after" -> ZERO + 150*MS + 1
            else -> ZERO + (case.step + 10)*MS
        }
        val tape = listOf(lead,pulse,emptyAt(case.step).copy(lag = whenRead-ZERO-case.step*MS)) +
            if (mode == "next") listOf(emptyAt(2*case.step)) else emptyList()
        val name = "$mode-$seed-" + case.id
        var reading: Reading? = null
        var baseline: List<Scan>? = null
        for (slot in listOf(false,true)) {
            val id = "visual-" + (if (slot) "slot-" else "base-") + name
            FixedRig(id, tape, ttlMs = if (slot) 150 else null, withHandheldSlot = slot,
                luma = { i -> when (i) { 1 -> old; 2 -> current; else -> null } },
            ).use { rig ->
                val hand = rig.handheld
                check(hand?.installed != true)
                lateinit var box: NormalizedRect
                if (mode != "off") hand?.install { a,b ->
                    check(a.captureNanos == ZERO && b.captureNanos == tape[2].c)
                    val start = System.nanoTime()
                    val result = VisualCorrespondence().compare(old,current,box,case.floorCalibrated)
                    reading = Reading(result,System.nanoTime()-start)
                    if (mode == "remove-in-match") hand.remove()
                    if (mode == "throw") error("simulated unavailable correlation")
                    if (mode == "pixels") null else corroborate(a,b,box,result,
                        if (mode == "late") whenRead + 1 else whenRead)
                }
                val first = rig.seed()
                box = first.images.getValue(TARGET).single().box
                if (mode == "reinstall") {
                    hand?.remove()
                    hand?.install { _,_ -> error("must wait for a new seed") }
                }
                val second = rig.gap()
                val active = '1' in rig.audit.bits
                val expected = slot && mode in setOf("assist","last","detach","next","assist-slow") &&
                    case.id in setOf("x10","slow")
                check(active == expected) { "$name active=$active expected=$expected $reading " + rig.observer?.reason }
                if (active) check(rig.audit.bits.count { it == '1' } == 1 && rig.audit.bits[1578] == '1')
                if (slot) {
                    val called = mode !in setOf("off","reinstall","at","after")
                    check((reading != null) == called) { "$id missing evaluation" }
                    log(id,case,seed,old,current,box,reading,active,whenRead,mode)
                }
                val seen = listOf(first,second).map { it.copy(frame = null) }
                if (slot) check(seen == baseline) else baseline = seen
                if (mode == "detach") {
                    hand?.remove()
                    rig.scan()
                    check('1' !in rig.audit.bits)
                    hand?.install { _,_ -> null }
                    rig.scan()
                    check('1' !in rig.audit.bits)
                }
                if (mode == "next") {
                    rig.frame(3)
                    check('1' !in rig.audit.bits)
                }
                for (d in -1L..1L) {
                    val q = ZERO + 150*MS + d
                    if (q < whenRead) continue
                    rig.advance(q)
                    rig.scan()
                    val live = active && d < 0 && mode !in setOf("next","detach")
                    check(('1' in rig.audit.bits) == live)
                }
                check(hand == null || hand.empty)
            }
        }
        return reading
    }

    private suspend fun exercise(seed: Int) {
        val results = cases.associate { it.id to checkNotNull(compare(it,seed)).value }
        for (case in listOf("removed","moved","out","false","occluded","replace","blank","no-scale")) {
            check(results.getValue(case).decision != "consistent") { "$seed $case " + results[case] }
        }
        val x = results.getValue("x10")
        check(x.decision == "consistent" && abs(checkNotNull(x.motion).right - .10) < .01 &&
            abs(checkNotNull(x.du) + 28.65889) < 2) { "$seed $x" }
        check(x.motion == results.getValue("removed").motion)
        val scene = TexturedScene(seed)
        val printed = cases.first { it.id == "print" }
        val solid = cases.first { it.id == "x10" }
        for (current in listOf(false,true)) {
            check(scene.render(printed,current).contentEquals(scene.render(solid,current)))
        }
        check(x == results.getValue("print"))
    }

    @Test
    fun development() = runBlocking { exercise(13) }

    @Test
    fun independentTextures() = runBlocking {
        for (seed in listOf(71,137,223)) exercise(seed)
    }

    @Test
    fun switchAndDeadline() = runBlocking {
        for (mode in listOf("off","assist","detach","remove-in-match","throw","reinstall",
            "next","last","at","after","late")) compare(PictureCase("x10"),13,mode)
        compare(PictureCase("slow",step=100),13,"assist-slow")
        for (id in listOf("removed","occluded","replace","moved","plain","false")) {
            compare(PictureCase(id,change=id),13,"assist")
        }
    }
}
