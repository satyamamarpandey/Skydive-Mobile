package dev.updraft.core.instant

import dev.updraft.core.commands.quote
import dev.updraft.core.data.SharedData
import dev.updraft.core.text.UnicodeSets
import dev.updraft.core.text.fold
import dev.updraft.core.text.isJsSpaceInternal
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * One phrase of the device grammar: literal words (folded) with typed slots among them. [slots] lists every slot (index into [words] and kind);
 * [slot] and [slotAt] are the first one (NONE and -1 when there is none). A slot that takes the rest of the sentence ([Slot.last]) stands only at the end.
 */
class DevicePhrase(val words: List<String>, val slots: List<Pair<Int, Slot>>) {
    enum class Slot(val token: String, val last: Boolean = false) {
        NONE(""),

        /** A whole number 0 to 100, digits or a spelled word. */
        NUMBER("{n}"),

        /** The words as said, at the end. */
        TEXT("{text}", true),

        /** As [TEXT], with a leading "the", "a" or "an" dropped: a place. */
        PLACE("{place}", true),

        /** A phone number: digit groups or spelled digits. */
        DIGITS("{digits}"),

        /** A host name, "example dot org". */
        HOST("{host}"),

        /** An email address, "pat at example dot org". */
        ADDRESS("{address}"),

        /** A time of day. Could be two times: then it is asked. */
        TIME("{time}"),

        /** A length of time for a timer. */
        DURATION("{duration}"),

        /** An event: a title and, at its end, a day and a time. */
        EVENT("{event}", true),

        /** A new contact: a name and, at its end, a number. */
        CONTACT("{contact}", true),

        /** The words of a thing to find on a page ("scroll to privacy"): at the end, a short phrase of a control's or a heading's own kind, never a sentence that joins two things. */
        TARGET("{target}", true),

        /** A percentage, 0 to 100, for a slider ("set 4 to 60 percent"). */
        VALUE("{value}"),

        /** The name of a control in the middle of a sentence ("set the seek bar to 60 percent"): one to [DeviceMatcher.MAX_SLOT_TOKENS] words, checked like a `{text}` name. */
        NAME("{name}"),
        ;

        companion object {
            fun of(token: String): Slot? = entries.firstOrNull { it != NONE && it.token == token }
        }
    }

    val slot: Slot get() = slots.firstOrNull()?.second ?: Slot.NONE
    val slotAt: Int get() = slots.firstOrNull()?.first ?: -1

    /** The words before the first slot (all of them when there is none). */
    val literalPrefix: List<String> get() = if (slots.isEmpty()) words else words.subList(0, slotAt)
}

/** What a phrase turns into. */
sealed interface DeviceAction {
    /** A fixed line, with `{n}` replaced by the number said. */
    data class Line(val template: String) : DeviceAction

    /** `tap "Name"` or `long "Name"`: the name is the words after the verb, checked against the screen by the caller. */
    data class ByName(val verb: String) : DeviceAction

    /** `long` or `double` on a badge number: only the label session knows which row that is. */
    data class ByNumber(val verb: String) : DeviceAction

    /** A sideways swipe: `left` is the finger moving left (the next page). */
    data class Swipe(val dir: String) : DeviceAction

    /** Not a command line: a change of Updraft's own state that only the agent can make (`dictation.start`, `dictation.stop`, 5.6). */
    data class Control(val what: String) : DeviceAction
}

class DeviceEntry(val id: String, val action: DeviceAction, val phrases: List<DevicePhrase>)

/** The device phrases of one language (`shared/data/device-grammar/<lang>.json`, hand-kept native data). */
class DeviceGrammar(private val raw: JsonObject) {
    private fun list(key: String): List<String> = ((raw[key] as? JsonArray) ?: JsonArray(emptyList())).map { (it as JsonPrimitive).content }
    private fun folded(key: String): List<String> = list(key).map { fold(it) }.filter { it.isNotEmpty() }

    val lang: String = (raw["lang"] as JsonPrimitive).content
    val polite: List<String> = folded("polite")
    val politeEnd: List<String> = folded("politeEnd")
    val articles: Set<String> = folded("articles").toSet()
    val roleWords: Set<String> = folded("roleWords").toSet()
    val joiners: Set<String> = folded("joiners").toSet()
    /** The words that begin "open <something>": a phrase that starts with one becomes a device action only when no installed app has that label (spec 5.1). */
    val openVerbs: List<List<String>> = list("openVerbs").map { fold(it).split(' ').filter { w -> w.isNotEmpty() } }.filter { it.isNotEmpty() }

    /** The spoken separators of a host name and an address ("dot", "at") and of a number ("plus"). */
    val dotWords: Set<String> = folded("dotWords").toSet()
    val atWords: Set<String> = folded("atWords").toSet()
    val plusWords: Set<String> = folded("plusWords").toSet()

    /** Time and duration words (phase C4c). */
    val clock: dev.updraft.core.device.ClockWords = dev.updraft.core.device.ClockWords(raw["clock"] as? JsonObject)
    /** The spoken punctuation of dictation (5.6). */
    val dictation: dev.updraft.core.voice.DictationWords = dev.updraft.core.voice.DictationWords(raw["dictation"] as? JsonObject)
    val numberWords: Map<String, Int> = ((raw["numberWords"] as? JsonObject) ?: JsonObject(emptyMap())).entries.associate { fold(it.key) to (it.value as JsonPrimitive).content.toInt() }
    val entries: List<DeviceEntry>

    init {
        val out = ArrayList<DeviceEntry>()
        for (e in (raw["entries"] as JsonArray)) {
            val o = e.jsonObject
            fun str(k: String): String? = (o[k] as? JsonPrimitive)?.content
            val action = when {
                str("line") != null -> DeviceAction.Line(str("line")!!)
                str("name") != null -> DeviceAction.ByName(str("name")!!)
                str("number") != null -> DeviceAction.ByNumber(str("number")!!)
                str("swipe") != null -> DeviceAction.Swipe(str("swipe")!!)
                str("control") != null -> DeviceAction.Control(str("control")!!)
                else -> error("device grammar $lang: entry ${str("id")} has no action")
            }
            val phrases = (o["say"] as JsonArray).map { phrase(it.jsonPrimitiveContent()) }
            out.add(DeviceEntry(str("id") ?: error("device grammar $lang: an entry has no id"), action, phrases))
        }
        entries = out
    }

    private fun kotlinx.serialization.json.JsonElement.jsonPrimitiveContent(): String = (this as JsonPrimitive).content

    private fun phrase(say: String): DevicePhrase {
        val words = fold(say).split(' ').filter { it.isNotEmpty() }
        val slots = ArrayList<Pair<Int, DevicePhrase.Slot>>()
        for ((i, w) in words.withIndex()) {
            val k = if (w.startsWith("{")) DevicePhrase.Slot.of(w) ?: error("device grammar $lang: \"$say\" has an unknown slot $w") else continue
            require(slots.none { it.second == k }) { "device grammar $lang: \"$say\" repeats a slot" }
            require(!k.last || i == words.size - 1) { "device grammar $lang: ${k.token} must be the last word of \"$say\"" }
            slots.add(i to k)
        }
        require(slots.size <= 2) { "device grammar $lang: \"$say\" has more than two slots" }
        // A number stands alone, or with a percentage only ("set {n} to {value} percent"); the other slots may be two in a phrase.
        val kinds = slots.map { it.second }.toSet()
        require(slots.none { it.second == DevicePhrase.Slot.NUMBER } || slots.size == 1 || kinds == setOf(DevicePhrase.Slot.NUMBER, DevicePhrase.Slot.VALUE)) { "device grammar $lang: \"$say\" mixes a number with another slot" }
        return DevicePhrase(words, slots)
    }
}

/** The shipped device grammars. A language without a reviewed file has no device phrases; English is always tried last ([grammarOrder]). */
object DeviceGrammars {
    /** The languages that have a reviewed file. The other 13 come with phase C10. */
    val languages: List<String> = listOf("en")

    private val cache = HashMap<String, DeviceGrammar>()

    @Synchronized
    fun get(lang: String): DeviceGrammar? {
        cache[lang]?.let { return it }
        if (lang !in languages) return null
        return DeviceGrammar(Json.parseToJsonElement(SharedData.text("device-grammar/$lang.json")).jsonObject).also { cache[lang] = it }
    }
}

/** What [DeviceMatcher.match] found. */
sealed interface DeviceMatch {
    val id: String

    /**
     * Command text, one line per command, ready for the line parser. [openLabel] is set when the phrase begins with an "open" verb: the words after it
     * are the label of an app, and when an installed app has that label the phrase is not a device action (spec 5.1: "open camera" still opens the app
     * called Camera). The caller checks that against its registry.
     */
    data class Lines(override val id: String, val text: String, val openLabel: String? = null) : DeviceMatch

    /** Something to say and nothing to run: the question "morning or evening?", or that a timer is out of range. Nothing was set. */
    data class Say(override val id: String, val text: String) : DeviceMatch

    /**
     * `tap "Name"` or `long "Name"`: the person named a control. [names] are the candidates, best first (as said, then without a leading article
     * or a trailing role word). The caller checks them against the screen it has: a name no row has is not a command (the sentence goes on to
     * the model, in `full`).
     */
    data class ByName(override val id: String, val verb: String, val names: List<String>, val value: Int? = null) : DeviceMatch

    /** `long press 4`, `double tap 4`, `set 4 to 60 percent`, `read 4`: [verb] on badge [n] ([value] for `set`). Only the open label session can say which row that is. */
    data class ByNumber(override val id: String, val verb: String, val n: Int, val value: Int? = null) : DeviceMatch

    /** A change of Updraft's own state, not a command line: `dictation.start` or `dictation.stop`. The agent acts on it; nothing reaches the gate. */
    data class Control(override val id: String, val what: String) : DeviceMatch
}

/** `long press 4`, `set 4 to 60 percent`: what [DeviceMatcher.numbered] found. */
data class NumberedGesture(val verb: String, val n: Int, val value: Int? = null)

/** A sideways swipe the matcher produced, for "again". */
data class LastSwipe(val dx: Long, val at: Long)

/**
 * `DeviceMatcher` (docs/PHONE-COVERAGE-SPEC.md 5.1): the person's own words, after the polite words, must be exactly one phrase of the grammar.
 * Pure: it reads a string and never makes an `Utterance`, never runs anything and never looks at the screen. It is consulted after stop words,
 * numbers, the screenshot command and workflow names, and before [InstantMatcher]; it never matches what the instant grammar already means
 * ("press enter", "scroll down"), and it is never asked for a partial result (R13: a device phrase is never early).
 *
 * Matching is strict: a template with a `{text}` slot starts with an unmistakable verb, the slot is at the end and takes the words as spoken, and
 * a sentence that joins two things ("tap Send and then ...") is not one phrase and falls through.
 */
class DeviceMatcher(private val now: () -> Long = System::currentTimeMillis) {
    @Volatile var lastSwipe: LastSwipe? = null
        private set

    /** Forget the last swipe and any question waiting for its answer (a new session, a stop). */
    fun forget() { lastSwipe = null; pending = null }

    /**
     * The match for [phrase], or null. [scrollAt] is the time of the instant matcher's last scroll: "again" repeats whichever of the two came
     * last. [langs]: language tags, most specific first; English is always tried last.
     */
    fun match(phrase: String?, screen: ScreenSize = ScreenSize(), langs: List<String>? = null, scrollAt: Long? = null): DeviceMatch? = find(phrase, screen, langs, scrollAt, commit = true)

    /**
     * [match] with or without its memory. With [commit] false nothing is remembered and the pending question is left alone: the caller only wants to know
     * what the words are (the number command asks, before the loop does).
     */
    private fun find(phrase: String?, screen: ScreenSize, langs: List<String>?, scrollAt: Long?, commit: Boolean): DeviceMatch? {
        val raw = (phrase ?: "").trim()
        if (raw.isEmpty()) return null
        val ask = pending?.takeIf { now() - it.at <= PENDING_MS }
        if (commit) pending = null
        for (lang in grammarOrder(langs)) {
            val g = DeviceGrammars.get(lang) ?: continue
            val r = matchWith(g, raw, screen, scrollAt, ask, commit)
            if (r != null) return r
        }
        return null
    }

    /** What [phrase] is, with no memory made or used: the agent asks while a dictation is open, where only "end dictation" and "delete that" are commands. */
    fun peek(phrase: String?, langs: List<String>? = null): DeviceMatch? = find(phrase, ScreenSize(), langs, null, commit = false)

    /** The spoken punctuation of the first language of [langs] that has any (English is always tried last). */
    fun dictationWords(langs: List<String>? = null): dev.updraft.core.voice.DictationWords =
        grammarOrder(langs).mapNotNull { DeviceGrammars.get(it)?.dictation }.firstOrNull { it.marks.isNotEmpty() } ?: dev.updraft.core.voice.DictationWords(null)

    /** The `long`/`double` badge command in [phrase], without making a command of it: (verb, number). The label session turns it into a line. */
    fun numbered(phrase: String?, langs: List<String>? = null): Pair<String, Int>? {
        val m = find(phrase, ScreenSize(), langs, null, commit = false) as? DeviceMatch.ByNumber ?: return null
        return m.verb to m.n
    }

    /** [numbered] with the percentage of `set 4 to 60 percent`: what the label session needs to write the line. */
    fun gesture(phrase: String?, langs: List<String>? = null): NumberedGesture? {
        val m = find(phrase, ScreenSize(), langs, null, commit = false) as? DeviceMatch.ByNumber ?: return null
        return NumberedGesture(m.verb, m.n, m.value)
    }

    /** A time that could be two: asked once, and answered by the next utterance ("morning", "evening"). [render] puts the answer on the line. */
    private class Pending(val id: String, val at: Long, val render: (Boolean) -> String?)

    @Volatile private var pending: Pending? = null

    private class Tok(val text: String, val folded: String)

    private fun tokens(s: String): List<Tok> {
        val out = ArrayList<Tok>()
        var i = 0
        while (i < s.length) {
            if (isJsSpaceInternal(s[i].code)) { i++; continue }
            var j = i
            while (j < s.length && !isJsSpaceInternal(s[j].code)) j++
            val t = s.substring(i, j)
            out.add(Tok(t, fold(t.trim(',', ';', ':'))))
            i = j
        }
        return out.filter { it.folded.isNotEmpty() }
    }

    private fun matchWith(g: DeviceGrammar, raw: String, screen: ScreenSize, scrollAt: Long?, ask: Pending?, commit: Boolean): DeviceMatch? {
        // "40%" is "40 percent"; the digits of any script are the ASCII digits; the closing marks of a sentence are not part of it.
        var s = asciiDigits(raw).replace("%", " percent ").replace('\u2018', '\'').replace('\u2019', '\'')
        s = s.trimEnd { it.isWhitespace() || it in ".!?\u3002\u0964\u06D4\uFF01\uFF1F" }
        var toks = tokens(s)
        if (toks.isEmpty()) return null
        // the polite words, at the start and at the end, as many times as they stand
        while (true) {
            val n = prefixLen(toks.map { it.folded }, g.polite)
            if (n == 0 || n >= toks.size) break
            toks = toks.drop(n)
        }
        while (true) {
            val n = suffixLen(toks.map { it.folded }, g.politeEnd)
            if (n == 0 || n >= toks.size) break
            toks = toks.dropLast(n)
        }
        val f = toks.map { it.folded }

        // The answer to "morning or evening?": only the next utterance after the question, and only these words.
        if (ask != null) {
            val answer = g.clock.answer(f)
            if (answer != null) return ask.render(answer)?.let { DeviceMatch.Lines(ask.id, it + "\n") }
        }

        if (f.size == 1 && (f[0] == "again" || f[0] == "more")) return again(screen, scrollAt)

        // Every phrase that fits, the one with the most literal words first ("press and hold {text}" before "press {text}"); a number slot before a text
        // slot at the same length ("long press 4" is a badge, "long press Photos" a name). The first that makes a command wins.
        val hits = ArrayList<Hit>()
        for (e in g.entries) for (p in e.phrases) tryPhrase(g, e, p, toks)?.let { hits.add(Hit(it, p.literalPrefix.size)) }
        hits.sortWith(compareByDescending<Hit> { it.size }.thenBy { if (it.match.phrase.slot == DevicePhrase.Slot.NUMBER) 0 else 1 })
        for (h in hits) finish(g, h.match, screen, commit)?.let { return it }
        return null
    }

    private class Hit(val match: Found, val size: Int)

    private class Found(val entry: DeviceEntry, val phrase: DevicePhrase, val caps: List<Cap>) {
        val number: Int? get() = caps.firstOrNull { it.kind == DevicePhrase.Slot.NUMBER }?.num
        val value: Int? get() = caps.firstOrNull { it.kind == DevicePhrase.Slot.VALUE }?.num
        val text: List<Tok>? get() = caps.firstOrNull { it.kind == DevicePhrase.Slot.TEXT || it.kind == DevicePhrase.Slot.NAME }?.toks
    }

    /** What one slot took from the sentence. */
    private class Cap(
        val kind: DevicePhrase.Slot,
        val num: Int? = null,
        val text: String? = null,
        val toks: List<Tok>? = null,
        val time: dev.updraft.core.device.ClockWords.Time? = null,
        val dur: dev.updraft.core.device.ClockWords.Dur? = null,
        val title: String? = null,
        val whenRead: dev.updraft.core.device.ClockWords.WhenRead? = null,
        val extra: String? = null,
    )

    private fun prefixLen(f: List<String>, phrases: List<String>): Int {
        var best = 0
        for (ph in phrases) {
            val w = ph.split(' ')
            if (w.size > best && w.size <= f.size && w.indices.all { f[it] == w[it] }) best = w.size
        }
        return best
    }

    private fun suffixLen(f: List<String>, phrases: List<String>): Int {
        var best = 0
        for (ph in phrases) {
            val w = ph.split(' ')
            if (w.size > best && w.size < f.size && w.indices.all { f[f.size - w.size + it] == w[it] }) best = w.size
        }
        return best
    }

    private fun tryPhrase(g: DeviceGrammar, e: DeviceEntry, p: DevicePhrase, toks: List<Tok>): Found? {
        if (p.slots.isEmpty()) return if (toks.map { it.folded } == p.words) Found(e, p, emptyList()) else null
        return bind(g, p, 0, 0, toks, emptyList())?.let { Found(e, p, it) }
    }

    /** Matches the phrase from word [i] against the tokens from [j]: literals must be equal, a slot takes one or more tokens that make a valid value. */
    private fun bind(g: DeviceGrammar, p: DevicePhrase, i: Int, j: Int, toks: List<Tok>, caps: List<Cap>): List<Cap>? {
        if (i == p.words.size) return if (j == toks.size) caps else null
        val w = p.words[i]
        val kind = if (w.startsWith("{")) DevicePhrase.Slot.of(w) else null
        if (kind == null) return if (j < toks.size && toks[j].folded == w) bind(g, p, i + 1, j + 1, toks, caps) else null
        val rest = toks.size - j
        val lens: IntProgression = when {
            kind == DevicePhrase.Slot.NUMBER || kind == DevicePhrase.Slot.VALUE -> 1..1
            kind.last -> rest..rest
            else -> 1..minOf(rest - (p.words.size - i - 1), MAX_SLOT_TOKENS)
        }
        for (len in lens) {
            if (len < 1 || j + len > toks.size) continue
            val cap = value(g, kind, toks.subList(j, j + len)) ?: continue
            bind(g, p, i + 1, j + len, toks, caps + cap)?.let { return it }
        }
        return null
    }

    private fun value(g: DeviceGrammar, kind: DevicePhrase.Slot, sub: List<Tok>): Cap? = when (kind) {
        DevicePhrase.Slot.NUMBER -> number(g, sub[0].folded)?.let { Cap(kind, num = it) }
        DevicePhrase.Slot.TEXT, DevicePhrase.Slot.NAME -> Cap(kind, toks = sub)
        DevicePhrase.Slot.VALUE -> number(g, sub[0].folded)?.let { Cap(kind, num = it) }
        DevicePhrase.Slot.PLACE -> placeText(g, sub)?.let { Cap(kind, text = it) }
        DevicePhrase.Slot.TARGET -> nameCandidates(g, sub, false)?.firstOrNull()?.let { Cap(kind, text = it) }
        DevicePhrase.Slot.DIGITS -> digitsOf(g, sub)?.let { Cap(kind, text = it) }
        DevicePhrase.Slot.HOST -> hostOf(g, sub)?.let { Cap(kind, text = it) }
        DevicePhrase.Slot.ADDRESS -> addressOf(g, sub)?.let { Cap(kind, text = it) }
        DevicePhrase.Slot.TIME -> g.clock.time(sub.map { it.folded })?.let { Cap(kind, time = it) }
        DevicePhrase.Slot.DURATION -> g.clock.duration(sub.map { it.folded })?.let { Cap(kind, dur = it) }
        DevicePhrase.Slot.EVENT -> eventOf(g, sub)
        DevicePhrase.Slot.CONTACT -> contactOf(g, sub)
        DevicePhrase.Slot.NONE -> null
    }

    private fun joined(sub: List<Tok>): String = sub.joinToString(" ") { it.text }.trim().trim('.', ',', ';', ':', '!', '?')

    private fun placeText(g: DeviceGrammar, sub: List<Tok>): String? {
        var from = 0
        while (from < sub.size - 1 && sub[from].folded in g.articles) from++
        return dev.updraft.core.device.Slots.text(joined(sub.subList(from, sub.size)))
    }

    /** Digit groups ("555 0100") and spelled digits ("five five five oh one zero zero"), at most one leading "plus". Null when anything else is in there. */
    private fun digitsOf(g: DeviceGrammar, sub: List<Tok>): String? {
        val out = StringBuilder()
        var spelled = false
        for ((i, t) in sub.withIndex()) {
            val d = t.folded.replace("-", "").replace("(", "").replace(")", "").replace(".", "")
            if (d in g.plusWords && i == 0) { out.append('+'); continue }
            if (d.isNotEmpty() && d.all { it in '0'..'9' }) {
                if (out.isNotEmpty() && out.last() != '+') out.append(' ')
                out.append(d)
                spelled = false
                continue
            }
            val w = g.clock.digitWord(d) ?: return null
            if (out.isNotEmpty() && out.last() != '+' && !spelled) out.append(' ')
            out.append(w)
            spelled = true
        }
        return dev.updraft.core.device.Slots.digits(out.toString())
    }

    /** Labels separated by the word for "dot" (or carrying their own dots): one label per token, never two side by side. */
    private fun labels(g: DeviceGrammar, sub: List<Tok>): String? {
        val parts = ArrayList<String>()
        var expect = true
        for (t in sub) {
            if (t.folded in g.dotWords) { if (expect) return null; expect = true; continue }
            if (!expect) return null
            parts.add(t.text.trim('.', ',', ';', ':', '!', '?').lowercase(Locale.ROOT))
            expect = false
        }
        return if (expect || parts.isEmpty()) null else parts.joinToString(".")
    }

    private fun hostOf(g: DeviceGrammar, sub: List<Tok>): String? = dev.updraft.core.device.Slots.host(labels(g, sub) ?: return null)

    private fun addressOf(g: DeviceGrammar, sub: List<Tok>): String? {
        sub.singleOrNull { it.text.contains('@') }?.let { return dev.updraft.core.device.Slots.address(labels(g, sub) ?: return null) }
        val at = sub.indexOfFirst { it.folded in g.atWords }
        if (at < 1 || at == sub.size - 1) return null
        val local = labels(g, sub.subList(0, at)) ?: return null
        val host = labels(g, sub.subList(at + 1, sub.size)) ?: return null
        return dev.updraft.core.device.Slots.address("$local@$host")
    }

    /** A title and, at its end, a day and a time: the shortest title after which the rest reads as exactly that. */
    private fun eventOf(g: DeviceGrammar, sub: List<Tok>): Cap? {
        for (k in 1 until sub.size) {
            val w = g.clock.whenOf(sub.subList(k, sub.size).map { it.folded }) ?: continue
            val title = dev.updraft.core.device.Slots.text(joined(sub.subList(0, k))) ?: continue
            return Cap(DevicePhrase.Slot.EVENT, title = title, whenRead = w)
        }
        return dev.updraft.core.device.Slots.text(joined(sub))?.let { Cap(DevicePhrase.Slot.EVENT, title = it) }
    }

    /** A name and, at its end, a number. */
    private fun contactOf(g: DeviceGrammar, sub: List<Tok>): Cap? {
        for (k in 1 until sub.size) {
            val d = digitsOf(g, sub.subList(k, sub.size)) ?: continue
            val name = dev.updraft.core.device.Slots.name(joined(sub.subList(0, k))) ?: continue
            return Cap(DevicePhrase.Slot.CONTACT, title = name, extra = d)
        }
        return dev.updraft.core.device.Slots.name(joined(sub))?.let { Cap(DevicePhrase.Slot.CONTACT, title = it) }
    }

    /** A whole number 0 to 100: ASCII digits (at most three) or a spelled number of the grammar. */
    private fun number(g: DeviceGrammar, t: String): Int? {
        if (t.isNotEmpty() && t.length <= 3 && t.all { it in '0'..'9' }) return t.toInt().takeIf { it in 0..100 }
        return g.numberWords[t]
    }

    private fun finish(g: DeviceGrammar, m: Found, screen: ScreenSize, commit: Boolean): DeviceMatch? {
        val a = m.entry.action
        return when (a) {
            is DeviceAction.Line -> line(g, m, a.template, commit)
            is DeviceAction.ByNumber -> DeviceMatch.ByNumber(m.entry.id, a.verb, m.number ?: return null, m.value)
            is DeviceAction.Control -> DeviceMatch.Control(m.entry.id, a.what)
            is DeviceAction.Swipe -> swipe(m.entry.id, a.dir, screen)
            is DeviceAction.ByName -> {
                val toks = m.text ?: return null
                val names = nameCandidates(g, toks, m.phrase.words.firstOrNull() == "press") ?: return null
                DeviceMatch.ByName(m.entry.id, a.verb, names, m.value)
            }
        }
    }

    /** The line of a phrase, with each slot written as its typed value. A time that could be two is asked, not set; a timer out of range is said, not set. */
    private fun line(g: DeviceGrammar, m: Found, template: String, commit: Boolean): DeviceMatch? {
        val id = m.entry.id
        m.caps.firstOrNull { it.dur is dev.updraft.core.device.ClockWords.Dur.OutOfRange }?.let { return DeviceMatch.Say(id, g.clock.rangeText) }
        val open = openLabel(g, m.phrase)
        val first = render(g, template, m.caps, null)
        if (first != null) return DeviceMatch.Lines(id, first + "\n", open)
        // Still waiting for "morning or evening": nothing runs, the question is said, and the next utterance may answer it.
        if (render(g, template, m.caps, true) == null) return null
        if (commit) pending = Pending(id, now()) { pm -> render(g, template, m.caps, pm) }
        return DeviceMatch.Say(id, g.clock.askText)
    }

    private fun render(g: DeviceGrammar, template: String, caps: List<Cap>, pm: Boolean?): String? {
        var out = template
        for (c in caps) {
            val token = c.kind.token
            val piece: String = when (c.kind) {
                DevicePhrase.Slot.NUMBER, DevicePhrase.Slot.VALUE -> c.num.toString()
                DevicePhrase.Slot.NAME -> return null // a name is for ByName only
                DevicePhrase.Slot.TEXT -> quote(dev.updraft.core.device.Slots.text(joined(c.toks ?: return null)) ?: return null)
                DevicePhrase.Slot.PLACE, DevicePhrase.Slot.TARGET, DevicePhrase.Slot.DIGITS, DevicePhrase.Slot.HOST, DevicePhrase.Slot.ADDRESS -> quote(c.text ?: return null)
                DevicePhrase.Slot.TIME -> {
                    val t = exact(g, c.time ?: return null, pm) ?: return null
                    quote("${dev.updraft.core.device.ClockCall.two(t.hour)}:${dev.updraft.core.device.ClockCall.two(t.minute)}")
                }
                DevicePhrase.Slot.DURATION -> (c.dur as? dev.updraft.core.device.ClockWords.Dur.Ok)?.seconds?.toString() ?: return null
                DevicePhrase.Slot.EVENT -> {
                    val w = c.whenRead
                    val at = w?.let { r ->
                        val t = r.time?.let { exact(g, it, pm) ?: return null }
                        dev.updraft.core.device.EventWhen(r.day, t?.hour, t?.minute).text
                    }
                    quote(c.title ?: return null) + (at?.let { " " + quote(it) } ?: "")
                }
                DevicePhrase.Slot.CONTACT -> quote(c.title ?: return null) + (c.extra?.let { " " + quote(it) } ?: "")
                DevicePhrase.Slot.NONE -> return null
            }
            out = out.replaceFirst(token, piece)
        }
        return out
    }

    private fun exact(g: DeviceGrammar, t: dev.updraft.core.device.ClockWords.Time, pm: Boolean?): dev.updraft.core.device.ClockWords.Time.Exact? = when (t) {
        is dev.updraft.core.device.ClockWords.Time.Exact -> t
        is dev.updraft.core.device.ClockWords.Time.Ambiguous -> pm?.let { g.clock.resolveAmbiguous(t, it) }
    }

    /** The words after an "open" verb of a slotless phrase (articles dropped): the label an installed app would have. Null for every other phrase. */
    private fun openLabel(g: DeviceGrammar, p: DevicePhrase): String? {
        if (p.slots.isNotEmpty()) return null
        for (v in g.openVerbs) {
            if (p.words.size > v.size && p.words.subList(0, v.size) == v) {
                var rest = p.words.drop(v.size)
                while (rest.size > 1 && rest.first() in g.articles) rest = rest.drop(1)
                return rest.joinToString(" ")
            }
        }
        return null
    }

    private fun swipe(id: String, dir: String, screen: ScreenSize): DeviceMatch {
        val dx = Math.floor(screen.width * SWIPE_FRACTION + 0.5).toLong() * (if (dir == "left") 1 else -1)
        lastSwipe = LastSwipe(dx, now())
        return DeviceMatch.Lines(id, swipeLine(screen, dx))
    }

    private fun swipeLine(screen: ScreenSize, dx: Long): String =
        "scroll ${Math.floor(screen.width / 2 + 0.5).toLong()} ${Math.floor(screen.height / 2 + 0.5).toLong()} $dx 0\n"

    private fun again(screen: ScreenSize, scrollAt: Long?): DeviceMatch? {
        val last = lastSwipe ?: return null
        val t = now()
        if (t - last.at > REPEAT_WINDOW_MS) return null
        if (scrollAt != null && scrollAt >= last.at) return null // a scroll came after the swipe: that is what "again" repeats
        lastSwipe = LastSwipe(last.dx, t)
        return DeviceMatch.Lines("swipe.again", swipeLine(screen, last.dx))
    }

    /**
     * The names a `{text}` slot may be, or null when the words are not a control's name: a number (that is the number command's), a sentence
     * that joins two things, more than [MAX_NAME_WORDS] words, a name with characters no control name has. For `press` a lone key word is the
     * instant grammar's ("press enter", "press search").
     */
    private fun nameCandidates(g: DeviceGrammar, toks: List<Tok>, viaPress: Boolean): List<String>? {
        if (toks.isEmpty() || toks.size > MAX_NAME_WORDS) return null
        if (toks.any { it.folded in g.joiners }) return null
        var from = 0
        while (from < toks.size - 1 && toks[from].folded in g.articles) from++
        val kept = toks.subList(from, toks.size)
        val ft = kept.map { it.folded }
        if (ft.all { t -> t.all { it in '0'..'9' } || g.numberWords.containsKey(t) } && ft.size == 1) return null // "tap 2": the number command's
        if (viaPress && ft.size == 1 && ft[0] in INSTANT_KEYS) return null
        val said = kept.joinToString(" ") { it.text }.trim().trim('.', ',', ';', ':', '!', '?')
        if (said.isEmpty() || said.length > MAX_NAME_CHARS || !nameOk(said)) return null
        val out = ArrayList<String>()
        out.add(said)
        if (kept.size > 1 && ft.last() in g.roleWords) {
            val shorter = kept.subList(0, kept.size - 1).joinToString(" ") { it.text }.trim().trim('.', ',', ';', ':', '!', '?')
            if (shorter.isNotEmpty()) out.add(shorter)
        }
        return out
    }

    private fun nameOk(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            val ok = cp in UnicodeSets.letter || cp in UnicodeSets.mark || cp in UnicodeSets.number || (cp < 128 && " .'&+-/".indexOf(cp.toChar()) >= 0)
            if (!ok) return false
        }
        return true
    }

    companion object {
        /** A sideways swipe moves the finger across 85% of the width, as the page scroll moves it 85% of the height. */
        const val SWIPE_FRACTION = 0.85
        const val MAX_SLOT_TOKENS = 14

        /** How long a question of Updraft's ("morning or evening?") waits for its answer. */
        const val PENDING_MS = 30_000L
        const val MAX_NAME_WORDS = 6
        const val MAX_NAME_CHARS = 40

        /** The key words of the instant grammar ("press enter", "press search"): `press` followed by one of them is the instant grammar's. */
        private val INSTANT_KEYS: Set<String> = setOf(
            "enter", "return", "go", "submit", "search", "back", "home", "backspace", "del", "delete", "tab", "escape", "esc", "space",
            "up", "down", "left", "right", "arrowup", "arrowdown", "arrowleft", "arrowright",
        )

        /** `{"verb":"tap","name":"Send"}` as the line the parser reads (`set "Seek" 60` with a [value]). */
        fun nameLine(verb: String, name: String, value: Int? = null): String = "$verb ${quote(name)}${if (value != null) " $value" else ""}\n"
    }
}
