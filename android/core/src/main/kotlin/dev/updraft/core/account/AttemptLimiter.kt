package dev.updraft.core.account

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Where the limiter keeps its counts: outside the vault, holding no account data (3.12). */
interface LimiterStorage {
    fun read(): String?
    fun write(text: String)
    fun clear()
}

/** A limiter store that forgets at the end of the process (tests, and the fallback when a file cannot be written). */
class MemoryLimiterStorage : LimiterStorage {
    private var text: String? = null
    override fun read(): String? = text
    override fun write(text: String) { this.text = text }
    override fun clear() { text = null }
}

/** What an email of one kind has to wait for: [waitMs] until the next may go out, [dayLimit] when five already went in the last 24 hours. */
data class EmailWait(val waitMs: Long, val dayLimit: Boolean)

enum class MailKind(val key: String) { VERIFY("verify"), RESET("reset") }

/**
 * The courtesy limiter (docs/ACCOUNTS-SPEC.md 3.12). One per install. It is UX, not security: anyone can call the REST API directly.
 *
 * Password attempts: after each failure wait 1, 2, 4 ... up to 60 s; forgotten after 15 minutes without a failure and on success.
 * `TOO_MANY_ATTEMPTS_TRY_LATER`: a 5 minute pause for every password request.
 * Emails (per kind): one per 60 s, five per rolling day, the first one included.
 * Persisted by [storage] with only counts and times, never an address, a token or an id.
 */
class AttemptLimiter(private val clock: Clock, private val storage: LimiterStorage = MemoryLimiterStorage()) {
    private class State(var f: Int = 0, var last: Long = 0, var until: Long = 0, val mail: MutableMap<String, MutableList<Long>> = mutableMapOf("verify" to mutableListOf(), "reset" to mutableListOf()))

    private fun clamp(v: Long?, t: Long, ahead: Long = 0): Long = if (v != null && v >= 0) minOf(v, t + ahead) else 0

    @Synchronized private fun load(): State {
        val t = clock.now()
        val s = State()
        try {
            val raw = storage.read()?.let { Json.parseToJsonElement(it).jsonObject }
            if (raw != null) {
                val f = (raw["f"] as? JsonPrimitive)?.longOrNull
                s.f = if (f != null && f > 0) minOf(f, 64).toInt() else 0
                s.last = clamp((raw["last"] as? JsonPrimitive)?.longOrNull, t)
                s.until = clamp((raw["until"] as? JsonPrimitive)?.longOrNull, t, TOO_MANY_PAUSE_MS) // a clock set back cannot stretch a pause
                val mail = raw["mail"] as? JsonObject
                for (k in listOf("verify", "reset")) {
                    val list = (mail?.get(k) as? JsonArray) ?: JsonArray(emptyList())
                    s.mail[k] = list.mapNotNull { clamp((it as? JsonPrimitive)?.longOrNull, t).takeIf { x -> x > 0 && t - x < DAY } }.takeLast(EMAIL_PER_DAY).toMutableList()
                }
            }
        } catch (_: RuntimeException) {
            // unreadable: start fresh
        }
        if (s.f > 0 && t - s.last >= FAILURE_FORGET_MS) s.f = 0
        return s
    }

    private fun save(s: State) {
        try {
            val json = buildJsonObject {
                put("f", s.f)
                put("last", s.last)
                put("until", s.until)
                put("mail", buildJsonObject { for ((k, v) in s.mail) put(k, buildJsonArray { v.forEach { add(JsonPrimitive(it)) } }) })
            }
            storage.write(json.toString())
        } catch (_: RuntimeException) {
            // the limiter is a courtesy
        }
    }

    private fun delayFor(failures: Int): Long = if (failures <= 0) 0 else minOf(BACKOFF_CAP_MS, 1000L shl minOf(failures - 1, 20))

    /** Milliseconds until the next password request may be sent (0: now). */
    @Synchronized fun passwordWaitMs(): Long {
        val s = load()
        val t = clock.now()
        return maxOf(0L, s.until - t, if (s.f > 0) s.last + delayFor(s.f) - t else 0L)
    }

    @Synchronized fun recordPasswordFailure() { val s = load(); s.f += 1; s.last = clock.now(); save(s) }
    @Synchronized fun recordPasswordSuccess() { val s = load(); s.f = 0; s.last = 0; s.until = 0; save(s) }
    @Synchronized fun recordTooMany() { val s = load(); s.until = clock.now() + TOO_MANY_PAUSE_MS; save(s) }

    @Synchronized fun emailWait(kind: MailKind): EmailWait {
        val s = load()
        val t = clock.now()
        val list = s.mail.getValue(kind.key)
        val gap = if (list.isNotEmpty()) maxOf(0L, list.last() + EMAIL_GAP_MS - t) else 0L
        if (list.size >= EMAIL_PER_DAY) return EmailWait(maxOf(gap, list.first() + DAY - t), true)
        return EmailWait(gap, false)
    }

    @Synchronized fun recordEmail(kind: MailKind) {
        val s = load()
        val list = s.mail.getValue(kind.key)
        list.add(clock.now())
        s.mail[kind.key] = list.takeLast(EMAIL_PER_DAY).toMutableList()
        save(s)
    }

    @Synchronized fun clear() { try { storage.clear() } catch (_: RuntimeException) { /* nothing to remove */ } }

    companion object {
        private const val MIN = 60_000L
        const val BACKOFF_CAP_MS: Long = 60_000
        const val FAILURE_FORGET_MS: Long = 15 * MIN
        const val TOO_MANY_PAUSE_MS: Long = 5 * MIN
        const val EMAIL_GAP_MS: Long = 60_000
        const val EMAIL_PER_DAY: Int = 5
        private const val DAY: Long = 24 * 60 * MIN
    }
}
