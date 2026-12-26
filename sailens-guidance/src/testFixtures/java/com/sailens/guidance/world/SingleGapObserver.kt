package com.sailens.guidance.world

import com.sailens.guidance.model.common.ObstacleCategory
import com.sailens.guidance.model.perception.ObstacleDetection
import com.sailens.guidance.semantics.CocoNavigationSemantics
import java.util.UUID

/**
 * A test-only, owner-thread observation. The driver witnesses an actual slot replacement
 * and samples a frozen reader. The observer has no reader, grant, frame buffer or output port.
 */
class SingleGapObserver(private val run: UUID, private val ttlNanos: Long) {
    init {
        require(ttlNanos in 0..150_000_000L)
    }

    /** Issued at exposure, never inferred from the wrapper timestamp or from similar pixels. */
    data class Source(val epoch: Long, val sample: Long?, val capture: Long, val receipt: Long)

    /** Borrowed only during commit. A null batch means that there is no proven detection run. */
    class Evidence(
        val source: Source,
        val released: Boolean,
        val batch: List<ObstacleDetection>?,
        val threshold: Float,
        val hasTracksOrContacts: Boolean,
        val images: Map<Int, List<ImageDetectionEvidence>>,
        val risks: List<UnlocalizedRiskEvidence>,
    )

    private val words = LongArray(38)
    private val scratch = LongArray(38)
    private var revision = 0L
    private var inFlight = false
    private var clock = 0L
    private var boundary = 0L
    private var lastSequence = 0L
    private var sampleHigh = 0L
    private var captureHigh = 0L
    private var receiptHigh = 0L
    private var closed = false
    private var poisoned = false
    private var seedSequence = 0L
    private var targetSequence = 0L
    private var targetCapture = 0L
    private var seedSample = 0L
    var origin = 0L
        private set
    var epoch = 1L
        private set
    var reason = "initial"
        private set

    val pending get() = !inFlight && origin != 0L && targetSequence == 0L
    val sourceSequence get() = seedSequence
    val sourceNumber get() = seedSample

    private fun discard(cause: String) {
        words.fill(0)
        seedSequence = 0
        seedSample = 0
        targetSequence = 0
        targetCapture = 0
        origin = 0
        reason = cause
    }

    fun interrupt(now: Long, cause: String) {
        if (closed) return
        boundary = maxOf(clock, now)
        revision++
        epoch++
        inFlight = false
        discard(cause)
        if (now < clock) poisoned = true
        clock = boundary
    }

    fun close() {
        interrupt(clock, "closed")
        closed = true
    }

    /** A contradictory clock seals this owner. Only an independently opened session can start again. */
    fun rejectClock(now: Long) {
        interrupt(now, "clock")
        poisoned = true
    }

    fun advance(now: Long) {
        if (closed || poisoned) return
        if (now < clock || now <= 0) {
            rejectClock(now)
            return
        }
        clock = now
        if (origin != 0L && now - origin >= ttlNanos) discard("deadline")
    }

    /** Only a successful beginResult can start a transaction. */
    fun begin(id: UUID, sequence: Long, now: Long): Long? {
        advance(now)
        if (closed || poisoned || id != run || sequence <= lastSequence) return null
        if (inFlight || targetSequence != 0L) discard("superseded")
        lastSequence = sequence
        inFlight = true
        return ++revision
    }

    fun cancel(ticket: Long?, now: Long, cause: String) {
        advance(now)
        if (ticket == revision && inFlight) interrupt(now, cause)
    }

    /** The callback is a test seam after extraction. It may supersede or invalidate this transaction. */
    fun commit(
        ticket: Long?,
        frame: WorldFrameReference?,
        now: Long,
        evidence: Evidence,
        beforeCommit: (() -> Unit)? = null,
    ) {
        advance(now)
        if (ticket != revision || !inFlight) return
        val s = evidence.source
        val number = s.sample
        if (s.capture <= captureHigh || s.receipt <= receiptHigh || s.receipt < s.capture || s.receipt > now) {
            rejectClock(now)
            return
        }
        val ordered = number != null && number > sampleHigh
        sampleHigh = maxOf(sampleHigh, number ?: 0L)
        captureHigh = maxOf(captureHigh, s.capture)
        receiptHigh = maxOf(receiptHigh, s.receipt)
        val batch = evidence.batch
        val reject = when {
            frame == null || frame.run != run || frame.sequence != lastSequence ||
                frame.captureNanos != s.capture -> "no-slot"
            s.epoch != epoch || s.capture <= boundary -> "boundary"
            !ordered -> "source"
            !evidence.released -> "proof-or-safety"
            batch == null -> "not-run"
            evidence.hasTracksOrContacts -> "track-or-contact"
            now - s.capture >= ttlNanos -> "too-old"
            else -> null
        }
        if (reject != null) {
            inFlight = false
            discard(reject)
            return
        }
        val raw = checkNotNull(batch).singleOrNull()
        val seed = raw != null && extract(raw, evidence)
        val empty = batch.isEmpty() && evidence.images.isEmpty() && evidence.risks.isEmpty()
        beforeCommit?.invoke()
        if (ticket != revision || !inFlight) return
        inFlight = false
        when {
            clock != now -> discard("interleaved-clock")
            seed -> {
                scratch.copyInto(words)
                seedSequence = lastSequence
                seedSample = checkNotNull(number)
                origin = s.capture
                targetSequence = 0
                targetCapture = 0
                reason = "seed"
            }
            !empty -> discard("other-evidence")
            origin == 0L -> discard("no-seed")
            lastSequence - seedSequence != 1L || checkNotNull(number) - seedSample != 1L -> discard("gap")
            else -> {
                targetSequence = lastSequence
                targetCapture = s.capture
                reason = "applied"
            }
        }
    }

    private fun extract(raw: ObstacleDetection, e: Evidence): Boolean {
        val box = raw.boundingBox
        if (raw.category != ObstacleCategory.STATIC_OBSTACLE ||
            CocoNavigationSemantics.toObstacleCategory(raw.classId) != ObstacleCategory.STATIC_OBSTACLE ||
            raw.confidence !in e.threshold..1f || e.threshold !in 0f..1f ||
            box.x !in 0f..1f || box.y !in 0f..1f || !(box.width > 0f && box.height > 0f) ||
            box.maxX > 1f || box.maxY > 1f || e.images.isEmpty() ||
            e.risks.singleOrNull() != UnlocalizedRiskEvidence(WorldRiskId.RawDetection(0), box,
                raw.confidence, UnlocalizedReason.IMAGE_ONLY)
        ) return false
        scratch.fill(0)
        val match = ImageDetectionEvidence(0, box, raw.confidence)
        for ((cell, items) in e.images) {
            if (cell !in 0 until 2400 || items.singleOrNull() != match) return false
            val index = cell ushr 6
            scratch[index] = scratch[index] or (1L shl (cell and 63))
        }
        return true
    }

    /** Inspect at one frozen clock tick. The caller owns the V0 values and any diagnostic copies. */
    fun active(frame: WorldFrameReference?, now: Long, permitted: Boolean): Boolean {
        advance(now)
        if (closed || inFlight || origin == 0L) return false
        val expected = if (targetSequence == 0L) seedSequence else targetSequence
        val capture = if (targetSequence == 0L) origin else targetCapture
        if (!permitted || frame == null || frame.run != run || frame.sequence != expected ||
            frame.captureNanos != capture
        ) {
            interrupt(now, "lost-read")
            return false
        }
        return targetSequence != 0L
    }

    /** The driver freezes the owner and its clock for the entire scan. No bitset escapes. */
    fun veto(cell: Int, frame: WorldFrameReference?, now: Long, permitted: Boolean): Boolean {
        require(cell in 0 until 2400)
        return active(frame, now, permitted) && (words[cell ushr 6] and (1L shl (cell and 63))) != 0L
    }
}
