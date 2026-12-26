package com.sailens.guidance.world

import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW

/** The ledger copies only observations. Logging and the cost of verifying each bit are outside the kernel. */
internal class GapAudit(private val name: String, private val ttl: Long?,
    private val rotation: RotationTrial? = null,
    private val handheld: HandheldTrial? = null) : AutoCloseable {
    private fun file(ext: String) = System.getenv("SAILENS_GAP_LEDGER")?.let {
        Files.newBufferedWriter(File(it, "$name.$ext").toPath(), CREATE_NEW)
    }

    private val journal = file("gap")
    private val costs = file("cost")
    private val threads = ManagementFactory.getThreadMXBean()
    private val heap = threads as? com.sun.management.ThreadMXBean
    private val thread = Thread.currentThread().id
    private val memory = ManagementFactory.getMemoryMXBean()
    var bits = ""
        private set
    var surfaces = ""
        private set

    init {
        journal?.appendLine("phase\tnow\tseq\tttl\tepoch\treason\tsource\tsample\tc0\tbits\tsurface")
        costs?.appendLine("phase\twallNs\tcpuNs\tthreadBytes\tusedHeap")
    }

    fun <T> measure(phase: String, work: () -> T): T {
        if (costs == null) return work()
        val cpu = threads.currentThreadCpuTime
        val bytes = heap?.getThreadAllocatedBytes(thread)
        val wall = System.nanoTime()
        try {
            return work()
        } finally {
            val elapsed = System.nanoTime() - wall
            val allocated = bytes?.let { heap!!.getThreadAllocatedBytes(thread) - it }
            val used = threads.currentThreadCpuTime - cpu
            costs.appendLine("$phase\t$elapsed\t$used\t$allocated\t" + memory.heapMemoryUsage.used)
        }
    }

    fun observe(phase: String, now: Long, s: Scan, observer: SingleGapObserver?, permitted: Boolean) {
        val cells = s.cells.toCharArray()
        val flags = CharArray(2400) { '0' }
        val temporal = observer?.active(s.frame, now, permitted) == true
        val corrected = if (observer == null) null else rotation?.layer(observer, s.frame, now, temporal)?.mask
        val matched = handheld?.read(phase, s, temporal, permitted)
        val active = when {
            handheld != null -> matched != null
            rotation != null -> corrected?.isEmpty == false
            else -> temporal
        }
        measure("bit-scan") {
            if (observer != null) for (i in flags.indices) {
                val veto = when {
                    handheld != null -> i == matched
                    rotation != null -> corrected?.get(i) == true
                    else -> observer.veto(i, s.frame, now, permitted)
                }
                if (veto) {
                    flags[i] = '1'
                    cells[i] = 'U'
                }
            }
        }
        bits = flags.concatToString()
        surfaces = cells.concatToString()
        check(active == ('1' in bits))
        if (active) {
            checkNotNull(observer)
            check(now - observer.origin in 0 until checkNotNull(ttl) * MS)
            check(checkNotNull(s.frame).sequence == observer.sourceSequence + 1L)
            check(permitted && s.images.isEmpty() && s.contacts.isEmpty() && s.risks.isEmpty())
        }
        for (i in flags.indices) {
            check(cells[i] == s.cells[i] || (s.surface(i) && cells[i] == 'U' && flags[i] == '1'))
        }
        journal?.appendLine(listOf(phase, now, s.frame?.sequence, ttl, observer?.epoch, observer?.reason,
            observer?.sourceSequence, observer?.sourceNumber, observer?.origin, bits, surfaces).joinToString("\t"))
    }

    override fun close() {
        costs?.close()
        journal?.close()
    }
}
