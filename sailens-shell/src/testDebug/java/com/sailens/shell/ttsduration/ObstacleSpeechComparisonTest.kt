package com.sailens.shell.ttsduration

import com.sailens.shell.device.eventResolver
import com.sailens.shell.ttsduration.TtsDurationProbe.Measurement
import com.sailens.shell.ttsduration.TtsDurationProbe.Report
import com.sailens.shell.ttsduration.TtsDurationProbe.Sentence
import com.sailens.shell.ttsduration.TtsDurationProbe.Trial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ObstacleSpeechComparisonTest {
    @Test
    fun `quick comparisons are a subset of the complete bilingual pairs with stable IDs`() {
        for ((locale, quickSize, size) in listOf(Triple(Locale.SIMPLIFIED_CHINESE, 24, 78), Triple(Locale.US, 22, 63))) {
            val resolver = eventResolver(locale)
            val quick = ObstacleSpeechComparison.sentences(locale, resolver, quick = true)
            val full = ObstacleSpeechComparison.sentences(locale, resolver, quick = false)
            assertEquals(quickSize, quick.size)
            assertEquals(size, full.size)
            assertEquals(size, full.distinctBy { it.variant }.size)
            assertEquals(size, full.distinctBy { it.text to it.minimumSpeechRate }.size)
            assertTrue(full.containsAll(quick))
            for (sentence in full) {
                val warning = sentence.variant.endsWith("警")
                assertEquals(if (warning) 1.65f else 1.3f, sentence.rateFor(1.3f))
                assertEquals(2f, sentence.rateFor(2f))
                assertFalse(sentence.text.endsWith("小心") || sentence.text.endsWith("Caution."))
            }
            val pairs = full.filter { it.variant.startsWith("C") }.groupBy { it.key }
            assertEquals(21, pairs.size)
            for (pair in pairs.values) assertEquals(setOf('常', '警'), pair.map { it.variant.last() }.toSet())
        }
    }

    @Test
    fun `critical but not near compares against the plain control and near gets the old prefix`() {
        val locale = Locale.SIMPLIFIED_CHINESE
        val quick = ObstacleSpeechComparison.sentences(locale, eventResolver(locale), quick = true)
            .associate { it.variant to it.text }
        assertEquals("前方有车辆", quick["O中02原"])
        assertEquals("前方有车", quick["C中02警"])
        assertEquals("注意，右侧有车辆", quick["O中08近"])
        assertEquals("右侧有车", quick["C中08警"])
        assertEquals("右侧有人", quick["C中07常"])
    }

    @Test
    fun `failed trials retain available timestamps without contributing a completion time`() {
        val sentence = Sentence("event_obstacle_center", "C英03警", "Obstacle ahead")
        val measurement = Measurement(
            sentence,
            listOf(
                Trial(1, 4, 0, 20_000_000, 920_000_000),
                Trial(2, 3, 0, 10_000_000, null),
                Trial(3, 1, 0, null, null),
            ),
        )
        assertEquals(2, measurement.failures)
        assertEquals(listOf(900.0), measurement.durationsMs)
        assertEquals(listOf(20.0, 10.0), measurement.startLatenciesMs)
        val report = Report(Locale.US, "engine", 1.3f, listOf(measurement), null)
        val file = TtsDurationProbe.markdown(report, "now")
        assertTrue(file.contains("| 900.0 | 900.0 | 20.0 / 10.0 | 15.0 | 2 |"))
        assertTrue(file.contains("| 2 | 3 | event_obstacle_center | C英03警 | 0 | 10000000 | - |"))
        assertFalse(TtsDurationProbe.markdown(report, "now", includeTrials = false).contains("| round |"))
    }
}
