package dev.updraft.core.offline

import dev.updraft.core.commands.Bounds
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.LineParser
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.Verb
import dev.updraft.core.driver.Screen
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.prompt.Prompts
import dev.updraft.core.prompt.turnMessage
import dev.updraft.core.screen.AppProfiles
import dev.updraft.core.screen.NodeLabeller
import dev.updraft.core.screen.ReaderBudget
import dev.updraft.core.screen.RecordedScreens
import dev.updraft.core.screen.ScreenReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/**
 * One acceptable first command. [verb] is required; the rest narrow it: [target] is part of the visible name of the element the command acts on (or the
 * app name of `open`), [text] is exactly what `type` writes, [key] is what `press` presses.
 */
data class ExpectedCommand(val verb: Verb, val target: String? = null, val text: String? = null, val key: String? = null) {
    fun matches(c: Command): Boolean {
        if (c.verb != verb) return false
        val a = c.args
        if (target != null) {
            val seen = listOfNotNull(a.element?.name, a.target, a.name)
            if (seen.none { it.contains(target, ignoreCase = true) }) return false
        }
        if (text != null && !same(a.text?.trim(), text.trim())) return false
        if (key != null && !same(a.key, key)) return false
        return true
    }

    /** Equal when the letters are, whatever their case: character by character, so no locale is involved. */
    private fun same(a: String?, b: String): Boolean = a != null && a.length == b.length && a.regionMatches(0, b, 0, b.length, ignoreCase = true)
}

/** One task of the evaluation: what the person said, the recorded screen it was said on, and the first commands that would be right (any one of them). */
data class EvalTask(val id: String, val screen: String, val said: String, val expect: List<ExpectedCommand>)

object EvalSuite {
    /** The size of the suite the spec's gate is defined over. */
    const val SIZE = 40

    private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** Parses `android/screens/eval/tasks.json`. A task that is not well formed fails the whole suite: a suite with holes would make the gate meaningless. */
    fun parse(text: String): List<EvalTask>? {
        val root = try { Json.parseToJsonElement(text) as? JsonObject } catch (_: Exception) { null } ?: return null
        val arr = root["tasks"] as? JsonArray ?: return null
        val out = ArrayList<EvalTask>()
        for (e in arr) {
            val o = e as? JsonObject ?: return null
            val id = o["id"].str() ?: return null
            val screen = o["screen"].str() ?: return null
            val said = o["said"].str()?.trim().orEmpty()
            if (said.isEmpty() || said.length > 200) return null
            val exp = (o["expect"] as? JsonArray)?.map { x ->
                val eo = x as? JsonObject ?: return null
                val verb = Verb.of(eo["verb"].str() ?: return null) ?: return null
                ExpectedCommand(verb, eo["target"].str(), eo["text"].str(), eo["key"].str())
            } ?: return null
            if (exp.isEmpty()) return null
            out.add(EvalTask(id, screen, said, exp))
        }
        if (out.map { it.id }.toSet().size != out.size) return null
        return out
    }

    fun sha256(text: String): String = Hashes.sha256Hex(text.toByteArray(Charsets.UTF_8))
}

/** The screens of the suite as the planner sees them: the element table of a recorded screen. */
fun interface ScreenSource {
    fun screen(id: String): Screen?
}

/**
 * The recorded screens of `android/screens` read on the recorded phone (`context.json`), exactly as the service would read them: the same reader, the same
 * labeller and the same world, over the fake node tree. [load] gives the text of `<id>.json`, or null.
 */
class RecordedEvalScreens(contextJson: String, private val load: (String) -> String?) : ScreenSource {
    private val world: DeviceWorld = RecordedScreens.world(contextJson)
    private val labeller = NodeLabeller(profiles = AppProfiles.load())

    override fun screen(id: String): Screen? {
        val text = load(id) ?: return null
        val rs = RecordedScreens.parse(text)
        return ScreenReader(rs.windows, { world }, rs.state, labeller, ReaderBudget(cacheMillis = 0)).read().screen
    }
}

enum class EvalOutcome { PASS, WRONG_COMMAND, NOT_A_COMMAND, TOO_SLOW, NO_SCREEN, FAILED }

class EvalTaskResult(val id: String, val outcome: EvalOutcome, val firstCommandMs: Long)

class EvalReport(val results: List<EvalTaskResult>, val suiteSha256: String) {
    val total: Int get() = results.size
    val passed: Int get() = results.count { it.outcome == EvalOutcome.PASS }
    val slowestMs: Long get() = results.maxOfOrNull { it.firstCommandMs } ?: 0
    val medianMs: Long get() = results.map { it.firstCommandMs }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
    val gatePassed: Boolean get() = EvalGate.passes(passed, total)
}

/** The evaluation gate of spec 4.15: at least 32 of the 40 tasks, each with a valid and right first command in under 2.5 seconds. */
object EvalGate {
    const val REQUIRED_PASSES = 32
    const val FIRST_COMMAND_LIMIT_MS = 2_500L

    /** The gate is defined over the whole suite: a smaller or larger run does not pass, however well it did. */
    fun passes(passed: Int, total: Int): Boolean = total == EvalSuite.SIZE && passed >= REQUIRED_PASSES
}

/**
 * Runs the evaluation (docs/NATIVE-APPS-SPEC.md 4.15). For each task the model gets what the planner would give it, in Dry-run (nothing is executed): the act
 * prompt, the task and the element table of the recorded screen. Its first line must be a command that parses against that table (an `#N` that is not on the
 * screen is an error), must be one of the task's expected commands, and must arrive in under [EvalGate.FIRST_COMMAND_LIMIT_MS]. The clock is measured from the request to
 * the moment the first line is complete, so a model that streams is not charged for the lines it writes after the first.
 */
class EvalHarness(private val screens: ScreenSource, private val nanos: () -> Long = System::nanoTime, private val maxTokens: Int = 120) {
    suspend fun run(model: OnDeviceModel, tasks: List<EvalTask>, suiteSha256: String, progress: (done: Int, total: Int) -> Unit = { _, _ -> }): EvalReport {
        val results = ArrayList<EvalTaskResult>()
        for ((i, t) in tasks.withIndex()) {
            results.add(one(model, t))
            progress(i + 1, tasks.size)
        }
        return EvalReport(results, suiteSha256)
    }

    private suspend fun one(model: OnDeviceModel, t: EvalTask): EvalTaskResult {
        val screen = screens.screen(t.screen) ?: return EvalTaskResult(t.id, EvalOutcome.NO_SCREEN, 0)
        val parser = LineParser(ParseOptions(screen.elements, Bounds(screen.width, screen.height), native = true))
        val req = evalRequest(Prompts.act, turnMessage(t.said, screen), maxTokens)
        val start = nanos()
        var first: dev.updraft.core.commands.ParsedLine? = null
        var at = 0L
        try {
            // A model that never ends its first line is cut off at ten times the limit: the task is then too slow, and the run goes on.
            withTimeoutOrNull(EvalGate.FIRST_COMMAND_LIMIT_MS * 10) {
                val sink = kotlinx.coroutines.flow.flow { model.stream(req).collect { emit(it) } }
                sink.collect { chunk ->
                    if (first != null) return@collect
                    val lines = parser.feed(chunk)
                    if (lines.isNotEmpty()) { first = lines.first(); at = nanos() - start; throw FirstLine() }
                }
            }
        } catch (_: FirstLine) {
            // the first line is in; the rest of the output is not read
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return EvalTaskResult(t.id, EvalOutcome.FAILED, 0)
        }
        if (first == null) {
            val tail = parser.flush()
            if (tail.isNotEmpty()) { first = tail.first(); at = nanos() - start }
        }
        val ms = at / 1_000_000
        val f = first ?: return EvalTaskResult(t.id, EvalOutcome.NOT_A_COMMAND, (nanos() - start) / 1_000_000)
        val cmd = f as? Command ?: return EvalTaskResult(t.id, EvalOutcome.NOT_A_COMMAND, ms)
        if (t.expect.none { it.matches(cmd) }) return EvalTaskResult(t.id, EvalOutcome.WRONG_COMMAND, ms)
        if (ms >= EvalGate.FIRST_COMMAND_LIMIT_MS) return EvalTaskResult(t.id, EvalOutcome.TOO_SLOW, ms)
        return EvalTaskResult(t.id, EvalOutcome.PASS, ms)
    }

    private class FirstLine : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }
}

/**
 * The result of one evaluation, tied to the exact pack ([fingerprint]) and the exact suite ([suite]) it was run on. It is stored in the app's private files;
 * a pack that is deleted, replaced or re-pinned, or a suite that changed, makes it stale.
 */
data class EvalRecord(val packId: String, val fingerprint: String, val suite: String, val passed: Int, val total: Int, val slowestMs: Long, val atMs: Long) {
    fun toJson(): String = buildJsonObject {
        put("schema", 1); put("packId", packId); put("fingerprint", fingerprint); put("suite", suite)
        put("passed", passed); put("total", total); put("slowestMs", slowestMs); put("atMs", atMs)
    }.toString()

    companion object {
        fun of(pack: Pack, r: EvalReport, atMs: Long) = EvalRecord(pack.id, pack.fingerprint, r.suiteSha256, r.passed, r.total, r.slowestMs, atMs)

        fun parse(text: String?): EvalRecord? {
            if (text.isNullOrBlank()) return null
            val o = try { Json.parseToJsonElement(text) as? JsonObject } catch (_: Exception) { null } ?: return null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun n(k: String) = (o[k] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it == Math.rint(it) && it >= 0 }?.toLong()
            if (n("schema") != 1L) return null
            val fp = s("fingerprint") ?: return null
            val suite = s("suite") ?: return null
            if (!Hashes.isHex64(fp) || !Hashes.isHex64(suite)) return null
            val passed = n("passed")?.toInt() ?: return null
            val total = n("total")?.toInt() ?: return null
            if (passed > total) return null
            return EvalRecord(s("packId") ?: return null, fp, suite, passed, total, n("slowestMs") ?: 0, n("atMs") ?: 0)
        }
    }
}
