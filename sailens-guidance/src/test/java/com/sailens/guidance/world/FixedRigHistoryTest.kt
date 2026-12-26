package com.sailens.guidance.world

import com.sailens.guidance.config.PerceptionConfig
import com.sailens.guidance.model.common.PerceptionProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class FixedRigHistoryTest {
    private fun FixedRig.noHistory() {
        check('1' !in audit.bits)
    }

    private fun FixedRig.footprint(seed: Scan, current: Scan, active: Boolean) {
        for (cell in current.cells.indices) {
            val expected = active && seed.image(cell)
            check((audit.bits[cell] == '1') == expected)
            check(audit.surfaces[cell] == if (expected) 'U' else current.cells[cell])
        }
        check(!active || (audit.bits[EDGE] == '1' && audit.bits[CONTROL] == '0'))
    }

    @Test
    fun identicalPrefixesHaveTheSameCostWhenTheBenchLeaves() = runBlocking<Unit> {
        for (dt in listOf(50L, 100L)) for (ttl in listOf(null, 0L, 100L, 150L)) {
            val outcomes = listOf(Batch.BENCH, Batch.EMPTY).map { last ->
                val script = listOf(lead, pulse, emptyAt(dt), Exposure(last, dt * 2 * MS))
                FixedRig("compare-$dt-$ttl-$last", script, ttlMs = ttl).use { rig ->
                    val a = rig.seed()
                    rig.noHistory()
                    val b = rig.gap()
                    val active = (ttl ?: 0) > dt + 10
                    rig.footprint(a, b, active)
                    val prefix = rig.audit.bits
                    val deadline = (ttl ?: 0) * MS
                    val next = (dt * 2 + 10) * MS
                    val receipt = script[3].r - ZERO
                    val queries = listOf(100 * MS, 150 * MS, next).flatMap { t -> (-1L..1L).map { t + it } }
                        .filter { it > script[2].at - ZERO && it < next }.sorted()
                    fun checkAt(at: Long) {
                        rig.advance(ZERO + at)
                        check(rig.scan() == b)
                        rig.footprint(a, b, at < deadline)
                    }
                    queries.filter { it < receipt }.forEach(::checkAt)
                    val third = rig.build(3)!!
                    queries.filter { it >= receipt }.forEach(::checkAt)
                    val c = rig.submit(third, ZERO + next)
                    if (last == Batch.BENCH) checkSeed(third, c) else checkEmpty(third, c)
                    rig.noHistory()
                    rig.advance(ZERO + maxOf(next, 150 * MS) + 1)
                    check(rig.scan() == c)
                    rig.noHistory()
                    Triple(a.copy(frame = null), b.copy(frame = null), prefix)
                }
            }
            assertEquals(outcomes.first(), outcomes.last())
        }
    }

    @Test
    fun noLaterResultAndRepeatedQueriesCannotRenewTheSource() = runBlocking<Unit> {
        for (ttl in listOf(0L, 100L, 150L)) {
            FixedRig("silence-$ttl", listOf(lead, pulse, emptyAt(50)), ttlMs = ttl).use { rig ->
                val a = rig.seed()
                val b = rig.gap()
                for (t in listOf(60L, 100L, 150L, 250L)) for (n in -1L..1L) {
                    val at = t * MS + n
                    if (at < 60 * MS) continue
                    rig.advance(ZERO + at)
                    val current = rig.scan()
                    if (at < 250 * MS) check(current == b) else check(current.unavailable == UnavailableReason.EXPIRED)
                    rig.footprint(a, current, at < ttl * MS)
                }
            }
        }
        for (ttl in listOf(100L, 150L)) for (n in -1L..1L) {
            val e = emptyAt(50).copy(lag = (ttl - 50) * MS + n)
            FixedRig("strict-$ttl-$n", listOf(lead, pulse, e), ttlMs = ttl).use { rig ->
                val a = rig.seed()
                rig.footprint(a, rig.gap(), n == -1L)
                rig.advance(ZERO + ttl * MS + 1)
                rig.scan()
                rig.noHistory()
            }
        }
    }

    @Test
    fun aDifferentMeasurementNeverExtendsTheOldAddress() = runBlocking<Unit> {
        for (batch in listOf(Batch.CAR, Batch.PERSON, Batch.MIXED, Batch.LOW, Batch.INVALID, Batch.MANY,
            Batch.BUILD_FAIL, Batch.NO_MAPPING, Batch.FROZEN, Batch.FAIL, Batch.LOST, Batch.EMPTY, Batch.SHIFT, Batch.SHIFT_LEFT)) {
            val inputs = listOf(lead, pulse, emptyAt(50), Exposure(batch, 70 * MS), emptyAt(95))
            FixedRig("replace-$batch", inputs).use { rig ->
                val a = rig.seed()
                val b = rig.gap()
                rig.footprint(a, b, true)
                val m = rig.build(3)
                val changed = if (m != null) rig.submit(m, inputs[3].at) else rig.scan()
                rig.noHistory()
                when (batch) {
                    Batch.MANY -> check(changed.unavailable == UnavailableReason.EVIDENCE_OVERFLOW)
                    Batch.BUILD_FAIL -> check(changed.unavailable == UnavailableReason.NO_FRAME)
                    Batch.NO_MAPPING -> check(!changed.surface(CONTROL))
                    Batch.LOST, Batch.FAIL -> check(changed == b)
                    Batch.SHIFT -> check(changed.image(CONTROL) && !changed.image(TARGET) && !rig.observer!!.pending)
                    Batch.SHIFT_LEFT -> check(changed.images.isNotEmpty() && !changed.image(TARGET) && changed.surface(CONTROL))
                    Batch.CAR, Batch.PERSON, Batch.MIXED -> check(changed.image(TARGET))
                    Batch.FROZEN -> check(changed.images == a.images)
                    Batch.INVALID -> check(m!!.raw.single().confidence.isNaN() && changed.risks.isNotEmpty())
                    else -> Unit
                }
                val after = rig.frame(4)
                if (batch == Batch.SHIFT_LEFT) {
                    check(rig.observer!!.origin == inputs[3].c)
                    check(rig.audit.bits[TARGET] == '0')
                    for (i in after.cells.indices) check((rig.audit.bits[i] == '1') == changed.image(i))
                } else rig.noHistory()
            }
        }
    }

    @Test
    fun controlsNeedFreshRunsAndProofOfAnUnbrokenMount() = runBlocking<Unit> {
        val negatives = listOf("horizontal", "walk", "start", "turn", "yaw-wrap", "rotation-gap", "gravity-gap",
            "one-stale", "tilt", "left-and-returned", "surface", "stall", "rebind", "unknown", "lost-then-replayed")
        for (cause in negatives) {
            val e = emptyAt(50).copy(forward = if (cause == "walk") 0.03f else 0f,
                yaw = when (cause) {
                    "turn" -> 1.5707964f
                    "yaw-wrap" -> -3.1241393f
                    else -> 0f
                })
            FixedRig("break-$cause", listOf(lead, pulse, e)).use { rig ->
                rig.seed()
                check(rig.observer!!.pending)
                val at = ZERO + 15 * MS
                when (cause) {
                    "horizontal" -> rig.mountSample(at, x = .03)
                    "walk" -> rig.mountSample(at, z = .03)
                    "start" -> rig.mountSample(at, z = .001)
                    "turn" -> rig.mountSample(at, yaw = 90.0)
                    "yaw-wrap" -> {
                        rig.mountSample(at, yaw = 179.0)
                        rig.mountSample(at + MS, yaw = -179.0)
                    }
                    "rotation-gap" -> rig.mountSample(at, rotation = null)
                    "gravity-gap" -> rig.mountSample(at, gravity = null)
                    "one-stale" -> rig.mountSample(at, rotation = at - MS)
                    "tilt" -> rig.mountSample(at, gravity = null, yaw = 90.0)
                    "left-and-returned" -> {
                        rig.mountSample(at, x = -.06, yaw = -20.0)
                        rig.mountSample(at + 2 * MS)
                    }
                    "surface" -> {
                        rig.advance(at)
                        rig.hideAndReturn()
                    }
                    else -> rig.invalidate(at, cause)
                }
                check(!rig.observer.pending)
                if (cause == "surface") rig.frame(2) else rig.gap()
                rig.noHistory()
            }
        }
        FixedRig("always-clear", listOf(lead, emptyAt(0), emptyAt(50), emptyAt(100))).use { rig ->
            for (i in rig.exposures.indices) {
                val s = rig.frame(i)
                check(s.surface(TARGET) && s.surface(CONTROL))
                rig.noHistory()
            }
        }
        val basic = PerceptionConfig.forProfile(PerceptionProfile.BASIC)
        FixedRig("basic", listOf(lead, pulse, emptyAt(50)), basic).use { rig ->
            for (i in rig.exposures.indices) {
                val m = rig.build(i)!!
                check(!m.ran)
                rig.submit(m, rig.exposures[i].at)
                rig.noHistory()
                check(!rig.observer!!.pending)
            }
        }
    }

    @Test
    fun aSupersededExtractionCannotEraseTheNewerCommit() = runBlocking<Unit> {
        FixedRig("commit-race", listOf(lead, emptyAt(0), pulse.copy(offset = 20 * MS, receipt = 22 * MS),
            emptyAt(50))).use { rig ->
            rig.frame(0)
            val earlier = rig.build(1)!!
            val later = rig.build(2)!!
            rig.beforeCommit = {
                rig.beforeCommit = null
                rig.submit(later, ZERO + 30 * MS)
            }
            val live = rig.submit(earlier, ZERO + 30 * MS)
            check(live.frame?.sequence == 3L)
            rig.footprint(live, rig.frame(3), true)
            check(rig.observer!!.origin == later.source.capture)
        }
        for (action in listOf("cancel", "hide", "rollback", "grant", "invalidated")) {
            FixedRig("commit-$action", listOf(lead, pulse, emptyAt(50))).use { rig ->
                rig.frame(0)
                rig.beforeCommit = {
                    rig.beforeCommit = null
                    when (action) {
                        "hide" -> rig.hideAndReturn()
                        "grant" -> rig.revoke(ZERO + 10 * MS)
                        "cancel" -> error("cancelled extraction")
                        "rollback" -> rig.observer!!.advance(ZERO)
                        else -> rig.invalidate(ZERO + 10 * MS, "motion")
                    }
                }
                val failure = runCatching { rig.frame(1) }.exceptionOrNull()
                if (action == "cancel") check(failure?.message == "cancelled extraction")
                else check(failure == null) { failure.toString() }
                check(!rig.observer!!.pending)
                if (action != "grant") {
                    rig.frame(2)
                    rig.noHistory()
                }
            }
        }
    }

    @Test
    fun replayRelativeClockPairsIfSupplied() = runBlocking<Unit> {
        // Optional private inputs contain five relative times, no classifications or future results.
        val file = System.getenv("SAILENS_GAP_TIMES") ?: return@runBlocking
        val rows = File(file).readLines()
        check(rows.isNotEmpty())
        for ((index, row) in rows.withIndex()) for (extra in listOf(0L, 10L, 20L)) {
            val (r0, d0, c1, r1, d1) = row.split(' ').map { it.toLong() }
            val first = pulse.copy(lag = d0 + extra * MS, receipt = r0)
            val second = Exposure(Batch.EMPTY, c1, lag = d1 - c1 + extra * MS, receipt = r1)
            FixedRig("relative-$index-$extra", listOf(lead, first, second)).use { rig ->
                val a = rig.seed()
                val b = rig.gap()
                rig.footprint(a, b, second.at - ZERO < 150 * MS)
                rig.advance(maxOf(second.at, ZERO + 150 * MS) + 1)
                check(rig.scan() == b)
                rig.noHistory()
            }
        }
    }
}
