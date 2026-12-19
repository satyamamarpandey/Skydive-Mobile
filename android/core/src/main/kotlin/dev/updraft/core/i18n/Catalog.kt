package dev.updraft.core.i18n

import dev.updraft.core.text.showBidi
import dev.updraft.core.text.stringOrNull
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A translation: a string, or a string for each plural form (`one`, `other`, ...). */
sealed interface Entry {
    data class Text(val value: String) : Entry

    data class Plural(val forms: Map<String, String>) : Entry
}

typealias Catalog = Map<String, Entry>

/** The result of [Catalogs.validate]: what was kept and the keys that were dropped, in the order they were met. */
data class Validated(val catalog: Catalog, val dropped: List<String>) {
    fun toJson(): JsonObject = buildJsonObject {
        put(
            "catalog",
            buildJsonObject {
                for ((k, e) in catalog) {
                    when (e) {
                        is Entry.Text -> put(k, e.value)
                        is Entry.Plural -> put(k, buildJsonObject { for ((f, v) in e.forms) put(f, v) })
                    }
                }
            },
        )
        put("dropped", JsonArray(dropped.map { JsonPrimitive(it) }))
    }
}

/**
 * Translation catalogs are untrusted data: validated key by key against English, then merged over it (I15). A catalog can
 * change words and nothing else. Behaviour is `validateCatalog` and `pickLocale` of js/i18n.js.
 */
object Catalogs {
    val SUPPORTED: List<String> = listOf("en", "es", "hi", "pt-BR", "id", "ar", "fr", "bn", "ru", "ja", "zh-Hans", "de", "tr", "ur")
    val RTL: Set<String> = setOf("ar", "he", "fa", "ur")
    private val PLURAL_FORMS = setOf("zero", "one", "two", "few", "many", "other")
    private const val MAX_LEN = 600

    /** The setting if supported; else the device languages by exact tag, then by language subtag; else `en`. */
    fun pickLocale(setting: String?, deviceLanguages: List<String> = emptyList()): String {
        if (setting != null && setting in SUPPORTED) return setting
        for (l in deviceLanguages) {
            val lower = l.lowercase(Locale.ROOT)
            SUPPORTED.firstOrNull { it.lowercase(Locale.ROOT) == lower }?.let { return it }
            val base = l.substringBefore('-').lowercase(Locale.ROOT)
            val sub = SUPPORTED.firstOrNull { it.lowercase(Locale.ROOT) == base } ?: SUPPORTED.firstOrNull { it.substringBefore('-').lowercase(Locale.ROOT) == base }
            if (sub != null) return sub
        }
        return "en"
    }

    /** Right-to-left? Exact, like the PWA: the language part must be written in lower case (`ar-SA` yes, `AR` no). */
    fun isRtl(tag: String): Boolean = tag.substringBefore('-') in RTL

    private fun isWordChar(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'

    /** The sorted, comma-joined `{name}` placeholders of a string (`params` of js/i18n.js). */
    internal fun placeholders(s: String): String {
        val names = ArrayList<String>()
        var i = 0
        while (i < s.length) {
            if (s[i] == '{') {
                var j = i + 1
                while (j < s.length && isWordChar(s[j])) j++
                if (j > i + 1 && j < s.length && s[j] == '}') {
                    names.add(s.substring(i + 1, j))
                    i = j + 1
                    continue
                }
            }
            i++
        }
        return names.sorted().joinToString(",")
    }

    private fun badChar(c: Char): Boolean = c.code <= 0x1f || c.code in 0x7f..0x9f || c.code in 0x202A..0x202E || c.code in 0x2066..0x2069

    // Direction marks are ordinary in right-to-left text; every other character that cannot be seen has no place in a translation.
    private fun hasHidden(v: String): Boolean {
        val x = v.filter { it != '\u200E' && it != '\u200F' && it != '\u061C' }
        return showBidi(x) != x
    }

    private fun okString(v: JsonElement?, expect: String): Boolean {
        val s = v.stringOrNull() ?: return false
        return s.isNotEmpty() && s.length <= MAX_LEN && s.none { badChar(it) } && !hasHidden(s) && placeholders(s) == expect
    }

    /** Reads an English-shaped catalog: strings and plural objects; anything else is skipped. */
    fun parse(obj: JsonObject): Catalog {
        val out = LinkedHashMap<String, Entry>()
        for ((k, v) in obj) {
            if (k == "_meta") continue
            when {
                v is JsonPrimitive && v.isString -> out[k] = Entry.Text(v.content)
                v is JsonObject -> {
                    val forms = LinkedHashMap<String, String>()
                    for ((f, fv) in v) fv.stringOrNull()?.let { forms[f] = it }
                    if ("other" in forms) out[k] = Entry.Plural(forms)
                }
                else -> Unit
            }
        }
        return out
    }

    /** Only the keys that exist in [en], with the same shape and placeholders (`validateCatalog`). */
    fun validate(obj: JsonElement?, en: Catalog): Validated {
        if (obj !is JsonObject) return Validated(emptyMap(), listOf("(not an object)"))
        val catalog = LinkedHashMap<String, Entry>()
        val dropped = ArrayList<String>()
        for ((key, v) in obj) {
            if (key == "_meta") continue
            val ref = en[key]
            if (ref == null) {
                dropped.add(key)
                continue
            }
            when (ref) {
                is Entry.Text -> if (okString(v, placeholders(ref.value))) catalog[key] = Entry.Text((v as JsonPrimitive).content) else dropped.add(key)
                is Entry.Plural -> {
                    val want = placeholders(ref.forms.getValue("other"))
                    val o = v as? JsonObject
                    if (o != null && "other" in o && o.keys.all { it in PLURAL_FORMS && okString(o[it], want) }) {
                        catalog[key] = Entry.Plural(o.mapValues { (_, fv) -> (fv as JsonPrimitive).content })
                    } else {
                        dropped.add(key)
                    }
                }
            }
        }
        return Validated(catalog, dropped)
    }
}
