package com.sailens.shell.sim

import com.sailens.guidance.model.common.EventPriority
import com.sailens.guidance.model.common.ObstacleCategory
import com.sailens.guidance.sim.*
import com.sailens.guidance.world.CurrentCellQuery
import com.sailens.guidance.world.SurfaceEvidence
import com.sailens.shell.guidance.settings.GuidanceFeedbackSettings
import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.MessageDigest
import java.util.HexFormat

class GapSessionTest {
    private val uuid = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")

    private fun compare(script: SessionScript, fixed: Boolean = false, expiry: Long? = null,
        depth: SimulatedDepthModel? = null): SessionRun {
        fun collect(enabled: Boolean): Pair<SessionRun, List<String>> {
            val ids = mutableMapOf<String, Int>()
            fun normalize(text: String) = uuid.replace(text) { "id" + ids.getOrPut(it.value) { ids.size } }
            val probe = SimulatedGapCheck(fixed, enabled)
            val rows = mutableListOf<String>()
            val hash = MessageDigest.getInstance("SHA-256")
            val session = SessionSimulator.run(script, depth = depth, queuedRiskExpiryMs = expiry, gapCheck = probe) { n, reader ->
                for (cell in 0 until 2400) {
                    val v = reader.currentCell(cell / 40, cell % 40)
                    if (fixed && n == 4L && cell == 31 * 40 + 20) {
                        check((v as CurrentCellQuery.Observed).evidence.surface == SurfaceEvidence.SEM_SURFACE)
                    }
                    hash.update(normalize(v.toString()).toByteArray())
                    hash.update(0.toByte())
                }
                rows += "$n " + HexFormat.of().formatHex(hash.digest())
            }
            check(session.observationFaults.isEmpty())
            check(probe.handled == rows.size && rows.isNotEmpty())
            check(probe.released == session.delivered.map { it + 1L }.toSet())
            if (fixed && enabled) check(probe.applied.keys == setOf(4L)) { "observed: " + probe.applied }
            else check(probe.applied.isEmpty())
            for (sample in session.cards) rows += normalize(sample.toString())
            for (sample in session.screens) rows += normalize(sample.toString())
            return session to rows
        }

        val (a, left) = collect(false)
        val (b, right) = collect(true)
        assertEquals(a.lines, b.lines)
        assertEquals(a.ledger, b.ledger)
        assertEquals(a.delivered, b.delivered)
        assertEquals(a.directorLog, b.directorLog)
        assertEquals(left, right)
        return b
    }

    @Test
    fun anAppliedVetoCannotAlterTheFollowingPersonPromptOrDepthRefusal() {
        val clear = World(Scenarios.street())
        val bench = Box(SceneClasses.WALL, -.4, .4, 3.0, 3.4, .5,
            detection = DetectedAs(13, "bench", ObstacleCategory.STATIC_OBSTACLE))
        val frames = List(17) { i ->
            val detections = when {
                i == 2 -> listOf(bench)
                i >= 4 -> listOf(Scenarios.personAt(0.0, 1.5))
                else -> emptyList()
            }
            ScenarioFrame(Pose(1.3f, 25f), clear, stationary = true, detWorld = clear.copy(boxes = detections))
        }
        val script = SessionScript("bench_to_person", "A person enters after one empty batch.",
            Scenario("bench_to_person", "", frames, stepMs = 100, alignClockToFrames = true),
            SessionScript.defaultActions(ScriptAction.Stop(3_000)), endAtMs = 3_200)
        val a = compare(script, fixed = true)
        val b = compare(script, fixed = true, depth = SimulatedDepthModel())
        val metric = compare(script, fixed = true, depth = SimulatedDepthModel(metric = SimulatedMetricDepth()))
        for (other in listOf(b, metric)) {
            check(other.rejectedAvailableDepth.isNotEmpty())
            assertEquals(a.lines, other.lines)
        }
        check(a.entries.filterIsInstance<TimelineEntry.Outcome>().any {
            it.trace.deliveredVia.isNotEmpty() && it.trace.messageKey == "event_obstacle_center_person"
        })
    }

    @Test
    fun anUnprovenMountCannotDelayAnUpgradeOrAQueuedReceipt() {
        val frames = List(50) { i ->
            val x = -1.2 + ((i - 10).coerceIn(0, 30) * .04)
            ScenarioFrame(Pose(Scenarios.HEIGHT, Scenarios.PITCH),
                World(Scenarios.street(), listOf(Scenarios.personAt(x, 1.8))))
        }
        val script = SessionScript("person_moves", "A person moves towards the centre.",
            Scenario("person_moves", "", frames, stepMs = 100, alignClockToFrames = true),
            SessionScript.defaultActions(ScriptAction.Stop(6_100)), endAtMs = 6_300)
        val result = compare(script, depth = SimulatedDepthModel())
        val decisions = result.entries.filterIsInstance<TimelineEntry.Frame>()
        val medium = decisions.single { it.seq == 14L }.events.first()
        val high = decisions.single { it.seq == 19L }.events.first()
        check(medium.priority == EventPriority.MEDIUM && high.priority >= EventPriority.HIGH)
        check(checkNotNull(medium.components.single().primaryTrackId) == high.components.single().primaryTrackId)
        check(result.entries.filterIsInstance<TimelineEntry.Outcome>().any {
            it.trace.eventId == high.id.toString() && it.trace.deliveredVia.isNotEmpty()
        })
        val queued = SessionScenarios.personStaysAhead.copy(
            settings = GuidanceFeedbackSettings(speechEnabled = false, hapticsEnabled = true))
        for (ttl in 149L..151L) {
            val run = compare(queued, expiry = ttl, depth = SimulatedDepthModel())
            val outcome = run.entries.filterIsInstance<TimelineEntry.Outcome>().single { it.trace.sourceSequenceNumber == 3L }
            check(outcome.atMs == 1400L && outcome.trace.deliveredVia.isNotEmpty() == (ttl >= 150L))
        }
    }

    @Test
    fun recoveryStopsAndBothSpeechOwnersKeepTheirTimelines() {
        for (script in listOf(SessionScenarios.backgroundAndBack, SessionScenarios.descriptionHoldsFloor,
            SessionScenarios.screenReaderLensCovered, SessionScenarios.stopWhileCovered,
            SessionScenarios.resultsStopBackground, SessionScenarios.stopAndRecoverySpeech)) {
            val run = compare(script)
            if (script === SessionScenarios.backgroundAndBack) {
                val release = run.entries.filterIsInstance<TimelineEntry.State>().single { it.trace.holdReleased != null }
                check(release.atMs == 13850L)
            }
        }
    }
}
