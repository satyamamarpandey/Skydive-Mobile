package dev.updraft.android.overlay

import android.app.Application
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import dev.updraft.core.i18n.NativeStrings
import dev.updraft.core.voice.stream.CaptionClause
import dev.updraft.core.voice.stream.CaptionStatus
import dev.updraft.core.voice.stream.CaptionView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The live caption of the real-time voice layer (docs/REALTIME-VOICE-SPEC.md 8): its window, its states and the rule that it carries no span and no log. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CaptionTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private fun strings() = NativeStrings.create()

    /** `plain` isolates every text between direction marks (U+2066 to U+2069); the tests compare what is written. */
    private fun clean(s: String) = s.filter { it !in '\u2066'..'\u2069' }
    private fun CaptionPillView.lines() = rows().map(::clean)

    private val text = "open mail then scroll down and turn on wifi"
    private fun view(vararg s: CaptionStatus): CaptionView {
        val spans = listOf(0 to 9, 15 to 26, 31 to text.length)
        return CaptionView(text, s.mapIndexed { i, st -> CaptionClause(spans[i].first, spans[i].second, st) })
    }

    @Test fun theCaptionWindowIsAnAccessibilityOverlayThatTakesNoTouchAndNoFocus() {
        val lp = OverlayWindows.caption()
        assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, lp.type)
        assertTrue(lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        assertTrue(lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        assertEquals(OverlayWindows.CAPTION_TITLE, lp.title)
        val others = listOf(OverlayWindows.ink(), OverlayWindows.status(), OverlayWindows.confirm(), OverlayWindows.blocked(), OverlayWindows.sentinel()).map { it.title.toString() }
        assertFalse(OverlayWindows.CAPTION_TITLE in others)
    }

    @Test fun eachClauseShowsHowItStandsAndTheStateIsSaidInWords() {
        val v = CaptionPillView(context, strings())
        v.bind(view(CaptionStatus.DONE, CaptionStatus.RUNNING, CaptionStatus.LISTENING), "ACTING", true)
        assertEquals("Doing it", clean(v.stateLine()))
        val rows = v.lines()
        assertEquals(3, rows.size)
        assertTrue(rows[0].startsWith("\u2713 ") && rows[0].endsWith("open mail"))
        assertTrue(rows[1].startsWith("\u25B6 ") && rows[1].endsWith("scroll down"))
        assertTrue(rows[2].startsWith("\u2026 "))
    }

    @Test fun aFailedClauseAndAStruckClauseAreMarkedAndTheStruckOneHasAStrikeThrough() {
        val v = CaptionPillView(context, strings())
        v.bind(view(CaptionStatus.FAILED, CaptionStatus.STRUCK, CaptionStatus.QUEUED), "ACTING", true)
        val rows = v.lines()
        assertTrue(rows[0].startsWith("\u2717 "))
        assertTrue(rows[1].startsWith("\u2013 "))
        assertTrue(rows[2].startsWith("\u00B7 "))
        val card = v.getChildAt(0) as android.widget.LinearLayout
        assertTrue((card.getChildAt(2) as android.widget.TextView).paintFlags and android.graphics.Paint.STRIKE_THRU_TEXT_FLAG != 0)
        assertEquals(0, (card.getChildAt(1) as android.widget.TextView).paintFlags and android.graphics.Paint.STRIKE_THRU_TEXT_FLAG)
    }

    @Test fun whenTheWordsMustStayOffTheScreenOnlyTheStateAndAPlaceholderAreShown() {
        val v = CaptionPillView(context, strings())
        v.bind(view(CaptionStatus.DONE, CaptionStatus.RUNNING, CaptionStatus.QUEUED), "THINKING", false)
        assertEquals("Working", clean(v.stateLine()))
        for (r in v.lines()) { assertTrue(r, r.endsWith("(not shown)")); assertFalse(r.contains("mail")) }
    }

    @Test fun everyStateHasAWordAndANoticeIsShownUnderTheLines() {
        for (s in listOf("LISTENING", "HEARING", "ACTING", "THINKING", "CONFIRM", "SPEAKING", "OFF")) {
            val v = CaptionPillView(context, strings())
            v.bind(null, s, true, "note")
            assertNotEquals(s, clean(v.stateLine()))
            assertEquals(listOf("note"), v.lines())
        }
    }

    @Test fun theCaptionCarriesNoSpanNoLogAndNoStorage() {
        val src = listOf("PillViews.kt", "OverlayHost.kt", "OverlayWindows.kt").joinToString("\n") { File("src/main/kotlin/dev/updraft/android/overlay/$it").readText() }
            .lines().joinToString("\n") { it.substringBefore("//") }.let { Regex("/\\*[\\s\\S]*?\\*/").replace(it, "") }
        val caption = src.substringAfter("class CaptionPillView").substringBefore("class BlockedCardView")
        for (w in listOf("Spannable", "Html", "Linkify", "Log.", "println", "SharedPreferences", "File", "setText(", "ClickableSpan")) assertFalse(w, caption.contains(w))
        assertTrue(caption.contains("paintFlags"))
    }
}
