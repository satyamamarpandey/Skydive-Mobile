package dev.updraft.android.ui

import dev.updraft.android.model.AppController
import java.time.Instant

/** "just now", "5 min ago", "3 h ago", "2 d ago" in the language in use (the catalog keys of the PWA's activity list). */
fun agoText(c: AppController, thenMs: Long, nowMs: Long): String {
    val min = Math.max(0L, (nowMs - thenMs) / 60_000L)
    return when {
        min < 1 -> c.t("apps.ago.now")
        min < 60 -> c.t("apps.ago.min", "n" to min)
        min < 60 * 24 -> c.t("apps.ago.hour", "n" to min / 60)
        else -> c.t("apps.ago.day", "n" to min / (60 * 24))
    }
}

fun isoToMs(iso: String?): Long? = try { if (iso.isNullOrEmpty()) null else Instant.parse(iso).toEpochMilli() } catch (_: java.time.format.DateTimeParseException) { null }
