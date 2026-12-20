package dev.updraft.core.overlay

import dev.updraft.core.instant.asciiDigits
import dev.updraft.core.instant.grammarOrder
import dev.updraft.core.text.fold

/** The four spoken commands about numbers (docs/NATIVE-APPS-SPEC.md 4.5, 6.4 rule 5). Nothing here carries text of the screen. */
sealed interface NumberCommand {
    data object ShowNumbers : NumberCommand
    data object HideNumbers : NumberCommand

    /** "click 2": the badge [n] of the open label session. */
    data class Click(val n: Int) : NumberCommand

    /** "confirm 47": the answer to the number on the confirmation pill. */
    data class Confirm(val n: Int) : NumberCommand
}

/** The words of one language. Every phrase is written as people say it and compared after [fold], so accents and case do not matter. */
private class Words(
    val click: List<String>,
    val confirm: List<String>,
    val show: List<String>,
    val hide: List<String>,
    /** Words that may stand between the verb and the number ("on", "number", "the"). They are dropped. */
    val fill: List<String> = emptyList(),
    /** Written without spaces (Japanese, Chinese): phrases are matched at the start or the end of the text. */
    val compact: Boolean = false,
    /** Suffix of a number in a compact language ("番", "号", "號"). */
    val suffix: List<String> = emptyList(),
)

/**
 * "Show numbers", "hide numbers", "click N" and "confirm N" in the 14 languages of the instant grammar. This is hand-kept native data (the
 * shared grammars are exported from the PWA, which has none of these); a language not yet reviewed by a speaker is still matched strictly:
 * the whole utterance must be one verb phrase and one number of at most three digits, so nothing else can be read as a command.
 * Digits of every script are accepted (`asciiDigits`), and so are the spelled-out numbers 1 to 10 listed here.
 */
object NumberCommands {
    private val WORDS: Map<String, Words> = mapOf(
        "en" to Words(
            click = listOf("click", "tap", "press", "select", "choose", "touch"), confirm = listOf("confirm"),
            show = listOf("show numbers", "show the numbers", "show labels", "numbers on", "number the screen", "show number labels"),
            hide = listOf("hide numbers", "hide the numbers", "hide labels", "numbers off", "remove numbers", "remove the numbers"),
            fill = listOf("on", "number", "no", "the", "item", "please"),
        ),
        "es" to Words(
            click = listOf("clic", "haz clic", "toca", "pulsa", "selecciona", "elige"), confirm = listOf("confirma", "confirmar"),
            show = listOf("muestra numeros", "muestra los numeros", "mostrar numeros", "mostrar los numeros", "ensena numeros"),
            hide = listOf("oculta numeros", "oculta los numeros", "ocultar numeros", "quita los numeros", "quitar numeros"),
            fill = listOf("en", "el", "numero", "la", "por favor"),
        ),
        "pt" to Words(
            click = listOf("clique", "clica", "toque", "toca", "selecione", "escolha"), confirm = listOf("confirmar", "confirma"),
            show = listOf("mostrar numeros", "mostre os numeros", "mostra numeros", "mostrar os numeros"),
            hide = listOf("ocultar numeros", "esconder numeros", "esconde os numeros", "oculte os numeros"),
            fill = listOf("no", "em", "o", "numero", "por favor"),
        ),
        "fr" to Words(
            click = listOf("clique", "clic", "touche", "appuie", "appuyer", "selectionne"), confirm = listOf("confirme", "confirmer"),
            show = listOf("affiche les numeros", "afficher les numeros", "montre les numeros", "afficher numeros", "affiche numeros"),
            hide = listOf("masque les numeros", "masquer les numeros", "cache les numeros", "cacher les numeros"),
            fill = listOf("sur", "le", "la", "numero", "s'il vous plait"),
        ),
        "de" to Words(
            click = listOf("klick", "klicke", "tippe", "tippen", "wahle", "druck", "drucke"), confirm = listOf("bestatige", "bestatigen"),
            show = listOf("zeige nummern", "zeig nummern", "zeige die nummern", "nummern anzeigen", "nummern zeigen"),
            hide = listOf("blende nummern aus", "nummern ausblenden", "verstecke nummern", "verberge die nummern", "nummern verbergen"),
            fill = listOf("auf", "die", "den", "nummer", "nr", "bitte"),
        ),
        "tr" to Words(
            click = listOf("tikla", "dokun", "sec", "bas"), confirm = listOf("onayla"),
            show = listOf("numaralari goster", "rakamlari goster", "numara goster"),
            hide = listOf("numaralari gizle", "rakamlari gizle", "numara gizle"),
            fill = listOf("numarali", "numara", "su", "lutfen"),
        ),
        "id" to Words(
            click = listOf("klik", "ketuk", "tekan", "pilih", "sentuh"), confirm = listOf("konfirmasi", "konfirmasikan"),
            show = listOf("tampilkan nomor", "munculkan nomor", "tunjukkan nomor", "tampilkan angka"),
            hide = listOf("sembunyikan nomor", "hilangkan nomor", "sembunyikan angka"),
            fill = listOf("nomor", "angka", "pada", "di", "tolong"),
        ),
        "ru" to Words(
            click = listOf("нажми", "кликни", "тапни", "выбери", "коснись"), confirm = listOf("подтверди", "подтвердить"),
            show = listOf("покажи номера", "показать номера", "покажи цифры", "показать цифры"),
            hide = listOf("скрой номера", "скрыть номера", "убери номера", "убрать номера", "скрой цифры"),
            fill = listOf("на", "номер", "цифру", "пожалуйста"),
        ),
        "ar" to Words(
            click = listOf("اضغط", "انقر", "اختر", "المس"), confirm = listOf("اكد", "تاكيد", "أكد", "تأكيد"),
            show = listOf("اظهر الارقام", "اعرض الارقام", "اظهار الارقام", "أظهر الأرقام", "أرني الأرقام"),
            hide = listOf("اخف الارقام", "اخفاء الارقام", "اخفي الارقام", "أخف الأرقام", "إخفاء الأرقام"),
            fill = listOf("على", "رقم", "من فضلك"),
        ),
        "hi" to Words(
            click = listOf("क्लिक", "क्लिक करो", "क्लिक करें", "दबाओ", "दबाएं", "टैप", "टैप करो", "टैप करें", "चुनो", "चुनें"),
            confirm = listOf("पुष्टि", "पुष्टि करो", "पुष्टि करें", "कन्फर्म", "कन्फर्म करो", "कन्फर्म करें"),
            show = listOf("नंबर दिखाओ", "नंबर दिखाइए", "नंबर दिखाएं", "नंबर दिखाएँ", "नंबर दिखाओ"),
            hide = listOf("नंबर छुपाओ", "नंबर छिपाओ", "नंबर हटाओ", "नंबर छुपाएं", "नंबर हटाएं"),
            fill = listOf("नंबर", "पर", "को", "कृपया"),
        ),
        "bn" to Words(
            click = listOf("ক্লিক", "ক্লিক করো", "ক্লিক করুন", "চাপো", "চাপুন", "ট্যাপ", "ট্যাপ করো", "ট্যাপ করুন", "বেছে নাও", "বাছাই করুন"),
            confirm = listOf("নিশ্চিত", "নিশ্চিত করো", "নিশ্চিত করুন", "কনফার্ম", "কনফার্ম করো", "কনফার্ম করুন"),
            show = listOf("নম্বর দেখাও", "নম্বর দেখান", "নাম্বার দেখাও", "নাম্বার দেখান"),
            hide = listOf("নম্বর লুকাও", "নম্বর সরাও", "নম্বর লুকান", "নাম্বার লুকাও", "নাম্বার সরান"),
            fill = listOf("নম্বর", "নাম্বার", "এ", "তে", "দয়া করে"),
        ),
        "ur" to Words(
            click = listOf("کلک", "کلک کریں", "دباؤ", "دبائیں", "ٹیپ", "ٹیپ کریں", "منتخب کریں", "چنیں"),
            confirm = listOf("تصدیق", "تصدیق کریں", "تصدیق کرو", "کنفرم", "کنفرم کریں", "کنفرم کرو"),
            show = listOf("نمبر دکھاؤ", "نمبر دکھائیں", "نمبرز دکھائیں", "نمبر دکھائو"),
            hide = listOf("نمبر چھپاؤ", "نمبر چھپائیں", "نمبر ہٹاؤ", "نمبر ہٹائیں", "نمبرز چھپائیں"),
            fill = listOf("نمبر", "پر", "کو", "براہ کرم"),
        ),
        "ja" to Words(
            click = listOf("クリック", "タップ", "押して", "押す", "選んで", "選択"), confirm = listOf("確認", "確定", "かくにん"),
            show = listOf("番号を表示", "番号を見せて", "番号表示", "番号を出して", "数字を表示"),
            hide = listOf("番号を非表示", "番号を消して", "番号を隠して", "番号非表示", "数字を非表示"),
            fill = listOf("を", "して", "ください", "お願いします", "の"), compact = true, suffix = listOf("番", "ばん"),
        ),
        "zh" to Words(
            click = listOf("点击", "点按", "点", "按", "选择", "选"), confirm = listOf("确认", "确定", "確認"),
            show = listOf("显示编号", "显示数字", "显示号码", "显示序号", "顯示編號", "显示标号"),
            hide = listOf("隐藏编号", "隐藏数字", "隐藏号码", "隐藏序号", "隱藏編號", "关闭编号"),
            fill = listOf("请", "把", "一下", "第"), compact = true, suffix = listOf("号", "號", "个"),
        ),
    )

    /** Spelled-out numbers 1 to 10 in English (the shared grammars list some in the other languages, for scroll counts only). */
    private val ENGLISH_NUMBERS = mapOf("one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10)

    val languages: Set<String> get() = WORDS.keys

    /** At most this many digits: badges are numbered 1 to 99 and a confirmation number has two. */
    private const val MAX_DIGITS = 3

    /**
     * The command the whole [text] says, or null. [langs] are language tags, most specific first (as for the instant matcher); English is
     * always tried last. The first language whose phrases match wins.
     */
    fun parse(text: String?, langs: List<String>? = null): NumberCommand? {
        val raw = asciiDigits(text ?: "").trim()
        if (raw.isEmpty() || raw.length > 80) return null
        for (lang in grammarOrder(langs)) {
            val w = WORDS[lang] ?: continue
            val r = if (w.compact) compact(w, raw) else spaced(w, raw)
            if (r != null) return r
        }
        return null
    }

    /** Marks (the signs of Devanagari, Bengali, Arabic) and joiners are part of a word; every other non-letter is punctuation. */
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
        return fold(sb.toString().replace('\u2019', '\'')).trim()
    }

    private fun number(token: String): Int? {
        if (token.isNotEmpty() && token.length <= MAX_DIGITS && token.all { it in '0'..'9' }) return token.toInt().takeIf { it > 0 }
        return ENGLISH_NUMBERS[token]
    }

    private fun phrases(list: List<String>): List<List<String>> = list.map { clean(it).split(' ').filter { t -> t.isNotEmpty() } }.filter { it.isNotEmpty() }

    private fun spaced(w: Words, raw: String): NumberCommand? {
        val toks = clean(raw).split(' ').filter { it.isNotEmpty() }
        if (toks.isEmpty()) return null
        fun tokens(list: List<String>) = phrases(list)
        // "show numbers" / "hide numbers": the whole text is the phrase, with the polite words dropped.
        val fills = tokens(w.fill)
        val noFill = dropFill(toks, fills)
        if (tokens(w.show).any { it == noFill || it == toks }) return NumberCommand.ShowNumbers
        if (tokens(w.hide).any { it == noFill || it == toks }) return NumberCommand.HideNumbers
        // Exactly one number, the rest is one verb phrase: "click 2", "click on 2", "2 पर क्लिक करो".
        val at = noFill.indices.filter { number(noFill[it]) != null }
        if (at.size != 1) return null
        val i = at.single()
        val n = number(noFill[i])!!
        val rest = noFill.filterIndexed { k, _ -> k != i }
        if (rest.isEmpty()) return null
        if (tokens(w.click).any { it == rest }) return NumberCommand.Click(n)
        if (tokens(w.confirm).any { it == rest }) return NumberCommand.Confirm(n)
        return null
    }

    /** Removes the filler words, longest phrase first, wherever they stand. */
    private fun dropFill(toks: List<String>, fills: List<List<String>>): List<String> {
        val out = ArrayList<String>()
        var i = 0
        val sorted = fills.sortedByDescending { it.size }
        while (i < toks.size) {
            val hit = sorted.firstOrNull { f -> i + f.size <= toks.size && f.indices.all { k -> toks[i + k] == f[k] } }
            if (hit != null) i += hit.size else out.add(toks[i++])
        }
        return out
    }

    private fun compact(w: Words, raw: String): NumberCommand? {
        var s = clean(raw).replace(" ", "")
        for (f in w.fill.map { clean(it).replace(" ", "") }.sortedByDescending { it.length }) {
            if (f.isNotEmpty() && s != f) s = s.replace(f, "")
        }
        val show = w.show.map { clean(it).replace(" ", "") }
        val hide = w.hide.map { clean(it).replace(" ", "") }
        // The fillers may have eaten part of a phrase ("を" in "番号を表示"), so phrases are compared with the same fillers dropped.
        fun strip(p: String): String { var t = p; for (f in w.fill.map { clean(it).replace(" ", "") }.sortedByDescending { it.length }) if (f.isNotEmpty() && t != f) t = t.replace(f, ""); return t }
        if (show.any { strip(it) == s || it == clean(raw).replace(" ", "") }) return NumberCommand.ShowNumbers
        if (hide.any { strip(it) == s || it == clean(raw).replace(" ", "") }) return NumberCommand.HideNumbers
        val digits = s.filter { it in '0'..'9' }
        if (digits.isEmpty() || digits.length > MAX_DIGITS) return null
        val n = digits.toInt().takeIf { it > 0 } ?: return null
        // The text without the number and its suffix is the verb phrase; the number is after it ("点击2号") or before it ("2番をタップ").
        val from = s.indexOfFirst { it in '0'..'9' }
        val to = s.indexOfLast { it in '0'..'9' } + 1
        if (to - from != digits.length) return null
        val sfx = w.suffix.map { clean(it).replace(" ", "") }
        val before = s.substring(0, from)
        var after = s.substring(to)
        sfx.firstOrNull { after.startsWith(it) }?.let { after = after.removePrefix(it) }
        if (before.isNotEmpty() && after.isNotEmpty()) return null
        val rest = before.ifEmpty { after }
        if (rest.isEmpty() || rest.any { it in '0'..'9' }) return null
        if (w.click.map { strip(clean(it).replace(" ", "")) }.any { it == rest }) return NumberCommand.Click(n)
        if (w.confirm.map { strip(clean(it).replace(" ", "")) }.any { it == rest }) return NumberCommand.Confirm(n)
        return null
    }
}
