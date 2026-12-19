package dev.updraft.core.golden

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One line of a `shared/golden/<module>.jsonl` file. */
class GoldenCase(val raw: JsonObject) {
    val module: String get() = raw["m"]!!.jsonPrimitive.content
    val function: String get() = raw["f"]!!.jsonPrimitive.content
    val hash: String get() = raw["h"]!!.jsonPrimitive.content
    val args: JsonArray get() = raw["a"]!!.jsonArray
    val result: JsonElement? get() = raw["r"]
    /** The clock the exporter pinned for this case, in milliseconds, when the function reads it. */
    val now: Long? get() = (raw["now"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
    val threw: String? get() = raw["x"]?.jsonPrimitive?.content
    val isSession: Boolean get() = raw["k"]?.jsonPrimitive?.content == "session"
    val calls: JsonArray get() = raw["calls"]!!.jsonArray
    val state: JsonObject? get() = raw["state"] as? JsonObject
}

object Golden {
    val repoRoot: File by lazy {
        val prop = System.getProperty("updraft.repoRoot")
        if (prop != null) {
            File(prop)
        } else {
            var dir: File? = File("").absoluteFile
            while (dir != null && !File(dir, "package.json").exists()) dir = dir.parentFile
            requireNotNull(dir) { "package.json not found above ${File("").absolutePath}" }
        }
    }

    val goldenDir: File get() = File(repoRoot, "shared/golden")

    fun cases(module: String): List<GoldenCase> =
        File(goldenDir, "$module.jsonl").readLines().filter { it.isNotBlank() }
            .map { GoldenCase(Json.parseToJsonElement(it).jsonObject) }

    fun manifest(): JsonObject = Json.parseToJsonElement(File(goldenDir, "manifest.json").readText()).jsonObject

    /** The case hashes the divergence file lists for [module] (a port's replay skips exactly these). */
    fun diverged(module: String): Set<String> = divergenceRows().filter { it.size >= 2 && it[1] == module }.map { it[0] }.toSet()

    /** The case hashes listed in the rows of DIVERGENCES.md (a row is `| hash | module | port | reason |`). */
    fun divergenceRows(): List<List<String>> =
        File(goldenDir, "DIVERGENCES.md").readLines()
            .filter { it.startsWith("|") }
            .map { row -> row.trim().trim('|').split('|').map { it.trim() } }
            .filter { it.isNotEmpty() && !it[0].startsWith("Case hash") && !it[0].startsWith("---") }
}

/** Canonical comparison of two JSON values: object key order and 2 versus 2.0 do not matter. */
object Canon {
    fun equal(a: JsonElement?, b: JsonElement?): Boolean {
        val x = a ?: JsonNull
        val y = b ?: JsonNull
        return when {
            x is JsonObject && y is JsonObject ->
                x.keys == y.keys && x.keys.all { equal(x[it], y[it]) }
            x is JsonArray && y is JsonArray -> x.size == y.size && x.indices.all { equal(x[it], y[it]) }
            x is JsonPrimitive && y is JsonPrimitive -> primitiveEqual(x, y)
            else -> false
        }
    }

    private fun primitiveEqual(x: JsonPrimitive, y: JsonPrimitive): Boolean {
        if (x is JsonNull || y is JsonNull) return x is JsonNull && y is JsonNull
        if (x.isString || y.isString) return x.isString && y.isString && x.content == y.content
        val bx = x.content.toBigDecimalOrNull()
        val by = y.content.toBigDecimalOrNull()
        if (bx != null && by != null) return bx.compareTo(by) == 0
        return x.content == y.content
    }

}
