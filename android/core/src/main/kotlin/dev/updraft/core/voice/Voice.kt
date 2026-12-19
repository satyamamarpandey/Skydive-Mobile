package dev.updraft.core.voice

import dev.updraft.core.text.isJsSpaceInternal
import java.text.BreakIterator
import java.util.Locale

/** The recognition and speech tags the app offers, in the PWA's order (js/voice.js). */
val SPEECH_LANGS: List<String> = listOf(
    "en-US", "en-GB", "en-IN", "es-ES", "es-MX", "es-US", "hi-IN", "pt-BR", "pt-PT", "id-ID", "ar-SA", "ar-EG", "fr-FR", "fr-CA",
    "bn-IN", "bn-BD", "ru-RU", "ja-JP", "zh-CN", "de-DE", "tr-TR", "ur-PK",
)

private val DEFAULT_TAG = mapOf(
    "en" to "en-US", "es" to "es-ES", "hi" to "hi-IN", "pt-BR" to "pt-BR", "id" to "id-ID", "ar" to "ar-SA", "fr" to "fr-FR",
    "bn" to "bn-IN", "ru" to "ru-RU", "ja" to "ja-JP", "zh-Hans" to "zh-CN", "de" to "de-DE", "tr" to "tr-TR", "ur" to "ur-PK",
)

/** How long the transcript must stay unchanged to count as "stable" (the end of an utterance), and the range a person may set. */
const val STABLE_MS = 350
const val STABLE_MIN_MS = 250
const val STABLE_MAX_MS = 600
const val CHUNK_MAX = 220
const val SPEAK_MAX = 1200

/** A speech tag from the fixed list, or empty. */
fun validSpeechLang(tag: String?): String = if (tag != null && tag in SPEECH_LANGS) tag else ""

/** The recognition language: the setting, else the app language's default tag, else the device's, else en-US. */
fun speechTag(speechLang: String?, uiLocale: String?, navLang: String = ""): String =
    validSpeechLang(speechLang).ifEmpty { DEFAULT_TAG[uiLocale ?: ""] ?: navLang.ifEmpty { "en-US" } }

/** A voice the platform offers (`SpeechSynthesisVoice` or `android.speech.tts.Voice`, reduced to what the choice needs). */
data class VoiceInfo(val name: String, val lang: String, val localService: Boolean = false)

private val SKIP_VOICE = listOf("eloquence", "effects", "espeak")

private fun skipped(name: String): Boolean { val n = name.lowercase(Locale.ROOT); return SKIP_VOICE.any { n.contains(it) } }

private fun norm(tag: String?): String = (tag ?: "").replace('_', '-').lowercase(Locale.ROOT)

/** The best installed voice for a tag: exact tag, then same language; local first; novelty voices skipped. */
fun pickVoice(voices: List<VoiceInfo>?, lang: String?): VoiceInfo? {
    val want = norm(lang)
    if (want.isEmpty()) return null
    val base = want.substringBefore('-')
    val ok = (voices ?: emptyList()).filter { !skipped(it.name) }
    fun rank(list: List<VoiceInfo>): VoiceInfo? = list.firstOrNull { it.localService } ?: list.firstOrNull()
    val exact = ok.filter { norm(it.lang) == want }
    if (exact.isNotEmpty()) return rank(exact)
    return rank(ok.filter { norm(it.lang).substringBefore('-') == base })
}

private fun collapseSpaces(s: String): String {
    val sb = StringBuilder(s.length)
    var pending = false
    for (c in s) {
        if (isJsSpaceInternal(c.code)) { pending = sb.isNotEmpty() || pending; continue }
        if (pending && sb.isNotEmpty()) sb.append(' ')
        pending = false
        sb.append(c)
    }
    return sb.toString()
}

private fun graphemes(s: String, locale: Locale): List<String> {
    val it = BreakIterator.getCharacterInstance(locale)
    it.setText(s)
    val out = ArrayList<String>()
    var a = it.first()
    var b = it.next()
    while (b != BreakIterator.DONE) { out.add(s.substring(a, b)); a = b; b = it.next() }
    return out
}

/**
 * Where sentences end. The JVM's `java.text.BreakIterator` follows older rules than ICU's, which is what the PWA's
 * `Intl.Segmenter` uses; the Android app passes a splitter over `android.icu.text.BreakIterator` so the phone behaves like the
 * recorded goldens, and the difference on the JVM is listed in `shared/golden/DIVERGENCES.md`.
 */
fun interface SentenceSplitter {
    fun split(text: String, locale: Locale): List<String>
}

val JdkSentences = SentenceSplitter { s, locale -> sentences(s, locale) }

private fun sentences(s: String, locale: Locale): List<String> {
    val it = BreakIterator.getSentenceInstance(locale)
    it.setText(s)
    val out = ArrayList<String>()
    var a = it.first()
    var b = it.next()
    while (b != BreakIterator.DONE) { s.substring(a, b).trim().let { t -> if (t.isNotEmpty()) out.add(t) }; a = b; b = it.next() }
    return out
}

/** Splits text into sentences of at most [max] characters, never inside a grapheme (or a surrogate pair), at most [total] in all. */
fun chunkText(text: String?, lang: String?, max: Int = CHUNK_MAX, total: Int = SPEAK_MAX, splitter: SentenceSplitter = JdkSentences): List<String> {
    val src = collapseSpaces(text ?: "")
    if (src.isEmpty()) return emptyList()
    val locale = if (lang.isNullOrEmpty()) Locale.ROOT else Locale.forLanguageTag(lang)
    val out = ArrayList<String>()
    fun pushLong(s: String) {
        var cur = ""
        fun flush() { if (cur.isNotEmpty()) { out.add(cur); cur = "" } }
        for (w in s.split(' ')) {
            if (w.length > max) {
                flush()
                var piece = ""
                for (g in graphemes(w, locale)) {
                    if ((piece + g).length > max) { out.add(piece); piece = "" }
                    piece += g
                }
                cur = piece
            } else if ((if (cur.isNotEmpty()) "$cur $w" else w).length > max) {
                flush(); cur = w
            } else {
                cur = if (cur.isNotEmpty()) "$cur $w" else w
            }
        }
        flush()
    }
    for (s in splitter.split(src, locale)) if (s.length <= max) out.add(s) else pushLong(s)
    // Total cap: whole chunks, then a grapheme-safe cut of the last one.
    val capped = ArrayList<String>()
    var used = 0
    for (c in out) {
        if (used + c.length <= total) { capped.add(c); used += c.length; continue }
        var piece = ""
        for (g in graphemes(c, locale)) { if (used + piece.length + g.length > total) break; piece += g }
        if (piece.isNotEmpty()) capped.add(piece)
        break
    }
    return capped
}

/**
 * The stable-text rule that ends an utterance early (js/voice.js `Voice`): the transcript has not changed for [stableMs], or the
 * recogniser says it is final. A pure state machine over a caller-supplied clock, so tests need no timers and the Android
 * engine drives it from recogniser callbacks and a handler tick.
 */
class StableText(stableMs: Int = STABLE_MS) {
    val stableMs: Int = stableMs.coerceIn(STABLE_MIN_MS, STABLE_MAX_MS)
    var text: String = ""
        private set
    private var changedAt: Long = -1
    private var armed = false

    /** A recogniser result. Returns the text when it is final (nothing is interim): the caller runs it now. */
    fun onResult(finalText: String, interim: String, anyFinal: Boolean, nowMs: Long): String? {
        val next = (finalText + interim).trim()
        val changed = next != text
        text = next
        if (text.isEmpty()) { armed = false; return null }
        if (anyFinal && interim.isEmpty()) { armed = false; return text }
        if (changed) { changedAt = nowMs; armed = true }
        return null
    }

    /** Call on a tick: returns the text once, when it has been unchanged for [stableMs]. */
    fun poll(nowMs: Long): String? {
        if (!armed || text.isEmpty() || nowMs - changedAt < stableMs) return null
        armed = false
        return text
    }

    fun reset() { text = ""; armed = false; changedAt = -1 }
}
