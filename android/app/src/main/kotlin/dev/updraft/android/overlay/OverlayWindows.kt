package dev.updraft.android.overlay

import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import dev.updraft.core.confirm.TouchAction
import dev.updraft.core.confirm.TouchSample
import dev.updraft.core.confirm.TouchSource
import dev.updraft.core.confirm.ToolType

/**
 * The window parameters of everything Updraft draws over other apps (docs/NATIVE-APPS-SPEC.md 4.5). All of them are
 * `TYPE_ACCESSIBILITY_OVERLAY`: they sit above application overlays, need no `SYSTEM_ALERT_WINDOW` and vanish when the service is turned
 * off. Each window has a title, which is how the service knows its own ink layer in the window list (the OS vouches for the package).
 */
object OverlayWindows {
    const val INK_TITLE = "Updraft ink layer"
    const val STATUS_TITLE = "Updraft status"
    const val CONFIRM_TITLE = "Updraft confirmation"
    const val SENTINEL_TITLE = "Updraft touch sentinel"
    const val BLOCKED_TITLE = "Updraft blocked"
    const val CAPTION_TITLE = "Updraft caption"

    private const val TYPE = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

    private fun base(w: Int, h: Int, flags: Int, title: String, gravity: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(w, h, TYPE, flags, PixelFormat.TRANSLUCENT).also {
            it.title = title
            it.gravity = gravity
        }

    /** Full screen, passes every touch, never takes focus. */
    fun ink(): WindowManager.LayoutParams = base(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        INK_TITLE, Gravity.TOP or Gravity.START,
    )

    private const val TOUCHABLE = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

    /** Small, draggable, touchable, never takes input focus away from the app under it. */
    fun status(): WindowManager.LayoutParams = base(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, TOUCHABLE, STATUS_TITLE, Gravity.TOP or Gravity.END)

    fun confirm(): WindowManager.LayoutParams = base(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT, TOUCHABLE, CONFIRM_TITLE, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)

    /**
     * The live caption of the sentence being spoken: along the bottom, never touchable and never focusable, so a touch goes to the app under it and the
     * window is looked through like the ink layer (its id is listed with the ink layer's).
     */
    fun caption(): WindowManager.LayoutParams = base(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        CAPTION_TITLE, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
    )

    fun blocked(): WindowManager.LayoutParams = base(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT, TOUCHABLE, BLOCKED_TITLE, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)

    /** 1 x 1 and out of the way; it hears `ACTION_OUTSIDE` for every touch that lands elsewhere (touch-to-pause). */
    fun sentinel(): WindowManager.LayoutParams = base(
        1, 1,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        SENTINEL_TITLE, Gravity.TOP or Gravity.START,
    )
}

/** A `MotionEvent` as the checks of the confirmation see it (spec 6.4 rule 3). Nothing of the event is kept. */
object TouchAdapter {
    private const val OBSCURED = MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED

    /** `FLAG_WINDOW_IS_OBSCURED`: another app's window lies over the very place of the touch. Updraft's own screens drop such a touch. */
    fun coveredByAnotherWindow(e: MotionEvent): Boolean = (e.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED) != 0

    fun sample(e: MotionEvent): TouchSample {
        val action = when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> TouchAction.DOWN
            MotionEvent.ACTION_UP -> TouchAction.UP
            MotionEvent.ACTION_MOVE -> TouchAction.MOVE
            MotionEvent.ACTION_CANCEL -> TouchAction.CANCEL
            MotionEvent.ACTION_OUTSIDE -> TouchAction.OUTSIDE
            else -> TouchAction.OTHER // a second finger, a hover, a scroll wheel: never part of a press
        }
        val source = when {
            e.isFromSource(android.view.InputDevice.SOURCE_STYLUS) -> TouchSource.STYLUS
            e.isFromSource(android.view.InputDevice.SOURCE_TOUCHSCREEN) -> TouchSource.TOUCHSCREEN
            else -> TouchSource.OTHER
        }
        val tool = when (if (e.pointerCount > 0) e.getToolType(0) else -1) {
            MotionEvent.TOOL_TYPE_FINGER -> ToolType.FINGER
            MotionEvent.TOOL_TYPE_STYLUS -> ToolType.STYLUS
            MotionEvent.TOOL_TYPE_MOUSE -> ToolType.MOUSE
            MotionEvent.TOOL_TYPE_ERASER -> ToolType.ERASER
            else -> ToolType.UNKNOWN
        }
        return TouchSample(action, e.eventTime, source, tool, e.deviceId, (e.flags and OBSCURED) != 0)
    }
}
