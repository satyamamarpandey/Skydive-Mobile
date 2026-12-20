package dev.updraft.core.capture

import dev.updraft.core.text.fold
import java.util.Locale

/**
 * "Take a screenshot": the person's own command (docs/NATIVE-APPS-SPEC.md 4.12), matched on the whole utterance in the 14 languages of the app. It is
 * looked at only on an `Utterance` (so only on the person's own words), before the planner loop, and it never reaches a model: the picture goes to the
 * private cache and waits for the person to share or delete it.
 */
object UserScreenshotCommand {
    private val EN = listOf("screenshot", "take a screenshot", "take screenshot", "take a screen shot", "capture the screen", "capture screen", "screen capture")
    private val PHRASES: Map<String, List<String>> = mapOf(
        "en" to EN,
        "es" to listOf("captura de pantalla", "haz una captura de pantalla", "toma una captura de pantalla", "captura la pantalla"),
        "fr" to listOf("capture d ecran", "fais une capture d ecran", "prends une capture d ecran", "capture l ecran"),
        "de" to listOf("screenshot", "mach einen screenshot", "bildschirmfoto", "mach ein bildschirmfoto", "bildschirmaufnahme"),
        "pt" to listOf("captura de tela", "tire uma captura de tela", "faca uma captura de tela", "print da tela"),
        "id" to listOf("tangkapan layar", "ambil tangkapan layar", "screenshot"),
        "ru" to listOf("скриншот", "сделай скриншот", "снимок экрана", "сделай снимок экрана"),
        "ja" to listOf("スクリーンショット", "スクリーンショットを撮って", "スクショ", "スクショを撮って"),
        "zh" to listOf("截图", "截屏", "帮我截图", "请截图", "截个图"),
        "tr" to listOf("ekran görüntüsü", "ekran görüntüsü al", "ekran görüntüsü çek"),
        "ar" to listOf("لقطة شاشة", "خذ لقطة شاشة", "التقط لقطة شاشة"),
        "hi" to listOf("स्क्रीनशॉट", "स्क्रीनशॉट लो", "स्क्रीनशॉट ले लो"),
        "bn" to listOf("স্ক্রিনশট", "স্ক্রিনশট নাও", "স্ক্রিনশট তোলো"),
        "ur" to listOf("اسکرین شاٹ", "اسکرین شاٹ لو", "اسکرین شاٹ لیں"),
    )

    private val folded: Map<String, Set<String>> = PHRASES.mapValues { (_, v) -> v.map { norm(it) }.toSet() }
    private val all: Set<String> by lazy { folded.values.flatten().toSet() }

    /** Folded, with every run of spaces and punctuation reduced to one space (an apostrophe or a full stop in "capture d'écran." is not a word). */
    private fun norm(s: String): String {
        val sb = StringBuilder()
        var gap = false
        for (c in fold(s)) {
            val t = Character.getType(c)
            val sep = Character.isWhitespace(c) || t == Character.SPACE_SEPARATOR.toInt() || t == Character.CONNECTOR_PUNCTUATION.toInt() || t == Character.DASH_PUNCTUATION.toInt() ||
                t == Character.START_PUNCTUATION.toInt() || t == Character.END_PUNCTUATION.toInt() || t == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
                t == Character.FINAL_QUOTE_PUNCTUATION.toInt() || t == Character.OTHER_PUNCTUATION.toInt()
            if (sep) { gap = sb.isNotEmpty(); continue }
            if (gap) sb.append(' ')
            gap = false
            sb.append(c)
        }
        return sb.toString()
    }

    /** True when the whole utterance is the command, in one of [langs] (grammar languages, most specific first; English always counts). */
    fun matches(text: String, langs: List<String>): Boolean {
        val t = norm(text)
        if (t.isEmpty() || t.length > 60) return false
        val bases = (langs.map { it.substringBefore('-').lowercase(Locale.ROOT) } + "en").distinct()
        return bases.any { b -> folded[b]?.contains(t) == true }
    }
}
