package com.sailens.guidance.world

import com.sailens.core.frame.ImageFrame
import com.sailens.core.mask.BinaryMask
import com.sailens.guidance.config.PerceptionConfig
import com.sailens.guidance.depth.geometry.DepthReading
import com.sailens.guidance.geometry.*
import com.sailens.guidance.model.common.ObstacleRunKind
import com.sailens.guidance.model.common.PerceptionProfile
import com.sailens.guidance.model.perception.ObstacleDetection
import com.sailens.guidance.model.perception.PerceptionFrameEvidence
import com.sailens.guidance.motion.MotionState
import com.sailens.guidance.motion.OrientationQuality
import com.sailens.guidance.safety.BaselineQualification
import com.sailens.guidance.safety.FrameFreshness
import com.sailens.guidance.semantics.CityscapesNavigationSemantics
import com.sailens.guidance.semantics.CocoNavigationSemantics
import com.sailens.guidance.sim.*
import com.sailens.runtime.InputImageMapping
import com.sailens.vision.semantic.SemanticContentRegion
import com.sailens.vision.semantic.SemanticImageMapping
import com.sailens.vision.taxonomy.CocoTaxonomy
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW

internal const val MS = 1_000_000L
internal const val ZERO = (Scenario.CLOCK_START_MS + 1500L) * MS
internal const val TARGET = 31 * 40 + 20
internal const val EDGE = 31 * 40 + 24
internal const val CONTROL = 31 * 40 + 29
internal val standard = PerceptionConfig.forProfile(PerceptionProfile.DEFAULT)
private val emptyStreet = World(Scenarios.street())
private val bench = Box(SceneClasses.WALL, -0.4, 0.4, 3.0, 3.4, 0.5,
    detection = DetectedAs(CocoTaxonomy.BENCH, "bench", CocoNavigationSemantics.toObstacleCategory(CocoTaxonomy.BENCH)))

internal enum class Batch { EMPTY, BENCH, LOW, FAIL, OCCLUDED, FROZEN, LOST, PERSON, CAR, SHIFT, SHIFT_LEFT, MIXED, MANY, INVALID, NO_MAPPING, BUILD_FAIL }

internal data class Exposure(
    val batch: Batch,
    val offset: Long,
    val lag: Long = 10 * MS,
    val receipt: Long = offset + 2 * MS,
    val wrongProof: Boolean = false,
    val forward: Float = 0f,
    val yaw: Float = 0f,
    val sourceGap: Int = 0,
    val identified: Boolean = true,
    val pitchDown: Float = 25f,
    val attitude: TurnSample? = null,
) {
    val c get() = ZERO + offset
    val r get() = ZERO + receipt
    val at get() = c + lag

    fun models(): ScenarioFrame {
        val boxes = when (batch) {
            Batch.BENCH, Batch.BUILD_FAIL -> listOf(bench)
            Batch.PERSON -> listOf(Scenarios.personAt(0.0, 3.1))
            Batch.CAR -> listOf(bench.copy(detection = DetectedAs(CocoTaxonomy.CAR, "car",
                CocoNavigationSemantics.toObstacleCategory(CocoTaxonomy.CAR))))
            Batch.SHIFT -> listOf(bench.copy(x0 = 0.75, x1 = 1.05))
            Batch.SHIFT_LEFT -> listOf(bench.copy(x0 = -1.05, x1 = -0.75))
            Batch.MIXED -> listOf(bench, Scenarios.personAt(0.8, 3.1))
            Batch.MANY -> List(standard.maxObstacles + 1) { bench }
            Batch.INVALID -> listOf(bench.copy(detection = bench.detection!!.copy(confidence = Float.NaN)))
            Batch.LOW -> listOf(bench.copy(detection = bench.detection!!.copy(confidence = 0.1f)))
            else -> emptyList()
        }
        return ScenarioFrame(
            Pose(1.3f, pitchDown, forward), emptyStreet, stationary = true,
            semWorld = if (batch == Batch.OCCLUDED) emptyStreet.copy(boxes = listOf(bench)) else emptyStreet,
            detWorld = emptyStreet.copy(boxes = boxes), detFails = batch == Batch.FAIL,
            delivery = when (batch) {
                Batch.FROZEN -> FrameDelivery.Frozen(1)
                Batch.LOST -> FrameDelivery.Lost
                else -> FrameDelivery.Delivered
            },
        )
    }
}

internal data class Made(
    val publication: WorldPublication,
    val baseline: BaselineQualification,
    val raw: List<ObstacleDetection>,
    val tracks: Int,
    val ran: Boolean,
    val currentSem: Boolean,
    val proof: Boolean,
    val source: SingleGapObserver.Source,
    val registeredInputs: Boolean,
    val pose: TurnPose? = null,
)

internal data class Scan(
    val frame: WorldFrameReference?,
    val cells: String,
    val risks: List<UnlocalizedRiskEvidence>,
    val unavailable: UnavailableReason?,
    val images: Map<Int, List<ImageDetectionEvidence>>,
    val contacts: Map<Int, List<ContactEvidence>>,
) {
    fun surface(i: Int) = cells[i] == 'S'
    fun image(i: Int) = i in images
}

/** A record of observations only. The optional destination must be fresh for each test run. */
internal class FixedRig(
    name: String,
    val exposures: List<Exposure>,
    private val config: PerceptionConfig = standard,
    ttlMs: Long? = 150,
    private val rotation: RotationTrial? = null,
    withHandheldSlot: Boolean = false,
    private val luma: ((Int) -> ByteArray?)? = null,
    private val depth: (Long) -> DepthReading = { DepthReading.NOT_CONFIGURED },
) : AutoCloseable, WorldAnalysisSource {
    private val log = System.getenv("SAILENS_WORLD_LEDGER")?.let {
        Files.newBufferedWriter(File(it, "$name.tsv").toPath(), CREATE_NEW)
    }
    private val scenario = Scenario("street", "fixed camera", exposures.map { it.models() })
    private val pipeline = SimulatedPipeline(scenario, perceptionConfig = config, withLocalWorld = true)
    private val camera = scenario.camera.cameraRecord().toCameraFacts()
    private val builder = LocalWorldModelBuilder(CityscapesNavigationSemantics)
    private val phone = PhoneGeometrySettings(1.3f, HeightSource.PRESET)
    private val centre = WorldImageProof.OpticalCentre(Any(), CameraVector(0.0, 0.0, 0.0))
    private val pinhole = WorldImageProof.Pinhole(720, 1280, 899.25f, 899.25f, 360f, 640f, 0f)
    private val input = InputImageMapping(720, 1280, 720, 1280,
        InputImageMapping.Axis(1.0, 0.0, 0, 720), InputImageMapping.Axis(1.0, 0.0, 0, 1280), 90)
    private val labels = SemanticImageMapping(input, 360, 640, SemanticContentRegion(0, 0, 360, 640))
    private var now = Scenario.CLOCK_START_MS * MS
    private var visible = true
    private val activity = AnalysisActivity({ now }) { visible }
    private var lease = checkNotNull(activity.grantAfterActivation())
    private var issued: WorldFrameAttestation? = null
    // The source numbers physical samples before delivery. A drop consumes a number,
    // a frozen delivery refers to the earlier exposure even with a fresh wrapper.
    private val origins = LongArray(exposures.size)
    private var nextSample = 100L
    val owner = LocalWorldOwner(this) { now }
    val observer = ttlMs?.let { SingleGapObserver(owner.run.id, it * MS) }
    val handheld = if (withHandheldSlot) {
        require(rotation == null && ttlMs == 150L)
        HandheldTrial(checkNotNull(observer)) { now }
    } else null
    val audit = GapAudit(name, ttlMs, rotation, handheld)
    var beforeCommit: (() -> Unit)? = null
    private var mount: Int? = 1
    private var safety = LocalWorldOwner.PublicationSafety(running = true, clearView = true)
    private var visibleEpoch = 1

    init {
        pipeline.profiles.activateSelected()
        pipeline.stationary.value = true
        owner.observeSafety(safety, false)
        log?.appendLine("run\tnow\tgrant\topened\tvisibility\tfixed\tphase\tseq\tfields")
    }

    override fun currentGrant() = activity.currentGrant()
    override fun evidenceFor(frame: ImageFrame) = issued?.takeIf { it.belongsTo(frame) }

    private fun record(phase: String, seq: Long?, vararg fields: Any?) {
        log?.appendLine(listOf(owner.run.id, now, currentGrant()?.number, currentGrant()?.openedAtNanos,
            visibleEpoch, mount, phase, seq, *fields).joinToString("\t"))
    }

    fun advance(time: Long) {
        check(time >= now)
        now = time
        observer?.advance(now)
        handheld?.tick()
        pipeline.clock.advanceBy(now / MS - pipeline.clock())
    }

    // A synchronous rigid-body reference, separate from the stationary flag in the pipeline.
    // Only exact, co-timed poses certify this artificial fixed interval.
    fun mountSample(time: Long, x: Double = 0.0, z: Double = 0.0, yaw: Double = 0.0,
        rotation: Long? = time, gravity: Long? = time) {
        advance(time)
        record("MOUNT", null, x, z, yaw, rotation, gravity)
        if (rotation != time || gravity != time) invalidate(time, "unproven-pose")
        else if (x != 0.0 || z != 0.0 || yaw != 0.0) invalidate(time, "rig-motion")
    }

    fun invalidate(time: Long, cause: String) {
        advance(time)
        mount = null
        observer?.interrupt(now, cause)
        handheld?.tick()
        record("BREAK", null, cause)
    }

    fun revoke(time: Long) {
        advance(time)
        check(activity.revokeBeforeInvalidating(lease) {
            visibleEpoch++
            observer?.interrupt(now, "revoked")
            check(scan("REVOKE").unavailable == UnavailableReason.NO_ANALYSIS_GRANT)
        })
    }

    fun reopen(time: Long) {
        advance(time)
        lease = checkNotNull(activity.grantAfterActivation())
        visibleEpoch++
        observer?.interrupt(now, "opened")
        check(scan("OPEN").unavailable == UnavailableReason.NO_FRAME)
    }

    fun hideAndReturn() {
        visible = false
        observer?.interrupt(now, "hidden")
        visibleEpoch++
        check(scan("HIDE").unavailable == UnavailableReason.NO_ANALYSIS_GRANT)
        visible = true
        visibleEpoch++
        check(scan("SHOW").unavailable == UnavailableReason.NO_FRAME)
    }

    fun safety(holding: Boolean, stop: Boolean = false) {
        safety = LocalWorldOwner.PublicationSafety(true, !stop, holding, stop)
        owner.observeSafety(safety, stop)
        if (stop || holding) {
            observer?.interrupt(now, "stop-or-hold")
            handheld?.tick()
        }
        record("SAFETY", null, holding, stop)
    }

    suspend fun build(index: Int): Made? {
        val e = exposures[index]
        val seq = index + 1L
        val delivery = scenario.frames[index].delivery
        val original = (delivery as? FrameDelivery.Frozen)?.fromIndex ?: index
        if (original == index) {
            nextSample += 1 + e.sourceGap
            origins[index] = nextSample
        }
        val sample = origins[original].takeIf { e.identified && it > 0L }
        if (e.batch == Batch.LOST) {
            advance(e.c)
            observer?.interrupt(now, "lost")
            handheld?.tick()
            record("LOST", seq, sample, e.c)
            return null
        }
        // A late report can carry a regressing receipt. Never move the owner clock backwards.
        advance(maxOf(now, e.r))
        val source = SingleGapObserver.Source(observer?.epoch ?: 0, sample, exposures[original].c, e.r)
        val frame = pipeline.cameraFrame(index).copy(timestamp = e.c, receivedElapsedRealtimeNanos = e.r,
            capturedElapsedRealtimeNanos = e.c)
        luma?.invoke(original)?.let { pixels ->
            val plane = checkNotNull(frame.yuvData).y
            check(plane.bytes.size == pixels.size && pixels.size == 1280 * 720)
            pixels.copyInto(plane.bytes)
        }
        check(e.c in 1..e.r && camera.clock == CameraClock.REALTIME)
        val g = scenario.frames[index].pose.gravity()
        val gravity = SensorSample(e.c, Vec3(g[0], g[1], g[2]))
        val facts = FrameFacts.of(frame)
        val geometry = CameraGeometryResolver().resolve(camera, facts, { gravity }, phone)
        check(geometry.quality == GeometryQuality.Ok && geometry.timeBasis == TimeBasis.CAMERA_REALTIME)
        val proof = WorldImageProof(if (e.wrongProof) frame.copy() else frame, camera, true, pinhole, true,
            listOf(Vec3(1f, 0f, 0f), Vec3(0f, -1f, 0f), Vec3(0f, 0f, -1f)), centre, centre)
        issued = WorldFrameAttestation(frame, lease, proof)
        val attestation = checkNotNull(owner.run.source?.evidenceFor(frame))
        check(attestation.belongsTo(frame) && evidenceFor(frame.copy()) == null)
        check(attestation.grant === currentGrant())
        val pose = rotation?.measure(geometry, e)
        if (rotation != null && pose == null) observer?.interrupt(now, "unproven-turn")
        val motion = pose?.motion ?: MotionState(e.c, e.yaw, 0f, pipeline.stationary.value, OrientationQuality.OK)
        record("SOURCE", seq, sample, e.c, e.r, frame.capturedElapsedRealtimeNanos, e.forward, motion,
            frame.yuvData!!.y.bytes.contentHashCode(), proof.belongsTo(frame, camera),
            exposures[original].c.takeIf { sample != null }, geometry.timeBasis, geometry.quality)
        val result = pipeline.processFrame(frame, geometry, recordWorldProvenance = true)
        if (result.isFailure) {
            check(e.batch == Batch.FAIL && pipeline.failed(seq))
            issued = null
            observer?.interrupt(now, "failure")
            handheld?.tick()
            record("FAIL", seq, result.exceptionOrNull())
            return null
        }
        val processed = result.getOrThrow()
        val p = if (e.batch == Batch.NO_MAPPING) processed.copy(
            frameEvidence = processed.frameEvidence?.let { PerceptionFrameEvidence(it.current, it.semanticSource, null, it.detectionMapping) },
        ) else processed
        val src = checkNotNull(p.frameEvidence)
        check(src.current.sequence == seq && src.current.captureNanos == e.c && src.semanticMapping == (if (e.batch == Batch.NO_MAPPING) null else labels))
        val ran = p.obstacleRunKind == ObstacleRunKind.DETECTION
        check(src.detectionMapping == if (ran) input else null)
        val quality = pipeline.frameQualityAnalyzer.analyzeDetailed(frame)
        lateinit var effective: BinaryMask
        val scene = pipeline.analyze.analyze(p) { effective = it }.copy(frameQuality = quality.stabilized)
        val events = pipeline.decide(scene)
        val baseline = pipeline.decide.qualification(scene)
        val scratch = if (e.batch == Batch.BUILD_FAIL) LocalWorldModelBuilder.Scratch(false) {
            error("injected build fault")
        } else owner.run.scratch
        val depthReading = depth(seq)
        val built = try {
            audit.measure("builder") {
                builder.build(owner.run.id, frame, facts, camera, geometry, attestation.proof, p, effective,
                    pipeline.profiles.activeConfig, baseline, depthReading, null, motion, scratch)
            }
        } catch (failure: IllegalStateException) {
            if (e.batch != Batch.BUILD_FAIL || failure.message != "injected build fault") throw failure
            null
        }
        if (built != null) {
            val expected = when {
                e.wrongProof -> SpatialRejection.PIXEL_DOMAIN_UNPROVEN
                rotation != null && e.pitchDown == 89f -> SpatialRejection.NOMINAL_GEOMETRY
                else -> null
            }
            check(built.spatial == expected) { "expected $expected, got ${built.spatial}" }
        }
        val pub = WorldPublication(owner.run, seq, frame.timestamp, frame.receivedElapsedRealtimeNanos,
            geometry.timeBasis, attestation.grant, built)
        record("BUILD", seq, baseline, src.semanticSource === src.current, src.semanticSource?.sequence,
            src.semanticMapping == labels, p.obstacleRunKind, src.detectionMapping == input,
            p.obstacleDetections.size, p.obstacles.size, built?.spatial, built?.snapshot?.projectable,
            built?.snapshot?.hasSpatialEvidence, p.obstacleDetections, p.obstacles.map { it.id to it.stableFrames },
            p.analysis.segmentation.classMap.contentHashCode(), events.map { it.messageKey }, pub.grant?.number)
        issued = null
        return Made(pub, baseline, p.obstacleDetections, p.obstacles.size, ran,
            src.semanticSource === src.current, built != null && built.spatial == null, source,
            src.semanticMapping == labels && src.detectionMapping == input && e.forward == 0f &&
                (if (rotation == null) e.yaw == 0f && e.pitchDown == 25f && e.attitude == null else pose != null),
            pose)
    }

    fun submit(made: Made, at: Long, monitor: () -> Unit = { owner.observeSafety(safety, false) }): Scan {
        advance(at)
        val p = made.publication
        val stale = FrameFreshness.isStale(FrameFreshness.ageNanos(p.capture, now))
        val offered = p.takeUnless { stale }
        scan("BEFORE")
        val admission = owner.beginResult(p.sequence, offered)
        val ticket = admission?.takeUnless { handheld?.installed == false }?.let {
            observer?.begin(p.run.id, p.sequence, now)
        }
        if (ticket != null && (p.timeBasis != TimeBasis.CAMERA_REALTIME || p.receipt < p.capture || p.receipt > now)) {
            observer?.rejectClock(now)
        }
        val cleared = scan("BEGIN")
        if (admission != null) check(cleared.frame == null)
        record("ADMIT", p.sequence, admission != null, admission?.grantVisibilityVersion, stale, p.run.id)
        val baseline = if (stale) FrameFreshness.STALE_QUALIFICATION.baseline else made.baseline
        try {
            audit.measure("monitor", monitor)
            audit.measure("finish") { owner.finishResult(admission, offered, baseline) }
        } catch (failure: Throwable) {
            observer?.cancel(ticket, now, "cancelled")
            throw failure
        }
        val finishedAt = now
        val seen = scan("AFTER") { current ->
            if (ticket != null) {
                val real = current.frame != null && current.frame == offered?.built?.snapshot?.frame &&
                    current.frame.sequence == p.sequence && current.frame.captureNanos == p.capture &&
                    currentGrant() === p.grant && p.grant === admission.grant &&
                    p.receipt == made.source.receipt && p.timeBasis == TimeBasis.CAMERA_REALTIME
                val allowed = real && made.proof && made.currentSem && made.registeredInputs &&
                    baseline == BaselineQualification.Qualified && allowed(current)
                val observation = audit.measure("extract") {
                    SingleGapObserver.Evidence(made.source, allowed, made.raw.takeIf { made.ran },
                        config.minObstacleConfidence, made.tracks != 0 || current.contacts.isNotEmpty(),
                        current.images, current.risks)
                }
                try {
                    audit.measure("observer") {
                        observer?.commit(ticket, current.frame.takeIf { real }, now, observation, beforeCommit)
                    }
                    if (rotation != null && observer != null) audit.measure("rotation") {
                        rotation.accepted(observer, made, current, now, allowed)
                    }
                } catch (failure: Throwable) {
                    observer?.cancel(ticket, now, "commit-error")
                    throw failure
                }
            }
        }
        val swapped = admission != null && seen.frame != null && seen.frame == offered?.built?.snapshot?.frame &&
            seen.frame.run == owner.run.id && seen.frame.sequence == p.sequence && seen.frame.captureNanos == p.capture
        record("RESULT", p.sequence, if (swapped) finishedAt else null, if (swapped) now else null,
            safety.running, safety.clearView, safety.hold, safety.stopping, baseline, seen.unavailable)
        if (swapped) {
            check(currentGrant() === p.grant && p.grant === admission.grant)
            check(p.capture > checkNotNull(p.grant).openedAtNanos && p.capture <= p.receipt && p.receipt <= finishedAt)
            val snapshot = checkNotNull(p.built?.snapshot)
            for (i in 0 until 2400) {
                val original = snapshot.read(i, true)
                check(seen.images[i].orEmpty() == original.conflicts.imageDetections)
                check(seen.contacts[i].orEmpty() == original.evidence.contacts)
                check(seen.risks == original.unlocalizedRisks)
                if (seen.surface(CONTROL)) check(seen.surface(i) == (original.evidence.surface == SurfaceEvidence.SEM_SURFACE))
                else check(!seen.surface(i) || original.evidence.surface == SurfaceEvidence.SEM_SURFACE)
            }
        }
        return seen
    }

    suspend fun frame(index: Int): Scan = submit(checkNotNull(build(index)), exposures[index].at)

    private fun allowed(s: Scan) = mount != null && currentGrant() === lease && visible &&
        safety.running && safety.clearView && !safety.hold && !safety.stopping && s.surface(CONTROL)

    fun scan(phase: String = "READ", commit: ((Scan) -> Unit)? = null): Scan {
        var s = audit.measure("reader") { freeze() }
        val hook = beforeCommit
        commit?.invoke(s)
        if (hook != null && commit != null) s = freeze()
        record(phase, s.frame?.sequence, s.frame?.captureNanos, s.unavailable, s.cells, s.images, s.contacts, s.risks)
        audit.observe(phase, now, s, observer, allowed(s))
        return s
    }

    private fun freeze(): Scan {
        val frozen = now
        val cells = StringBuilder(2400)
        val images = mutableMapOf<Int, List<ImageDetectionEvidence>>()
        val contacts = mutableMapOf<Int, List<ContactEvidence>>()
        var first: CurrentCellQuery? = null
        for (i in 0 until 2400) {
            val cell = owner.reader.currentCell(i / 40, i % 40)
            if (i == 0) first = cell
            when (cell) {
                is CurrentCellQuery.Unavailable -> {
                    check(cell == first)
                    cells.append('-')
                }
                is CurrentCellQuery.Observed -> {
                    val head = first as CurrentCellQuery.Observed
                    check(cell.frame == head.frame && cell.unlocalizedRisks == head.unlocalizedRisks)
                    if (cell.conflicts.imageDetections.isNotEmpty()) images[i] = cell.conflicts.imageDetections
                    if (cell.evidence.contacts.isNotEmpty()) contacts[i] = cell.evidence.contacts
                    cells.append(if (cell.evidence.surface == SurfaceEvidence.SEM_SURFACE) 'S' else 'U')
                }
            }
        }
        check(now == frozen)
        val observed = first as? CurrentCellQuery.Observed
        val s = Scan(observed?.frame, cells.toString(), observed?.unlocalizedRisks.orEmpty(),
            (first as? CurrentCellQuery.Unavailable)?.reason, images, contacts)
        return s
    }

    override fun close() {
        handheld?.remove()
        observer?.close()
        owner.close()
        check(scan("CLOSE").unavailable == UnavailableReason.INACTIVE)
        audit.close()
        log?.close()
        pipeline.stop()
    }
}
