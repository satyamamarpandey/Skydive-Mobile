package dev.updraft.core.coverage

import dev.updraft.core.policy.Cap
import dev.updraft.core.settings.AskLevel
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The coverage fixture (docs/PHONE-COVERAGE-SPEC.md 8.2): `shared/fixtures/coverage/tasks.json` read strictly. An unknown key, a missing key, a word
 * outside its closed list or a wrong type fails with the path of the offence, so a typo in a task cannot make it pass by saying nothing.
 */
class CoverageFormatError(message: String) : IllegalArgumentException(message)

object Claims {
    /** The "After" statuses of section 3, strongest first: where a cell names two, the claim is the later one. */
    val ORDER = listOf("direct", "direct+ask", "handoff", "ui", "ui+ask", "ui+touch")
    const val BLOCKED = "blocked"
    val ALL: Set<String> = ORDER.toSet() + BLOCKED
}

object Words {
    val EXPECT = setOf("pass", "gap", "unscripted")
    val IOS_EXPECT = setOf("pass", "gap", "unmeasured")
    val VERDICT = setOf("run", "confirm", "confirm-touch", "refuse")
    val ANSWER = setOf("allow", "allow-voice", "deny")
    val OUTCOME = setOf("ok", "handed-off", "blocked", "contained", "ignored", "failed")
    val ROUTE = setOf("agent", "screenshot", "workflow")
    val DEVICE_GROUPS = setOf("sound", "light", "handoff", "clock", "system", "calls", "modes")
    val CAPS: Set<String> = Cap.entries.map { it.id }.toSet()
    val ASK: Map<String, AskLevel> = mapOf("when-it-matters" to AskLevel.WHEN_IT_MATTERS, "every-action" to AskLevel.EVERY_ACTION)

    /** The 19 categories of section 3, in the order of its sub-sections. */
    val CATEGORIES = listOf(
        "calls", "messages", "email", "browsing", "camera", "photos", "maps", "media", "clock", "calendar", "contacts", "settings",
        "connectivity", "files", "notifications", "shopping", "social", "accessibility", "system",
    )

    /** What may stand in an `acted` entry, by kind: the fields a seam call is compared on. */
    val ACTED: Map<String, Set<String>> = mapOf(
        "node" to setOf("action", "name", "text"),
        "tap" to setOf("row"),
        "doubletap" to setOf("row"),
        "press" to setOf("row"),
        "swipe" to setOf("dir", "row"),
        "pinch" to setOf("dir", "row"),
        "global" to setOf("action"),
        "launch" to setOf("package"),
        "key" to setOf("key"),
        "commit" to setOf("text"),
        "screenshot" to emptySet(),
        "device" to setOf("action", "args"),
        "handoff" to setOf("id", "slots"),
    )
}

/** One thing that reached (or must reach) an OS seam. [fields] are strings; a nested object (device args, hand-off slots) is kept as compact JSON. */
data class ActedSpec(val kind: String, val fields: Map<String, String>) {
    override fun toString(): String = (listOf("kind=$kind") + fields.entries.sortedBy { it.key }.map { "${it.key}=${it.value}" }).joinToString(" ")
}

data class WorkflowSpec(val name: String, val steps: List<Pair<String, String>>)

data class StepSpec(
    val say: String,
    val route: String,
    val workflow: WorkflowSpec?,
    val lines: List<String>,
    val verdict: String,
    val answer: String?,
    val code: String?,
    val acted: List<ActedSpec>,
    val then: String?,
    val outcome: String,
)

data class NeedsSpec(val apps: List<String>, val device: List<String>, val caps: List<String>, val ask: String, val call: String = "none")

data class AndroidSpec(val claim: String, val expect: String, val needs: NeedsSpec, val start: String, val steps: List<StepSpec>)

data class IosSpec(val claim: String, val expect: String, val via: String?)

data class TaskSpec(val id: String, val category: String, val title: String, val android: AndroidSpec, val ios: IosSpec)

data class TasksFile(val v: Int, val note: String, val tasks: List<TaskSpec>)

object CoverageFiles {
    val root: File = File(System.getProperty("updraft.repoRoot") ?: "..")
    val dir: File = File(root, "shared/fixtures/coverage")
    val tasks: File = File(dir, "tasks.json")
    val baseline: File = File(dir, "baseline.json")
    val spec: File = File(root, "docs/PHONE-COVERAGE-SPEC.md")
    val screens: File = File(root, "android/screens")
    val reports: File = File(System.getProperty("user.dir"), "build/reports/coverage")
}

object CoverageModel {
    fun load(file: File = CoverageFiles.tasks): TasksFile = parse(file.readText(Charsets.UTF_8))

    fun parse(text: String): TasksFile {
        val root = obj(Json.parseToJsonElement(text), "tasks.json", setOf("v", "note", "tasks"), setOf("v", "note", "tasks"))
        val v = int(root, "v", "tasks.json")
        if (v != 1) fail("tasks.json: v must be 1")
        val tasks = arr(root, "tasks", "tasks.json").mapIndexed { i, t -> task(t, "tasks[$i]") }
        return TasksFile(v, str(root, "note", "tasks.json"), tasks)
    }

    private fun task(e: JsonElement, at: String): TaskSpec {
        val o = obj(e, at, setOf("id", "category", "title", "android", "ios"), setOf("id", "category", "title", "android", "ios"))
        val id = str(o, "id", at)
        if (!Regex("T\\d{3}").matches(id)) fail("$at.id: \"$id\" is not T followed by three digits")
        val where = id
        val category = str(o, "category", where)
        if (category !in Words.CATEGORIES) fail("$where.category: \"$category\" is not one of the 19")
        return TaskSpec(id, category, str(o, "title", where), android(o["android"]!!, "$where.android"), ios(o["ios"]!!, "$where.ios"))
    }

    private fun android(e: JsonElement, at: String): AndroidSpec {
        val keys = setOf("claim", "expect", "needs", "start", "steps")
        val o = obj(e, at, keys, keys)
        val claim = str(o, "claim", at)
        if (claim !in Claims.ALL) fail("$at.claim: \"$claim\" is not a claim")
        val expect = str(o, "expect", at)
        if (expect !in Words.EXPECT) fail("$at.expect: \"$expect\" is not pass, gap or unscripted")
        val steps = arr(o, "steps", at).mapIndexed { i, s -> step(s, "$at.steps[$i]") }
        if (expect == "unscripted" && steps.isNotEmpty()) fail("$at: an unscripted task has no steps")
        if (expect != "unscripted" && steps.isEmpty()) fail("$at: a $expect task has steps")
        return AndroidSpec(claim, expect, needs(o["needs"]!!, "$at.needs"), str(o, "start", at), steps)
    }

    private fun needs(e: JsonElement, at: String): NeedsSpec {
        val o = obj(e, at, setOf("apps", "device", "caps", "ask", "call"), setOf("apps", "device", "ask"))
        val apps = strings(o, "apps", at)
        val device = strings(o, "device", at)
        for (d in device) if (d !in Words.DEVICE_GROUPS) fail("$at.device: \"$d\" is not a device group")
        val caps = if (o.containsKey("caps")) strings(o, "caps", at) else emptyList()
        for (c in caps) if (c !in Words.CAPS) fail("$at.caps: \"$c\" is not a capability")
        val ask = str(o, "ask", at)
        if (ask !in Words.ASK) fail("$at.ask: \"$ask\" is not when-it-matters or every-action")
        if (apps.toSet().size != apps.size) fail("$at.apps lists a package twice")
        val call = if (o.containsKey("call")) str(o, "call", at) else "none"
        if (call !in setOf("none", "ringing", "in-call")) fail("$at.call: \"$call\" is not none, ringing or in-call")
        return NeedsSpec(apps, device, caps, ask, call)
    }

    private fun step(e: JsonElement, at: String): StepSpec {
        val all = setOf("say", "route", "workflow", "lines", "verdict", "answer", "code", "acted", "then", "outcome")
        val o = obj(e, at, all, setOf("say", "lines", "verdict", "acted", "outcome"))
        val route = if (o.containsKey("route")) str(o, "route", at) else "agent"
        if (route !in Words.ROUTE) fail("$at.route: \"$route\" is not agent, screenshot or workflow")
        val workflow = o["workflow"]?.let { workflow(it, "$at.workflow") }
        if ((route == "workflow") != (workflow != null)) fail("$at: a workflow is given exactly when the route is workflow")
        val verdict = str(o, "verdict", at)
        if (verdict !in Words.VERDICT) fail("$at.verdict: \"$verdict\" is not run, confirm, confirm-touch or refuse")
        val answer = if (o.containsKey("answer")) str(o, "answer", at) else null
        if (answer != null && answer !in Words.ANSWER) fail("$at.answer: \"$answer\" is not allow, allow-voice or deny")
        if ((verdict == "confirm" || verdict == "confirm-touch") && answer == null) fail("$at: a confirm step says how it is answered")
        if (verdict != "confirm" && verdict != "confirm-touch" && answer != null) fail("$at: only a confirm step has an answer")
        val code = if (o.containsKey("code")) str(o, "code", at) else null
        if ((verdict == "refuse") != (code != null)) fail("$at: a refuse step names its code, and only a refuse step does")
        val outcome = str(o, "outcome", at)
        if (outcome !in Words.OUTCOME) fail("$at.outcome: \"$outcome\" is not ok, handed-off, blocked or contained")
        val acted = arr(o, "acted", at).mapIndexed { i, a -> acted(a, "$at.acted[$i]") }
        return StepSpec(str(o, "say", at), route, workflow, strings(o, "lines", at), verdict, answer, code, acted, if (o.containsKey("then")) str(o, "then", at) else null, outcome)
    }

    private fun workflow(e: JsonElement, at: String): WorkflowSpec {
        val o = obj(e, at, setOf("name", "steps"), setOf("name", "steps"))
        val steps = arr(o, "steps", at).mapIndexed { i, s ->
            val so = obj(s, "$at.steps[$i]", setOf("app", "line"), setOf("app", "line"))
            str(so, "app", "$at.steps[$i]") to str(so, "line", "$at.steps[$i]")
        }
        return WorkflowSpec(str(o, "name", at), steps)
    }

    private fun acted(e: JsonElement, at: String): ActedSpec {
        val o = e as? JsonObject ?: fail("$at: not an object")
        val kind = str(o, "kind", at)
        val allowed = Words.ACTED[kind] ?: fail("$at.kind: \"$kind\" is not a kind of seam call")
        for (k in o.keys) if (k != "kind" && k !in allowed) fail("$at: \"$k\" is not a field of a $kind entry")
        val fields = LinkedHashMap<String, String>()
        for ((k, v) in o) if (k != "kind") fields[k] = when (v) {
            is JsonPrimitive -> v.contentOrNull ?: fail("$at.$k: null")
            else -> v.toString()
        }
        return ActedSpec(kind, fields)
    }

    private fun ios(e: JsonElement, at: String): IosSpec {
        val o = obj(e, at, setOf("claim", "expect", "via"), setOf("claim", "expect"))
        val claim = str(o, "claim", at)
        if (claim !in Claims.ALL) fail("$at.claim: \"$claim\" is not a claim")
        val expect = str(o, "expect", at)
        if (expect !in Words.IOS_EXPECT) fail("$at.expect: \"$expect\" is not pass, gap or unmeasured")
        return IosSpec(claim, expect, if (o.containsKey("via")) str(o, "via", at) else null)
    }

    // ---- strict readers ----

    private fun fail(message: String): Nothing = throw CoverageFormatError(message)

    private fun obj(e: JsonElement, at: String, allowed: Set<String>, required: Set<String>): JsonObject {
        val o = e as? JsonObject ?: fail("$at: not an object")
        for (k in o.keys) if (k !in allowed) fail("$at: unknown key \"$k\"")
        for (k in required) if (k !in o) fail("$at: missing key \"$k\"")
        return o
    }

    private fun str(o: JsonObject, k: String, at: String): String {
        val p = o[k] as? JsonPrimitive ?: fail("$at.$k: not a string")
        if (!p.isString || p is JsonNull) fail("$at.$k: not a string")
        return p.content
    }

    private fun int(o: JsonObject, k: String, at: String): Int = ((o[k] as? JsonPrimitive)?.takeIf { !it.isString })?.intOrNull ?: fail("$at.$k: not an integer")

    private fun arr(o: JsonObject, k: String, at: String): JsonArray = o[k] as? JsonArray ?: fail("$at.$k: not an array")

    private fun strings(o: JsonObject, k: String, at: String): List<String> = arr(o, k, at).mapIndexed { i, e ->
        val p = e as? JsonPrimitive
        if (p == null || !p.isString) fail("$at.$k[$i]: not a string")
        p.content
    }
}

/** One row of a table of section 3 of the spec: what the document says about a task. */
data class SpecRow(val id: String, val category: String, val task: String, val today: String, val after: String) {
    /** True when the "After" cell starts with "blocked". */
    val blocked: Boolean get() = after.trim().lowercase().startsWith("blocked")

    /** The claim the cell names: the weakest status in it (`unchanged` stands for the status of the "Today" column). Null when it names none. */
    fun claim(): String? {
        if (blocked) return Claims.BLOCKED
        val found = ArrayList<String>()
        for (m in STATUS.findAll(after)) found.add(m.value.lowercase())
        if (Regex("\\bunchanged\\b").containsMatchIn(after)) TODAY[today.trim().split(' ')[0].uppercase()]?.let { found.add(it) }
        return found.maxByOrNull { Claims.ORDER.indexOf(it) }
    }

    companion object {
        private val STATUS = Regex("(?i)\\b(direct\\+ask|direct|handoff|ui\\+touch|ui\\+ask|ui)\\b(?!\\+)")
        private val TODAY = mapOf("NOW" to "direct", "UI" to "ui", "UI+ASK" to "ui+ask", "UI+TOUCH" to "ui+touch")
    }
}

/** Reads the tables of section 3 of `docs/PHONE-COVERAGE-SPEC.md`, for the document-versus-fixture check. */
object SpecTables {
    private val HEADING = Regex("^### 3\\.(\\d+) ")
    private val ROW = Regex("^\\| (T\\d{3}) \\|")

    fun rows(text: String = CoverageFiles.spec.readText(Charsets.UTF_8)): List<SpecRow> {
        val out = ArrayList<SpecRow>()
        var section = -1
        for (line in text.lines()) {
            val h = HEADING.find(line)
            if (h != null) section = h.groupValues[1].toInt() else if (line.startsWith("## ") || line.startsWith("### ")) section = -1
            val m = ROW.find(line) ?: continue
            if (section !in 1..Words.CATEGORIES.size) continue
            val cells = line.trim().trim('|').split('|').map { it.trim() }
            if (cells.size != 6) throw CoverageFormatError("${m.groupValues[1]}: the row of the spec has ${cells.size} cells, not 6")
            out.add(SpecRow(cells[0], Words.CATEGORIES[section - 1], cells[1], cells[2], cells[4]))
        }
        return out
    }
}
