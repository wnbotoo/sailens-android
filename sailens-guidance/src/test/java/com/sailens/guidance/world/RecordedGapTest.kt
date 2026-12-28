package com.sailens.guidance.world

import com.sailens.guidance.config.AnalysisConfig
import com.sailens.guidance.config.PerceptionConfig
import com.sailens.guidance.evaluation.SealedCaptures
import com.sailens.guidance.safety.BaselineQualification
import com.sailens.guidance.safety.GuidanceQualifier
import com.sailens.guidance.semantics.DefaultNavigationSemanticsProvider
import com.sailens.guidance.trace.capture.CaptureModes
import com.sailens.guidance.trace.capture.CaptureSchema
import com.sailens.guidance.trace.capture.CaptureSessionReader
import com.sailens.guidance.trace.capture.orThrow
import com.sailens.guidance.trace.regression.RegressionReplay
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW

/** Read only an explicit list of open captures. Never infer a world publication from a decision. */
class RecordedGapTest {
    @Test
    fun recordedTracksAndDecisions() {
        val list = System.getenv("SAILENS_OPEN_SESSIONS")
        assumeTrue("Optional recorded regression sessions", list != null)
        val output = File(checkNotNull(System.getenv("SAILENS_OPEN_RESULTS")))
        val paths = File(checkNotNull(list)).readLines().map(::File)
        check(paths.isNotEmpty() && paths.distinctBy { it.canonicalFile }.size == paths.size)
        val mismatches = mutableListOf<String>()
        for (directory in paths) {
            check(!SealedCaptures.isSealed(directory))
            val session = CaptureSessionReader.read(directory).orThrow()
            val manifest = session.manifest
            check(directory.name == manifest.sessionId && manifest.captureMode == CaptureModes.MODEL_REGRESSION)
            val block = checkNotNull(manifest.regression)
            val perception = CaptureSchema.json.decodeFromJsonElement(
                PerceptionConfig.serializer(), checkNotNull(block.perceptionConfig),
            )
            val analysis = CaptureSchema.json.decodeFromJsonElement(
                AnalysisConfig.serializer(), checkNotNull(block.analysisConfig),
            )
            val semantics = DefaultNavigationSemanticsProvider().semanticSegmentationSemantics()
            check(block.taxonomyId == null || block.taxonomyId == semantics.taxonomyId.value)
            val report = Files.newBufferedWriter(File(output, directory.name + ".tsv").toPath(), CREATE_NEW).use { log ->
                log.appendLine("seq\tcapture\tdecideMs\ttracks\tqualified\tevents\tsources")
                RegressionReplay(perception, analysis, semantics).replay(
                    frames = session.regressionFrames,
                    revokes = session.revokes,
                    classMap = { CaptureSessionReader.classMap(session, it) },
                    firstLostSeq = block.stats.firstLostSeq,
                    cutKept = session.cutKept,
                    heardAfterCut = session.heardAfterCut,
                    qualificationRecorded = block.qualificationRecorded,
                    onFrame = { record, result ->
                        val q = GuidanceQualifier.baseline(checkNotNull(result.snapshot), analysis)
                        // Match a surviving track to its actual last measurement, including after an empty run.
                        val sources = result.obstacles.joinToString("|") { track ->
                            val m = track.measurement
                            listOf(track.id, m?.frameSequence, m?.frameTimestampNanos, track.stableFrames)
                                .joinToString(",")
                        }
                        log.appendLine(listOf(record.seq, record.sensorTimestampNanos, result.decidedAt,
                            result.obstacles.size, q == BaselineQualification.Qualified, result.events.size, sources).joinToString("\t"))
                    },
                )
            }
            val whole = report.exact && report.stoppedAtLostSeq == null &&
                report.framesReplayed == session.regressionFrames.size && block.stats.framesLost == 0L
            Files.newBufferedWriter(File(output, directory.name + ".audit").toPath(), CREATE_NEW).use {
                it.appendLine("whole\tframes\tdecisions\tapproximate\tmismatch\twarnings")
                it.appendLine(listOf(whole, report.framesReplayed, report.decisions, report.approximateFrames.size,
                    report.firstMismatch?.seq, session.warnings.size).joinToString("\t"))
            }
            if (!whole) mismatches += directory.name + " " + report.firstMismatch
        }
        check(mismatches.isEmpty()) { mismatches }
    }
}
