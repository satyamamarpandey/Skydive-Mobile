package dev.updraft.core.policy

import dev.updraft.core.data.SharedData
import dev.updraft.core.text.fold
import dev.updraft.core.text.jsTrim
import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class PracticeApp(val id: AppId, val name: String, val icon: String, val color: String)

/** One entry of the screenshot ("Guide") catalog of well-known real apps (`REAL_CATALOG` in js/apps.js). */
data class CatalogApp(val id: String, val name: String, val category: String, val sensitive: Boolean)

/**
 * The six practice apps of the PWA, built from `shared/data/practice-apps.json`. Used by the parity tests and by the
 * Kotlin ports of the E1 to E22 table; a phone uses a device registry instead (spec 2.4). Behaviour is `js/apps.js`.
 */
class PracticeRegistry private constructor(root: JsonObject) : AppRegistry {
    val apps: List<PracticeApp> = root["practiceApps"]!!.jsonArray.map {
        val o = it.jsonObject
        PracticeApp(o["id"]!!.jsonPrimitive.content, o["name"]!!.jsonPrimitive.content, o["icon"]!!.jsonPrimitive.content, o["color"]!!.jsonPrimitive.content)
    }
    val ids: List<AppId> = apps.map { it.id }

    /** The app names of every shipped language, so "open Mensajes" finds the app whatever the interface language is. */
    val localNames: Map<AppId, List<String>> = root["localAppNames"]!!.jsonObject.mapValues { (_, v) -> v.jsonArray.map { it.jsonPrimitive.content } }

    val appCaps: Map<AppId, List<Cap>> = root["appCaps"]!!.jsonObject.mapValues { (_, v) -> v.jsonArray.map { capOf(it.jsonPrimitive.content) } }

    /** What "Allow recommended" and switching an app on turns on (`DEFAULT_ON`). */
    val defaultOn: Map<AppId, List<Cap>> = root["defaultOn"]!!.jsonObject.mapValues { (_, v) -> v.jsonArray.map { capOf(it.jsonPrimitive.content) } }

    val realCatalog: List<CatalogApp> = root["realCatalog"]!!.jsonArray.map {
        val o = it.jsonObject
        CatalogApp(o["id"]!!.jsonPrimitive.content, o["name"]!!.jsonPrimitive.content, o["category"]!!.jsonPrimitive.content, o["sensitive"]!!.jsonPrimitive.boolean)
    }

    val sensitiveNote: String = root["sensitiveNote"]!!.jsonPrimitive.content

    init {
        check(apps.map { it.id }.toSet() == appCaps.keys && appCaps.keys == defaultOn.keys) { "practice-apps.json: app tables disagree" }
    }

    private fun capOf(id: String): Cap = requireNotNull(Cap.of(id)) { "practice-apps.json names an unknown capability: $id" }

    /** `appName`: the name of an app, "Home screen" for the launcher, or the id itself. */
    fun appName(id: String?): String =
        apps.firstOrNull { it.id == id }?.name ?: if (id == HOME) "Home screen" else id ?: ""

    override fun label(app: AppId): String = appName(app)

    override fun offers(app: AppId, cap: Cap): Boolean = appCaps[app]?.contains(cap) == true

    override fun category(app: AppId): AppCategory = AppCategory.NORMAL

    override fun resolveApp(name: String): AppRef? {
        val id = resolveId(name) ?: return null
        return if (id == HOME) AppRef.Home else AppRef.App(id)
    }

    /** `resolveApp` of js/apps.js: an app id, `"home"`, or null. A loose name ("messages", "Settings app", "dir", "Mensajes"). */
    fun resolveId(name: String?): String? {
        val n = removeFirstWordApp((name ?: "").lowercase(Locale.ROOT)).jsTrim()
        if (n == "home" || n == "home screen") return HOME
        val byName = apps.firstOrNull { it.name.lowercase(Locale.ROOT) == n || it.id == n }
            ?: apps.firstOrNull { it.name.lowercase(Locale.ROOT).startsWith(n) && n.length >= 3 }
            ?: apps.firstOrNull { n.isNotEmpty() && n.contains(it.name.lowercase(Locale.ROOT)) }
        if (byName != null) return byName.id
        // The aliases, in the order of the PWA (apps[0] directory, apps[1] messages, apps[4] shop).
        if (listOf("contact", "people", "phonebook", "phone book").any { n.contains(it) }) return apps[0].id
        if (listOf("sms", "chat", "text").any { n.contains(it) }) return apps[1].id
        if (listOf("store", "cart", "buy").any { n.contains(it) }) return apps[4].id
        return localApp(name)?.id
    }

    /** A name in any shipped language: the whole name, or the front of a longer one ("mensajes app"). */
    private fun localApp(name: String?): PracticeApp? {
        val f = removeAppWords(fold(name)).jsTrim()
        if (f.isEmpty()) return null
        for (a in apps) if ((localNames[a.id] ?: emptyList()).any { fold(it) == f }) return a
        for (a in apps) {
            if (f.length >= 3 && (localNames[a.id] ?: emptyList()).any { fold(it).startsWith(f) || f.startsWith(fold(it)) }) return a
        }
        return null
    }

    companion object {
        /** The registry of the build's `shared/data/practice-apps.json`. */
        val default: PracticeRegistry by lazy { PracticeRegistry(Json.parseToJsonElement(SharedData.text("practice-apps.json")).jsonObject) }

        // JavaScript's \b: a boundary between an ASCII word character and anything else (also the ends of the string).
        private fun isWord(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'

        private fun boundary(s: String, i: Int): Boolean {
            val before = i > 0 && isWord(s[i - 1])
            val after = i < s.length && isWord(s[i])
            return before != after
        }

        /** `s.replace(/\bapp\b/, '')`: the first whole word "app" only. */
        private fun removeFirstWordApp(s: String): String {
            var from = 0
            while (true) {
                val i = s.indexOf("app", from)
                if (i < 0) return s
                if (boundary(s, i) && boundary(s, i + 3)) return s.substring(0, i) + s.substring(i + 3)
                from = i + 1
            }
        }

        // The words for "app" of the shipped languages, in the order of js/apps.js (the first that fits at a position wins).
        private val APP_WORDS = listOf(
            "app", "aplicacion", "aplicativo", "aplikasi", "application", "appli", "ऐप", "تطبيق", "অ্যাপ", "приложение", "アプリ",
            "应用程序", "应用", "anwendung", "uygulaması", "uygulamasını", "uygulama", "ایپ",
        )

        /**
         * `s.replace(/\b(?:app|aplicacion|...)\b/gu, '')`. JavaScript's \b looks at ASCII word characters only, so a word
         * written in another script is removed only where it touches an ASCII letter or digit; that is kept on purpose.
         */
        private fun removeAppWords(s: String): String {
            val out = StringBuilder()
            var i = 0
            while (i < s.length) {
                val hit = APP_WORDS.firstOrNull { s.startsWith(it, i) && boundary(s, i) && boundary(s, i + it.length) }
                if (hit != null) i += hit.length else { out.append(s[i]); i++ }
            }
            return out.toString()
        }

        /** `slug`: a short id from a display name: ASCII lower case, digits and single hyphens, at most 40 characters. */
        fun slug(name: String?): String {
            val decomposed = Normalizer.normalize(name ?: "", Normalizer.Form.NFKD)
            val sb = StringBuilder()
            for (ch in decomposed) if (ch !in '\u0300'..'\u036f') sb.append(ch)
            val lower = sb.toString().lowercase(Locale.ROOT)
            val runs = StringBuilder()
            var inRun = false
            for (ch in lower) {
                if (ch in 'a'..'z' || ch in '0'..'9') {
                    runs.append(ch)
                    inRun = false
                } else if (!inRun) {
                    runs.append('-')
                    inRun = true
                }
            }
            val s = runs.toString().trim('-').take(40).trimEnd('-')
            return s.ifEmpty { "app" }
        }
    }
}
