package dev.updraft.core.act

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The clipboard buttons by name (docs/PHONE-COVERAGE-SPEC.md 5.7) and the scans that keep the clipboard out of Updraft's code (A8, C-6). */
class ClipboardWordsTest {
    @Test fun paste_copy_and_cut_in_the_fourteen_languages() {
        val paste = mapOf(
            "en" to "Paste", "es" to "Pegar", "pt" to "Colar", "fr" to "Coller", "de" to "Einfügen", "id" to "Tempel", "tr" to "Yapıştır", "ru" to "Вставить",
            "ar" to "لصق", "hi" to "पेस्ट", "bn" to "পেস্ট", "ur" to "پیسٹ", "ja" to "貼り付け", "zh" to "粘贴",
        )
        val copy = mapOf(
            "en" to "Copy", "es" to "Copiar", "pt" to "Copiar", "fr" to "Copier", "de" to "Kopieren", "id" to "Salin", "tr" to "Kopyala", "ru" to "Копировать",
            "ar" to "نسخ", "hi" to "कॉपी", "bn" to "কপি", "ur" to "کاپی", "ja" to "コピー", "zh" to "复制",
        )
        assertEquals(14, paste.size)
        for ((l, w) in paste) assertEquals(l, ClipboardWords.Kind.PASTE, ClipboardWords.kind(w))
        for ((l, w) in copy) assertEquals(l, ClipboardWords.Kind.COPY, ClipboardWords.kind(w))
        assertEquals(ClipboardWords.Kind.COPY, ClipboardWords.kind("Cut"))
        assertEquals(ClipboardWords.Kind.PASTE, ClipboardWords.kind("  PASTE as plain text "))
    }

    @Test fun ordinaryControlsAreNotClipboardButtons() {
        for (n in listOf("Send", "Copyright notice and terms of service for this app", "Select all", "Paste this long sentence about nothing in particular", "", null, "Pasteurised milk")) assertNull(n, ClipboardWords.kind(n))
    }

    // ---- the scans: nothing of Updraft's code touches the clipboard ----

    private fun code(f: File): String = f.readText().lines().map { it.trim() }.filter { !it.startsWith("*") && !it.startsWith("/*") && !it.startsWith("//") }.joinToString("\n")

    private fun sources(dir: String): List<File> = File(System.getProperty("updraft.repoRoot"), dir).walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "kts" || it.extension == "xml") }.filter { "/build/" !in it.invariantSeparatorsPath }.toList()

    @Test fun noCodeInAndroidNamesTheClipboardApisOrTheirNodeActions() {
        val main = sources("android/core/src/main") + sources("android/app/src")
            .filter { "/src/test" !in it.invariantSeparatorsPath && "/src/androidTest" !in it.invariantSeparatorsPath }
        assertTrue(main.size > 100)
        val bad = listOf("ClipboardManager", "ACTION_COPY", "ACTION_CUT", "ACTION_PASTE", "primaryClip", "ClipData", "setPrimaryClip")
        for (f in main) {
            val c = code(f)
            for (w in bad) assertFalse("${f.path}: $w", c.contains(w))
        }
    }

    @Test fun theScanFindsWhatItLooksFor() {
        val tmp = File.createTempFile("scan", ".kt").also { it.writeText("class X { fun f(c: android.content.ClipboardManager) = AccessibilityNodeInfo.ACTION_PASTE }") }
        try { assertTrue(code(tmp).contains("ClipboardManager") && code(tmp).contains("ACTION_PASTE")) } finally { tmp.delete() }
    }
}
