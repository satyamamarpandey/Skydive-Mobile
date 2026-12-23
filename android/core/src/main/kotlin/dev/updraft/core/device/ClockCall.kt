package dev.updraft.core.device

import dev.updraft.core.commands.quote
import dev.updraft.core.policy.DeviceCap

/**
 * The clock actions of docs/PHONE-COVERAGE-SPEC.md 5.3 (phase C4c): an alarm or a timer created without showing the clock app, and the one that rings
 * dismissed or snoozed. They are carried out through the clock app's own documented actions like a hand-off, but they do commit one thing on purpose (C-4: an alarm or a timer is
 * created), so they are their own group and run announced. A time that could be two times is never made here: the matcher asks first.
 */
sealed interface ClockCall : LaunchCall {
    override val cap: DeviceCap get() = DeviceCap.CLOCK
    override val announce: String? get() = plain

    /** An alarm at [hour]:[minute] (24-hour), with an optional label. */
    data class Alarm(val hour: Int, val minute: Int, val label: String?) : ClockCall {
        init {
            require(hour in 0..23 && minute in 0..59)
        }

        val time: String get() = "${two(hour)}:${two(minute)}"
        override val line get() = "device alarm ${quote(time)}" + (label?.let { " ${quote(it)}" } ?: "")
        override val plain get() = "Alarm at " + spoken(hour, minute) + (label?.let { ": $it" } ?: "")
        override val audit get() = "Set an alarm"
    }

    /** A timer of [seconds] (1 to 86,400), with an optional label. */
    data class Timer(val seconds: Int, val label: String?) : ClockCall {
        init {
            require(seconds in MIN_SECONDS..MAX_SECONDS)
        }

        override val line get() = "device timer $seconds" + (label?.let { " ${quote(it)}" } ?: "")
        override val plain get() = "Timer for " + length(seconds) + (label?.let { ": $it" } ?: "")
        override val audit get() = "Set a timer"
    }

    /** Dismiss the alarm that rings (`ALARM_SEARCH_MODE_NEXT`). Not reversible by Updraft. */
    data object Dismiss : ClockCall {
        override val line get() = "device alarm dismiss"
        override val plain get() = "Stopping the alarm"
        override val audit get() = "Dismiss the alarm"
    }

    data object Snooze : ClockCall {
        override val line get() = "device alarm snooze"
        override val plain get() = "Snoozing the alarm"
        override val audit get() = "Snooze the alarm"
    }

    companion object {
        /** Two digits, no locale involved. */
        fun two(n: Int): String = n.toString().padStart(2, '0')

        const val MIN_SECONDS = 1
        const val MAX_SECONDS = 86_400
        private val HHMM = Regex("([01]\\d|2[0-3]):([0-5]\\d)")

        /** "7:30 in the morning": the time said back before the action (the person hears what was understood). */
        fun spoken(hour: Int, minute: Int): String {
            val h12 = if (hour % 12 == 0) 12 else hour % 12
            val part = when (hour) { 0 -> "at night"; in 1..11 -> "in the morning"; 12 -> "at noon"; in 13..17 -> "in the afternoon"; else -> "in the evening" }
            val m = if (minute == 0) "" else ":${two(minute)}"
            return if (hour == 0 && minute == 0) "midnight" else if (hour == 12 && minute == 0) "noon" else "$h12$m $part"
        }

        /** "10 minutes", "1 hour 30 minutes". */
        fun length(seconds: Int): String {
            val h = seconds / 3600
            val m = seconds % 3600 / 60
            val s = seconds % 60
            val parts = ArrayList<String>()
            if (h > 0) parts.add("$h hour" + if (h != 1) "s" else "")
            if (m > 0) parts.add("$m minute" + if (m != 1) "s" else "")
            if (s > 0) parts.add("$s second" + if (s != 1) "s" else "")
            return parts.joinToString(" ")
        }

        /** Reads a clock line, or null when [action] is not one. */
        fun parse(action: String, rest: List<String>, quoted: List<String>): DeviceCall.Companion.Parsed? {
            fun bad(why: String) = DeviceCall.Companion.Parsed.Bad(why)
            fun ok(c: ClockCall) = DeviceCall.Companion.Parsed.Ok(c)
            fun label(i: Int): String? = quoted.getOrNull(i)?.let { Slots.text(it, Slots.MAX_NAME) }
            return when (action) {
                "alarm" -> {
                    if (quoted.isEmpty() && rest.size == 1 && rest[0] == "dismiss") return ok(Dismiss)
                    if (quoted.isEmpty() && rest.size == 1 && rest[0] == "snooze") return ok(Snooze)
                    if (rest.isNotEmpty() || quoted.size !in 1..2) return bad("device alarm needs a time like \"07:30\", dismiss or snooze")
                    val m = HHMM.matchEntire(quoted[0]) ?: return bad("device alarm: the time is HH:MM, 24-hour")
                    if (quoted.size == 2 && label(1) == null) return bad("device alarm: the label is empty or too long")
                    ok(Alarm(m.groupValues[1].toInt(), m.groupValues[2].toInt(), label(1)))
                }
                "timer" -> {
                    if (rest.size != 1 || quoted.size > 1) return bad("device timer needs the seconds")
                    val s = rest[0]
                    if (s.isEmpty() || s.length > 5 || !s.all { it in '0'..'9' }) return bad("device timer needs the seconds")
                    val n = s.toInt()
                    if (n !in MIN_SECONDS..MAX_SECONDS) return bad("device timer is 1 to $MAX_SECONDS seconds")
                    if (quoted.size == 1 && label(0) == null) return bad("device timer: the label is empty or too long")
                    ok(Timer(n, label(0)))
                }
                else -> null
            }
        }
    }
}
