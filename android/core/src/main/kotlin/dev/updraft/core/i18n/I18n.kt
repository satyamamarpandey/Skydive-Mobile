package dev.updraft.core.i18n

import dev.updraft.core.data.SharedData
import dev.updraft.core.text.jsNumberToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Marks a value as text from the screen or the model: [I18n.tParts] hands it back so the page can isolate it. */
class Iso(val value: String) {
    override fun toString(): String = value
}

/** A piece of a translated sentence: fixed words, or an [Iso] value to put in an isolating span. */
sealed interface TextPart {
    val text: String

    data class Plain(override val text: String) : TextPart

    data class Isolated(override val text: String) : TextPart
}

/**
 * Translations (js/i18n.js). English is part of the build; the other catalogs are validated key by key and merged over it.
 * Not thread-safe: the UI thread owns it. A key that exists nowhere is returned as itself (a test forbids that in shipped
 * code).
 */
class I18n(
    private val en: Catalog = englishCatalog,
    private val loader: (String) -> JsonObject? = ::loadShipped,
) {
    var tag: String = "en"
        private set
    private var catalog: Catalog = emptyMap()
    var reviewed: Boolean = false
        private set

    /** Makes [requested] the current language (or English when it is not supported or its file is unusable). Returns the tag in use. */
    fun setLocale(requested: String): String {
        val want = if (requested in Catalogs.SUPPORTED) requested else "en"
        if (want == "en") {
            tag = "en"
            catalog = emptyMap()
            reviewed = false
            return tag
        }
        val raw = try { loader(want) } catch (_: Exception) { null }
        if (raw == null) {
            tag = "en"
            catalog = emptyMap()
            reviewed = false
        } else {
            tag = want
            catalog = Catalogs.validate(raw, en).catalog
            reviewed = (raw["_meta"] as? JsonObject)?.get("reviewed")?.let { it.toString() == "true" } ?: false
        }
        return tag
    }

    val isRtl: Boolean get() = Catalogs.isRtl(tag)

    fun has(key: String): Boolean = key in en

    private fun template(key: String, p: Map<String, Any?>): String? {
        val e = catalog[key] ?: en[key] ?: return null
        return when (e) {
            is Entry.Text -> e.value
            is Entry.Plural -> {
                val n = if ("count" in p) toNumber(p["count"]) else 0.0
                e.forms[Plural.select(tag, if (n.isFinite()) n else 0.0)] ?: e.forms.getValue("other")
            }
        }
    }

    /** The text for a key, with `{name}` placeholders filled from [p]; a placeholder with no value stays as written. */
    fun t(key: String, p: Map<String, Any?> = emptyMap()): String {
        val v = template(key, p) ?: return key
        return fill(v, p) { text(it) }.joinToString("") { it.text }
    }

    /** Like [t], as pieces: fixed words, and [TextPart.Isolated] for [Iso] values. */
    fun tParts(key: String, p: Map<String, Any?> = emptyMap()): List<TextPart> {
        val v = template(key, p) ?: return listOf(TextPart.Plain(key))
        return fill(v, p) { text(it) }
    }

    private fun text(v: Any?): String = when (v) {
        is Iso -> v.value
        is Double -> jsNumberToString(v)
        is Int -> v.toString()
        is Long -> v.toString()
        null -> "undefined"
        else -> v.toString()
    }

    private fun fill(template: String, p: Map<String, Any?>, render: (Any?) -> String): List<TextPart> {
        val out = ArrayList<TextPart>()
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) {
                out.add(TextPart.Plain(plain.toString()))
                plain.clear()
            }
        }
        var i = 0
        while (i < template.length) {
            if (template[i] == '{') {
                var j = i + 1
                while (j < template.length && (template[j] in 'a'..'z' || template[j] in 'A'..'Z' || template[j] in '0'..'9' || template[j] == '_')) j++
                if (j > i + 1 && j < template.length && template[j] == '}') {
                    val name = template.substring(i + 1, j)
                    if (name in p) {
                        val v = p[name]
                        if (v is Iso) {
                            flush()
                            out.add(TextPart.Isolated(v.value))
                        } else {
                            plain.append(render(v))
                        }
                    } else {
                        plain.append(template, i, j + 1)
                    }
                    i = j + 1
                    continue
                }
            }
            plain.append(template[i])
            i++
        }
        flush()
        return out
    }

    private fun toNumber(v: Any?): Double = when (v) {
        is Number -> v.toDouble()
        is String -> v.trim().toDoubleOrNull() ?: Double.NaN
        else -> Double.NaN
    }

    companion object {
        /** `locales/en.json` of the build. */
        val englishCatalog: Catalog by lazy { Catalogs.parse(Json.parseToJsonElement(SharedData.text("locales/en.json")).jsonObject) }

        /** `locales/<tag>.json` of the build, or null. */
        fun loadShipped(tag: String): JsonObject? =
            try { Json.parseToJsonElement(SharedData.text("locales/$tag.json")).jsonObject } catch (_: IllegalStateException) { null }
    }
}
