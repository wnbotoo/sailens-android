package com.sailens.guidance.sim

import com.sailens.core.frame.ImageFrame
import com.sailens.guidance.geometry.GeometryQuality
import com.sailens.guidance.geometry.TimeBasis
import com.sailens.guidance.model.scene.SceneResult
import com.sailens.guidance.safety.BaselineQualification
import com.sailens.guidance.world.*

/**
 * Synchronous witness for the shell simulator. Only a separately scripted rigid camera
 * can open a comparison. Other sessions exercise refusal and output equivalence.
 */
class SimulatedGapCheck(val rigidCamera: Boolean, private val enabled: Boolean) {
    private var observer: SingleGapObserver? = null
    private var current: LocalWorldOwner? = null
    private var ticket: Long? = null
    private var seq = 0L
    private var origin = 0L
    private var sem = 0L
    private var det = 0L
    private var sample: SingleGapObserver.Source? = null
    private var mapped = false
    private var grant: AnalysisGrant? = null
    private var threshold = 0f
    val released = mutableSetOf<Long>()
    val applied = mutableMapOf<Long, Int>()
    var handled = 0
        private set

    internal fun exposure(frame: ImageFrame, index: Int, independent: Boolean, threshold: Float) {
        if (!rigidCamera) return
        require(frame.capturedElapsedRealtimeNanos == frame.timestamp)
        val n = index + 1L
        check(frame.sequenceNumber == n && independent)
        origin = n
        this.threshold = threshold
        sem = 0L
        det = 0L
        mapped = false
        sample = SingleGapObserver.Source(observer?.epoch ?: 1L, n, frame.timestamp, frame.receivedElapsedRealtimeNanos)
    }

    internal fun segmented(frame: ImageFrame, mapping: Boolean) {
        sem = frame.sequenceNumber
        mapped = mapping
    }

    internal fun detected(frame: ImageFrame, mapping: Boolean) {
        det = frame.sequenceNumber
        mapped = mapped && mapping
    }

    // The simulator lends the same object separately to the two consumers.
    private val loans = java.util.IdentityHashMap<ImageFrame, Int>()

    fun borrowed(frame: ImageFrame) {
        loans[frame] = (loans[frame] ?: 0) + 1
    }

    fun returned(frame: ImageFrame) {
        val count = checkNotNull(loans[frame]) { "frame returned without an outstanding loan" }
        if (count == 1) loans.remove(frame) else loans[frame] = count - 1
        released.add(frame.sequenceNumber)
    }

    fun open(owner: LocalWorldOwner) {
        observer?.close()
        current = owner
        seq = 0L
        grant = owner.run.source?.currentGrant()
        observer = if (enabled) SingleGapObserver(owner.run.id, 150_000_000L) else null
    }

    /** Executed inside observeResult, before notifying the monitor. */
    fun cleared(owner: LocalWorldOwner, result: SceneResult, at: Long) {
        if (owner !== current) return
        val n = result.sequenceNumber
        check(n > seq)
        seq = n
        check(owner.reader.currentCell(0, 0) is CurrentCellQuery.Unavailable)
        ticket = observer?.begin(owner.run.id, n, at)
    }

    /** No later UI observation is used as a receipt. */
    fun published(owner: LocalWorldOwner, result: SceneResult, at: Long) {
        if (owner !== current) return
        handled++
        val o = observer ?: return
        val p = result.worldPublication
        val source = sample
        if (!rigidCamera || source == null || p == null || grant == null ||
            p.grant !== grant || owner.run.source?.currentGrant() !== grant || p.run !== owner.run ||
            p.sequence != seq || p.capture != source.capture || p.receipt != source.receipt ||
            p.timeBasis != TimeBasis.CAMERA_REALTIME || p.built?.spatial != null ||
            result.qualification.baseline != BaselineQualification.Qualified ||
            result.capturedElapsedRealtimeNanos != p.capture || seq != origin || sem != seq || det != seq ||
            !mapped || seq !in released
        ) {
            o.cancel(ticket, at, "unproven")
            return
        }
        val reference = p.built?.snapshot?.frame
        val head = owner.reader.currentCell(0, 0) as? CurrentCellQuery.Observed
        if (head == null || head.frame != reference || head.frame.geometryQuality != GeometryQuality.Ok) {
            o.cancel(ticket, at, "no-slot")
            return
        }
        val images = mutableMapOf<Int, List<ImageDetectionEvidence>>()
        var contact = false
        var control = false
        for (i in 0 until 2400) {
            val cell = owner.reader.currentCell(i / 40, i % 40) as CurrentCellQuery.Observed
            check(cell.frame == head.frame && cell.unlocalizedRisks == head.unlocalizedRisks)
            if (cell.conflicts.imageDetections.isNotEmpty()) images[i] = cell.conflicts.imageDetections
            if (cell.evidence.contacts.isNotEmpty()) contact = true
            if (i == 31 * 40 + 29) control = cell.evidence.surface == SurfaceEvidence.SEM_SURFACE
        }
        val evidence = SingleGapObserver.Evidence(source, control, result.obstacleDetections, threshold,
            contact || result.obstacles.isNotEmpty(), images, head.unlocalizedRisks)
        o.commit(ticket, reference, at, evidence)
        val bits = (0 until 2400).count { o.veto(it, reference, at, control) }
        if (bits > 0) {
            check(o.veto(31 * 40 + 20, reference, at, control))
            check(!o.veto(31 * 40 + 29, reference, at, control))
            applied[seq] = bits
        }
    }

    fun close() {
        check(loans.isEmpty()) { "missing returns: " + loans.size }
        observer?.close()
        current = null
    }
}
