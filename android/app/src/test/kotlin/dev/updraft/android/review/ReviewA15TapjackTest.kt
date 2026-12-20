package dev.updraft.android.review

import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.updraft.android.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Security review of A9 to A15 (shared/spec/driver.md section 16 rule 7): a touch that reached Updraft's own screen through another app's window starts
 * nothing and switches nothing. Every start by touch (a workflow's Run, Talk live, Record, Download) and every permission switch is in this activity.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReviewA15TapjackTest {
    private fun event(action: Int, flags: Int): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().also { it.id = 0; it.toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().also { it.x = 200f; it.y = 400f })
        return MotionEvent.obtain(0, 10, action, 1, props, coords, 0, 0, 1f, 1f, 3, 0, InputDevice.SOURCE_TOUCHSCREEN, flags)
    }

    @Test fun aTouchThroughAnotherAppsWindowNeverReachesTheScreens() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        var seen = 0
        val probe = View(activity).also { it.setOnTouchListener { _, _ -> seen++; true } }
        activity.addContentView(probe, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        shadowOf(Looper.getMainLooper()).idle()
        val decor = activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 400, 800)
        activity.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, 0))
        activity.dispatchTouchEvent(event(MotionEvent.ACTION_UP, 0))
        assertEquals("an ordinary touch is delivered", 2, seen)
        activity.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, MotionEvent.FLAG_WINDOW_IS_OBSCURED))
        activity.dispatchTouchEvent(event(MotionEvent.ACTION_UP, MotionEvent.FLAG_WINDOW_IS_OBSCURED))
        assertEquals("a covered touch was delivered", 2, seen)
    }
}
