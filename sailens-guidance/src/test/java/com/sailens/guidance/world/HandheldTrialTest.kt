package com.sailens.guidance.world

import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Same camera, owner, admission and query schedule for the absent and removable instruments. */
class HandheldTrialTest {
    private val input = listOf(lead, pulse, emptyAt(50))

    private suspend fun pair(name: String, tape: List<Exposure> = input, script: suspend FixedRig.() -> Unit) {
        for (slot in listOf(false, true)) {
            val arm = if (slot) "slot" else "base"
            FixedRig("hand-$arm-$name", tape, ttlMs = if (slot) 150 else null, withHandheldSlot = slot).use {
                check(it.handheld?.installed != true)
                it.script()
            }
        }
    }

    // Synthetic independent observation of a single marked point. The physical target is
    // never supplied as a presence label. No such instrument exists in the reference host.
    private fun reference(a: WorldFrameReference, b: WorldFrameReference) = HandheldTrial.Match(
        a, b, b.captureNanos + 2 * MS, b.captureNanos + 200 * MS,
        .1, 3.0, 331.3411084, 534.0664101, samePoint = true, continuous = true, uncertaintyMeters = .001,
    )

    private fun FixedRig.verify(positive: Boolean = false) {
        val applied = positive && handheld != null
        // The old centre ray is in the plane through the camera. Moving right by 10 cm
        // places the known feature's shadow at (-0.13117, 3.93512) in the new axes.
        val cell = 39 * 40 + 18
        check(audit.bits.count { it == '1' } == if (applied) 1 else 0) { "expected $applied: " + observer?.reason }
        check((audit.bits[cell] == '1') == applied)
        if (applied) check(audit.surfaces[cell] == 'U')
    }

    private fun FixedRig.read(ms: Long, positive: Boolean = false) {
        advance(ZERO + ms * MS)
        scan()
        verify(positive)
    }

    @Test
    fun eitherSourceOfAmbiguityDiscardsTheWholeCandidate() = runBlocking {
        val changes = mapOf<String, (HandheldTrial.Match) -> HandheldTrial.Match?>(
            "absent" to { null },
            "imu-only" to { it.copy(rightMeters = null, forwardRangeMeters = null, measuredU = null, measuredV = null) },
            "motion-only" to { it.copy(measuredU = null, measuredV = null) },
            "no-range" to { it.copy(forwardRangeMeters = null) },
            "no-translation" to { it.copy(rightMeters = null) },
            "wrong-range" to { it.copy(forwardRangeMeters = 1.0) },
            "reversed-sign" to { it.copy(rightMeters = -.1) },
            "unmatched" to { it.copy(samePoint = false) },
            "cross-cell" to { it.copy(uncertaintyMeters = .03) },
            "touch-edge" to { it.copy(rightMeters = .0, measuredU = 360.0, uncertaintyMeters = 0.0) },
            "unbounded" to { it.copy(uncertaintyMeters = null) },
            "bad-error" to { it.copy(uncertaintyMeters = Double.NaN) },
            "nan" to { it.copy(rightMeters = Double.NaN) },
            "invalid-depth" to { it.copy(forwardRangeMeters = -1.0) },
            "stale" to { it.copy(until = ZERO + 60 * MS) },
            "early" to { it.copy(delivered = it.current.captureNanos - 1) },
            "late" to { it.copy(delivered = ZERO + 60 * MS + 1) },
            "wrong-frame" to { it.copy(current = it.original) },
            "wrong-origin" to { it.copy(original = it.current) },
            "break" to { it.copy(continuous = false) },
            "out-of-view" to { it.copy(measuredU = -2.0) },
            "side-effect" to { it.copy(measuredU = 360.0) },
            "vertical-conflict" to { it.copy(measuredV = 540.0) },
            "fault" to { error("measurement unavailable") },
        )
        for ((name, change) in changes) pair("reject-$name") {
            var requests = 0
            handheld?.install { a, b ->
                requests++
                if (requests == 1) change(reference(a, b)) else reference(a, b)
            }
            seed()
            gap()
            verify()
            check(handheld == null || handheld.empty)
            read(61)
            read(91)
            check(requests == if (handheld != null) 1 else 0)
            if (name == "fault") check(handheld?.installed != true)
        }
    }

    @Test
    fun installationNeedsNewCapturesAndCannotAdoptAnOldResult() = runBlocking<Unit> {
        for (case in listOf("absent", "install-after-seed", "in-flight", "off-on", "in-commit", "in-measure",
            "late-fault", "remove", "withdraw", "replace", "expired-match", "prior-withdrawal")) {
            pair("switch-$case") {
                val slot = handheld
                val prior = if (case in listOf("absent", "install-after-seed", "in-flight")) null
                    else slot?.install(::reference)
                when (case) {
                    "in-measure", "late-fault" -> slot?.install { a, b ->
                        slot.remove()
                        slot.install(::reference)
                        if (case == "late-fault") error("old failed callback")
                        reference(a, b)
                    }
                    "expired-match" -> slot?.install { a, b -> reference(a, b).copy(until = ZERO + 65 * MS) }
                    "prior-withdrawal" -> slot?.install(::reference)
                }
                if (case == "in-flight") {
                    frame(0)
                    val origin = checkNotNull(build(1))
                    advance(ZERO + 5 * MS)
                    slot?.install(::reference)
                    checkSeed(origin, submit(origin, pulse.at))
                } else seed()
                if (case == "install-after-seed") slot?.install(::reference)
                if (case == "off-on") {
                    slot?.remove()
                    slot?.install(::reference)
                }
                if (case == "in-commit") beforeCommit = {
                    slot?.remove()
                    slot?.install(::reference)
                }
                gap()
                val live = case in listOf("remove", "withdraw", "replace", "expired-match", "prior-withdrawal")
                verify(live)
                advance(ZERO + 65 * MS)
                when (case) {
                    "remove" -> slot?.remove()
                    "withdraw", "prior-withdrawal" -> if (prior != null) slot?.withdraw(prior)
                    "replace" -> slot?.install(::reference)
                }
                val remains = case == "prior-withdrawal"
                if (!remains) check(slot == null || slot.empty)
                read(65, remains)
                if (case == "remove" || case == "withdraw") slot?.install(::reference)
                read(66, remains)
                if (case == "late-fault") check(slot == null || slot.installed)
                read(150)
                check(slot == null || slot.empty)
            }
        }
        pair("switch-fresh", input + listOf(emptyAt(1250), Exposure(Batch.BENCH, 1300 * MS), emptyAt(1350))) {
            val old = handheld?.install(::reference)
            seed()
            gap()
            verify(true)
            handheld?.remove()
            read(60)
            handheld?.install(::reference)
            read(61)
            frame(3)
            val m = checkNotNull(build(4))
            checkSeed(m, submit(m, exposures[4].at))
            frame(5)
            verify(true)
            if (old != null) handheld.withdraw(old)
            read(1361, true)
            read(1450)
        }
    }

    @Test
    fun boundedMeasurementCannotExtendTheClockOrSurviveAnotherResult() = runBlocking {
        for (step in listOf(50L, 100L)) {
            for (late in listOf<Long?>(null, -1L, 0L, 1L)) {
                val first = emptyAt(step).copy(lag = if (late == null) 10 * MS else (150 - step) * MS + late)
                pair("limit-$step-$late", listOf(lead, pulse, first)) {
                    handheld?.install(::reference)
                    seed()
                    gap()
                    verify(first.at < ZERO + 150 * MS)
                    for (n in -1L..1L) {
                        val time = ZERO + 150 * MS + n
                        if (time < first.at) continue
                        advance(time)
                        repeat(2) {
                            scan()
                            verify(n < 0)
                        }
                    }
                    check(handheld == null || handheld.empty)
                }
            }
            pair("next-$step", listOf(lead, pulse, emptyAt(step), emptyAt(2 * step))) {
                handheld?.install(::reference)
                seed()
                gap()
                verify(true)
                if (step == 100L) read(150)
                frame(3)
                verify()
                read(220)
            }
        }
    }

    @Test
    fun removingDuringEveryStageDoesNotReviveAnOldMeasurement() = runBlocking {
        for (case in listOf("same-ns", "before-accept", "late-return", "left", "switch-many")) {
            pair("extra-$case") {
                val slot = handheld
                var calls = 0
                val first = slot?.install { a, b ->
                    calls++
                    if (case == "late-return") slot.remove()
                    val m = reference(a, b)
                    if (case == "left") m.copy(rightMeters = -.1, measuredU = 388.6588916) else m
                }
                if (case == "same-ns") {
                    frame(0)
                    advance(ZERO)
                    slot?.install(::reference)
                    frame(1)
                } else seed()
                val next = checkNotNull(build(2))
                if (case == "before-accept") {
                    slot?.remove()
                    slot?.install(::reference)
                }
                submit(next, exposures[2].at)
                if (case == "left" && slot != null) {
                    check(audit.bits.count { it == '1' } == 1 && audit.bits[39 * 40 + 21] == '1')
                } else verify(case == "switch-many")
                if (case == "switch-many" && slot != null) {
                    repeat(64) {
                        slot.remove()
                        slot.install(::reference)
                        slot.withdraw(checkNotNull(first))
                        check(slot.installed && slot.empty)
                    }
                }
                if (case == "left") slot?.remove()
                read(60)
                read(75)
                check(slot == null || slot.empty)
                check(calls == if (slot != null && case in listOf("left", "late-return", "switch-many")) 1 else 0)
            }
        }
    }

    @Test
    fun riskOrLossOfAuthorityAlwaysWins() = runBlocking {
        for (case in listOf("revoke", "hide", "hold", "move", "unknown", "gap", "frozen", "forward",
            "person", "car", "lost", "fail", "before-swap")) {
            val next = when (case) {
                "gap" -> emptyAt(50).copy(sourceGap = 1)
                "frozen" -> emptyAt(50).copy(batch = Batch.FROZEN)
                "forward" -> emptyAt(50).copy(forward = .1f)
                "unknown" -> emptyAt(50).copy(identified = false)
                else -> emptyAt(50)
            }
            val more = when (case) {
                "person", "car", "lost", "fail" -> listOf(Exposure(Batch.valueOf(case.uppercase()), 70 * MS))
                else -> emptyList()
            }
            pair("guard-$case", listOf(lead, pulse, next) + more) {
                handheld?.install(::reference)
                seed()
                if (case == "before-swap") {
                    val m = checkNotNull(build(2))
                    submit(m, next.at) { handheld?.remove() }
                } else frame(2)
                verify(case !in listOf("gap", "unknown", "frozen", "forward", "before-swap"))
                advance(ZERO + 65 * MS)
                when (case) {
                    "revoke" -> revoke(ZERO + 65 * MS)
                    "hide" -> hideAndReturn()
                    "hold" -> safety(true, true)
                    "move" -> mountSample(ZERO + 65 * MS, x = .01)
                }
                if (more.isNotEmpty()) {
                    val made = build(3)
                    if (made != null) check(submit(made, exposures[3].at).image(TARGET))
                }
                if (case in listOf("hold", "move", "lost", "fail")) check(handheld == null || handheld.empty)
                read(81)
                read(92)
            }
        }
    }
}
