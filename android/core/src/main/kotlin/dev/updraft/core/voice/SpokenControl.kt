package dev.updraft.core.voice

import dev.updraft.core.instant.asciiDigits
import dev.updraft.core.instant.grammarOrder
import dev.updraft.core.text.fold

/** The two spoken words that only ever end something (spec 4.6 rule 3). */
enum class Spoken {
    /** "stop": ends the run, the gesture in flight, a pending confirmation and speech. */
    STOP,

    /** "cancel", "no": answers a pending confirmation with no; with no confirmation it ends a run that is going. */
    CANCEL,
}

/**
 * "Stop" and "cancel" in the 14 languages of the instant grammar. Hand-kept native data like [dev.updraft.core.overlay.NumberCommands]. The whole
 * utterance must be one of the phrases (after the polite words are dropped), so "don't stop the music" is not a stop. Both words are on the
 * safe side: they can only end something, so they are honoured also while Updraft is speaking and in a pill that is touch only.
 */
object SpokenControl {
    private class Words(val stop: List<String>, val cancel: List<String>, val fill: List<String> = emptyList(), val compact: Boolean = false)

    private val WORDS: Map<String, Words> = mapOf(
        "en" to Words(
            stop = listOf("stop", "stop it", "stop that", "stop now", "stop updraft", "halt", "abort", "stop everything"),
            cancel = listOf("cancel", "cancel that", "cancel it", "no", "nope", "never mind", "do not", "don't"),
            fill = listOf("please", "ok", "okay", "hey", "updraft"),
        ),
        "es" to Words(
            stop = listOf("para", "parar", "detente", "detener", "alto", "basta", "para ya", "detente ya", "para updraft"),
            cancel = listOf("cancela", "cancelar", "cancela eso", "no", "olvidalo", "mejor no"),
            fill = listOf("por favor", "oye", "updraft"),
        ),
        "pt" to Words(
            stop = listOf("pare", "parar", "para", "pare agora", "para ja", "chega", "interrompa", "pare updraft"),
            cancel = listOf("cancela", "cancelar", "cancele", "nao", "esquece", "deixa pra la"),
            fill = listOf("por favor", "ei", "updraft"),
        ),
        "fr" to Words(
            stop = listOf("stop", "arrete", "arreter", "arretez", "arrete toi", "stoppe", "ca suffit", "arrete tout"),
            cancel = listOf("annule", "annuler", "annulez", "annule ca", "non", "laisse tomber", "oublie"),
            fill = listOf("s'il te plait", "s'il vous plait", "svp", "updraft"),
        ),
        "de" to Words(
            stop = listOf("stopp", "stop", "halt", "anhalten", "hor auf", "aufhoren", "stopp jetzt", "stoppen"),
            cancel = listOf("abbrechen", "abbruch", "brich ab", "storniere", "nein", "vergiss es", "lass es"),
            fill = listOf("bitte", "hey", "updraft"),
        ),
        "tr" to Words(
            stop = listOf("dur", "durdur", "dur artik", "bitir", "yeter", "dur updraft"),
            cancel = listOf("iptal", "iptal et", "vazgec", "hayir", "bos ver", "olmaz"),
            fill = listOf("lutfen", "updraft"),
        ),
        "id" to Words(
            stop = listOf("berhenti", "stop", "hentikan", "berhenti sekarang", "cukup", "berhenti updraft"),
            cancel = listOf("batal", "batalkan", "tidak", "jangan", "lupakan", "nggak jadi"),
            fill = listOf("tolong", "updraft"),
        ),
        "ru" to Words(
            stop = listOf("стоп", "стой", "остановись", "остановить", "хватит", "прекрати", "стоп апдрафт"),
            cancel = listOf("отмена", "отмени", "отменить", "нет", "не надо", "забудь"),
            fill = listOf("пожалуйста", "апдрафт"),
        ),
        "ar" to Words(
            stop = listOf("توقف", "قف", "اوقف", "أوقف", "كفى", "توقف الان", "توقف الآن", "اوقف كل شيء"),
            cancel = listOf("الغاء", "إلغاء", "الغ", "ألغ", "لا", "انس ذلك", "لا شكرا"),
            fill = listOf("من فضلك", "لو سمحت"),
        ),
        "hi" to Words(
            stop = listOf("रुको", "रुक जाओ", "रुकिए", "बंद करो", "रोको", "बस", "स्टॉप", "रुको अभी"),
            cancel = listOf("रद्द करो", "रद्द", "कैंसल", "कैंसल करो", "नहीं", "रहने दो", "छोड़ो"),
            fill = listOf("कृपया", "प्लीज"),
        ),
        "bn" to Words(
            stop = listOf("থামো", "থামুন", "থামাও", "বন্ধ করো", "বন্ধ করুন", "স্টপ", "যথেষ্ট"),
            cancel = listOf("বাতিল", "বাতিল করো", "বাতিল করুন", "ক্যান্সেল", "না", "থাক", "ছেড়ে দাও"),
            fill = listOf("দয়া করে", "প্লিজ"),
        ),
        "ur" to Words(
            stop = listOf("رکو", "رک جاؤ", "رکیے", "بند کرو", "بند کریں", "روکو", "اسٹاپ", "بس"),
            cancel = listOf("منسوخ", "منسوخ کرو", "منسوخ کریں", "کینسل", "نہیں", "رہنے دو", "چھوڑو"),
            fill = listOf("براہ کرم", "پلیز"),
        ),
        "ja" to Words(
            stop = listOf("止まって", "止めて", "ストップ", "停止", "やめて", "止まれ", "とまって", "とめて"),
            cancel = listOf("キャンセル", "取り消し", "取り消して", "いいえ", "やめておく", "きゃんせる", "やっぱりやめる"),
            fill = listOf("お願いします", "ください", "すぐ"), compact = true,
        ),
        "zh" to Words(
            stop = listOf("停", "停止", "停下", "停下来", "别动", "住手", "暫停", "停止吧"),
            cancel = listOf("取消", "不", "不要", "算了", "不用了", "取消吧", "取消它"),
            fill = listOf("请", "马上"), compact = true,
        ),
    )

    val languages: Set<String> get() = WORDS.keys

    private fun isPunct(c: Char): Boolean {
        if (c.isLetterOrDigit() || c.isWhitespace() || c == '\'' || c == '\u2019') return false
        return when (Character.getType(c).toByte()) {
            Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT -> false
            else -> true
        }
    }

    private fun clean(raw: String): String {
        val sb = StringBuilder()
        for (c in raw) sb.append(if (isPunct(c)) ' ' else c)
        return fold(sb.toString().replace('\u2019', '\'')).trim().split(' ').filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun dropFill(tokens: List<String>, fills: List<List<String>>): List<String> {
        val out = ArrayList<String>()
        var i = 0
        val sorted = fills.sortedByDescending { it.size }
        while (i < tokens.size) {
            val hit = sorted.firstOrNull { f -> i + f.size <= tokens.size && f.indices.all { k -> tokens[i + k] == f[k] } }
            if (hit != null) i += hit.size else out.add(tokens[i++])
        }
        return out
    }

    /**
     * The control word the whole [text] says, or null. [langs] are language tags, most specific first; English is tried last. A stop word wins
     * over a cancel word in any language (the order of the checks).
     */
    fun parse(text: String?, langs: List<String>? = null): Spoken? {
        val raw = asciiDigits(text ?: "").trim()
        if (raw.isEmpty() || raw.length > 40) return null
        var cancel = false
        for (lang in grammarOrder(langs)) {
            val w = WORDS[lang] ?: continue
            val s = clean(raw)
            if (s.isEmpty()) continue
            val stopSet = w.stop.map { clean(it) }
            val cancelSet = w.cancel.map { clean(it) }
            if (w.compact) {
                val c = s.replace(" ", "")
                val fills = w.fill.map { clean(it).replace(" ", "") }.filter { it.isNotEmpty() }
                var bare = c
                for (f in fills.sortedByDescending { it.length }) if (bare != f) bare = bare.replace(f, "")
                if (stopSet.any { it.replace(" ", "") == c || it.replace(" ", "") == bare }) return Spoken.STOP
                if (cancelSet.any { it.replace(" ", "") == c || it.replace(" ", "") == bare }) cancel = true
            } else {
                val toks = s.split(' ')
                val fills = w.fill.map { clean(it).split(' ').filter { t -> t.isNotEmpty() } }.filter { it.isNotEmpty() }
                val bare = dropFill(toks, fills).joinToString(" ")
                if (stopSet.any { it == s || it == bare }) return Spoken.STOP
                if (cancelSet.any { it == s || it == bare }) cancel = true
            }
        }
        return if (cancel) Spoken.CANCEL else null
    }
}
