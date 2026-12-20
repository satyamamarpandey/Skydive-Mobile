package dev.updraft.core.confirm

/** `MotionEvent` actions the confirmation cares about. */
enum class TouchAction { DOWN, UP, MOVE, CANCEL, OUTSIDE, OTHER }

/** The input source class of the event (`InputDevice.SOURCE_TOUCHSCREEN`, `SOURCE_STYLUS`). Anything else is [OTHER]: a mouse, a keyboard, a dispatched gesture with no device. */
enum class TouchSource { TOUCHSCREEN, STYLUS, OTHER }

/** `MotionEvent.getToolType`. */
enum class ToolType { FINGER, STYLUS, MOUSE, ERASER, UNKNOWN }

/**
 * One touch event on the confirmation pill, reduced to what the checks need. The Android view builds it from a `MotionEvent`; nothing
 * here keeps the event or any coordinate (docs/NATIVE-APPS-SPEC.md 6.4 rule 3).
 *
 * [obscured]: `FLAG_WINDOW_IS_OBSCURED` or `FLAG_WINDOW_IS_PARTIALLY_OBSCURED` is set on the event. [deviceId]: `MotionEvent.getDeviceId`,
 * `-1` for an event the system made up (a virtual device); a real screen has a non-negative id.
 */
data class TouchSample(
    val action: TouchAction,
    val timeMs: Long,
    val source: TouchSource = TouchSource.TOUCHSCREEN,
    val tool: ToolType = ToolType.FINGER,
    val deviceId: Int = 3,
    val obscured: Boolean = false,
) {
    /** A finger or a pen on a real touchscreen. */
    val genuine: Boolean
        get() = (source == TouchSource.TOUCHSCREEN || source == TouchSource.STYLUS) &&
            (tool == ToolType.FINGER || tool == ToolType.STYLUS) && deviceId >= 0
}

/** What a button made of one more event. */
enum class Press { NONE, DROPPED, PRESSED }

/**
 * The press of one pill button (6.4 rule 3): `ACTION_DOWN` and `ACTION_UP` from a real touchscreen or stylus, a finger or a pen as tool, a
 * real device id, held at least [minHoldMs], and no event of the press flagged as obscured. Anything else resets the press: [DROPPED] is
 * returned for the event that broke it, and the button stays unpressed until a whole new valid press arrives.
 *
 * With [dropObscured] false (the Cancel button) an obscured event is accepted: cancelling is safe whoever covers the pill.
 */
class ButtonGuard(private val minHoldMs: Long = MIN_HOLD_MS, private val dropObscured: Boolean = true) {
    private var downAt = -1L

    /** Events refused so far (a number for the tests and the diagnostics, never content). */
    var dropped = 0
        private set

    fun on(e: TouchSample): Press {
        when (e.action) {
            TouchAction.DOWN -> {
                if (!ok(e)) return drop()
                downAt = e.timeMs
                return Press.NONE
            }
            TouchAction.MOVE -> {
                if (downAt < 0) return Press.NONE
                if (!ok(e)) return drop()
                return Press.NONE
            }
            TouchAction.UP -> {
                val d = downAt
                downAt = -1
                if (d < 0 || !ok(e)) return drop()
                if (e.timeMs - d < minHoldMs) return drop()
                return Press.PRESSED
            }
            TouchAction.CANCEL, TouchAction.OUTSIDE -> { downAt = -1; return Press.NONE }
            TouchAction.OTHER -> return if (downAt >= 0) drop() else Press.NONE
        }
    }

    private fun ok(e: TouchSample): Boolean = e.genuine && !(dropObscured && e.obscured)

    private fun drop(): Press { downAt = -1; dropped++; return Press.DROPPED }

    fun reset() { downAt = -1 }

    companion object {
        const val MIN_HOLD_MS = 80L
    }
}
