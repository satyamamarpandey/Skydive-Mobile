package dev.updraft.core.text

import dev.updraft.core.data.SharedData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A set of code points kept as sorted inclusive ranges; membership is a binary search (docs/NATIVE-APPS-SPEC.md 2.3 rule 1). */
class CodeSet(private val lo: IntArray, private val hi: IntArray) {
    val rangeCount: Int get() = lo.size

    operator fun contains(cp: Int): Boolean {
        var a = 0
        var b = lo.size - 1
        while (a <= b) {
            val m = (a + b) ushr 1
            when {
                cp < lo[m] -> b = m - 1
                cp > hi[m] -> a = m + 1
                else -> return true
            }
        }
        return false
    }

    companion object {
        fun of(vararg ranges: IntRange): CodeSet = CodeSet(
            IntArray(ranges.size) { ranges[it].first },
            IntArray(ranges.size) { ranges[it].last },
        )

        internal fun fromJson(a: JsonArray): CodeSet = CodeSet(
            IntArray(a.size) { a[it].jsonArray[0].jsonPrimitive.int },
            IntArray(a.size) { a[it].jsonArray[1].jsonPrimitive.int },
        )
    }
}

/**
 * The Unicode classes the JavaScript code uses, as exported by Node (`shared/data/unicode-sets.json`). Neither the JVM's
 * `java.util.regex` nor Android's ICU is asked about a property: they disagree on versions (2.3 rule 1).
 */
object UnicodeSets {
    private val classes: JsonObject =
        Json.parseToJsonElement(SharedData.text("unicode-sets.json")).jsonObject["classes"]!!.jsonObject

    private fun load(name: String): CodeSet = CodeSet.fromJson(classes[name]!!.jsonArray)

    val letter: CodeSet = load("L")
    val mark: CodeSet = load("M")
    val number: CodeSet = load("N")
    val decimalDigit: CodeSet = load("Nd")
    val format: CodeSet = load("Cf")
    val control: CodeSet = load("Cc")
    val privateUse: CodeSet = load("Co")
    val lineSeparator: CodeSet = load("Zl")
    val paragraphSeparator: CodeSet = load("Zp")
    val latin: CodeSet = load("Script_Latin")
    val greek: CodeSet = load("Script_Greek")
    val cyrillic: CodeSet = load("Script_Cyrillic")
    val han: CodeSet = load("Script_Han")
    val hiragana: CodeSet = load("Script_Hiragana")
    val katakana: CodeSet = load("Script_Katakana")
    val hangul: CodeSet = load("Script_Hangul")
    val extendedPictographic: CodeSet = load("Extended_Pictographic")

    /** What JavaScript's `\s` (and `String.prototype.trim`) treats as white space. */
    val jsSpace: CodeSet = load("JS_s")

    /** The class `[\p{L}\p{M}\p{N}]` that bounds a risk word. */
    fun isLetterMarkNumber(cp: Int): Boolean = cp in letter || cp in mark || cp in number

    /** The class `[\\p{L}\\p{N}]` that bounds a run of spread-out letters. */
    fun isLetterNumber(cp: Int): Boolean = cp in letter || cp in number

    val names: Set<String> get() = classes.keys
}
