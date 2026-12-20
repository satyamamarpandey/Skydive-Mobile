package dev.updraft.core.review

import dev.updraft.core.act.FrameMasks
import dev.updraft.core.screen.FakeUiWindow
import dev.updraft.core.screen.Rect
import dev.updraft.core.screen.WindowType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Section 16 rule 4: on API 31 to 33 a frame is cut out of a picture of the whole display. Only the window that passed the rules of 4.12 is kept, and
 * whatever lies over it (another app, the keyboard, a heads-up notification, the status bar, Updraft's own pills) is painted black.
 */
class ReviewA15FrameMaskTest {
    private val own = "dev.updraft.android"
    private val display = 1080 to 2400
    private fun w(id: Int, pkg: String, r: Rect, layer: Int, type: WindowType = WindowType.APPLICATION) = FakeUiWindow(id, type, layer, pkg, r, id == 1, false, null)
    private val top = Rect(0, 0, 1080, 1200)
    private val bottom = Rect(0, 1200, 1080, 2400)

    @Test fun theOtherHalfOfASplitScreenIsNotInTheFrame() {
        val m = FrameMasks.of(listOf(w(1, "com.example.chat", top, 1), w(2, "com.example.bank", bottom, 1)), 1, display, emptySet(), own)!!
        assertEquals(top, m.keep)
        assertTrue(m.black.isEmpty())
    }

    @Test fun whatLiesOverTheWindowIsPaintedBlack() {
        val full = Rect(0, 0, 1080, 2400)
        val windows = listOf(
            w(1, "com.example.chat", full, 1),
            w(2, "com.android.systemui", Rect(0, 0, 1080, 80), 5, WindowType.SYSTEM), // the status bar
            w(3, "com.android.systemui", Rect(40, 100, 1040, 400), 6, WindowType.SYSTEM), // a heads-up notification
            w(4, "com.example.keyboard", Rect(0, 1600, 1080, 2400), 4, WindowType.INPUT_METHOD),
            w(5, own, Rect(0, 2000, 1080, 2400), 9, WindowType.ACCESSIBILITY_OVERLAY), // the confirmation pill, with its number
            w(6, "com.example.bubbles", Rect(900, 900, 1080, 1080), 7), // another app's overlay
            w(7, own, full, 10, WindowType.ACCESSIBILITY_OVERLAY), // the ink layer: hidden for the picture
            w(8, "com.example.chat", Rect(100, 500, 980, 900), 2), // the app's own dialog
            w(9, "com.example.launcher", full, 0), // under the window in front
        )
        val m = FrameMasks.of(windows, 1, display, setOf(7), own)!!
        assertEquals(full, m.keep)
        assertEquals(
            setOf(Rect(0, 0, 1080, 80), Rect(40, 100, 1040, 400), Rect(0, 1600, 1080, 2400), Rect(0, 2000, 1080, 2400), Rect(900, 900, 1080, 1080)),
            m.black.toSet(),
        )
    }

    @Test fun blackPartsAreRelativeToTheWindowAndCutToIt() {
        val m = FrameMasks.of(listOf(w(1, "com.example.chat", bottom, 1), w(2, "com.example.keyboard", Rect(0, 1000, 1080, 1500), 3, WindowType.INPUT_METHOD)), 1, display, emptySet(), own)!!
        assertEquals(listOf(Rect(0, 0, 1080, 300)), m.black)
    }

    @Test fun aWindowOnTheSameLayerCoversToo() {
        val m = FrameMasks.of(listOf(w(1, "com.example.chat", top, 1), w(2, "com.example.other", Rect(0, 600, 1080, 1800), 1)), 1, display, emptySet(), own)!!
        assertEquals(listOf(Rect(0, 600, 1080, 1200)), m.black)
    }

    @Test fun noWindowInFrontMeansNoPicture() {
        assertNull(FrameMasks.of(listOf(w(2, "com.example.bank", bottom, 1)), 1, display, emptySet(), own))
        assertNull(FrameMasks.of(listOf(w(1, own, top, 1)), 1, display, emptySet(), own))
        assertNull(FrameMasks.of(listOf(w(1, "com.example.chat", Rect(2000, 0, 3000, 100), 1)), 1, display, emptySet(), own))
    }

    @Test fun twoLooksAtTheWindowListPaintOverWhatEitherSaw() {
        val a = FrameMasks.of(listOf(w(1, "com.example.chat", top, 1)), 1, display, emptySet(), own)!!
        val b = FrameMasks.of(listOf(w(1, "com.example.chat", top, 1), w(3, "com.android.systemui", Rect(40, 100, 1040, 400), 6, WindowType.SYSTEM)), 1, display, emptySet(), own)!!
        assertEquals(listOf(Rect(40, 100, 1040, 400)), a.with(b)!!.black)
        val moved = FrameMasks.of(listOf(w(1, "com.example.chat", bottom, 1)), 1, display, emptySet(), own)!!
        assertNull(a.with(moved))
    }
}
