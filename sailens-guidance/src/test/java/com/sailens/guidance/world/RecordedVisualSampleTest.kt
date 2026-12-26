package com.sailens.guidance.world

import com.sailens.core.geometry.NormalizedRect
import com.sailens.guidance.evaluation.SealedCaptures
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.MessageDigest
import java.util.UUID
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

/**
 * Optional timing on stored pictures. Two neighbouring event JPEGs may span multiple decisions.
 * Their patch counts are diagnostic only. Never feed them to the observer as a live pair.
 */
class RecordedVisualSampleTest {
    private val threads = ManagementFactory.getThreadMXBean()
    private val allocations = threads as? com.sun.management.ThreadMXBean

    private data class Cost<T>(val value: T, val wall: Long, val cpu: Long?, val bytes: Long?)

    private inline fun <T> measure(action: () -> T): Cost<T> {
        val cpu = threads.currentThreadCpuTime
        val bytes = allocations?.currentThreadAllocatedBytes
        val start = System.nanoTime()
        val result = action()
        val elapsed = System.nanoTime() - start
        val allocated = bytes?.takeIf { it >= 0 }?.let { allocations.currentThreadAllocatedBytes - it }
        val used = if (cpu >= 0) threads.currentThreadCpuTime - cpu else null
        return Cost(result, elapsed, used, allocated)
    }

    private fun image(root: File, row: Map<String, String>, end: Int): ByteArray {
        val seq = row.getValue("seq$end").toLong()
        val path = "windows/" + seq.toString().padStart(6, '0') + ".jpg"
        check(row.getValue("path$end") == path)
        val file = File(root, path)
        check(file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()))
        check(!SealedCaptures.isSealed(file) && !SealedCaptures.isSealed(checkNotNull(file.parentFile)))
        val bytes = file.readBytes()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        check(hash == row.getValue("sha$end"))
        return bytes
    }

    // Read the JPEG Y samples directly. Keep sensor order; rotation belongs to the matcher.
    private fun luminance(bytes: ByteArray): ByteArray {
        val reader = ImageIO.getImageReadersByFormatName("JPEG").next()
        try {
            MemoryCacheImageInputStream(bytes.inputStream()).use { stream ->
                reader.input = stream
                val raster = reader.readRaster(0, null)
                check(raster.width == 1280 && raster.height == 720 && raster.numBands == 3)
                val result = ByteArray(1280 * 720)
                val samples = IntArray(1280)
                for (y in 0 until 720) {
                    raster.getSamples(0, y, 1280, 1, 0, samples)
                    for (x in samples.indices) result[y * 1280 + x] = samples[x].toByte()
                }
                return result
            }
        } finally {
            reader.dispose()
        }
    }

    @Test
    fun measureRecordedWindowsWithoutRenewingHistory() {
        val path = System.getenv("SAILENS_VISUAL_SAMPLES")
        assumeTrue("Optional open capture index", path != null)
        val captures = File(checkNotNull(System.getenv("SAILENS_OPEN_SESSIONS"))).readLines()
            .map(::File).associateBy { it.name }
        val records = File(checkNotNull(path)).readLines()
        val fields = records.first().split('\t')
        val rows = records.drop(1).map {
            val items = it.split('\t')
            check(fields.size == items.size)
            fields.zip(items).toMap()
        }
        check(rows.isNotEmpty())
        val out = File(checkNotNull(System.getenv("SAILENS_OPEN_RESULTS")), "cost.tsv")
        Files.newBufferedWriter(out.toPath(), CREATE_NEW).use { log ->
            log.appendLine("id\tseq0\tseq1\tround\tloadNs\tloadCpu\tloadBytes\tdecodeNs\tdecodeCpu\tdecodeBytes" +
                "\tmatchNs\tmatchCpu\tmatchBytes\tbackground\ttracked\tdu\tdv\tdecision")
            for (row in rows) {
                val id = row.getValue("id")
                val old = row.getValue("seq0").toLong()
                val current = row.getValue("seq1").toLong()
                val c0 = row.getValue("c0").toLong()
                val c1 = row.getValue("c1").toLong()
                check(old < current && c1 - c0 in 1 until 150 * MS)
                val directory = captures.getValue(id)
                check(!SealedCaptures.isSealed(directory))
                val box = NormalizedRect(row.getValue("x").toFloat(), row.getValue("y").toFloat(),
                    row.getValue("width").toFloat(), row.getValue("height").toFloat())
                val load = measure { image(directory, row, 0) to image(directory, row, 1) }
                val decode = measure { luminance(load.value.first) to luminance(load.value.second) }
                val (a, b) = decode.value
                val gate = SingleGapObserver(UUID.fromString(id), 150 * MS)
                val slot = HandheldTrial(gate) { c0 }
                check(!slot.installed && slot.empty)
                val initial = slot.install { _, _ -> error("No publication evidence on a JPEG") }
                slot.remove()
                check(!slot.installed && slot.empty)
                val replacement = slot.install { _, _ -> error("Cannot restore a seed on reconnect") }
                slot.withdraw(initial)
                check(slot.installed && slot.empty)
                var first: VisualCorrespondence.Result? = null
                repeat(3) { round ->
                    val match = measure {
                        VisualCorrespondence().compare(a, b, box, floorKnown = false)
                    }
                    val v = match.value
                    if (round == 0) first = v
                    check(v == first && v.motion == null && v.decision == "no-scale")
                    val io = if (round == 0) listOf(load.wall, load.cpu, load.bytes, decode.wall, decode.cpu,
                        decode.bytes) else List(6) { null }
                    log.appendLine((listOf(id, old, current, round) + io + listOf(match.wall, match.cpu,
                        match.bytes, v.found, v.tracked, v.du, v.dv, v.decision)).joinToString("\t"))
                }
                slot.withdraw(replacement)
                gate.advance(row.getValue("decision1Ns").toLong())
                check(!slot.installed && slot.empty)
            }
        }
    }
}
