package com.sailens.guidance.world

import com.sailens.core.geometry.NormalizedRect
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW

/**
 * Replay-only upper bound at decision entry. A candidate cannot publish a cell.
 * The recording has no proof of the current object, slot admission or authorised read.
 */
class RecordedConfidenceTest {
    private data class Entry(
        val run: Int,
        val seq: Long,
        val capture: Long,
        val decide: Long,
        val count: Int,
        val label: Int,
        val box: NormalizedRect?,
        val allowed: Boolean,
        val tracks: Int,
    )

    private class Counter(val hits: Int, private val span: Long) {
        private var revision = 0L
        private var installed = false
        private var run = -1
        private var seq = -1L
        private var label = -1

        // Only the newest measurement retains image coordinates. Older support has no spatial payload.
        private var newest: NormalizedRect? = null
        private var time = 0L
        private var before = 0L
        private var third = 0L

        init {
            require(hits in 1..3 && span in 150 * MS..500 * MS)
        }

        private fun clear() {
            newest = null
            label = -1
            time = 0
            before = 0
            third = 0
        }

        fun empty() = newest == null && time == 0L && before == 0L && third == 0L

        fun attach(): Long {
            clear()
            installed = true
            return ++revision
        }

        fun remove(ticket: Long) {
            if (ticket != revision) return
            installed = false
            revision++
            clear()
        }

        private fun invalidAge(now: Long, then: Long) = then <= 0 || now < then || now - then >= 150 * MS

        private fun overlaps(a: NormalizedRect, b: NormalizedRect): Boolean {
            val w = minOf(a.maxX, b.maxX) - maxOf(a.x, b.x)
            val h = minOf(a.maxY, b.maxY) - maxOf(a.y, b.y)
            if (w <= 0 || h <= 0) return false
            val intersection = w * h
            return intersection >= .5f * (a.width * a.height + b.width * b.height - intersection)
        }

        // Only reports a possible time window. It exposes neither a location nor a readable mark.
        fun observe(ticket: Long, f: Entry): Boolean {
            if (!installed || ticket != revision) return false
            if (run != f.run || f.seq != seq + 1 || invalidAge(f.decide, time)) clear()
            run = f.run
            seq = f.seq
            if (!f.allowed || f.tracks != 0 || invalidAge(f.decide, f.capture)) {
                clear()
                return false
            }
            if (f.count == 0) {
                val first = when (hits) {
                    1 -> time
                    2 -> before
                    else -> third
                }
                val possible = newest != null && first > 0 && f.capture > time && f.decide - first < span
                clear()
                return possible
            }
            val b = f.box
            if (f.count != 1 || b == null || f.label < 0) {
                clear()
                return false
            }
            val old = newest
            val compatible = hits > 1 && old != null && time < f.capture && label == f.label && overlaps(old, b)
            third = if (compatible && hits == 3 && before > 0 && f.decide - before < span) before else 0
            before = if (compatible) time else 0
            label = f.label
            time = f.capture
            newest = b
            return false
        }
    }

    private fun load(file: File): List<Entry> = file.useLines { lines ->
        lines.drop(1).map { row ->
            val x = row.split('\t')
            check(x.size == 15)
            val label = x[5].toInt()
            if (label >= 0) {
                check(x[4] == "1" && x[6].toFloat() in .4f..1f)
                check(label == 11 || label == 13 || label == 56 || label == 58)
            }
            val box = if (label < 0) null else NormalizedRect(
                x[7].toFloat(), x[8].toFloat(), x[9].toFloat(), x[10].toFloat(),
            )
            if (box != null) {
                check(box.x >= 0 && box.y >= 0 && box.width > 0 && box.height > 0)
                check(box.maxX <= 1 && box.maxY <= 1)
            }
            Entry(x[0].toInt(), x[1].toLong(), x[2].toLong(), x[3].toLong(), x[4].toInt(),
                label, box, x[11] == "1", x[12].toInt())
        }.toList()
    }

    private fun switches(data: List<Entry>, out: File) {
        Files.newBufferedWriter(out.resolve("switches.tsv").toPath(), CREATE_NEW).use { log ->
            log.appendLine("hits\tpossible\tdisabled\tdetach\treconnect\tstale\tcontinued\tsecondEmpty")
            for (hits in 1..3) {
                val gate = Counter(hits, 500 * MS)
                for (e in data) check(!gate.observe(0L, e) && gate.empty())
                // Reattach on every real prefix. A delayed removal from the old connection must
                // not interrupt the new generation, even when no three-hit gap is observable.
                val probe = Counter(hits, 500 * MS)
                var generation = probe.attach()
                for (e in data) {
                    if (e.box == null || !e.allowed || e.tracks != 0 ||
                        e.decide - e.capture !in 0 until 150 * MS
                    ) continue
                    val prior = generation
                    generation = probe.attach()
                    check(probe.empty())
                    check(!probe.observe(generation, e) && !probe.empty())
                    probe.remove(prior)
                    check(!probe.observe(prior, e) && !probe.empty())
                    probe.remove(generation)
                    check(probe.empty())
                }
                val original = gate.attach()
                var tested = 0
                var next = 0
                for (i in data.indices) {
                    val e = data[i]
                    if (!gate.observe(original, e)) continue
                    check(gate.empty() && e.count == 0 && e.decide - data[i - 1].capture in 0 until 150 * MS)
                    check(e.decide - data[i - hits].capture in 0 until 500 * MS)
                    // Change only the observer's lifecycle. All detections and times are recorded.
                    val slot = Counter(hits, 500 * MS)
                    var key = slot.attach()
                    for (j in i - hits until i) check(!slot.observe(key, data[j]))
                    check(!slot.empty())
                    slot.remove(key)
                    check(slot.empty() && !slot.observe(key, e))
                    val stale = key
                    key = slot.attach()
                    slot.remove(stale)
                    check(!slot.observe(stale, e) && !slot.observe(key, e) && slot.empty())
                    val continued = Counter(hits, 500 * MS)
                    val abandoned = continued.attach()
                    continued.remove(abandoned)
                    val valid = continued.attach()
                    for (j in i - hits until i) check(!continued.observe(valid, data[j]))
                    continued.remove(abandoned)
                    check(!continued.observe(abandoned, e) && !continued.empty())
                    check(continued.observe(valid, e) && continued.empty())
                    val more = data.getOrNull(i + 1)
                    if (more != null && more.run == e.run && more.seq == e.seq + 1 && more.count == 0) {
                        check(!continued.observe(valid, more) && continued.empty())
                        next++
                    }
                    tested++
                }
                log.appendLine(listOf(hits, tested, data.size, tested, tested, tested, tested, next).joinToString("\t"))
            }
        }
    }

    @Test
    fun measureRealRunsWithoutRestoringExpiredCoordinates() {
        val name = System.getenv("SAILENS_CONFIDENCE_INPUT")
        assumeTrue("Optional local chronological measurements", name != null)
        val data = load(File(checkNotNull(name)))
        val out = File(checkNotNull(System.getenv("SAILENS_OPEN_RESULTS")))
        check(data.isNotEmpty())
        data.zipWithNext().forEach { (a, b) ->
            if (a.run == b.run) check(a.seq < b.seq && a.capture < b.capture && a.decide <= b.decide)
            else check(a.run < b.run)
        }
        switches(data, out)
        val modes = listOf(0 to 150, 1 to 150, 2 to 150, 2 to 500, 3 to 150, 3 to 500)
        val expected = IntArray(modes.size)
        Files.newBufferedWriter(out.resolve("possible.tsv").toPath(), CREATE_NEW).use { log ->
            log.appendLine("hits\tspan\trun\tseq\tageNs\toldestNs")
            modes.forEachIndexed { j, (hits, span) ->
                val gate = Counter(maxOf(1, hits), span * MS)
                val key = if (hits == 0) 0L else gate.attach()
                for (i in data.indices) {
                    val e = data[i]
                    if (!gate.observe(key, e)) continue
                    val sinceLast = e.decide - data[i - 1].capture
                    val sinceFirst = e.decide - data[i - hits].capture
                    check(hits > 0 && sinceLast in 0 until 150 * MS && sinceFirst in 0 until span * MS)
                    check(e.count == 0 && gate.empty())
                    log.appendLine(listOf(hits, span, e.run, e.seq, sinceLast, sinceFirst).joinToString("\t"))
                    expected[j]++
                }
            }
        }

        val threads = ManagementFactory.getThreadMXBean()
        val allocation = threads as? com.sun.management.ThreadMXBean
        Files.newBufferedWriter(out.resolve("cost.tsv").toPath(), CREATE_NEW).use { log ->
            log.appendLine("round\torder\thits\tspan\tframes\tpossible\twallNs\tcpuNs\tbytes")
            // Rotate order. Measure the same stream, including rejections. Exclude input parsing and journal output.
            for (round in -12 until 36) for (position in modes.indices) {
                val j = (position + round + 12) % modes.size
                val (hits, span) = modes[j]
                val gate = Counter(maxOf(1, hits), span * MS)
                val key = if (hits == 0) 0L else gate.attach()
                var observed = 0
                val cpu = threads.currentThreadCpuTime
                val bytes = allocation?.currentThreadAllocatedBytes
                val start = System.nanoTime()
                for (i in data.indices) if (gate.observe(key, data[i])) observed++
                val elapsed = System.nanoTime() - start
                val allocated = bytes?.takeIf { it >= 0 }?.let { allocation.currentThreadAllocatedBytes - it }
                val used = if (cpu >= 0) threads.currentThreadCpuTime - cpu else null
                check(observed == expected[j])
                log.appendLine(listOf(round, position, hits, span, data.size, observed, elapsed, used, allocated)
                    .joinToString("\t"))
            }
        }
    }
}
