package dev.updraft.android.overlay

import android.view.InputDevice
import android.view.MotionEvent
import android.view.WindowManager
import dev.updraft.core.confirm.TouchAction
import dev.updraft.core.confirm.TouchSource
import dev.updraft.core.confirm.ToolType
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Spec 4.5 and 6.4 rule 3 on the real framework classes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 37])
class OverlayWindowsTest {
    private val all = listOf(OverlayWindows.ink(), OverlayWindows.status(), OverlayWindows.confirm(), OverlayWindows.blocked(), OverlayWindows.sentinel())

    @Test fun everyWindowIsAnAccessibilityOverlayAndNeverASystemAlertWindow() {
        for (lp in all) {
            assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, lp.type)
            assertFalse(lp.type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        }
    }

    @Test fun theInkLayerIsFullScreenNotTouchableAndNeverTakesFocus() {
        val lp = OverlayWindows.ink()
        assertTrue(lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        assertTrue(lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, lp.width)
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, lp.height)
        assertEquals(OverlayWindows.INK_TITLE, lp.title)
    }

    @Test fun thePillsAreTouchableButNeverTakeInputFocus() {
        for (lp in listOf(OverlayWindows.status(), OverlayWindows.confirm(), OverlayWindows.blocked())) {
            assertEquals(0, lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            assertTrue(lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        }
    }

    @Test fun theSentinelIsOneByOneAndWatchesOutsideTouches() {
        val lp = OverlayWindows.sentinel()
        assertEquals(1, lp.width); assertEquals(1, lp.height)
        assertTrue(lp.flags and WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH != 0)
        assertTrue(lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL != 0)
    }

    @Test fun everyWindowHasADistinctTitle() = assertEquals(all.size, all.map { it.title.toString() }.toSet().size)

    private fun event(action: Int, t: Long, flags: Int = 0, source: Int = InputDevice.SOURCE_TOUCHSCREEN, tool: Int = MotionEvent.TOOL_TYPE_FINGER, device: Int = 5): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().also { it.id = 0; it.toolType = tool })
        val coords = arrayOf(MotionEvent.PointerCoords().also { it.x = 10f; it.y = 10f })
        return MotionEvent.obtain(0, t, action, 1, props, coords, 0, 0, 1f, 1f, device, 0, source, flags)
    }

    @Test fun aPlainFingerTouchIsGenuineAndNotObscured() {
        val s = TouchAdapter.sample(event(MotionEvent.ACTION_DOWN, 100))
        assertEquals(TouchAction.DOWN, s.action)
        assertTrue(s.genuine); assertFalse(s.obscured)
        assertEquals(100L, s.timeMs)
    }

    @Test fun theObscuredFlagIsCarried() = assertTrue(TouchAdapter.sample(event(MotionEvent.ACTION_DOWN, 1, flags = MotionEvent.FLAG_WINDOW_IS_OBSCURED)).obscured)

    @Test fun thePartiallyObscuredFlagIsCarriedToo() = assertTrue(TouchAdapter.sample(event(MotionEvent.ACTION_UP, 1, flags = MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)).obscured)

    @Test fun aMouseIsNotGenuine() {
        val s = TouchAdapter.sample(event(MotionEvent.ACTION_DOWN, 1, source = InputDevice.SOURCE_MOUSE, tool = MotionEvent.TOOL_TYPE_MOUSE))
        assertEquals(TouchSource.OTHER, s.source); assertEquals(ToolType.MOUSE, s.tool); assertFalse(s.genuine)
    }

    @Test fun aStylusIsGenuine() {
        val s = TouchAdapter.sample(event(MotionEvent.ACTION_DOWN, 1, source = InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN, tool = MotionEvent.TOOL_TYPE_STYLUS))
        assertEquals(TouchSource.STYLUS, s.source); assertTrue(s.genuine)
    }

    @Test fun anEventOfTheVirtualDeviceIsNotGenuine() = assertFalse(TouchAdapter.sample(event(MotionEvent.ACTION_DOWN, 1, device = -1)).genuine)

    @Test fun aSecondFingerIsNotPartOfAPress() = assertEquals(TouchAction.OTHER, TouchAdapter.sample(event(MotionEvent.ACTION_POINTER_DOWN, 1)).action)

    @Test fun anOutsideEventIsReportedAsOutside() = assertEquals(TouchAction.OUTSIDE, TouchAdapter.sample(event(MotionEvent.ACTION_OUTSIDE, 1)).action)

    @Test fun aWholeObscuredPressOnTheRealButtonNeverPresses() {
        var pressed = 0
        val g = dev.updraft.core.confirm.ButtonGuard()
        for (e in listOf(event(MotionEvent.ACTION_DOWN, 0, MotionEvent.FLAG_WINDOW_IS_OBSCURED), event(MotionEvent.ACTION_UP, 300, MotionEvent.FLAG_WINDOW_IS_OBSCURED))) {
            if (g.on(TouchAdapter.sample(e)) == dev.updraft.core.confirm.Press.PRESSED) pressed++
        }
        assertEquals(0, pressed)
    }

    @Test fun noOverlaySourceReadsThePermissionOrUsesTheOldOverlayType() {
        val text = File("src/main/kotlin/dev/updraft/android/overlay").walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { Regex("/\\*[\\s\\S]*?\\*/").replace(it.readText(), "").lines().joinToString("\n") { l -> l.substringBefore("//") } }
        assertFalse(text.contains("SYSTEM_ALERT_WINDOW") || text.contains("TYPE_APPLICATION_OVERLAY") || text.contains("TYPE_PHONE"))
    }
}
