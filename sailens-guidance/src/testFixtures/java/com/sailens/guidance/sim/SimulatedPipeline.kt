package com.sailens.guidance.sim

import com.sailens.core.frame.FrameSourceGeometry
import com.sailens.core.frame.ImageFrame
import com.sailens.core.frame.ImagePixelFormat
import com.sailens.core.frame.Yuv420FrameData
import com.sailens.core.frame.YuvPlaneData
import com.sailens.core.log.LogService
import com.sailens.guidance.config.AnalysisConfig
import com.sailens.guidance.config.PerceptionConfig
import com.sailens.guidance.config.PipelinePerformanceBudget
import com.sailens.guidance.config.TraceRuntimeConfig
import com.sailens.guidance.depth.DefaultDepthRepository
import com.sailens.guidance.depth.GroundContactDistanceEstimator
import com.sailens.guidance.depth.ImagePositionDepthEstimator
import com.sailens.guidance.depth.geometry.DepthEvidenceRecorder
import com.sailens.guidance.depth.geometry.DepthGeometryConfig
import com.sailens.guidance.depth.geometry.DepthGeometryLane
import com.sailens.guidance.depth.geometry.DepthGeometrySwitch
import com.sailens.guidance.depth.geometry.DepthModelCheckResult
import com.sailens.guidance.depth.geometry.DepthPreparedInput
import com.sailens.guidance.depth.geometry.DepthProducer
import com.sailens.guidance.depth.geometry.DepthSourceUnavailable
import com.sailens.guidance.depth.geometry.ThermalLevel
import com.sailens.guidance.geometry.CameraFactsSource
import com.sailens.guidance.geometry.GroundFitter
import com.sailens.guidance.geometry.PhoneGeometrySettings
import com.sailens.guidance.geometry.SensorSample
import com.sailens.guidance.geometry.Vec3
import com.sailens.guidance.geometry.toCameraFacts
import com.sailens.guidance.model.common.ObstacleProviderType
import com.sailens.guidance.model.common.PerceptionProfile
import com.sailens.guidance.model.perception.ObstacleDetection
import com.sailens.guidance.model.perception.ObstacleModelOutput
import com.sailens.guidance.model.perception.SegmentationMask
import com.sailens.guidance.model.perception.SegmentationOutput
import com.sailens.guidance.motion.MotionTracker
import com.sailens.guidance.motion.OrientationSource
import com.sailens.guidance.processor.analysis.ConnectivityChecker
import com.sailens.guidance.processor.analysis.CrossValidator
import com.sailens.guidance.processor.analysis.FrameQualityAnalyzer
import com.sailens.guidance.processor.analysis.GroundRecognitionAnalyzer
import com.sailens.guidance.processor.analysis.GroundTypeDetector
import com.sailens.guidance.processor.analysis.KotlinConnectivityStatsExtractor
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
import com.sailens.guidance.repository.DeviceSensorRepository
import com.sailens.guidance.repository.ObstacleProvider
import com.sailens.guidance.repository.PerceptionRepository
import com.sailens.guidance.semantics.CityscapesNavigationSemantics
import com.sailens.guidance.trace.NoOpTraceService
import com.sailens.guidance.usecase.decision.DecideEventsUseCase
import com.sailens.guidance.usecase.perception.AnalyzeSceneUseCase
import com.sailens.guidance.usecase.perception.ProcessFrameUseCase
import com.sailens.guidance.usecase.scene.StartSceneAnalysisUseCase
import com.sailens.guidance.usecase.scene.StopSceneAnalysisUseCase
import com.sailens.core.runtime.MlRuntimeInfo
import com.sailens.runtime.InputPreprocessCache
import com.sailens.runtime.accelerator.AcceleratorCoordinator
import com.sailens.vision.depth.DepthInputTransform
import com.sailens.vision.depth.DepthMap
import com.sailens.vision.depth.DepthRun
import com.sailens.vision.depth.DepthSourceMapping
import com.sailens.vision.depth.DepthTimes
import com.sailens.vision.depth.DisparityMap
import com.sailens.vision.depth.MeasurementKey
import com.sailens.vision.depth.MetricDepthMap
import com.sailens.vision.depth.ResizePolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import com.sailens.guidance.world.LocalWorldModelBuilder
import kotlin.math.abs
import kotlin.random.Random

/**
 * The real Guidance pipeline for one [scenario], wired as `DomainBindingsModule` wires the app
 * (docs/geometry.md §7): `StartSceneAnalysisUseCase` and everything below it, with fakes only at the
 * model boundary, a clock and a stationary flag that the caller moves, and the processors and
 * [cooldownManager] held here, so a caller can also stop the session with [stop] and report back to
 * the same cooldown.
 *
 * Two substitutions, both because the native libraries are arm64-only and this runs on the JVM:
 * - connectivity uses the Kotlin fallback, not `NativeConnectivityStatsExtractor`. The two are known
 *   to differ on a narrowing corridor (the native kernel skips the perspective width scaling), so
 *   blockage, width and flood figures are the fallback's, not the shipped kernel's;
 * - semantic stats are computed by the Kotlin extractor from the class map, where the device gets
 *   them from the fused native postprocess.
 *
 * The models report what [render] makes of each frame's pose and world (or the frame's own
 * [ScenarioFrame.semWorld] / [ScenarioFrame.detWorld]); frames are rendered here, up front, once per
 * distinct view. A frame frozen on an earlier one gets that frame's picture. [ScenarioFrame.semFails]
 * and [ScenarioFrame.detFails] make the model fail when it runs on that frame.
 *
 * @param semanticInit holds the segmentation model's initialisation; null: initialised from the start,
 *   so the pipeline never initialises it.
 * @param detectionInit the same for the detector.
 * @param renders keeps the rendering of the last scenario across pipelines, for a test that runs one scenario many
 *   times in a row; null: this pipeline renders its own.
 * @param depth a depth model for the depth lane (docs/geometry.md §6), run through the real lane and ground fit; null:
 *   no lane, as in a host that has none. The lane sees every frame the segmentation model is given, as a second
 *   subscription to the camera would, on its own threads and at its own pace: nothing waits for it.
 */
class SimulatedPipeline(
    val scenario: Scenario,
    analysisConfig: AnalysisConfig = AnalysisConfig(),
    // What the app's standard runtime profile runs: sem + det, every frame.
    perceptionConfig: PerceptionConfig = PerceptionConfig.forProfile(
        profile = PerceptionProfile.DEFAULT,
        realtimeObstacleProviderType = ObstacleProviderType.DETECTION_MODEL,
    ),
    /** The phone settings the user would have set; the scenario's pose is the truth they approximate. */
    phoneGeometry: () -> PhoneGeometrySettings = { PhoneGeometrySettings.DEFAULT },
    semanticInit: ModelInitGate? = null,
    detectionInit: ModelInitGate? = null,
    renders: ScenarioRenders? = null,
    val depth: SimulatedDepthModel? = null,
    /** The lane's fitter for each depth session; the lane's own default unless a test watches it. */
    depthFitter: () -> GroundFitter = { GroundFitter() },
    /** The lane's depth evidence recorder; none unless a test watches the runs. */
    depthEvidence: DepthEvidenceRecorder = DepthEvidenceRecorder.None,
    withLocalWorld: Boolean = false,
    preprocessCache: InputPreprocessCache? = null,
    private val gapCheck: SimulatedGapCheck? = null,
) {
    private val semantics = CityscapesNavigationSemantics

    /** The pipeline's monotonic clock; it starts at [Scenario.CLOCK_START_MS]. */
    val clock = SimulatedClock(Scenario.CLOCK_START_MS)
    private val cameraFacts = scenario.facts(0).camera.toCameraFacts()
    val world = if (withLocalWorld) SimulatedWorldAnalysis(scenario.camera, cameraFacts) { clock() * 1_000_000L } else null

    /** What the device's motion sensors say. */
    val stationary = MutableStateFlow(false)

    /** The scenario frame whose gravity the device's sensors report. */
    @Volatile
    var currentIndex: Int = 0

    /** The frame each frame's picture comes from: its own, or the one it is frozen on. */
    private val contentIndex = IntArray(scenario.frames.size).also { content ->
        scenario.frames.forEachIndexed { index, frame ->
            val delivery = frame.delivery
            content[index] = if (delivery is FrameDelivery.Frozen) content[delivery.fromIndex] else index
        }
    }
    private val classMaps: Array<IntArray?>
    private val detections: Array<List<ObstacleDetection>?>

    init {
        val rendered = (renders ?: ScenarioRenders()).of(scenario, contentIndex)
        classMaps = rendered.first
        detections = rendered.second
    }

    private val failedFrames = ConcurrentHashMap.newKeySet<Long>()

    /** Whether frame [sequenceNumber] failed in a model, so the pipeline dropped it. */
    fun failed(sequenceNumber: Long): Boolean = sequenceNumber in failedFrames

    private fun indexOf(frame: ImageFrame) = (frame.sequenceNumber - 1).toInt()

    /** The segmentation model. */
    val segmentation = SimulatedSegmentation(semanticInit)

    /** The detector. */
    val detector = SimulatedDetector(detectionInit)

    inner class SimulatedSegmentation internal constructor(private val gate: ModelInitGate?) : PerceptionRepository {
        /** How many times the pipeline asked it to initialise. */
        val initializations = AtomicInteger()

        /** How many times the pipeline released it. */
        val releases = AtomicInteger()
        override val isInitialized: Boolean get() = gate?.initialized ?: true
        override suspend fun initialize() {
            initializations.incrementAndGet()
            gate?.await()
        }
        override suspend fun release() {
            releases.incrementAndGet()
        }
        override suspend fun segment(frame: ImageFrame): Result<SegmentationOutput> {
            if (depth != null && frame.sequenceNumber !in depth.omittedDeliveries) depthChannel.trySend(frame)
            val index = indexOf(frame)
            if (scenario.frames[index].semFails) {
                failedFrames += frame.sequenceNumber
                return Result.failure(SimulatedModelFailure("segmentation", frame.sequenceNumber))
            }
            val ids = checkNotNull(classMaps[index]) { "frame ${frame.sequenceNumber} was not rendered" }
            gapCheck?.segmented(frame, world?.semanticMapping(frame) != null)
            return Result.success(SegmentationOutput(
                SegmentationMask(scenario.camera.mapWidth, scenario.camera.mapHeight, ids.copyOf()), 0, 0, 0,
                imageMapping = world?.semanticMapping(frame),
            ))
        }
    }

    inner class SimulatedDetector internal constructor(private val gate: ModelInitGate?) : ObstacleProvider {
        /** How many times the pipeline asked it to initialise. */
        val initializations = AtomicInteger()

        /** How many times the pipeline released it. */
        val releases = AtomicInteger()
        override val isInitialized: Boolean get() = gate?.initialized ?: true
        override suspend fun initialize() {
            initializations.incrementAndGet()
            gate?.await()
        }
        override fun release() {
            releases.incrementAndGet()
        }
        override suspend fun detect(frame: ImageFrame): ObstacleModelOutput {
            val index = indexOf(frame)
            if (scenario.frames[index].detFails) {
                failedFrames += frame.sequenceNumber
                throw SimulatedModelFailure("detection", frame.sequenceNumber)
            }
            gapCheck?.detected(frame, world?.detectionMapping(frame) != null)
            return ObstacleModelOutput(
                checkNotNull(detections[index]) { "frame ${frame.sequenceNumber} was not rendered" },
                imageMapping = world?.detectionMapping(frame),
            )
        }
    }

    private val orientation = object : OrientationSource {
        private val noRotation = MotionTracker()
        override fun start() = Unit
        override fun stop() = Unit
        override fun gravityNear(timeNanos: Long) = scenario.facts(currentIndex).gravity
            .minByOrNull { abs(it.timestampNanos - timeNanos) }
            ?.let { SensorSample(it.timestampNanos, Vec3(it.values[0], it.values[1], it.values[2])) }
        // Scenarios carry no rotation vector yet.
        override fun motionState(atNanos: Long, isStationary: Boolean) = noRotation.state(atNanos, isStationary)
    }

    private val sensors = object : DeviceSensorRepository {
        override val deviceRotation: StateFlow<Int> = MutableStateFlow(0)
        override val deviceRotationValue = 0
        override val deviceRotationDegree = 0
        override val isStationary: StateFlow<Boolean> = stationary
        override fun startObserving() = Unit
        override fun stopObserving() = Unit
    }

    val profiles = PerceptionProfileManager(perceptionConfig)
    val segmentationAnalyzer = SegmentationAnalyzer(analysisConfig, semantics)
    val obstacleTracker = ObstacleTracker(perceptionConfig)
    val processFrame = ProcessFrameUseCase(
        profileManager = profiles,
        perceptionRepository = segmentation,
        realtimeObstacleProvider = detector,
        depthRepository = DefaultDepthRepository(ImagePositionDepthEstimator(), GroundContactDistanceEstimator(semantics)),
        segmentationAnalyzer = segmentationAnalyzer,
        obstacleExtractor = ObstacleExtractor(perceptionConfig, semantics),
        obstacleTracker = obstacleTracker,
        clock = clock,
    )
    val connectivityChecker = ConnectivityChecker(analysisConfig, KotlinConnectivityStatsExtractor(analysisConfig))
    val roadSafetyAnalyzer = RoadSafetyAnalyzer(analysisConfig, semantics)
    val groundTypeDetector = GroundTypeDetector(analysisConfig)
    val sceneClassifier = SceneClassifier(analysisConfig)
    val groundRecognitionAnalyzer = GroundRecognitionAnalyzer(analysisConfig, semantics, clock)
    val analyze = AnalyzeSceneUseCase(
        connectivityChecker = connectivityChecker,
        roadSafetyAnalyzer = roadSafetyAnalyzer,
        groundTypeDetector = groundTypeDetector,
        sceneClassifier = sceneClassifier,
        crossValidator = CrossValidator(analysisConfig),
        obstacleOcclusionAnalyzer = ObstacleOcclusionAnalyzer(perceptionConfig),
        groundRecognitionAnalyzer = groundRecognitionAnalyzer,
    )
    val cooldownManager = analysisConfig.detFirst.let {
        CooldownManager(
            proximityEscalation = it.proximityEscalation,
            retryInterrupted = it.retryInterrupted,
            metricOnlyRepeatMs = it.metricGate?.metricOnlyRepeatMs ?: 6_000L,
        )
    }
    val decide = DecideEventsUseCase(
        EventGenerator(analysisConfig),
        EventConflictResolver(analysisConfig.detFirst.keepBlockedWithObstacle),
        EventMerger(),
        cooldownManager,
        sensors,
        clock,
    )
    val frameQualityAnalyzer = FrameQualityAnalyzer()

    private val depthChannel = Channel<ImageFrame>(Channel.CONFLATED)

    /** The depth lane's frames, for `StartSceneAnalysisUseCase`'s `depthFrames`; null without [depth]. */
    val depthFrames: ((Long) -> Flow<ImageFrame>)? = depth?.let { { _ -> depthChannel.receiveAsFlow() } }

    /** Every depth producer the lane built, in order: one per session that got past its model check. */
    val depthRunners: MutableList<SimulatedDepthSource> = java.util.Collections.synchronizedList(mutableListOf())

    /** The depth lane, wired as `GuidanceModule` wires it; null without [depth]. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val depthLane: DepthGeometryLane? = depth?.let { model ->
        DepthGeometryLane(
            producerFactory = {
                (model.metric?.let { SimulatedMetricDepthProducer(model, it) } ?: SimulatedDepthRunner(model)).also { depthRunners += it }
            },
            modelCheck = {
                if (model.checkThrows) throw IllegalStateException("simulated depth model check failure")
                DepthModelCheckResult.Compatible
            },
            coordinator = AcceleratorCoordinator(),
            thermal = { model.thermal },
            traceService = NoOpTraceService,
            config = DepthGeometryConfig(),
            logService = SilentLog,
            fitterFactory = depthFitter,
            elapsedMs = clock,
            threadCpuNanos = { -1L },
            // In the world counterfactual, finish a due depth run before advancing the test clock.
            laneDispatcher = if (withLocalWorld) Dispatchers.Unconfined else Dispatchers.Default.limitedParallelism(1),
            fitDispatcher = if (withLocalWorld) Dispatchers.Unconfined else Dispatchers.Default.limitedParallelism(1),
            evidence = depthEvidence,
        )
    }

    /** A depth source of the simulator's, counting its runs. */
    abstract inner class SimulatedDepthSource : DepthProducer {
        /** Runs that reached the source. */
        val inferences = AtomicInteger()
    }

    /**
     * The depth model for [depth]: the disparity [renderDisparity] gives each frame's own pose and world, `a/Z + b`,
     * at the model's size and with the letterbox the contract fixes.
     */
    inner class SimulatedDepthRunner internal constructor(private val model: SimulatedDepthModel) : SimulatedDepthSource() {
        override val needsAccelerator: Boolean get() = true

        override suspend fun initialize() {
            if (model.initFails) throw UnsatisfiedLinkError("simulated depth model initialization failure")
        }

        override suspend fun prepare(frame: ImageFrame): DepthPreparedInput {
            val rotated = frame.rotationDegrees == 90 || frame.rotationDegrees == 270
            val transform = DepthInputTransform.create(
                if (rotated) frame.height else frame.width,
                if (rotated) frame.width else frame.height,
                model.width,
                model.height,
                ResizePolicy.PAD_KEEP_ASPECT,
            )
            return DepthPreparedInput(transform, detail = null, preprocessMs = 0, payload = Prepared(contentIndex[indexOf(frame)], frame.timestamp))
        }

        private inner class Prepared(val content: Int, val timestampNanos: Long)

        override suspend fun infer(input: DepthPreparedInput): DepthRun<DepthMap> {
            inferences.incrementAndGet()
            val prepared = input.payload as Prepared
            val content = scenario.frames[prepared.content]
            val t = input.transform
            var values = renderDisparity(
                scenario.camera, content.pose, content.world, model.width, model.height, t.analysisWidth, t.analysisHeight,
                { x, y -> t.toAnalysisX(x) to t.toAnalysisY(y) },
            )
            // A model that outputs depth: Z = a / (d - b), the sky capped far away.
            if (model.inverted) values = FloatArray(values.size) { i -> if (values[i] > 0.2001f) (10f / (values[i] - 0.2f)).coerceAtMost(200f) else 200f }
            return DepthRun(
                DisparityMap(model.width, model.height, values, t, DepthTimes.ofFrame(prepared.timestampNanos)), nonFiniteCount = 0, detail = null, preprocessMs = 0,
                inferenceMs = 0, outputReadMs = 0, runtimeInfo = MlRuntimeInfo("simulated", "simulated", "simulated", "kotlin_ground_fit"),
                shapeLabel = "1x3x${model.height}x${model.width}>1x${model.height}x${model.width}",
            )
        }

        override suspend fun release() = Unit
    }

    /**
     * The metric source for [depth] ([SimulatedDepthModel.metric]): Z from [renderMetricDepth] for each frame's own pose
     * and world on its depth image, turned upright and placed by the mapping it reports, with its faults. It does not
     * use the accelerator. A mapping that is not a scale per axis and an offset makes it refuse itself at initialization.
     */
    inner class SimulatedMetricDepthProducer internal constructor(
        private val model: SimulatedDepthModel,
        private val source: SimulatedMetricDepth,
    ) : SimulatedDepthSource() {
        override val needsAccelerator: Boolean get() = false

        private var mapped: DepthSourceMapping.Result.Mapped? = null
        private var measurement: Measurement? = null

        private inner class Measurement(val bucket: Int, val pose: Pose, val map: MetricDepthMap)

        override suspend fun initialize() {
            if (model.initFails) throw UnsatisfiedLinkError("simulated depth source initialization failure")
            measurement = null
            val camera = scenario.camera
            mapped = when (val result = DepthSourceMapping.map(source.width, source.height, camera.bufferWidth, camera.bufferHeight, camera.sensorOrientation, source.toBuffer)) {
                is DepthSourceMapping.Result.Mapped -> result
                is DepthSourceMapping.Result.Refused -> throw DepthSourceUnavailable(DepthSourceUnavailable.MAPPING)
            }
        }

        private inner class Prepared(val index: Int, val content: Int, val timestampNanos: Long)

        override suspend fun prepare(frame: ImageFrame): DepthPreparedInput {
            val index = indexOf(frame)
            return DepthPreparedInput(checkNotNull(mapped).transform, detail = null, preprocessMs = 0, payload = Prepared(index, contentIndex[index], frame.timestamp))
        }

        override suspend fun infer(input: DepthPreparedInput): DepthRun<DepthMap> {
            inferences.incrementAndGet()
            if (source.fails) throw IllegalStateException("simulated metric depth failure")
            val prepared = input.payload as Prepared
            val content = scenario.frames[prepared.content]
            val bucket = prepared.index / source.holdFrames
            val cached = measurement?.takeIf { it.bucket == bucket } ?: measure(prepared, bucket).also { measurement = it }
            val times = cached.map.times.copy(viewTimeNanos = prepared.timestampNanos + source.viewOffsetNanos)
            var output = reprojectMetricDepth(scenario.camera, cached.map, cached.pose, content.pose, times)
            if (source.emptyFrom?.let { prepared.index >= it } == true) {
                output = MetricDepthMap(output.width, output.height, FloatArray(output.width * output.height) { Float.NaN }, null, source.minConfidence, output.transform, times)
            }
            return DepthRun(
                output, nonFiniteCount = 0, detail = null, preprocessMs = 0, inferenceMs = 0, outputReadMs = 0,
                runtimeInfo = MlRuntimeInfo("simulated_metric", "none", "none", "kotlin_ground_fit"), shapeLabel = "metric ${output.width}x${output.height}",
            )
        }

        private fun measure(prepared: Prepared, bucket: Int): Measurement {
            val content = scenario.frames[prepared.content]
            val map = checkNotNull(mapped)
            val t = map.transform
            val w = map.uprightWidth
            val h = map.uprightHeight
            val classes = IntArray(w * h)
            val depth = renderMetricDepth(
                scenario.camera, content.pose, content.world, w, h, t.analysisWidth, t.analysisHeight,
                { x, y -> t.toAnalysisX(x) to t.toAnalysisY(y) }, source.noise, source.seed + prepared.content, classes,
            )
            for (i in depth.indices) {
                var z = depth[i].toDouble() * source.scale + source.offsetM
                source.quantizeM?.let { step -> z = Math.round(z / step) * step }
                depth[i] = z.toFloat()
            }
            val measured = if (source.mixedEdges) mixEdges(depth, w, h) else depth
            val random = kotlin.random.Random(source.seed * 31 + prepared.content)
            val confidence = FloatArray(w * h) { i ->
                val c = source.confidenceOf(classes[i], measured[i].toDouble())
                source.sparse?.let { share -> if (random.nextDouble() < share) c else 0f } ?: c
            }
            val nothing = source.empty || (source.emptyFrom?.let { prepared.index >= it } ?: false)
            for (y in 0 until h) for (x in 0 until w) if (nothing || source.hole(x, y)) measured[y * w + x] = Float.NaN
            // The first delivered frame in a hold owns its measurement, including its noise, holes and confidence.
            val measuredAt = prepared.timestampNanos - source.measurementLagNanos
            val times = DepthTimes(
                measurementTimeNanos = measuredAt.takeIf { source.reportsMeasurementTime },
                viewTimeNanos = prepared.timestampNanos + source.viewOffsetNanos,
                measurementKey = MeasurementKey(sourceEpoch = 1, measurement = prepared.index.toLong()),
            )
            return Measurement(bucket, content.pose, MetricDepthMap(w, h, measured, confidence, source.minConfidence, t, times))
        }

        override suspend fun release() { measurement = null }

        /** A pixel beside a depth edge (a jump of more than 30 %) reads the mean of its own depth and its neighbour's. */
        private fun mixEdges(depth: FloatArray, w: Int, h: Int): FloatArray {
            val out = depth.copyOf()
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                for (n in listOfNotNull(if (x + 1 < w) i + 1 else null, if (y + 1 < h) i + w else null)) {
                    val a = depth[i]
                    val b = depth[n]
                    if (a.isFinite() && b.isFinite() && kotlin.math.abs(a - b) > 0.3f * minOf(a, b)) out[i] = (a + b) / 2
                }
            }
            return out
        }
    }

    /** Starts a session: the pipeline the app's Guidance screen collects. */
    val start = StartSceneAnalysisUseCase(
        profileManager = profiles,
        perceptionRepository = segmentation,
        realtimeObstacleProvider = detector,
        processFrameUseCase = processFrame,
        analyzeSceneUseCase = analyze,
        decideEventsUseCase = decide,
        frameQualityAnalyzer = frameQualityAnalyzer,
        logService = SilentLog,
        traceService = NoOpTraceService,
        traceRuntimeConfig = TraceRuntimeConfig(enabled = false),
        pipelineBudget = PipelinePerformanceBudget(),
        orientationSource = orientation,
        cameraFactsSource = CameraFactsSource { cameraFacts },
        phoneGeometry = phoneGeometry,
        isStationary = { stationary.value },
        depthLane = depthLane,
        depthSwitch = DepthGeometrySwitch(initial = depth != null),
        localWorldBuilder = world?.let { LocalWorldModelBuilder(semantics) },
        elapsedRealtimeNanos = { clock() * 1_000_000L },
        uptimeMillis = clock,
    )

    /** Stops a session (resets every processor and the cooldown) and releases the models. */
    val stop = StopSceneAnalysisUseCase(
        perceptionRepository = segmentation,
        realtimeObstacleProvider = detector,
        processFrameUseCase = processFrame,
        segmentationAnalyzer = segmentationAnalyzer,
        obstacleTracker = obstacleTracker,
        connectivityChecker = connectivityChecker,
        roadSafetyAnalyzer = roadSafetyAnalyzer,
        groundTypeDetector = groundTypeDetector,
        sceneClassifier = sceneClassifier,
        frameQualityAnalyzer = frameQualityAnalyzer,
        groundRecognitionAnalyzer = groundRecognitionAnalyzer,
        cooldownManager = cooldownManager,
        logService = SilentLog,
        preprocessCache = preprocessCache,
    )

    /**
     * Frame [index] as the camera would deliver it: the scenario camera's buffer size, rotation,
     * timestamps and sensor-to-buffer transform (what the camera geometry reads), and luma for the
     * frame-quality check -- textured, flat when the lens is covered, or dark. Only the luma the check
     * samples is filled. A frozen frame carries its own timestamps and the luma of the frame it is
     * frozen on.
     */
    fun cameraFrame(index: Int): ImageFrame {
        val record = scenario.facts(index).frame
        val content = contentIndex[index]
        val w = record.sourceWidth
        val h = record.sourceHeight
        // Seeded by the sequence number of the frame whose picture this is.
        val random = Random(content + 1L)
        val y = when (scenario.frames[content].effectiveLighting) {
            Lighting.NORMAL -> ByteArray(w * h) { (110 + random.nextInt(-35, 35)).toByte() }
            Lighting.COVERED -> ByteArray(w * h) { 6 }
            Lighting.DARK -> ByteArray(w * h) { (20 + random.nextInt(-17, 18)).toByte() }
        }
        val chroma = YuvPlaneData(ByteArray(w * h / 2), w, 2)
        return ImageFrame(
            w, h, ByteArray(0), ImagePixelFormat.YUV_420_888, record.sensorTimestampNanos, record.rotationDegrees, record.seq,
            yuvData = Yuv420FrameData(YuvPlaneData(y, w, 1), chroma, chroma),
            receivedElapsedRealtimeNanos = record.receivedElapsedRealtimeNanos,
            sourceGeometry = FrameSourceGeometry(checkNotNull(record.sensorToBufferTransform), 0, 0, w, h),
            capturedElapsedRealtimeNanos = record.sensorTimestampNanos.takeIf { gapCheck?.rigidCamera == true },
        ).also {
            world?.deliver(it)
            gapCheck?.exposure(it, index, content == index, profiles.activeConfig.minObstacleConfidence)
        }
    }

    private object SilentLog : LogService {
        override fun debug(tag: String, message: String, data: Map<String, Any>?) = Unit
        override fun info(tag: String, message: String, data: Map<String, Any>?) = Unit
        override fun warning(tag: String, message: String, data: Map<String, Any>?, throwable: Throwable?) = Unit
        override fun error(tag: String, message: String, throwable: Throwable?) = Unit
    }
}

/**
 * Each frame's class map and detections, rendered once per distinct view, and the last scenario's kept (by identity)
 * for the next pipeline given the same instance. Rendering is the slow part of a simulated run. Nothing writes to
 * them: the segmentation hands out a copy of the class map, and the detections are a read-only list.
 */
class ScenarioRenders {
    private var last: Triple<Scenario, Array<IntArray?>, Array<List<ObstacleDetection>?>>? = null

    @Synchronized
    fun of(scenario: Scenario, contentIndex: IntArray): Pair<Array<IntArray?>, Array<List<ObstacleDetection>?>> {
        last?.takeIf { it.first === scenario }?.let { return it.second to it.third }
        val classMaps = arrayOfNulls<IntArray>(scenario.frames.size)
        val detections = arrayOfNulls<List<ObstacleDetection>>(scenario.frames.size)
        // A standing user repeats the same view frame after frame.
        val views = HashMap<Pair<Pose, World>, RenderedFrame>()
        fun view(pose: Pose, world: World) = views.getOrPut(pose to world) { render(scenario.camera, pose, world) }
        scenario.frames.forEachIndexed { index, frame ->
            if (frame.delivery == FrameDelivery.Lost) return@forEachIndexed
            val content = scenario.frames[contentIndex[index]]
            classMaps[index] = view(content.pose, content.semWorld ?: content.world).classMap
            detections[index] = view(content.pose, content.detWorld ?: content.world).detections
        }
        last = Triple(scenario, classMaps, detections)
        return classMaps to detections
    }
}

/**
 * The simulator's depth model: its input size (portrait, 9:16 here, so the letterbox is small), whether it outputs
 * depth instead of disparity, whether its static check or its initialization throws, and the device's thermal status
 * the lane sees. With [metric], the lane's source is that metric source instead of a model ([width], [height] and
 * [inverted] then mean nothing).
 */
data class SimulatedDepthModel(
    val width: Int = 126,
    val height: Int = 224,
    val inverted: Boolean = false,
    val checkThrows: Boolean = false,
    val initFails: Boolean = false,
    val thermal: ThermalLevel = ThermalLevel.NONE,
    val metric: SimulatedMetricDepth? = null,
    val omittedDeliveries: LongRange = LongRange.EMPTY,
)

/** A model failing on one frame, as a scenario scripted it. */
class SimulatedModelFailure(model: String, sequenceNumber: Long) : RuntimeException("simulated $model failure on frame $sequenceNumber")

/** The pipeline's monotonic clock, milliseconds. Only the caller moves it. */
class SimulatedClock(startMs: Long) : () -> Long {
    private val now = AtomicLong(startMs)

    override fun invoke(): Long = now.get()

    fun advanceBy(ms: Long) {
        now.addAndGet(ms)
    }
}

/**
 * Holds a simulated model's initialisation until the caller says how it ends: [release] (it
 * succeeds) or [fail] (it throws). Until then the model is not initialised and `initialize()` waits.
 *
 * @param cancellable false: a waiting `initialize()` ignores cancellation until released or failed, as
 *   a model load that cannot be interrupted.
 * @param onWaiting told, on the pipeline's thread, each time `initialize()` starts waiting, before it
 *   waits: a caller that drives time can tell a pipeline held here from one still on its way.
 */
class ModelInitGate(val cancellable: Boolean = true, private val onWaiting: () -> Unit = {}) {
    private val outcome = CompletableDeferred<Unit>()

    /** Whether the initialisation has succeeded. */
    @Volatile
    var initialized: Boolean = false
        private set

    /** How many times `initialize()` has started waiting. */
    val waits = AtomicInteger()

    fun release() {
        outcome.complete(Unit)
    }

    fun fail(cause: Throwable) {
        outcome.completeExceptionally(cause)
    }

    internal suspend fun await() {
        waits.incrementAndGet()
        onWaiting()
        if (cancellable) outcome.await() else withContext(NonCancellable) { outcome.await() }
        initialized = true
    }
}
