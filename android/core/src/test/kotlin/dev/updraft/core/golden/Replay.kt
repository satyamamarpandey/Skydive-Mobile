package dev.updraft.core.golden

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/** Replays every case of a module and returns the failures, each described in one line. */
object Replay {
    class Outcome(val total: Int, val skipped: Int, val failures: List<String>)

    fun module(module: String, diverged: Set<String> = Golden.diverged(module), only: Set<String>? = null): Outcome {
        val cases = Golden.cases(module).filter { only == null || it.function in only }
        val failures = ArrayList<String>()
        var skipped = 0
        for (c in cases) {
            if (c.hash in diverged) {
                skipped++
                continue
            }
            try {
                if (c.isSession && c.module == "instant") {
                    val (results, state) = AgentGolden.runInstantSession(c.calls)
                    val expected = c.calls.map { it.jsonObjectResult() }
                    for (i in expected.indices) {
                        if (!Canon.equal(results[i], expected[i])) failures.add("${c.hash} session call $i: expected ${expected[i]} got ${results[i]}")
                    }
                    if (!Canon.equal(state, c.state)) failures.add("${c.hash} session state: expected ${c.state} got $state")
                } else if (c.isSession) {
                    val (results, state) = GoldenRegistry.runSession(c.args, c.calls)
                    val expected = c.calls.map { it.jsonObjectResult() }
                    for (i in expected.indices) {
                        if (!Canon.equal(JsonArray(listOf(results[i])), JsonArray(listOf(expected[i])))) {
                            failures.add("${c.hash} session call $i: expected ${expected[i]} got ${results[i]}")
                        }
                    }
                    if (!Canon.equal(state, c.state)) failures.add("${c.hash} session state: expected ${c.state} got $state")
                } else {
                    val got = GoldenRegistry.call(c.module, c.function, c.args, c.now)
                    val want = c.result ?: JsonNull
                    if (!Canon.equal(got, want) && !sameUpToDroppedOrder(c, got, want)) failures.add("${c.hash} ${c.function}(${c.args}): expected $want got $got")
                }
            } catch (t: Throwable) {
                failures.add("${c.hash} ${c.function} threw ${t::class.simpleName}: ${t.message}")
            }
        }
        return Outcome(cases.size, skipped, failures)
    }

    private fun kotlinx.serialization.json.JsonElement.jsonObjectResult(): kotlinx.serialization.json.JsonElement =
        (this as kotlinx.serialization.json.JsonObject)["r"] ?: JsonNull

    /**
     * `validateCatalog` lists the dropped keys in the order it met them, and the canonical form of the golden files sorts the
     * keys of the recorded input, so that order cannot be rebuilt from the file. Everything else must still be identical.
     */
    private fun sameUpToDroppedOrder(c: GoldenCase, got: JsonElement, want: JsonElement): Boolean {
        if (c.module != "i18n" || c.function != "validateCatalog") return false
        val g = got as? JsonObject ?: return false
        val w = want as? JsonObject ?: return false
        val gd = g["dropped"] as? JsonArray ?: return false
        val wd = w["dropped"] as? JsonArray ?: return false
        return Canon.equal(g["catalog"], w["catalog"]) && gd.map { it.toString() }.sorted() == wd.map { it.toString() }.sorted()
    }
}
