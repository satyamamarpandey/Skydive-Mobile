package dev.updraft.core.text

import dev.updraft.core.data.SharedData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Look-alike letters mapped to ASCII (`shared/data/confusables.json`, from js/confusables.js). */
object Confusables {
    private val pairs: List<Pair<Int, String>> =
        Json.parseToJsonElement(SharedData.text("confusables.json")).jsonObject["pairs"]!!.jsonArray.map { p ->
            p.jsonArray[0].jsonPrimitive.content.codePointAt(0) to p.jsonArray[1].jsonPrimitive.content
        }

    private val toAscii: Map<Int, String> = pairs.toMap()

    /** The other direction, for Cyrillic sources only. The first source listed for a target wins, as in JS. */
    private val toCyrillic: Map<String, Int> = LinkedHashMap<String, Int>().also { m ->
        for ((k, v) in pairs) if (k in UnicodeSets.cyrillic && v !in m) m[v] = k
    }

    fun ascii(cp: Int): String? = toAscii[cp]

    fun cyrillic(ch: String): Int? = toCyrillic[ch]

    val size: Int get() = pairs.size
}
