package dev.updraft.core.selftest

import dev.updraft.core.golden.Golden
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The 300-case subset the phone replays (docs/NATIVE-APPS-SPEC.md 2.5), chosen from `shared/golden` by a fixed rule, so that the file in
 * `core/src/main/resources/updraft/selftest/cases.jsonl` can be checked against it. `UPDRAFT_UPDATE_SELFTEST=1 ./gradlew :core:test --tests '*SelfTestCasesTest*'`
 * rewrites the file; read the diff.
 *
 * The rule: a quota per function; in each function the cases with non-ASCII text come first (that is where ICU and the JVM can differ), the rest follow in
 * hash order; the gate cases are spread over their outcomes (action and code) in turn; a case whose line is longer than 4,000 characters is left out.
 */
object SelfTestSelection {
    val quotas: Map<String, Int> = linkedMapOf(
        "textnorm.displayText" to 12, "textnorm.fold" to 14, "textnorm.skeleton" to 14, "textnorm.collapseSpaced" to 10,
        "textnorm.squeezeCjk" to 10, "textnorm.matchForms" to 12, "textnorm.mixedScript" to 9, "textnorm.showBidi" to 9,
        "commands.parseLine" to 45, "commands.parseAll" to 10, "commands.cleanLine" to 8, "commands.quote" to 8,
        "commands.takeQuoted" to 8, "commands.normalizeKey" to 8, "commands.targetPoint" to 3,
        "safety.classify" to 62, "safety.gate" to 48, "safety.isRisky" to 10,
    )

    const val MAX_LINE = 4000

    private class Line(val text: String, val obj: JsonObject) {
        val hash: String = obj["h"]!!.jsonPrimitive.content
        val nonAscii: Boolean = text.any { it.code > 127 }
        val stratum: String = obj["r"].let { r -> if (r is JsonObject) (r["action"]?.toString() ?: "") + "/" + (r["code"]?.toString() ?: "") else "" }
    }

    fun select(): List<String> {
        val out = ArrayList<String>()
        for (module in listOf("textnorm", "commands", "safety")) {
            val lines = File(Golden.goldenDir, "$module.jsonl").readLines().filter { it.isNotBlank() && it.length <= MAX_LINE }
                .map { Line(it, Json.parseToJsonElement(it).jsonObject) }
                .filter { it.obj["k"] == null }
            for ((key, quota) in quotas) {
                if (!key.startsWith("$module.")) continue
                val fn = key.substringAfter('.')
                val mine = lines.filter { it.obj["f"]!!.jsonPrimitive.content == fn }.sortedBy { it.hash }
                val ordered = (mine.filter { it.nonAscii } + mine.filter { !it.nonAscii })
                val picked = if (key == "safety.gate") spread(ordered, quota) else ordered.take(quota)
                require(picked.size == quota) { "$key: only ${picked.size} of $quota cases available" }
                out.addAll(picked.map { it.text })
            }
        }
        return out
    }

    private fun spread(ordered: List<Line>, quota: Int): List<Line> {
        val buckets = ordered.groupBy { it.stratum }.toSortedMap().values.map { ArrayDeque(it) }
        val out = ArrayList<Line>()
        while (out.size < quota && buckets.any { it.isNotEmpty() }) for (b in buckets) if (b.isNotEmpty() && out.size < quota) out.add(b.removeFirst())
        return out
    }
}
