package dev.updraft.core.kill

/** The two key codes the kill switch looks at (`KeyEvent.KEYCODE_VOLUME_DOWN` and `KEYCODE_VOLUME_UP`; a test in `:app` pins them against the SDK). */
object VolumeKeys {
    const val DOWN = 25
    const val UP = 24
}

/**
 * Volume-down twice within 400 ms stops a run (spec 4.6 rule 2). The service asks for key events only while Running; the filter is still
 * defensive: [onKey] looks at the two volume key codes and returns false for every other key without remembering anything, and it remembers
 * nothing but the time of the last volume-down (no key log, A8 spirit).
 */
class VolumeKeyDetector(private val stop: StopControl, private val windowMs: Long = WINDOW_MS) {
    private var lastDownAt = -1L
    private var swallowUp = false

    /**
     * One key event. [down]: `ACTION_DOWN` (else `ACTION_UP`); [repeat]: `repeatCount`, so holding a key counts once. [running]: the service is in
     * the Running state. Returns true when the event was consumed (the press that stopped the run, and its release).
     */
    @Synchronized
    fun onKey(keyCode: Int, down: Boolean, repeat: Int, timeMs: Long, running: Boolean): Boolean {
        if (keyCode != VolumeKeys.DOWN && keyCode != VolumeKeys.UP) return false
        if (!running) { lastDownAt = -1L; swallowUp = false; return false }
        if (keyCode == VolumeKeys.UP) return false
        if (!down) {
            val s = swallowUp
            swallowUp = false
            return s
        }
        if (repeat != 0) return swallowUp
        val prev = lastDownAt
        if (prev >= 0 && timeMs - prev in 0..windowMs) {
            lastDownAt = -1L
            swallowUp = true
            stop.stop()
            return true
        }
        lastDownAt = timeMs
        return false
    }

    @Synchronized fun reset() { lastDownAt = -1L; swallowUp = false }

    companion object {
        const val WINDOW_MS = 400L
    }
}

/**
 * When Updraft's own gestures are on the screen (spec 4.6 rule 4): from the moment one is dispatched to its end plus 80 ms. A touch
 * outside Updraft's windows during that time is the executor's own, not the person's.
 */
class GestureClock(private val graceMs: Long = GRACE_MS) {
    @Volatile private var startedAt = -1L
    @Volatile private var endedAt = -1L

    fun begin(nowMs: Long) { startedAt = nowMs; endedAt = Long.MAX_VALUE - graceMs }

    fun end(nowMs: Long) { endedAt = nowMs }

    /** True when [timeMs] falls in a gesture the executor dispatched, or in the grace period after it. */
    fun own(timeMs: Long): Boolean = startedAt >= 0 && timeMs >= startedAt - graceMs && timeMs <= endedAt + graceMs

    companion object {
        const val GRACE_MS = 80L
    }
}

/**
 * Touch-to-pause (spec 4.6 rule 4): any touch by the person outside Updraft's own windows pauses the run. The sentinel (a 1 x 1 window
 * with `FLAG_WATCH_OUTSIDE_TOUCH`) reports each `ACTION_OUTSIDE`; one inside the time of a gesture the executor dispatched is ignored.
 * Resuming is never automatic. Only the pause verb is held, so a touch can never start or continue anything.
 */
class TouchPause(private val control: StopControl, private val gestures: GestureClock, private val running: () -> Boolean) {
    @Volatile var ignored = 0
        private set

    @Volatile private var ownTouchAt = Long.MIN_VALUE / 2

    /**
     * A touch landed on one of Updraft's own windows (the pills): the sentinel is outside those, so it hears an `ACTION_OUTSIDE` for the same
     * touch, and that one is not "outside Updraft's windows".
     */
    fun ownTouch(timeMs: Long) { ownTouchAt = timeMs }

    /** Returns true when the touch paused the run. */
    fun onOutside(timeMs: Long): Boolean {
        if (!running()) return false
        if (Math.abs(timeMs - ownTouchAt) <= OWN_SLOP_MS) { ignored++; return false }
        if (gestures.own(timeMs)) { ignored++; return false }
        control.pause()
        return true
    }

    companion object {
        /** How close an own-window touch and an outside event must be to be the same touch. */
        const val OWN_SLOP_MS = 150L
    }
}
