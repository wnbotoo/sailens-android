package com.sailens.guidance.usecase.scene

import com.sailens.guidance.model.common.ObstacleCategory
import com.sailens.guidance.depth.DistanceFrame
import com.sailens.guidance.depth.DistanceEstimate
import com.sailens.core.frame.ImageFrame
import com.sailens.core.frame.ImagePixelFormat
import com.sailens.core.geometry.NormalizedRect
import com.sailens.core.log.LogService
import com.sailens.guidance.config.AnalysisConfig
import com.sailens.guidance.config.PerceptionConfig
import com.sailens.guidance.config.PipelinePerformanceBudget
import com.sailens.guidance.config.TraceRuntimeConfig
import com.sailens.guidance.model.common.DistanceLevel
import com.sailens.guidance.model.common.PerceptionProfile
import com.sailens.guidance.motion.NoOrientationSource
import com.sailens.guidance.motion.OrientationSource
import com.sailens.guidance.model.analysis.FrameQuality
import com.sailens.guidance.model.perception.ObstacleModelOutput
import com.sailens.guidance.model.perception.SegmentationMask
import com.sailens.guidance.model.perception.SegmentationOutput
import com.sailens.guidance.processor.analysis.ConnectivityChecker
import com.sailens.guidance.processor.analysis.CrossValidator
import com.sailens.guidance.processor.analysis.FrameQualityAnalyzer
import com.sailens.guidance.processor.analysis.GroundRecognitionAnalyzer
import com.sailens.guidance.processor.analysis.GroundTypeDetector
import com.sailens.guidance.processor.analysis.ObstacleOcclusionAnalyzer
import com.sailens.guidance.processor.analysis.RoadSafetyAnalyzer
import com.sailens.guidance.processor.analysis.SceneClassifier
import com.sailens.guidance.processor.decision.CooldownManager
import com.sailens.guidance.processor.decision.EventConflictResolver
import com.sailens.guidance.processor.decision.EventGenerator
import com.sailens.guidance.processor.decision.EventMerger
import com.sailens.guidance.processor.perception.ObstacleExtractor
import com.sailens.guidance.processor.perception.ObstacleTracker
import com.sailens.guidance.processor.perception.PerceptionProfileManager
import com.sailens.guidance.processor.perception.SegmentationAnalyzer
import com.sailens.guidance.repository.DepthRepository
import com.sailens.guidance.repository.DeviceSensorRepository
import com.sailens.guidance.repository.ObstacleProvider
import com.sailens.guidance.repository.PerceptionRepository
import com.sailens.guidance.semantics.CityscapesNavigationSemantics
import com.sailens.guidance.trace.NoOpTraceService
import com.sailens.guidance.depth.GroundContactDistanceConfig
import com.sailens.guidance.depth.geometry.DepthGeometryConfig
import com.sailens.guidance.depth.geometry.DepthGeometryLane
import com.sailens.guidance.depth.geometry.DepthGeometrySwitch
import com.sailens.guidance.depth.geometry.DepthModelCheck
import com.sailens.guidance.depth.geometry.ThermalStatusSource
import com.sailens.guidance.geometry.HeightSource
import com.sailens.guidance.geometry.PhoneGeometrySettings
import com.sailens.guidance.model.trace.DepthRunTrace
import com.sailens.guidance.model.trace.FrameTrace
import com.sailens.guidance.model.trace.SessionTraceMetadata
import com.sailens.guidance.model.trace.SessionTraceSummary
import com.sailens.runtime.accelerator.AcceleratorCoordinator
import com.sailens.guidance.safety.GuidanceCapability
import com.sailens.guidance.safety.GuidanceQualification
import com.sailens.guidance.safety.FrameFreshness
import com.sailens.guidance.safety.isStaleAt
import com.sailens.guidance.safety.isStaleFrame
import com.sailens.guidance.safety.traceLevel
import com.sailens.guidance.safety.traceReasons
import com.sailens.guidance.safety.visionFaults
import com.sailens.guidance.service.TraceService
import com.sailens.guidance.usecase.decision.DecideEventsUseCase
import com.sailens.guidance.usecase.perception.AnalyzeSceneUseCase
import com.sailens.guidance.usecase.perception.ProcessFrameUseCase
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * A session whose frames keep failing must end, so the shell can tell the user out loud. Before,
 * every failed frame was dropped and the session kept "running" -- producing no prompts at all.
 */
class StartSceneAnalysisFailureTest {

    @Test
    fun `a run of failed frames ends the session with a pipeline failure`() {
        val useCase = useCase(repository = ScriptedRepository(List(10) { false }), maxFailures = 3)

        try {
            runBlocking { useCase(frames(10), releaseFrame = {}, semanticMaskSnapshot = { false }).toList() }
            fail("the session should have ended")
        } catch (error: GuidancePipelineFailedException) {
            assertEquals(3, error.consecutiveFailures)
        }
    }

    @Test
    fun `isolated failures are dropped and the session carries on`() {
        // fail, fail, ok, fail, fail, ok: never three in a row.
        val script = listOf(false, false, true, false, false, true)
        val useCase = useCase(repository = ScriptedRepository(script), maxFailures = 3)

        val results = runBlocking {
            useCase(frames(script.size), releaseFrame = {}, semanticMaskSnapshot = { false }).toList()
        }

        assertEquals(2, results.size)
        assertTrue(results.all { it.sequenceNumber in setOf(3L, 6L) })
    }

    // Not a failure case, but this is where a whole session can be run end to end.
    @Test
    fun `the semantic mask leaves the pipeline only when asked for`() {
        val script = List(3) { true }

        val unasked = runBlocking {
            useCase(ScriptedRepository(script), maxFailures = 3)(frames(3), releaseFrame = {}, semanticMaskSnapshot = { false }).toList()
        }
        val asked = runBlocking {
            useCase(ScriptedRepository(script), maxFailures = 3)(frames(3), releaseFrame = {}, semanticMaskSnapshot = { true }).toList()
        }

        assertTrue(unasked.all { it.segmentationMask == null })
        assertEquals(3, asked.size)
        asked.forEach { result ->
            val mask = checkNotNull(result.segmentationMask)
            assertEquals(4, mask.width)
            assertTrue(mask.classMap.all { it == 0 })
        }
    }

    @Test
    fun `every frame goes back to its source once, after it has been processed`() {
        // ok, fail, ok: a processed frame, a failed one and one more processed frame.
        val events = mutableListOf<String>()
        val useCase = useCase(ScriptedRepository(listOf(true, false, true), events), maxFailures = 3)

        runBlocking {
            useCase(
                frames(3),
                releaseFrame = { events += "release ${it.sequenceNumber}" },
                semanticMaskSnapshot = { false },
            ).toList()
        }

        assertEquals(
            listOf("segment 1", "release 1", "segment 2", "release 2", "segment 3", "release 3"),
            events,
        )
    }

    @Test
    fun `the frame that ends the session is still given back`() {
        val released = mutableListOf<Long>()
        val useCase = useCase(ScriptedRepository(List(5) { false }), maxFailures = 2)

        try {
            runBlocking {
                useCase(
                    frames(5),
                    releaseFrame = { released += it.sequenceNumber },
                    semanticMaskSnapshot = { false },
                ).toList()
            }
            fail("the session should have ended")
        } catch (_: GuidancePipelineFailedException) {
        }

        assertEquals(listOf(1L, 2L), released)
    }

    @Test
    fun `the session holds the orientation sensors exactly while it runs, failure or not`() {
        val calls = mutableListOf<String>()
        val sensors = object : OrientationSource by NoOrientationSource {
            override fun start() { calls += "start" }
            override fun stop() { calls += "stop" }
        }

        runBlocking {
            useCase(ScriptedRepository(List(3) { true }), maxFailures = 3, orientation = sensors)(
                frames(3), releaseFrame = {}, semanticMaskSnapshot = { false },
            ).toList()
        }
        assertEquals(listOf("start", "stop"), calls)

        calls.clear()
        try {
            runBlocking {
                useCase(ScriptedRepository(List(5) { false }), maxFailures = 2, orientation = sensors)(
                    frames(5), releaseFrame = {}, semanticMaskSnapshot = { false },
                ).toList()
            }
            fail("the session should have ended")
        } catch (_: GuidancePipelineFailedException) {
        }
        assertEquals(listOf("start", "stop"), calls)
    }

    // Not a failure case either: the qualification and its trace fields, over a whole session.
    @Test
    fun `each frame carries its qualification, traced with the frame quality and the receipt-to-decision time`() {
        val traced = mutableListOf<FrameTrace>()
        val trace = object : TraceService by NoOpTraceService {
            override fun recordFrame(frameTrace: FrameTrace) {
                traced += frameTrace
            }
        }
        // Flat frames read as a covered lens: classified at once, debounced after a few frames.
        val received = 900_000_000L
        val results = runBlocking {
            useCase(ScriptedRepository(List(10) { true }), maxFailures = 3, trace = trace)(
                frames(10, receivedAt = { seq -> if (seq % 2L == 0L) received else 0L }),
                releaseFrame = {},
                semanticMaskSnapshot = { false },
            ).toList()
        }

        assertEquals(10, traced.size)
        val levels = results.map { it.qualification.baseline.traceLevel }
        assertTrue("$levels", "qualified" in levels && "unqualified" in levels)
        results.zip(traced).forEach { (result, frame) ->
            assertEquals(result.visionFaults, result.qualification.baseline.visionFaults())
            assertEquals(result.qualification.baseline.traceLevel, frame.qualification)
            assertEquals(result.qualification.baseline.traceReasons, frame.qualificationReasons)
            assertEquals("obstructed", frame.frameQualityClassified)
            assertEquals(result.visionFaults.frameQuality.name.lowercase(), frame.frameQuality)
            assertEquals(GuidanceCapability.entries.map { it.name.lowercase() }.toSet(), frame.capabilities.keys)
            // Received at 900 ms by the elapsed clock, decided at its 1 000 ms; unknown when the source did not say.
            if (frame.sequenceNumber % 2L == 0L) {
                assertEquals(100.0, frame.receiptToDecisionMs!!, 1e-9)
            } else {
                assertNull(frame.receiptToDecisionMs)
            }
        }
    }

    @Test
    fun `old captures bypass perception even with fresh receipts while comparable fresh and unknown stamps are processed`() {
        val now = 10_000_000_000L
        val atLimit = now - FrameFreshness.MAX_CAPTURE_AGE_NANOS
        val capturedAt = listOf(atLimit) + List(6) { atLimit - 1 } + listOf(null, now + 1, now - 80_000_000)
        val calls = mutableListOf<String>()
        val traced = mutableListOf<FrameTrace>()
        val trace = object : TraceService by NoOpTraceService {
            override fun recordFrame(frameTrace: FrameTrace) { traced += frameTrace }
        }
        val results = runBlocking {
            useCase(ScriptedRepository(List(4) { true }, calls), maxFailures = 3, trace = trace, elapsedRealtimeNanos = { now })(
                frames(capturedAt.size, receivedAt = { now - 1_000_000 }).map { frame ->
                    val capture = capturedAt[frame.sequenceNumber.toInt() - 1]
                    frame.copy(timestamp = capture ?: frame.timestamp, capturedElapsedRealtimeNanos = capture)
                },
                releaseFrame = { calls += "release ${it.sequenceNumber}" },
                semanticMaskSnapshot = { false },
            ).toList()
        }

        val analyzed = listOf(1L, 8L, 9L, 10L)
        assertEquals(analyzed.map { "segment $it" }, calls.filter { it.startsWith("segment") })
        assertEquals((1..10).map { "release $it" }, calls.filter { it.startsWith("release") })
        assertEquals((1L..10L).toList(), results.map { it.sequenceNumber })
        assertEquals((2L..7L).toList(), results.filter { it.qualification.baseline.isStaleFrame }.map { it.sequenceNumber })
        assertTrue(results.subList(1, 7).all { it.events.isEmpty() && it.passableMask == null && it.isStaleAt(now) })
        assertEquals(analyzed, traced.map { it.sequenceNumber })
        assertEquals(listOf(500.0, null, null, 80.0), traced.map { it.captureAgeAtAnalysisMs })
        assertTrue("expired only in the queue", !results.first().isStaleAt(now) && results.first().isStaleAt(now + 1))
        assertEquals("stale frames did not advance the lens debounce", FrameQuality.OK, results.last().visionFaults.frameQuality)
    }

    @Test
    fun `stale frame summaries report peaks at recovery and cancellation with the suspend offset`() {
        val nowNanos = 10_000_000_000L
        val ageMs = listOf(2_067L, 2_300L, 80L, 600L, 950L)
        val warnings = mutableListOf<Map<String, Any>>()
        val summaries = mutableListOf<Map<String, Any>>()
        val logger = object : LogService by SilentLog {
            override fun warning(tag: String, message: String, data: Map<String, Any>?, throwable: Throwable?) {
                if (message == "Camera frame too old for analysis") warnings += checkNotNull(data)
            }

            override fun info(tag: String, message: String, data: Map<String, Any>?) {
                if (message == "Stale camera frames rejected before analysis") summaries += checkNotNull(data)
            }
        }
        val source = flow {
            emitAll(frames(ageMs.size, receivedAt = { nowNanos - 1_000_000 }).map { frame ->
                val capture = nowNanos - ageMs[frame.sequenceNumber.toInt() - 1] * 1_000_000L
                frame.copy(timestamp = capture, capturedElapsedRealtimeNanos = capture)
            })
            awaitCancellation()
        }
        val results = runBlocking {
            useCase(
                ScriptedRepository(listOf(true)),
                maxFailures = 3,
                elapsedRealtimeNanos = { nowNanos },
                uptimeMillis = { 8_000L },
                logService = logger,
            )(source, releaseFrame = {}, semanticMaskSnapshot = { false }).take(ageMs.size).toList()
        }

        assertEquals(listOf(true, true, false, true, true), results.map { it.qualification.baseline.isStaleFrame })
        assertEquals(listOf(1L, 4L), warnings.map { it["sequenceNumber"] })
        assertEquals(listOf(2_067.0, 600.0), warnings.map { it["captureAgeMs"] })
        assertEquals(listOf(2L, 2L), summaries.map { it["rejectedFrames"] })
        assertEquals(listOf(2_300.0, 950.0), summaries.map { it["maxCaptureAgeMs"] })
        assertTrue((warnings + summaries).all { it["elapsedMinusUptimeMs"] == 2_000L })
        assertEquals(1, (warnings + summaries).map { checkNotNull(it["sessionId"]) }.toSet().size)
    }

    @Test
    fun `the optional inputs change the capabilities, never the baseline`() {
        fun run(orientation: OrientationSource, groundContact: Boolean, phone: PhoneGeometrySettings): List<GuidanceQualification> = runBlocking {
            useCase(
                ScriptedRepository(List(8) { true }),
                maxFailures = 3,
                orientation = orientation,
                groundContact = GroundContactDistanceConfig(enabled = groundContact),
                phone = phone,
            )(frames(8), releaseFrame = {}, semanticMaskSnapshot = { false }).toList().map { it.qualification }
        }

        val turning = object : OrientationSource by NoOrientationSource {}
        val runs = listOf(NoOrientationSource, turning).flatMap { orientation ->
            listOf(true, false).flatMap { groundContact ->
                listOf(PhoneGeometrySettings.DEFAULT, PhoneGeometrySettings(1.15f, HeightSource.PRESET)).map { phone ->
                    run(orientation, groundContact, phone)
                }
            }
        }
        val baselines = runs.map { qualifications -> qualifications.map { it.baseline } }
        assertTrue(baselines.all { it == baselines.first() })
        assertTrue("the inputs did change something", runs.map { q -> q.map { it.capabilities } }.distinct().size > 1)
    }

    @Test
    fun `the depth session closes before the trace does, so its closing record is in the trace`() {
        val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
        val trace = object : TraceService by NoOpTraceService {
            override fun startSession(metadata: SessionTraceMetadata) {
                calls += "start"
            }

            override fun recordDepthRun(record: DepthRunTrace): Boolean {
                calls += "depth ${record.outcome}"
                return true
            }

            override fun finishSession(summary: SessionTraceSummary) {
                calls += "finish"
            }
        }
        val lane = DepthGeometryLane(
            producerFactory = { error("no model, no producer") },
            modelCheck = DepthModelCheck.None,
            coordinator = AcceleratorCoordinator(),
            thermal = ThermalStatusSource.None,
            traceService = trace,
            config = DepthGeometryConfig(),
            logService = SilentLog,
        )
        val results = runBlocking {
            useCase(ScriptedRepository(List(3) { true }), maxFailures = 3, trace = trace, depthLane = lane)(
                frames(3),
                releaseFrame = {},
                semanticMaskSnapshot = { false },
                depthFrames = { emptyFlow() },
            ).toList()
        }
        assertEquals(3, results.size)
        assertEquals(listOf("start", "depth ${DepthRunTrace.CLOSED}", "finish"), calls)
    }

    private fun useCase(
        repository: PerceptionRepository,
        maxFailures: Int,
        orientation: OrientationSource = NoOrientationSource,
        trace: TraceService = NoOpTraceService,
        groundContact: GroundContactDistanceConfig = GroundContactDistanceConfig(),
        phone: PhoneGeometrySettings = PhoneGeometrySettings.DEFAULT,
        depthLane: DepthGeometryLane? = null,
        elapsedRealtimeNanos: () -> Long = { 1_000_000_000L },
        uptimeMillis: () -> Long = { elapsedRealtimeNanos() / 1_000_000L },
        logService: LogService = SilentLog,
    ): StartSceneAnalysisUseCase {
        val perceptionConfig = PerceptionConfig(profile = PerceptionProfile.BASIC, groundContact = groundContact)
        val analysisConfig = AnalysisConfig()
        val semantics = CityscapesNavigationSemantics
        val cooldown = CooldownManager()
        return StartSceneAnalysisUseCase(
            profileManager = PerceptionProfileManager(perceptionConfig),
            perceptionRepository = repository,
            realtimeObstacleProvider = NoObstacles,
            processFrameUseCase = ProcessFrameUseCase(
                profileManager = PerceptionProfileManager(perceptionConfig),
                perceptionRepository = repository,
                realtimeObstacleProvider = NoObstacles,
                depthRepository = object : DepthRepository {
                    override fun estimateDistance(boundingBox: NormalizedRect, category: ObstacleCategory, frame: DistanceFrame) =
                        DistanceEstimate.today(DistanceLevel.FAR)
                },
                segmentationAnalyzer = SegmentationAnalyzer(analysisConfig, semantics),
                obstacleExtractor = ObstacleExtractor(perceptionConfig, semantics),
                obstacleTracker = ObstacleTracker(perceptionConfig),
                clock = { 1_000L },
            ),
            analyzeSceneUseCase = AnalyzeSceneUseCase(
                connectivityChecker = ConnectivityChecker(analysisConfig),
                roadSafetyAnalyzer = RoadSafetyAnalyzer(analysisConfig, semantics),
                groundTypeDetector = GroundTypeDetector(analysisConfig),
                sceneClassifier = SceneClassifier(analysisConfig),
                crossValidator = CrossValidator(analysisConfig),
                obstacleOcclusionAnalyzer = ObstacleOcclusionAnalyzer(perceptionConfig),
                groundRecognitionAnalyzer = GroundRecognitionAnalyzer(
                    analysisConfig,
                    semantics,
                    clock = { 1_000L },
                ),
            ),
            decideEventsUseCase = DecideEventsUseCase(
                eventGenerator = EventGenerator(analysisConfig),
                conflictResolver = EventConflictResolver(),
                eventMerger = EventMerger(),
                cooldownManager = cooldown,
                deviceSensorRepository = StillSensors,
                clock = { 1_000L },
            ),
            frameQualityAnalyzer = FrameQualityAnalyzer(),
            logService = logService,
            traceService = trace,
            traceRuntimeConfig = TraceRuntimeConfig(enabled = trace !== NoOpTraceService),
            pipelineBudget = PipelinePerformanceBudget(maxConsecutiveFrameFailures = maxFailures),
            orientationSource = orientation,
            phoneGeometry = { phone },
            depthLane = depthLane,
            depthSwitch = DepthGeometrySwitch(initial = depthLane != null),
            elapsedRealtimeNanos = elapsedRealtimeNanos,
            uptimeMillis = uptimeMillis,
        )
    }

    private fun frames(count: Int, receivedAt: (Long) -> Long = { 0L }) = (1..count).map { index ->
        ImageFrame(
            width = 4,
            height = 4,
            pixelBytes = ByteArray(4 * 4 * 4) { 100 },
            pixelFormat = ImagePixelFormat.RGBA_8888,
            timestamp = index * 33_000_000L,
            rotationDegrees = 0,
            sequenceNumber = index.toLong(),
            receivedElapsedRealtimeNanos = receivedAt(index.toLong()),
        )
    }.asFlow()

    /** Succeeds or fails per call, in order. */
    private class ScriptedRepository(
        private val script: List<Boolean>,
        private val events: MutableList<String>? = null,
    ) : PerceptionRepository {
        private var call = 0
        override val isInitialized: Boolean = true
        override suspend fun initialize() = Unit
        override suspend fun segment(frame: ImageFrame): Result<SegmentationOutput> {
            events?.add("segment ${frame.sequenceNumber}")
            val ok = script.getOrElse(call++) { true }
            if (!ok) return Result.failure(IllegalStateException("GPU delegate lost"))
            return Result.success(
                SegmentationOutput(
                    mask = SegmentationMask(width = 4, height = 4, classMap = IntArray(16)),
                    preprocessTimeMs = 1,
                    inferenceTimeMs = 1,
                    postprocessTimeMs = 1,
                )
            )
        }
        override suspend fun release() = Unit
    }

    private object NoObstacles : ObstacleProvider {
        override val isInitialized: Boolean = true
        override suspend fun initialize() = Unit
        override suspend fun detect(frame: ImageFrame) = ObstacleModelOutput(detections = emptyList())
        override fun release() = Unit
    }

    private object StillSensors : DeviceSensorRepository {
        override val deviceRotation: StateFlow<Int> = MutableStateFlow(0)
        override val deviceRotationValue: Int = 0
        override val deviceRotationDegree: Int = 0
        override val isStationary: StateFlow<Boolean> = MutableStateFlow(false)
        override fun startObserving() = Unit
        override fun stopObserving() = Unit
    }

    private object SilentLog : LogService {
        override fun debug(tag: String, message: String, data: Map<String, Any>?) = Unit
        override fun info(tag: String, message: String, data: Map<String, Any>?) = Unit
        override fun warning(tag: String, message: String, data: Map<String, Any>?, throwable: Throwable?) = Unit
        override fun error(tag: String, message: String, throwable: Throwable?) = Unit
    }
}
