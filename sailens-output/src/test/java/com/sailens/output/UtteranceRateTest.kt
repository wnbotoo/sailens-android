package com.sailens.output

import org.junit.Assert.assertEquals
import org.junit.Test

class UtteranceRateTest {
    private val regular = UtteranceLedger.Entry("normal", "text", null, null)
    private val fast = regular.copy(id = "fast", minimumSpeechRate = 1.65f)

    @Test
    fun rateIsLocalToTheSubmissionIncludingRequeues() {
        val entries = listOf(regular, fast, regular, fast.copy(id = "again"), regular)
        assertEquals(listOf(1.3f, 1.65f, 1.3f, 1.65f, 1.3f), entries.map { it.rateFor(1.3f) })
        assertEquals(2.1f, fast.rateFor(2.1f))
        assertEquals(0.7f, regular.rateFor(0.7f))
        assertEquals(1.65f, fast.rateFor(0.7f))
        assertEquals(3f, fast.copy(minimumSpeechRate = 4f).rateFor(1f))
    }
}
