package dev.updraft.core.act

import dev.updraft.core.data.SharedData
import dev.updraft.core.text.fold
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * The names of the controls that move the clipboard (docs/PHONE-COVERAGE-SPEC.md 5.7). Updraft never touches the clipboard (A8); the app's own Paste,
 * Copy and Cut buttons do, and a tap that a **model** or an **imported workflow** chose on one asks first (`clipboard-button`), touch only for Paste
 * (`clipboard-paste`): paste moves whatever the clipboard holds, which may be a password or a one-time code, into a field the model chose.
 *
 * Hand-kept data, 14 languages ([SharedData] `clipboard-words.json`); a name matches when, after folding, it is one of the words or begins with one at a
 * word boundary and has at most [MAX_WORDS] words. A language written without spaces matches a short name that holds the word.
 */
object ClipboardWords {
    enum class Kind { PASTE, COPY }

    const val MAX_WORDS = 4
    private const val MAX_COMPACT_CHARS = 10

    private class Lists(val paste: List<String>, val copy: List<String>, val compactPaste: List<String>, val compactCopy: List<String>)

    private val lists: Lists by lazy {
        val o = Json.parseToJsonElement(SharedData.text("clipboard-words.json")).jsonObject
        val compact = (o["noSpace"] as JsonArray).map { (it as JsonPrimitive).content }.toSet()
        fun collect(key: String, only: Boolean): List<String> =
            (o[key] as JsonObject).entries.filter { (it.key in compact) == only }.flatMap { e -> (e.value as JsonArray).map { fold((it as JsonPrimitive).content) } }.filter { it.isNotEmpty() }.distinct()
        Lists(collect("paste", false), collect("copy", false), collect("paste", true), collect("copy", true))
    }

    /** What the control called [name] does to the clipboard, or null when it is not one of the clipboard buttons. */
    fun kind(name: String?): Kind? {
        val f = fold(name ?: "")
        if (f.isEmpty()) return null
        val words = f.split(' ').filter { it.isNotEmpty() }
        fun spaced(list: List<String>): Boolean = words.size <= MAX_WORDS && list.any { w -> f == w || f.startsWith("$w ") }
        fun compact(list: List<String>): Boolean = f.length <= MAX_COMPACT_CHARS && list.any { f.contains(it) }
        return when {
            spaced(lists.paste) || compact(lists.compactPaste) -> Kind.PASTE
            spaced(lists.copy) || compact(lists.compactCopy) -> Kind.COPY
            else -> null
        }
    }
}
