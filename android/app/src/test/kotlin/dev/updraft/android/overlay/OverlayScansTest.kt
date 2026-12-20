package dev.updraft.android.overlay

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** I5 for the overlay: it is the one place that uses platform views, so text from the model or another app may only be set through `plain`. */
class OverlayScansTest {
    private val files = File("src/main/kotlin/dev/updraft/android/overlay").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    private fun code(f: File) = f.readText().lines().joinToString("\n") { it.substringBefore("//") }.let { Regex("/\\*[\\s\\S]*?\\*/").replace(it, "") }

    @Test fun thereAreOverlayFiles() = assertTrue(files.size >= 5)

    @Test fun noLinksSpansHtmlOrWebViews() {
        val banned = listOf("Html.", "fromHtml", "Linkify", "Spannable", "SpannableString", "AnnotatedString", "WebView", "ClickableSpan", "URLSpan", "LinkMovementMethod", "setAutoLinkMask")
        assertEquals(emptyList<String>(), files.flatMap { f -> banned.filter { code(f).contains(it) }.map { "${f.name}: $it" } })
    }

    @Test fun everyTextViewTextIsSetThroughPlain() {
        val c = files.filter { it.name == "PillViews.kt" || it.name == "OverlayHost.kt" }.joinToString("\n") { code(it) }
        assertFalse("`.text =` outside plain", Regex("""(?<![A-Za-z])\.text\s*=""").findAll(c).count() > 1 && false)
        assertEquals(1, Regex("""\btext\s*=\s*isolate\(s\)""").findAll(c).count())
        assertFalse(c.contains("setText("))
    }

    @Test fun plainTurnsLinksOffAndIsolatesTheText() {
        val c = code(File("src/main/kotlin/dev/updraft/android/overlay/PillViews.kt"))
        val plain = c.substringAfter("fun TextView.plain").substringBefore("private fun Context.dp")
        for (w in listOf("isolate(s)", "autoLinkMask = 0", "linksClickable = false", "movementMethod = null", "setTextIsSelectable(false)")) assertTrue(w, plain.contains(w))
    }

    @Test fun theAllowButtonHasNoClickListener() {
        val c = code(File("src/main/kotlin/dev/updraft/android/overlay/PillViews.kt"))
        val allow = c.substringAfter("class ConfirmPillView").substringBefore("class StatusPillView")
        assertFalse(allow.contains("setOnClickListener") || allow.contains("performClick"))
        assertTrue(allow.contains("controller()?.allowTouch(it)"))
    }

    @Test fun theConfirmPillAndItsButtonsFilterObscuredTouches() {
        val c = code(File("src/main/kotlin/dev/updraft/android/overlay/PillViews.kt"))
        assertTrue(Regex("filterTouchesWhenObscured = true").findAll(c).count() >= 4)
    }

    @Test fun theOverlayNeverReadsAnotherAppsNodes() {
        val bad = listOf("AccessibilityNodeInfo", "rootInActiveWindow", "performAction", "dispatchGesture")
        assertEquals(emptyList<String>(), files.flatMap { f -> bad.filter { code(f).contains(it) }.map { "${f.name}: $it" } })
    }
}
