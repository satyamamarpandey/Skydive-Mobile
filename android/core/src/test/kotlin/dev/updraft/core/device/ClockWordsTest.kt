package dev.updraft.core.device

import dev.updraft.core.instant.DeviceGrammars
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Time of day, length of time and the day of an event, said in English (docs/PHONE-COVERAGE-SPEC.md 5.3, phase C4c). */
class ClockWordsTest {
    private val clock = DeviceGrammars.get("en")!!.clock

    private fun words(s: String) = s.lowercase().split(' ').filter { it.isNotEmpty() }

    private fun exact(h: Int, m: Int) = ClockWords.Time.Exact(h, m)

    private fun time(s: String) = clock.time(words(s))

    @Test fun twoHundredTimesParseToTheRightValueOrToAnAsk() {
        var n = 0
        fun same(said: String, want: ClockWords.Time?) { assertEquals(said, want, time(said)); n++ }
        for (h in 1..12) for (m in listOf(0, 5, 15, 30, 45)) {
            val mm = m.toString().padStart(2, '0')
            val am = if (h == 12) 0 else h
            val pm = if (h == 12) 12 else h + 12
            same("$h:$mm am", exact(am, m))
            same("$h:$mm pm", exact(pm, m))
            same("$h:$mm", ClockWords.Time.Ambiguous(h, m))
            same("$h $mm in the morning".let { if (h == 12) "$h:$mm am" else it }, exact(am, m))
            same("$h:$mm in the evening".let { if (h == 12) "$h:$mm pm" else it }, exact(pm, m))
        }
        // spoken
        same("seven thirty in the morning", exact(7, 30))
        same("seven thirty am", exact(7, 30))
        same("seven thirty", ClockWords.Time.Ambiguous(7, 30))
        same("seven", ClockWords.Time.Ambiguous(7, 0))
        same("seven pm", exact(19, 0))
        same("seven o'clock", ClockWords.Time.Ambiguous(7, 0))
        same("seven o'clock in the evening", exact(19, 0))
        same("six oh five am", exact(6, 5))
        same("six fifteen pm", exact(18, 15))
        same("twelve forty five pm", exact(12, 45))
        same("twelve forty five am", exact(0, 45))
        same("eleven twenty five at night", exact(23, 25))
        same("two at night", exact(2, 0))
        same("nine at night", exact(21, 0))
        same("half past six", ClockWords.Time.Ambiguous(6, 30))
        same("half past six in the evening", exact(18, 30))
        same("quarter past nine am", exact(9, 15))
        same("quarter to eight pm", exact(19, 45))
        same("quarter to one pm", exact(12, 45))
        same("ten to seven in the morning", exact(6, 50))
        same("twenty five past four pm", exact(16, 25))
        same("five minutes to nine am", exact(8, 55))
        same("noon", exact(12, 0))
        same("midday", exact(12, 0))
        same("midnight", exact(0, 0))
        same("7:30pm", exact(19, 30))
        same("7:30am", exact(7, 30))
        same("730 pm", exact(19, 30))
        same("730", ClockWords.Time.Ambiguous(7, 30))
        same("7 30 p m", exact(19, 30))
        same("7 30 a.m.", exact(7, 30))
        same("12 noon".let { "noon" }, exact(12, 0))
        same("12 in the afternoon", exact(12, 0))
        // 24-hour times are exact
        same("19:30", exact(19, 30))
        same("0730", exact(7, 30))
        same("07:30", exact(7, 30))
        same("00:05", exact(0, 5))
        same("23:59", exact(23, 59))
        same("nineteen thirty", exact(19, 30))
        same("oh seven thirty", exact(7, 30))
        same("twenty two fifteen", exact(22, 15))
        same("18", exact(18, 0))
        same("0", exact(0, 0))
        // not times
        for (bad in listOf("", "soon", "7 7", "7 75", "13:75", "24:00", "7:3", "seven seven", "half past", "quarter past thirteen", "7:30 pm am", "19:30 pm", "0 am", "13 am", "twelve in the morning", "12 in the evening", "25", "banana", "7 30 31")) {
            assertNull("\"$bad\"", time(bad)); n++
        }
        assertTrue("$n phrases", n >= 200)
    }

    @Test fun anAnswerIsOnlyMorningOrEveningWordsAndAnAmbiguousTimeTakesIt() {
        for (a in listOf("morning", "in the morning", "am", "a m", "this morning")) assertEquals(a, false, clock.answer(words(a)))
        for (a in listOf("evening", "in the evening", "pm", "p m", "afternoon", "in the afternoon", "tonight", "at night", "this evening")) assertEquals(a, true, clock.answer(words(a)))
        for (a in listOf("yes", "seven", "volume up", "no", "morning evening", "")) assertNull(a, clock.answer(words(a)))
        assertEquals(exact(7, 30), clock.resolveAmbiguous(ClockWords.Time.Ambiguous(7, 30), false))
        assertEquals(exact(19, 30), clock.resolveAmbiguous(ClockWords.Time.Ambiguous(7, 30), true))
        assertEquals(exact(0, 15), clock.resolveAmbiguous(ClockWords.Time.Ambiguous(12, 15), false))
        assertEquals(exact(12, 15), clock.resolveAmbiguous(ClockWords.Time.Ambiguous(12, 15), true))
    }

    private fun dur(s: String) = clock.duration(words(s))

    @Test fun lengthsOfTimeParseToSecondsAndOutOfRangeIsSaidNotSet() {
        val ok = mapOf(
            "10 minutes" to 600, "ten minutes" to 600, "1 minute" to 60, "a minute" to 60, "an hour" to 3600, "one hour" to 3600, "2 hours" to 7200, "90 seconds" to 90, "ninety seconds" to 90,
            "1 second" to 1, "a second" to 1, "30 seconds" to 30, "thirty seconds" to 30, "45 minutes" to 2700, "forty five minutes" to 2700, "1 hour 30 minutes" to 5400, "1 hour and 30 minutes" to 5400,
            "an hour and a half" to 5400, "two hours and a half" to 9000, "half an hour" to 1800, "half hour" to 1800, "a half hour" to 1800, "24 hours" to 86_400, "1440 minutes" to 86_400,
            "5 min" to 300, "5 mins" to 300, "2 hrs" to 7200, "1 hour 1 minute 1 second" to 3661, "twenty minutes" to 1200, "fifteen minutes" to 900, "three minutes" to 180,
            "one minute thirty seconds" to 90, "ninety nine seconds" to 99, "sixty seconds" to 60, "4 hours 5 minutes" to 14_700, "86400 seconds" to 86_400, "20 seconds" to 20,
        )
        for ((said, secs) in ok) assertEquals(said, ClockWords.Dur.Ok(secs), dur(said))
        for (said in listOf("25 hours", "1441 minutes", "86401 seconds", "100 hours", "9999 hours", "48 hours")) assertEquals(said, ClockWords.Dur.OutOfRange, dur(said))
        for (bad in listOf("", "soon", "ten", "minutes", "10 apples", "10 minutes 5", "and 5 minutes", "a lot", "1 hour and", "half")) assertNull("\"$bad\"", dur(bad))
        // zero seconds is out of range, not a timer
        assertEquals(ClockWords.Dur.OutOfRange, dur("0 seconds"))
    }

    private fun whenOf(s: String) = clock.whenOf(words(s))

    @Test fun theDayAndTimeAtTheEndOfAnEventSentence() {
        val r = whenOf("tomorrow at 3 pm")!!
        assertEquals(Day.TOMORROW, r.day)
        assertEquals(exact(15, 0), r.time)
        assertEquals(Day.FRIDAY, whenOf("on friday at 9 am")!!.day)
        assertEquals(Day.TODAY, whenOf("today")!!.day)
        assertNull(whenOf("today")!!.time)
        assertNull(whenOf("at noon")!!.day)
        assertEquals(exact(12, 0), whenOf("at noon")!!.time)
        assertEquals(Day.TOMORROW, whenOf("at 3 pm tomorrow")!!.day)
        assertEquals(ClockWords.Time.Ambiguous(3, 0), whenOf("tomorrow at three")!!.time)
        for (bad in listOf("", "soon", "tomorrow soon", "at", "on", "friday friday", "3 pm", "tomorrow 3 pm")) assertNull("\"$bad\"", whenOf(bad))
        assertEquals("tomorrow 15:00", EventWhen(Day.TOMORROW, 15, 0).text)
        assertEquals("friday", EventWhen(Day.FRIDAY, null, null).text)
        assertEquals("09:05", EventWhen(null, 9, 5).text)
    }
}
