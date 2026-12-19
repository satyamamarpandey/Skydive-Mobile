package dev.updraft.core.golden

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull

/** Replays every case of a module and returns the failures, each described in one line. */
object Replay {
    class Outcome(val total: Int, val skipped: Int, val failures: List<String>)

    fun module(module: String, diverged: Set<String> = emptySet()): Outcome {
        val cases = Golden.cases(module)
        val failures = ArrayList<String>()
        var skipped = 0
        for (c in cases) {
            if (c.hash in diverged) {
                skipped++
                continue
            }
            try {
                if (c.isSession) {
                    val (results, state) = GoldenRegistry.runSession(c.args, c.calls)
                    val expected = c.calls.map { it.jsonObjectResult() }
                    for (i in expected.indices) {
                        if (!Canon.equal(JsonArray(listOf(results[i])), JsonArray(listOf(expected[i])))) {
                            failures.add("${c.hash} session call $i: expected ${expected[i]} got ${results[i]}")
                        }
                    }
                    if (!Canon.equal(state, c.state)) failures.add("${c.hash} session state: expected ${c.state} got $state")
                } else {
                    val got = GoldenRegistry.call(c.module, c.function, c.args)
                    val want = c.result ?: JsonNull
                    if (!Canon.equal(got, want)) failures.add("${c.hash} ${c.function}(${c.args}): expected $want got $got")
                }
            } catch (t: Throwable) {
                failures.add("${c.hash} ${c.function} threw ${t::class.simpleName}: ${t.message}")
            }
        }
        return Outcome(cases.size, skipped, failures)
    }

    private fun kotlinx.serialization.json.JsonElement.jsonObjectResult(): kotlinx.serialization.json.JsonElement =
        (this as kotlinx.serialization.json.JsonObject)["r"] ?: JsonNull
}
