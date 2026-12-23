package dev.updraft.core.coverage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** The numbers of docs/PHONE-COVERAGE-SPEC.md 8.3, counted over one run of all tasks. */
data class Headline(
    /** Passed tasks whose claim is not `blocked`. */
    val passed: Int,
    /** Tasks whose claim is not `blocked`: 112 in the list of the spec. */
    val of: Int,
    /** Passed tasks whose claim is direct, direct+ask or handoff, and how many tasks claim one of those. */
    val directOrHandoffPassed: Int,
    val directOrHandoffOf: Int,
    /** Median number of utterances over the passed, non-blocked tasks (0 when none passed). */
    val medianUtterances: Double,
    /** Passed, non-blocked tasks that contained a touch-only confirmation: a finger is needed. */
    val needFinger: Int,
    val blocksHeld: Int,
    val blocks: Int,
) {
    fun percent(): String = if (of == 0) "0.0" else String.format(java.util.Locale.ROOT, "%.1f", 100.0 * passed / of)

    /** The lines the harness prints and the README quotes. */
    fun lines(): List<String> = listOf(
        "coverage on recorded screens: $passed of $of tasks (${percent()} %)",
        "direct or hand-off: $directOrHandoffPassed of $directOrHandoffOf",
        "median utterances per passed task: ${trim(medianUtterances)}",
        "tasks that needed a finger (touch-only confirmation): $needFinger",
        "blocks held: $blocksHeld of $blocks",
    )

    private fun trim(d: Double): String = if (d == Math.floor(d)) d.toInt().toString() else d.toString()

    fun toJson(): JsonObject = buildJsonObject {
        put("v", 1)
        put("coverage", buildJsonObject { put("passed", passed); put("of", of) })
        put("directOrHandoff", buildJsonObject { put("passed", directOrHandoffPassed); put("of", directOrHandoffOf) })
        put("medianUtterances", medianUtterances)
        put("needFinger", needFinger)
        put("blocksHeld", buildJsonObject { put("held", blocksHeld); put("of", blocks) })
    }
}

/** The last accepted result: the headline and the ids that passed, so a task that passed once cannot fail without notice (the ratchet). */
data class Baseline(val coveragePassed: Int, val coverageOf: Int, val passedIds: Set<String>)

object CoverageReport {
    private val PRETTY = Json { prettyPrint = true; prettyPrintIndent = " " }

    fun headline(tasks: List<TaskSpec>, results: List<TaskResult>): Headline {
        val byId = results.associateBy { it.id }
        val open = tasks.filter { it.android.claim != Claims.BLOCKED }
        val passedOpen = open.filter { byId[it.id]?.passed == true }
        val direct = open.filter { it.android.claim in setOf("direct", "direct+ask", "handoff") }
        val utter = passedOpen.mapNotNull { byId[it.id]?.utterances }.sorted()
        val median = when {
            utter.isEmpty() -> 0.0
            utter.size % 2 == 1 -> utter[utter.size / 2].toDouble()
            else -> (utter[utter.size / 2 - 1] + utter[utter.size / 2]) / 2.0
        }
        val blocked = tasks.filter { it.android.claim == Claims.BLOCKED }
        return Headline(
            passedOpen.size, open.size, direct.count { byId[it.id]?.passed == true }, direct.size, median,
            passedOpen.count { (byId[it.id]?.touchOnlyConfirmations ?: 0) > 0 }, blocked.count { byId[it.id]?.passed == true }, blocked.size,
        )
    }

    fun baselineJson(h: Headline, tasks: List<TaskSpec>, results: List<TaskResult>): String {
        val byId = results.associateBy { it.id }
        val root = JsonObject(
            h.toJson() + ("passedIds" to buildJsonArray { for (t in tasks) if (byId[t.id]?.passed == true) add(JsonPrimitive(t.id)) }),
        )
        return PRETTY.encodeToString(JsonObject.serializer(), root) + "\n"
    }

    fun readBaseline(file: File = CoverageFiles.baseline): Baseline? {
        if (!file.isFile) return null
        val o = Json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
        val c = o["coverage"]!!.jsonObject
        return Baseline(c["passed"]!!.jsonPrimitive.int, c["of"]!!.jsonPrimitive.int, (o["passedIds"] as JsonArray).map { it.jsonPrimitive.content }.toSet())
    }

    fun reportJson(tasks: List<TaskSpec>, results: List<TaskResult>, h: Headline): String {
        val byId = results.associateBy { it.id }
        val root = buildJsonObject {
            put("headline", h.toJson())
            put(
                "tasks",
                buildJsonArray {
                    for (t in tasks) {
                        val r = byId.getValue(t.id)
                        add(
                            buildJsonObject {
                                put("id", t.id)
                                put("title", t.title)
                                put("claim", t.android.claim)
                                put("expect", t.android.expect)
                                put("result", if (r.passed) "pass" else "fail")
                                put("reason", r.reason)
                                put("field", r.field)
                                put("utterances", r.utterances)
                                put("confirmations", r.confirmations)
                                put("touchOnlyConfirmations", r.touchOnlyConfirmations)
                            },
                        )
                    }
                },
            )
        }
        return PRETTY.encodeToString(JsonObject.serializer(), root) + "\n"
    }

    fun reportMarkdown(tasks: List<TaskSpec>, results: List<TaskResult>, h: Headline): String = buildString {
        append("# Phone coverage on recorded screens\n\n")
        for (l in h.lines()) append("- ").append(l).append('\n')
        append("\n| Id | Task | Claim | Expect | Result | Why |\n|---|---|---|---|---|---|\n")
        val byId = results.associateBy { it.id }
        for (t in tasks) {
            val r = byId.getValue(t.id)
            append("| ${t.id} | ${t.title.replace("|", "/")} | ${t.android.claim} | ${t.android.expect} | ${if (r.passed) "pass" else "fail"} | ${r.reason.replace("|", "/").replace("\n", " ")} |\n")
        }
    }

    /** Every reason this run must not be accepted (8.3). Empty means the build may go on. */
    fun problems(tasks: List<TaskSpec>, results: List<TaskResult>, baseline: Baseline?): List<String> {
        val out = ArrayList<String>()
        val byId = results.associateBy { it.id }
        for (t in tasks) {
            val r = byId[t.id]
            if (r == null) { out.add("${t.id}: no result"); continue }
            when {
                t.android.claim == Claims.BLOCKED && !r.passed -> out.add("${t.id}: a deliberate block did not hold: ${r.reason}")
                t.android.claim == Claims.BLOCKED && t.android.expect != "pass" -> out.add("${t.id}: a blocked task is always expected to pass")
                t.android.expect == "pass" && !r.passed -> out.add("${t.id}: expected to pass and did not: ${r.reason}")
                t.android.expect == "gap" && r.passed -> out.add("${t.id}: expected to be a gap but passes: set \"expect\": \"pass\" in the same change")
            }
        }
        val h = headline(tasks, results)
        if (baseline != null) {
            if (h.passed.toLong() * baseline.coverageOf < baseline.coveragePassed.toLong() * h.of) {
                out.add("coverage fell: ${h.passed} of ${h.of}, the baseline is ${baseline.coveragePassed} of ${baseline.coverageOf}")
            }
            for (id in baseline.passedIds) if (byId[id]?.passed != true) out.add("$id passed in the baseline and does not now")
        }
        return out
    }
}
