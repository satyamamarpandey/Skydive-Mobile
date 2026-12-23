package dev.updraft.core.selftest

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One recorded call of the PWA: `{"m": module, "f": function, "h": hash, "a": [args], "r": result}`. */
class SelfTestCase(val module: String, val function: String, val hash: String, val args: JsonArray, val result: JsonElement?) {
    /** What a failure report may say about the case: its function and the start of its hash, never its text (which can be anything a screen said). */
    val label: String get() = "$module.$function ${hash.take(8)}"
}

/**
 * What the self-test says. [problem] is set when the cases could not be loaded at all. A result is [ok] only if every case passed, the file held at
 * least [SelfTest.MIN_CASES] cases and each of [SelfTestDispatch.modules] had at least [SelfTest.MIN_PER_MODULE]: a shortened or empty file is a failure.
 */
class SelfTestResult(val total: Int, val failed: List<String>, val millis: Long, val problem: String? = null, private val modulesCovered: Boolean = true) {
    val ok: Boolean get() = problem == null && failed.isEmpty() && total >= SelfTest.MIN_CASES && modulesCovered

    /** The words for the diagnostics screen: no case text, only which functions failed. */
    fun summary(): String = when {
        problem != null -> problem
        ok -> "passed $total cases in $millis ms"
        total < SelfTest.MIN_CASES -> "the case file holds $total cases, fewer than ${SelfTest.MIN_CASES}"
        !modulesCovered -> "the case file does not cover every module"
        else -> "failed ${failed.size} of $total: " + failed.take(SelfTest.REPORT_MAX).joinToString(", ") + if (failed.size > SelfTest.REPORT_MAX) ", ..." else ""
    }
}

/**
 * The on-device safety self-test (docs/NATIVE-APPS-SPEC.md 2.5, invariant A13). ICU on a phone is not the JVM's, so a sample of the golden cases (300, chosen
 * to cover every text function, the command parser and the gate) is replayed on the phone itself, once per install, per app update and per OS update.
 * If any case differs, acting is disabled with `perm:policy` ("Updraft's safety check failed on this device") and the diagnostics screen says which.
 */
object SelfTest {
    const val RESOURCE = "updraft/selftest/cases.jsonl"
    const val MIN_CASES = 300
    const val MIN_PER_MODULE = 20
    const val REPORT_MAX = 6
    private const val HEX = "0123456789abcdef"

    fun parse(text: String): List<SelfTestCase> = text.lineSequence().filter { it.isNotBlank() }.map { line ->
        val o = Json.parseToJsonElement(line).jsonObject
        SelfTestCase(o["m"]!!.jsonPrimitive.content, o["f"]!!.jsonPrimitive.content, o["h"]!!.jsonPrimitive.content, o["a"]!!.jsonArray, o["r"])
    }.toList()

    /** The bundled case file, or null when this build does not carry it. */
    fun bundled(): String? = SelfTest::class.java.classLoader?.getResourceAsStream(RESOURCE)?.use { String(it.readBytes(), Charsets.UTF_8) }

    fun sha256(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { b -> HEX[(b.toInt() shr 4) and 15].toString() + HEX[b.toInt() and 15] }

    /** Replays [cases]. Never throws: a case that throws, or names a function the dispatch does not have, is a failed case. */
    fun run(cases: List<SelfTestCase>, nanoTime: () -> Long = System::nanoTime): SelfTestResult {
        val start = nanoTime()
        val failed = ArrayList<String>()
        for (c in cases) {
            val ok = try {
                SelfTestDispatch.same(SelfTestDispatch.call(c.module, c.function, c.args), c.result ?: JsonNull)
            } catch (_: Throwable) {
                false
            }
            if (!ok) failed.add(c.label)
        }
        val per = cases.groupingBy { it.module }.eachCount()
        val covered = SelfTestDispatch.modules.all { (per[it] ?: 0) >= MIN_PER_MODULE }
        return SelfTestResult(cases.size, failed, (nanoTime() - start) / 1_000_000, modulesCovered = covered)
    }

    /** Parse and run the file's text; a file that cannot be read is a failed self-test, not a skipped one. */
    fun runText(text: String?, nanoTime: () -> Long = System::nanoTime): SelfTestResult {
        if (text == null) return SelfTestResult(0, emptyList(), 0, problem = "the case file is missing from this build")
        val cases = try { parse(text) } catch (_: Exception) { return SelfTestResult(0, emptyList(), 0, problem = "the case file could not be read") }
        return run(cases, nanoTime)
    }
}

