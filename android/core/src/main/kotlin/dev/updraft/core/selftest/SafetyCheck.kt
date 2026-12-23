package dev.updraft.core.selftest

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Where the record of the last self-test is kept (one small file in app-private storage). */
interface SafetyStore {
    fun read(): String?
    fun write(text: String)
}

/**
 * What a record is valid for: the app (version and flavor), the OS (build fingerprint, security patch, ICU version) and the case file itself. A change of
 * any of them means the test runs again; so does a record that says it failed.
 */
class SafetyKey(val app: String, val os: String, val cases: String) {
    fun encode(): String = "$app|$os|$cases"
}

enum class SafetyState { PENDING, PASSED, FAILED }

/**
 * A13: acting is allowed only while this is [SafetyState.PASSED]. It is PENDING until [ensure] ran, so a caller that forgot to run it finds acting
 * disabled, never enabled. [actingAllowed] runs [ensure] itself on first use, so the order of start-up does not matter.
 */
class SafetyCheck(
    private val store: SafetyStore,
    private val cases: () -> String?,
    private val key: (String?) -> SafetyKey,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    @Volatile var state: SafetyState = SafetyState.PENDING
        private set

    @Volatile var result: SelfTestResult? = null
        private set

    /** True when this run was answered by a stored record of the same app, OS and cases instead of a replay. */
    @Volatile var fromRecord: Boolean = false
        private set

    val actingAllowed: Boolean
        get() {
            if (state == SafetyState.PENDING) ensure()
            return state == SafetyState.PASSED
        }

    @Synchronized
    fun ensure(): SafetyState {
        if (state != SafetyState.PENDING) return state
        val text = try { cases() } catch (_: Exception) { null }
        val k = key(text).encode()
        val stored = try { store.read() } catch (_: Exception) { null }
        val record = stored?.let { decode(it) }
        if (record != null && record.key == k && record.ok) {
            fromRecord = true
            result = SelfTestResult(record.total, emptyList(), record.millis)
            state = SafetyState.PASSED
            return state
        }
        val r = SelfTest.runText(text, nanoTime)
        result = r
        state = if (r.ok) SafetyState.PASSED else SafetyState.FAILED
        try {
            store.write(encode(k, r))
        } catch (_: Exception) {
            // The record is an optimisation: the test simply runs again next time.
        }
        return state
    }

    /** One line for the diagnostics screen. */
    fun summary(): String = when (state) {
        SafetyState.PENDING -> "not run yet"
        SafetyState.PASSED -> if (fromRecord) "passed (checked on this app and OS build)" else result?.summary() ?: "passed"
        SafetyState.FAILED -> result?.summary() ?: "failed"
    }

    private class Record(val key: String, val ok: Boolean, val total: Int, val millis: Long)

    private fun encode(k: String, r: SelfTestResult): String = buildJsonObject {
        put("key", k)
        put("ok", r.ok)
        put("total", r.total)
        put("ms", r.millis)
        put("failed", JsonArray(r.failed.take(SelfTest.REPORT_MAX).map { JsonPrimitive(it) }))
    }.toString()

    private fun decode(text: String): Record? = try {
        val o = Json.parseToJsonElement(text).jsonObject
        Record(
            o["key"]!!.jsonPrimitive.content, o["ok"]!!.jsonPrimitive.booleanOrNull == true,
            o["total"]!!.jsonPrimitive.content.toInt(), o["ms"]!!.jsonPrimitive.content.toLong(),
        )
    } catch (_: Exception) {
        null
    }
}
