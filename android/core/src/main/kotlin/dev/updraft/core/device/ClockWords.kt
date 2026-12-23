package dev.updraft.core.device

import dev.updraft.core.text.fold
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The day an event is on, as said: today, tomorrow or the next such weekday. */
enum class Day(val word: String) {
    TODAY("today"), TOMORROW("tomorrow"), MONDAY("monday"), TUESDAY("tuesday"), WEDNESDAY("wednesday"), THURSDAY("thursday"), FRIDAY("friday"), SATURDAY("saturday"), SUNDAY("sunday"),
    ;

    companion object {
        fun of(word: String): Day? = entries.firstOrNull { it.word == word }
    }
}

/**
 * When an event starts, in the one written form `device event` carries: `tomorrow 15:00`, `friday 09:00`, `today`, `15:00`. [hour] and [minute] are both
 * set or both null; a day without a time is an all-day event, a time without a day is today. The Android side turns it into a start time with the
 * phone's own calendar and clock.
 */
data class EventWhen(val day: Day?, val hour: Int?, val minute: Int?) {
    init {
        require((hour == null) == (minute == null)) { "hour and minute go together" }
        require(day != null || hour != null) { "an event time names a day or a time" }
    }

    val text: String get() = listOfNotNull(day?.word, hour?.let { "${ClockCall.two(it)}:${ClockCall.two(minute!!)}" }).joinToString(" ")

    companion object {
        private val HHMM = Regex("([01]\\d|2[0-3]):([0-5]\\d)")

        /** Reads the written form; anything else is null. */
        fun parse(s: String): EventWhen? {
            val parts = s.trim().split(' ')
            if (parts.isEmpty() || parts.size > 2 || parts.any { it.isEmpty() }) return null
            var day: Day? = null
            var time: String? = null
            for ((i, p) in parts.withIndex()) {
                val d = Day.of(p)
                if (d != null && i == 0) day = d else if (HHMM.matches(p) && time == null) time = p else return null
            }
            val m = time?.let { HHMM.matchEntire(it)!! }
            return if (day == null && m == null) null else EventWhen(day, m?.groupValues?.get(1)?.toInt(), m?.groupValues?.get(2)?.toInt())
        }
    }
}

/**
 * Time and duration words of one language (the `clock` object of `shared/data/device-grammar/<lang>.json`), and the readers built on them. Pure and
 * strict: a reading is exact, ambiguous (a 12-hour time with no am or pm: it is **asked**, never guessed) or nothing. Phase C10 adds the other languages
 * by adding their words; the code does not change.
 */
class ClockWords(private val raw: JsonObject?) {
    private fun norm(t: String): String = fold(t).replace("'", "").replace(".", "").replace("\u2019", "").trim(',', ';', ':')

    private fun split(s: String): List<String> = s.split(' ', '-').map { norm(it) }.filter { it.isNotEmpty() }

    private fun seqs(key: String): List<List<String>> = ((raw?.get(key) as? JsonArray) ?: JsonArray(emptyList())).map { split((it as JsonPrimitive).content) }.filter { it.isNotEmpty() }

    private fun words(key: String): Set<String> = seqs(key).filter { it.size == 1 }.map { it[0] }.toSet()

    private val numbers: Map<String, Int> = ((raw?.get("numbers") as? JsonObject) ?: JsonObject(emptyMap())).entries.associate { norm(it.key) to (it.value as JsonPrimitive).content.toInt() }
    private val am = seqs("am")
    private val pm = seqs("pm")
    private val noon = seqs("noon")
    private val midnight = seqs("midnight")
    private val morning = seqs("morning")
    private val afternoon = seqs("afternoon")
    private val evening = seqs("evening")
    private val night = seqs("night")
    private val half = words("half")
    private val quarter = words("quarter")
    private val past = words("past")
    private val toWord = words("to")
    private val oclock = words("oclock")
    private val oh = words("oh")
    private val article = words("a")
    private val and = words("and")
    private val minuteWord = words("minuteWord")
    private val halfAnHour = seqs("halfAnHour")
    private val at = words("at")
    private val on = words("on")
    private val unitSecond = words("second")
    private val unitMinute = words("minute")
    private val unitHour = words("hour")
    private val days: Map<String, Day> = ((raw?.get("days") as? JsonObject) ?: JsonObject(emptyMap())).entries.flatMap { (k, v) ->
        val d = Day.of(k)
        if (d == null) emptyList() else (v as JsonArray).map { norm((it as JsonPrimitive).content) to d }
    }.toMap()

    /** What Updraft asks when a time could be two: said aloud, nothing is set. */
    val askText: String = (raw?.get("ask") as? JsonPrimitive)?.content ?: "Morning or evening?"

    /** What it says when a timer is out of range. */
    val rangeText: String = (raw?.get("range") as? JsonPrimitive)?.content ?: "A timer can be from 1 second to 24 hours."

    /** A time of day as read. */
    sealed interface Time {
        data class Exact(val hour: Int, val minute: Int) : Time
        /** [hour12] is 1 to 12: the person did not say morning or evening. */
        data class Ambiguous(val hour12: Int, val minute: Int) : Time
    }

    sealed interface Dur {
        data class Ok(val seconds: Int) : Dur
        data object OutOfRange : Dur
    }

    /** A day and a time read from the tail of an event sentence. */
    class WhenRead(val day: Day?, val time: Time?)

    private fun toks(tokens: List<String>): List<String> = tokens.flatMap { split(it) }

    private fun endsWith(t: List<String>, phrases: List<List<String>>): Int {
        var best = 0
        for (p in phrases) if (p.size > best && p.size < t.size && t.subList(t.size - p.size, t.size) == p) best = p.size
        return best
    }

    private fun isDigits(s: String) = s.isNotEmpty() && s.all { it in '0'..'9' }

    /** A whole number at [i]: digits (at most 4) or spelled out ("twenty five"); the value and how many tokens it used. */
    private fun numberAt(t: List<String>, i: Int, maxDigits: Int = 4): Pair<Int, Int>? {
        val s = t.getOrNull(i) ?: return null
        if (isDigits(s)) return if (s.length <= maxDigits) s.toInt() to 1 else null
        val v = numbers[s] ?: return null
        if (v in 20..90 && v % 10 == 0) {
            val u = t.getOrNull(i + 1)?.let { numbers[it] }
            if (u != null && u in 1..9) return (v + u) to 2
        }
        return v to 1
    }

    private enum class Mark { AM, PM, MORNING, AFTERNOON, EVENING, NIGHT }

    private class Core(val hour: Int, val minute: Int, val h24: Boolean)

    /** Reads a time of day from [tokens] (the words after "for" or "at"). Null when it is not one. */
    fun time(tokens: List<String>): Time? {
        var t = toks(tokens)
        if (t.isEmpty()) return null
        if (t.size == 1 && noon.any { it == t }) return Time.Exact(12, 0)
        if (t.size == 1 && midnight.any { it == t }) return Time.Exact(0, 0)
        if (noon.any { it == t }) return Time.Exact(12, 0)
        if (midnight.any { it == t }) return Time.Exact(0, 0)
        var mark: Mark? = null
        for ((m, list) in listOf(Mark.MORNING to morning, Mark.AFTERNOON to afternoon, Mark.EVENING to evening, Mark.NIGHT to night, Mark.AM to am, Mark.PM to pm)) {
            val n = endsWith(t, list)
            if (n > 0) { mark = m; t = t.subList(0, t.size - n); break }
        }
        // "7 30 am": the marker may also stand as the last token glued to digits ("7:30pm", "730am")
        if (mark == null && t.isNotEmpty()) {
            val last = t.last()
            glued@ for ((m, list) in listOf(Mark.AM to am, Mark.PM to pm)) for (p in list) if (p.size == 1 && last.length > p[0].length && last.endsWith(p[0]) && isDigits(last.dropLast(p[0].length).replace(":", ""))) {
                mark = m
                t = t.dropLast(1) + last.dropLast(p[0].length)
                break@glued
            }
        }
        if (t.isEmpty()) return null
        val core = core(t) ?: return null
        return resolve(core, mark)
    }

    private fun core(t: List<String>): Core? {
        fun hourOf(i: Int): Pair<Int, Int>? = numberAt(t, i)?.takeIf { it.first in 1..12 }
        // half past six, quarter past six, quarter to seven
        if (t.size >= 3 && t[0] in half && t[1] in past) { val h = hourOf(2) ?: return null; return if (2 + h.second == t.size) Core(h.first, 30, false) else null }
        if (t.size >= 3 && t[0] in quarter && (t[1] in past || t[1] in toWord)) {
            val h = hourOf(2) ?: return null
            if (2 + h.second != t.size) return null
            return if (t[1] in past) Core(h.first, 15, false) else Core(if (h.first == 1) 12 else h.first - 1, 45, false)
        }
        // ten past six, twenty five to seven, ten minutes to seven
        run {
            val n = numberAt(t, 0) ?: return@run
            if (n.first !in 1..59) return@run
            var i = n.second
            if (t.getOrNull(i) in minuteWord) i++
            val rel = t.getOrNull(i) ?: return@run
            if (rel !in past && rel !in toWord) return@run
            val h = hourOf(i + 1) ?: return null
            if (i + 1 + h.second != t.size) return null
            return if (rel in past) Core(h.first, n.first, false) else Core(if (h.first == 1) 12 else h.first - 1, 60 - n.first, false)
        }
        // six o'clock
        if (t.size >= 2 && t.last() in oclock) { val h = numberAt(t, 0) ?: return null; return if (h.second == t.size - 1 && h.first in 1..12) Core(h.first, 0, false) else null }
        // 7:30, 07:30
        if (t.size == 1 && t[0].contains(':')) {
            val p = t[0].split(':')
            if (p.size != 2 || !isDigits(p[0]) || !isDigits(p[1]) || p[0].length !in 1..2 || p[1].length != 2) return null
            val h = p[0].toInt()
            val m = p[1].toInt()
            if (h > 23 || m > 59) return null
            return Core(h, m, p[0].length == 2 && p[0].startsWith("0") || h == 0 || h > 12)
        }
        // 730, 0730, 1930
        if (t.size == 1 && isDigits(t[0]) && t[0].length in 3..4) {
            val s = t[0].padStart(4, '0').let { if (t[0].length == 3) "0" + t[0] else it }
            val h = s.substring(0, 2).toInt()
            val m = s.substring(2).toInt()
            if (h > 23 || m > 59) return null
            return Core(h, m, t[0].length == 4 && t[0].startsWith("0") || h == 0 || h > 12)
        }
        // oh seven thirty (24-hour), seven thirty, seven oh five, seven
        var i = 0
        var lead = false
        if (t[0] in oh && t.size > 1) { lead = true; i = 1 }
        val hn = numberAt(t, i) ?: return null
        var hour = hn.first
        if (hour > 23) return null
        i += hn.second
        var minute = 0
        if (i < t.size) {
            if (t[i] in oh) {
                i++
                val mn = numberAt(t, i) ?: return null
                if (mn.first !in 0..9) return null
                minute = mn.first
                i += mn.second
            } else {
                val mn = numberAt(t, i) ?: return null
                if (mn.first > 59) return null
                // "seven five" is not a time; two digits or a spelled number of 10 and up is
                if (mn.first < 10 && !(isDigits(t[i]) && t[i].length == 2)) return null
                minute = mn.first
                i += mn.second
            }
            if (i != t.size) return null
        }
        val zeroLead = isDigits(t[if (lead) 1 else 0]) && t[if (lead) 1 else 0].length == 2 && t[if (lead) 1 else 0].startsWith("0")
        val h24 = lead || hour == 0 || hour > 12 || zeroLead
        return Core(hour, minute, h24)
    }

    private fun resolve(c: Core, mark: Mark?): Time? {
        val h = c.hour
        val m = c.minute
        if (m !in 0..59) return null
        if (c.h24) {
            if (mark == null) return Time.Exact(h, m)
            if (h > 12 || h == 0) return null
        }
        if (h !in 1..12) return null
        return when (mark) {
            null -> Time.Ambiguous(h, m)
            Mark.AM -> Time.Exact(if (h == 12) 0 else h, m)
            Mark.PM -> Time.Exact(if (h == 12) 12 else h + 12, m)
            Mark.MORNING -> if (h == 12) null else Time.Exact(h, m)
            Mark.AFTERNOON -> Time.Exact(if (h == 12) 12 else h + 12, m)
            Mark.EVENING -> if (h == 12) null else Time.Exact(h + 12, m)
            Mark.NIGHT -> Time.Exact(if (h == 12) 0 else if (h in 1..5) h else h + 12, m)
        }
    }

    /** True for an answer of "afternoon or evening" kind, false for "morning", null for words that are neither (the answer to the question of [askText]). */
    fun answer(tokens: List<String>): Boolean? {
        val t = toks(tokens)
        if (t.isEmpty()) return null
        if ((morning + am).any { it == t }) return false
        if ((afternoon + evening + night + pm).any { it == t }) return true
        // a bare "morning" / "evening"
        if (t.size == 1) {
            if (morning.any { it.last() == t[0] }) return false
            if ((afternoon + evening + night).any { it.last() == t[0] }) return true
        }
        return null
    }

    /** Puts a spoken-back answer onto an ambiguous time. */
    fun resolveAmbiguous(a: Time.Ambiguous, pm: Boolean): Time.Exact =
        Time.Exact(if (pm) (if (a.hour12 == 12) 12 else a.hour12 + 12) else (if (a.hour12 == 12) 0 else a.hour12), a.minute)

    /** A length of time ("10 minutes", "an hour and a half", "1 hour 30 minutes", "half an hour"); [Dur.OutOfRange] when it is not 1 second to 24 hours. */
    fun duration(tokens: List<String>): Dur? {
        val t = toks(tokens)
        if (t.isEmpty()) return null
        if (halfAnHour.any { it == t }) return Dur.Ok(1800)
        if (t.last() in and) return null
        var i = 0
        var total = 0L
        var groups = 0
        var lastUnit = 0L
        while (i < t.size) {
            if (t[i] in and && groups > 0) { i++; continue }
            // "and a half" after "an hour" / "a minute"
            if (t[i] in half && groups > 0 && lastUnit > 0) { total += lastUnit / 2; i++; lastUnit = 0; continue }
            if (t[i] in article && t.getOrNull(i + 1) in half && groups > 0 && lastUnit > 0) { total += lastUnit / 2; i += 2; lastUnit = 0; continue }
            val n: Pair<Int, Int>? = if (t[i] in article) 1 to 1 else numberAt(t, i, 6)
            if (n == null) return null
            val u = t.getOrNull(i + n.second) ?: return null
            val unit = when (u) { in unitSecond -> 1L; in unitMinute -> 60L; in unitHour -> 3600L; else -> return null }
            total += n.first.toLong() * unit
            lastUnit = unit
            groups++
            i += n.second + 1
            if (total > 10_000_000) return Dur.OutOfRange
        }
        if (groups == 0) return null
        return if (total in 1..86_400) Dur.Ok(total.toInt()) else Dur.OutOfRange
    }

    /** The day and the time at the end of an event sentence: `tomorrow at three`, `at 3 pm tomorrow`, `on friday`, `at noon`. Null when [tokens] are not exactly that. */
    fun whenOf(tokens: List<String>): WhenRead? {
        var t = toks(tokens)
        if (t.isEmpty()) return null
        var day: Day? = null
        if (t[0] in on && t.size > 1 && days.containsKey(t[1])) t = t.drop(1)
        if (days.containsKey(t[0])) { day = days[t[0]]; t = t.drop(1) } else if (days.containsKey(t.last())) {
            day = days[t.last()]
            t = t.dropLast(1)
            if (t.isNotEmpty() && t.last() in on) t = t.dropLast(1)
        }
        if (t.isEmpty()) return if (day != null) WhenRead(day, null) else null
        if (t[0] !in at) return null
        val time = time(t.drop(1)) ?: return null
        return WhenRead(day, time)
    }

    /** True when [word] is one the grammar treats as a digit word of a phone number ("zero" to "nine", "oh"). */
    fun digitWord(word: String): Int? {
        val w = norm(word)
        if (w in oh) return 0
        return numbers[w]?.takeIf { it in 0..9 }
    }
}
