package com.sailens.guidance.world

import com.sailens.guidance.safety.FrameFreshness
import com.sailens.guidance.safety.PromptHold
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FixedRigControlsTest {
    @Test
    fun slowerFramesAndProcessingStraddleBothCutoffs() = runBlocking<Unit> {
        for (dt in listOf(150L, 200L)) {
            FixedRig("slow-$dt", listOf(lead, pulse, emptyAt(dt))).use {
                it.seed()
                it.gap()
            }
        }
        for (ttl in listOf(100L, 150L)) for (delta in -1L..1L) {
            val later = emptyAt(50).copy(lag = (ttl - 50) * MS + delta)
            FixedRig("delay-$ttl-$delta", listOf(lead, pulse, later)).use {
                val first = it.seed()
                val gap = it.gap()
                it.advance(ZERO + 151 * MS)
                check(it.scan() == gap)
                val age = later.at - checkNotNull(first.frame).captureNanos
                assertEquals(ttl * MS + delta, age)
                assertEquals(delta < 0, age in 0 until ttl * MS)
            }
        }
        for (age in listOf(160L, 200L, 501L)) {
            val late = pulse.copy(lag = age * MS)
            FixedRig("late-$age", listOf(lead, late, emptyAt(age + 10))).use {
                it.frame(0)
                val read = it.frame(1)
                when (age) {
                    160L -> check(read.image(TARGET) && read.surface(CONTROL))
                    200L -> check(read.unavailable == UnavailableReason.EXPIRED)
                    else -> check(read.unavailable == UnavailableReason.NO_FRAME)
                }
                it.gap()
            }
        }
    }

    @Test
    fun noMoreResultsAndFreshnessAreSeparateClocks() = runBlocking<Unit> {
        FixedRig("quiet", listOf(lead, pulse, emptyAt(50))).use { rig ->
            rig.seed()
            val next = rig.gap()
            for (cutoff in listOf(100L, 150L, 250L)) for (delta in -1L..1L) {
                val t = ZERO + cutoff * MS + delta
                rig.advance(t)
                val observed = rig.scan()
                if (t < ZERO + 250 * MS) assertEquals(next, observed)
                else check(observed.unavailable == UnavailableReason.EXPIRED)
            }
        }
        FixedRig("no-result", listOf(lead, pulse)).use { rig ->
            val seed = rig.seed()
            for (delta in -1L..1L) {
                rig.advance(ZERO + 200 * MS + delta)
                val read = rig.scan()
                if (delta < 0) assertEquals(seed, read) else check(read.unavailable == UnavailableReason.EXPIRED)
            }
        }
        for (cutoff in listOf(200L, 500L)) for (delta in -1L..1L) {
            val age = cutoff * MS + delta
            val delay = pulse.copy(lag = age)
            FixedRig("age-$cutoff-$delta", listOf(lead, delay)).use { rig ->
                rig.frame(0)
                val read = rig.frame(1)
                assertEquals(age > 500 * MS, FrameFreshness.isStale(FrameFreshness.ageNanos(ZERO, delay.at)))
                when {
                    age < 200 * MS -> check(read.image(TARGET))
                    age <= 500 * MS -> check(read.unavailable == UnavailableReason.EXPIRED)
                    else -> check(read.unavailable == UnavailableReason.NO_FRAME)
                }
            }
        }
    }

    @Test
    fun stableTrackAndOccludingSemanticsAlreadySuppressTheSurface() = runBlocking<Unit> {
        FixedRig("stable", listOf(lead, pulse, Exposure(Batch.BENCH, 50 * MS),
            Exposure(Batch.BENCH, 100 * MS), emptyAt(150))).use { rig ->
            rig.seed()
            rig.frame(2)
            val stable = checkNotNull(rig.build(3))
            val third = rig.submit(stable, ZERO + 110 * MS)
            check(stable.tracks == 1 && third.image(TARGET) && third.contacts.isNotEmpty())
            val next = checkNotNull(rig.build(4))
            check(next.ran && next.raw.isEmpty() && next.tracks == 1)
            val last = rig.submit(next, ZERO + 160 * MS)
            check(last.risks.single().reason == UnlocalizedReason.STALE_TRACK)
            check(last.images.isEmpty() && last.contacts.isEmpty() && last.cells.all { it == 'U' })
        }
        FixedRig("occluded", listOf(lead, pulse, Exposure(Batch.OCCLUDED, 50 * MS))).use { rig ->
            rig.seed()
            val next = checkNotNull(rig.build(2))
            check(next.ran && next.raw.isEmpty() && next.currentSem)
            val last = rig.submit(next, ZERO + 60 * MS)
            check(last.surface(CONTROL) && !last.surface(TARGET) && !last.image(TARGET))
        }
    }

    @Test
    fun distinguishDetectorAndSemanticProvenance() = runBlocking<Unit> {
        for (case in listOf("skipped", "filtered", "reused", "wrong-proof", "frozen", "failed", "lost")) {
            val config = when (case) {
                "skipped" -> standard.copy(detectionTargetFps = 1)
                "reused" -> standard.copy(semanticTargetFps = 1)
                else -> standard
            }
            val batch = when (case) {
                "filtered" -> Batch.LOW
                "frozen" -> Batch.FROZEN
                "failed" -> Batch.FAIL
                "lost" -> Batch.LOST
                else -> Batch.EMPTY
            }
            val e = Exposure(batch, 50 * MS, wrongProof = case == "wrong-proof")
            FixedRig(case, listOf(lead, pulse, e, emptyAt(100)), config).use { rig ->
                val seed = rig.seed()
                val m = rig.build(2)
                if (case == "failed" || case == "lost") {
                    check(m == null && rig.scan() == seed)
                    val following = rig.frame(3)
                    check(following.frame?.sequence == 4L && following.surface(TARGET))
                } else {
                    checkNotNull(m)
                    val read = rig.submit(m, e.at)
                    when (case) {
                        "skipped" -> check(!m.ran && m.raw.isEmpty() && read.surface(TARGET))
                        "filtered" -> check(m.ran && m.raw.single().confidence < config.minObstacleConfidence &&
                            m.tracks == 0 && read.images.isEmpty() && read.surface(TARGET))
                        "reused" -> check(!m.currentSem && m.ran && read.cells.all { it == 'U' })
                        "wrong-proof" -> check(!m.proof && read.cells.all { it == 'U' })
                        "frozen" -> {
                            checkSeed(m, read)
                            check(seed.frame != read.frame && seed.images == read.images)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun sourceContinuityIsIndependentOfStationaryAndEndpointPose() = runBlocking<Unit> {
        for (case in listOf("advance", "turn", "return", "no-mount", "source-gap", "unknown-sample")) {
            val next = emptyAt(50).copy(
                forward = if (case == "advance") 0.03f else 0f,
                yaw = if (case == "turn") (Math.PI / 2).toFloat() else 0f,
                identified = case != "unknown-sample", sourceGap = if (case == "source-gap") 1 else 0,
            )
            FixedRig(case, listOf(lead, pulse, next)).use { rig ->
                if (case == "no-mount") rig.invalidate(ZERO - 1300 * MS, "unknown")
                rig.seed()
                if (case in listOf("advance", "turn", "return")) {
                    rig.invalidate(ZERO + 20 * MS, case)
                    if (case == "return") rig.invalidate(ZERO + 40 * MS, "back-at-origin")
                }
                rig.gap()
            }
        }
    }

    @Test
    fun earlierBoundariesDoNotChangeTheRawWorld() = runBlocking<Unit> {
        for (case in listOf("move-after", "revoke-after", "stop-after", "second-empty")) {
            FixedRig(case, listOf(lead, pulse, emptyAt(50), emptyAt(60))).use { rig ->
                rig.seed()
                val first = rig.gap()
                when (case) {
                    "move-after" -> {
                        rig.invalidate(ZERO + 75 * MS, "translation")
                        check(rig.scan() == first)
                    }
                    "revoke-after" -> rig.revoke(ZERO + 80 * MS)
                    "stop-after" -> {
                        rig.advance(ZERO + 90 * MS)
                        rig.safety(holding = true, stop = true)
                        check(rig.scan().cells.all { it == 'U' })
                    }
                    else -> {
                        val second = rig.frame(3)
                        check(second.surface(TARGET) && second.frame != first.frame)
                    }
                }
            }
        }
    }

    @Test
    fun repeatedAndForeignPublicationsCannotBorrowAReceipt() = runBlocking<Unit> {
        FixedRig("outer", listOf(lead, pulse, emptyAt(50))).use { outer ->
            FixedRig("foreign", listOf(lead, emptyAt(0))).use { other ->
                outer.frame(0)
                other.frame(0)
                val p = checkNotNull(outer.build(1))
                val q = checkNotNull(other.build(1))
                val current = outer.submit(p, ZERO + 10 * MS)
                checkSeed(p, current)
                assertEquals(current, outer.submit(p, ZERO + 11 * MS))
                assertEquals(current, outer.submit(q, ZERO + 12 * MS))
                val foreign = q.publication
                val sameSeq = WorldPublication(outer.owner.run, foreign.sequence, foreign.capture, foreign.receipt,
                    foreign.timeBasis, p.publication.grant, foreign.built)
                assertEquals(current, outer.submit(q.copy(publication = sameSeq), ZERO + 13 * MS))
                outer.gap()
            }
        }
    }

    @Test
    fun aMonitorCallbackCanReplaceOrInvalidateTheAdmission() = runBlocking<Unit> {
        FixedRig("reentrant", listOf(lead, emptyAt(0), Exposure(Batch.BENCH, 20 * MS), emptyAt(50))).use { rig ->
            rig.frame(0)
            val a = checkNotNull(rig.build(1))
            val b = checkNotNull(rig.build(2))
            val after = rig.submit(a, ZERO + 30 * MS) {
                rig.safety(holding = false)
                checkSeed(b, rig.submit(b, ZERO + 30 * MS))
            }
            check(after.frame?.sequence == 3L && after.image(TARGET))
            check(rig.frame(3).surface(TARGET))
        }
        FixedRig("hide", listOf(lead, pulse, emptyAt(50))).use { rig ->
            rig.frame(0)
            val m = checkNotNull(rig.build(1))
            val read = rig.submit(m, ZERO + 10 * MS) {
                rig.safety(holding = false)
                rig.hideAndReturn()
            }
            check(read.unavailable == UnavailableReason.NO_FRAME)
            rig.gap()
        }
    }

    @Test
    fun captureAndReceiptWatermarksCannotBeRolledBack() = runBlocking<Unit> {
        val back = emptyAt(-1).copy(receipt = 20 * MS, lag = 25 * MS)
        val receiptBack = emptyAt(5).copy(receipt = 19 * MS, lag = 25 * MS)
        FixedRig("rollback", listOf(lead, pulse, back, receiptBack, emptyAt(50))).use { rig ->
            rig.seed()
            check(rig.frame(2).unavailable == UnavailableReason.NO_FRAME)
            check(rig.frame(3).unavailable == UnavailableReason.NO_FRAME)
            check(rig.frame(4).surface(TARGET))
        }
    }

    @Test
    fun grantRecoveryAndPromptHoldRequireFreshSpans() = runBlocking<Unit> {
        val recovery = listOf(emptyAt(105).copy(receipt = 110 * MS), emptyAt(355), emptyAt(605), emptyAt(625))
        FixedRig("regrant", listOf(lead, pulse, emptyAt(50)) + recovery).use { rig ->
            rig.seed()
            val inFlight = checkNotNull(rig.build(2))
            rig.revoke(ZERO + 55 * MS)
            rig.reopen(ZERO + 100 * MS)
            check(rig.submit(inFlight, ZERO + 101 * MS).unavailable == UnavailableReason.NO_FRAME)
            for (i in 3..5) check(rig.frame(i).cells.all { it == 'U' })
            check(rig.frame(6).surface(CONTROL))
        }
        val hold = PromptHold<String>()
        FixedRig("hold", listOf(lead, pulse) + recovery).use { rig ->
            rig.seed()
            rig.advance(ZERO + 20 * MS)
            hold.step(ZERO / MS + 20, "stop", null)
            rig.safety(holding = true, stop = true)
            for ((j, e) in recovery.withIndex()) {
                val m = checkNotNull(rig.build(j + 2))
                val read = rig.submit(m, e.at) {
                    hold.step(e.at / MS, null, PromptHold.Result(m.publication.sequence, e.r / MS))
                    rig.safety(holding = hold.held != null)
                }
                assertEquals(j == 3, read.surface(CONTROL))
            }
        }
    }
}
