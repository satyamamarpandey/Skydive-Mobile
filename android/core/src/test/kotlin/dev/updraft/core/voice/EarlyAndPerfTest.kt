package dev.updraft.core.voice

import dev.updraft.core.instant.InstantMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarlyAndPerfTest {
    private val clock = Clock()
    private val m = EarlyMatcher(InstantMatcher(clock))
    private val en = listOf("en-US")

    @Test fun scrollPageAndClearAreEarlyAtOnce() {
        for (p in listOf("scroll down", "page down", "clear")) {
            val d = m.decide(p, en)
            assertNotNull(p, d)
            assertEquals(p, EarlyClass.NOW, d!!.klass)
        }
    }

    @Test fun backAndHomeWaitForTheirPartialToSettle() {
        assertEquals(EarlyClass.HOLD, m.decide("go back", en)!!.klass)
        assertEquals(EarlyClass.HOLD, m.decide("go home", en)!!.klass)
    }

    @Test fun numbersWaitAndConfirmIsNeverEarly() {
        assertEquals(EarlyClass.HOLD, m.decide("show numbers", en)!!.klass)
        assertEquals(EarlyClass.HOLD, m.decide("click 4", en)!!.klass)
        assertNull(m.decide("confirm 47", en))
    }

    @Test fun openingAnAppTypingAndTasksAreNotEarly() {
        assertNull(m.decide("open settings", en))
        assertNull(m.decide("type hello", en))
        assertNull(m.decide("send a message to anna saying hi", en))
        assertNull(m.decide("", en))
    }

    @Test fun anEarlyPeekDoesNotCountAsAScroll() {
        val inst = InstantMatcher(clock)
        val early = EarlyMatcher(inst)
        early.decide("scroll down", en)
        assertNull(inst.lastScroll)
    }

    @Test fun peekKindNamesTheKindWithoutRunningIt() {
        val inst = InstantMatcher(clock)
        assertEquals("scroll", inst.peekKind("scroll down", langs = en))
        assertNull(inst.peekKind("what is the weather", langs = en))
    }

    // ---------- perf ----------

    @Test fun beginAndEndRecordAStage() {
        val p = VoicePerf(clock = clock)
        p.begin(VoiceStage.MIC_TO_LISTENING, 100)
        assertEquals(60L, p.end(VoiceStage.MIC_TO_LISTENING, 160))
        assertEquals(1, p.list().size)
        assertNull(p.end(VoiceStage.MIC_TO_LISTENING, 200))
    }

    @Test fun theRingKeepsTwoHundred() {
        val p = VoicePerf(clock = clock)
        repeat(260) { p.record(VoiceStage.END_OF_SPEECH, it.toLong()) }
        assertEquals(200, p.list().size)
        assertEquals(60L, p.list().first().ms)
    }

    @Test fun theSummaryComparesWithTheBudgetTable() {
        val p = VoicePerf(clock = clock)
        for (ms in listOf(20L, 30L, 40L, 50L)) p.record(VoiceStage.EARLY_DECISION_TO_ACTION, ms)
        val s = p.summary().single()
        assertEquals(30L, s.medianMs)
        assertTrue(s.withinBudget)
        repeat(10) { p.record(VoiceStage.EARLY_DECISION_TO_ACTION, 400) }
        assertFalse(p.summary().single().withinBudget)
    }

    @Test fun theBudgetsAreTheNumbersOfSpec51() {
        assertEquals(80, VoiceStage.MIC_TO_LISTENING.medianMs); assertEquals(200, VoiceStage.MIC_TO_LISTENING.p95Ms)
        assertEquals(120, VoiceStage.WAKE_TO_LISTENING.medianMs); assertEquals(250, VoiceStage.WAKE_TO_LISTENING.p95Ms)
        assertEquals(400, VoiceStage.LISTEN_OWN_MIC.medianMs); assertEquals(700, VoiceStage.LISTEN_OWN_MIC.p95Ms)
        assertEquals(60, VoiceStage.EARLY_DECISION_TO_ACTION.medianMs); assertEquals(150, VoiceStage.EARLY_DECISION_TO_ACTION.p95Ms)
        assertEquals(350, VoiceStage.END_OF_SPEECH.medianMs); assertEquals(600, VoiceStage.END_OF_SPEECH.p95Ms)
        assertEquals(150, VoiceStage.END_OF_SPEECH_TO_FIRST_ACTION_INSTANT.medianMs)
    }

    @Test fun anEarlyDecisionOnAPartialIsWellInsideItsJvmBudget() {
        // The 60 ms budget row is a JVM-measurable stage: matching a partial must be cheap (warm-up first, then the median of 200).
        repeat(50) { m.decide("scroll down", en) }
        val times = (1..200).map { val t0 = System.nanoTime(); m.decide("scroll down", en); (System.nanoTime() - t0) / 1_000_000.0 }.sorted()
        assertTrue("median ${times[100]} ms", times[100] < VoiceStage.EARLY_DECISION_TO_ACTION.medianMs)
        assertTrue("p95 ${times[190]} ms", times[190] < VoiceStage.EARLY_DECISION_TO_ACTION.p95Ms)
    }

    @Test fun aPerfEntryHoldsNoContent() {
        val fields = PerfEntry::class.java.declaredFields.map { it.name }.toSet()
        assertEquals(setOf("stage", "ms", "atMs"), fields)
    }
}
