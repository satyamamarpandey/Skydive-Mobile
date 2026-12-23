package dev.updraft.core.screen

import dev.updraft.core.data.SharedData
import dev.updraft.core.risk.RiskLexicon
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The curated labels of `shared/data/app-profiles.json` (spec 4.3): per package, view ids that carry a risk, and fields whose Enter sends. */
class AppProfiles(root: JsonObject) {
    private class Profile(val risk: Map<String, String>, val enterSends: Set<String>)

    private val profiles: Map<String, Profile> = (root["profiles"] as? JsonObject)?.mapValues { (_, v) ->
        val o = v as? JsonObject
        Profile(
            (o?.get("risk") as? JsonObject)?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap(),
            (o?.get("enterSends") as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet() ?: emptySet(),
        )
    } ?: emptyMap()

    fun riskOf(pkg: String, idName: String): String? = profiles[pkg]?.risk?.get(idName)

    fun enterSends(pkg: String, idName: String): Boolean = profiles[pkg]?.enterSends?.contains(idName) == true

    val packages: Set<String> get() = profiles.keys

    companion object {
        val empty = AppProfiles(JsonObject(emptyMap()))
        fun load(): AppProfiles = AppProfiles(Json.parseToJsonElement(SharedData.text("app-profiles.json")).jsonObject)
    }
}

/** What the labeller is told about one row, taken from the node and its place in the tree. */
class RowFacts(
    val pkg: String,
    val role: String,
    val name: String,
    val idName: String = "",
    val value: String = "",
    val editable: Boolean = false,
    val password: Boolean = false,
    val inputType: Int = 0,
    val imeAction: Int? = null,
    val merged: Boolean = false,
    val listItem: Boolean = false,
    val web: Boolean = false,
    val dialogText: String = "",
    val actionable: Boolean = true,
)

class Labels(val secure: Boolean, val enterRisk: String?, val risk: String?, val sens: Boolean)

/**
 * Real apps carry no `data-risk`, so the labels are derived from what the row shows (docs/NATIVE-APPS-SPEC.md 4.3). Pure: the input
 * is the row, the output four fields. The words are those of every shipped language at once ([lexicon]).
 */
class NodeLabeller(
    private val lexicon: RiskLexicon = RiskLexicon.default,
    private val profiles: AppProfiles = AppProfiles.empty,
) {
    fun label(f: RowFacts): Labels = Labels(secure(f), enterRisk(f), risk(f), sens(f))

    /** `isPassword`, or an input type of a password or numeric-password variation. */
    fun secure(f: RowFacts): Boolean = f.password || isPasswordInputType(f.inputType)

    /** The IME action `send` is `send`; `go`, `search`, `done`, `next` and anything unknown give none. A profile can say a field sends. */
    fun enterRisk(f: RowFacts): String? = when {
        f.imeAction == IME_ACTION_SEND -> "send"
        f.editable && f.idName.isNotEmpty() && profiles.enterSends(f.pkg, f.idName) -> "send"
        else -> null
    }

    /** First hit of: the package profile, the name, the tokens of the id name, the text of the dialog the row sits in. */
    fun risk(f: RowFacts): String? {
        if (f.idName.isNotEmpty()) profiles.riskOf(f.pkg, f.idName)?.let { return it }
        lexicon.classify(f.name)?.let { return it.id }
        if (f.idName.isNotEmpty()) lexicon.classify(idTokens(f.idName))?.let { return it.id }
        if (f.dialogText.isNotEmpty()) lexicon.classify(f.dialogText)?.let { return it.id }
        return null
    }

    /**
     * Every value of an editable, every text row, every merged or list-item name, any name longer than 24 characters, and any name that
     * holds a run of 4 to 8 digits, alone or beside words (a one-time code on a button or a chip is content, not a control's name: AT6).
     */
    fun sens(f: RowFacts): Boolean =
        (f.editable && f.value.isNotEmpty()) || f.role == "text" || f.merged || f.listItem || f.name.codePointCount(0, f.name.length) > 24 ||
            looksLikeCode(f.name)

    companion object {
        const val IME_ACTION_SEND = 4

        private const val CLASS_MASK = 0xf
        private const val VARIATION_MASK = 0xff0
        private const val CLASS_TEXT = 0x1
        private const val CLASS_NUMBER = 0x2
        private val TEXT_PASSWORDS = setOf(0x80, 0x90, 0xe0) // PASSWORD, VISIBLE_PASSWORD, WEB_PASSWORD
        private const val NUMBER_PASSWORD = 0x10

        private const val FLAG_MULTI_LINE = 0x20000

        /** `InputType`: a text field that takes more than one line (`TYPE_TEXT_FLAG_MULTI_LINE`). 0, a field with no input type, is not: dictation adds no line break there. */
        fun isMultiLine(t: Int): Boolean = (t and CLASS_MASK) == CLASS_TEXT && (t and FLAG_MULTI_LINE) != 0

        /** `InputType`: a text password (hidden, visible or web) or a numeric password. */
        fun isPasswordInputType(t: Int): Boolean {
            val cls = t and CLASS_MASK
            val variation = t and VARIATION_MASK
            return (cls == CLASS_TEXT && variation in TEXT_PASSWORDS) || (cls == CLASS_NUMBER && variation == NUMBER_PASSWORD)
        }

        /**
         * True when [name] holds 4 to 8 digits in one group: `493021`, `493 021`, `493-021`, `Code: 4930`. Digits of any script count; a
         * space or a hyphen between two digits does not end the group. No regular expression (spec 2.3).
         */
        fun looksLikeCode(name: String): Boolean {
            var run = 0
            var i = 0
            val n = name.length
            while (i < n) {
                val c = name[i]
                if (Character.isDigit(c)) {
                    run++
                } else if ((c == ' ' || c == '-' || c == '\u00a0') && run > 0 && i + 1 < n && Character.isDigit(name[i + 1])) {
                    // a separator inside the group
                } else {
                    if (run in 4..8) return true
                    run = 0
                }
                i++
            }
            return run in 4..8
        }

        /** `send_button` and `sendButton` both give `send button`. No regular expression (spec 2.3). */
        fun idTokens(idName: String): String {
            val sb = StringBuilder(idName.length + 4)
            var prev = ' '
            for (c in idName) {
                when {
                    c == '_' || c == '-' || c == '.' || c == ':' || c == '/' -> if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')
                    c.isUpperCase() && prev.isLowerCase() -> { sb.append(' '); sb.append(c) }
                    else -> sb.append(c)
                }
                prev = c
            }
            return sb.toString().trim()
        }
    }
}
