package dev.updraft.core.i18n

import dev.updraft.core.data.SharedData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * The strings of the native apps: the shared catalogs of the PWA (`shared/data/locales`) plus the strings that exist only on a
 * phone (`shared/data/native-locales`, hand-kept; English is complete, another language may hold only some keys and the rest falls
 * back to English). Both go through the same validator (I15), so a catalog can change words and nothing else.
 */
object NativeStrings {
    private fun native(tag: String): JsonObject? =
        try { Json.parseToJsonElement(SharedData.text("native-locales/$tag.json")).jsonObject } catch (_: IllegalStateException) { null }

    /** English: the shared catalog and the native-only keys. */
    val english: Catalog by lazy { I18n.englishCatalog + Catalogs.parse(native("en") ?: JsonObject(emptyMap())) }

    /** `locales/<tag>.json` of the shared data with the native keys of the same language laid over it. */
    fun load(tag: String): JsonObject? {
        val shared = I18n.loadShipped(tag) ?: return null
        val own = native(tag) ?: return shared
        return JsonObject(shared + own.filterKeys { it != "_meta" })
    }

    /** Has a person who speaks the language reviewed the catalog (`_meta.reviewed`)? English is the source, so yes. */
    fun reviewed(tag: String): Boolean =
        tag == "en" || ((I18n.loadShipped(tag)?.get("_meta") as? JsonObject)?.get("reviewed")?.toString() == "true")

    fun create(): I18n = I18n(english, ::load)
}
