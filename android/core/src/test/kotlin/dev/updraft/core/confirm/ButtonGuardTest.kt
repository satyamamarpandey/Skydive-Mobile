package dev.updraft.core.confirm

import dev.updraft.core.confirm.PillFx.touch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Docs/NATIVE-APPS-SPEC.md 6.4 rule 3: a real, unobscured touch of at least 80 ms, from a touchscreen or a stylus. */
class ButtonGuardTest {
    private fun press(g: ButtonGuard, down: TouchSample, up: TouchSample): Press { g.on(down); return g.on(up) }

    @Test fun aFingerPressOfEnoughTimeIsAPress() =
        assertEquals(Press.PRESSED, press(ButtonGuard(), touch(TouchAction.DOWN, 0), touch(TouchAction.UP, 100)))

    @Test fun aStylusPressIsAPress() {
        val d = touch(TouchAction.DOWN, 0, source = TouchSource.STYLUS, tool = ToolType.STYLUS)
        val u = touch(TouchAction.UP, 100, source = TouchSource.STYLUS, tool = ToolType.STYLUS)
        assertEquals(Press.PRESSED, press(ButtonGuard(), d, u))
    }

    @Test fun aReleaseBefore80MsIsDropped() = assertEquals(Press.DROPPED, press(ButtonGuard(), touch(TouchAction.DOWN, 0), touch(TouchAction.UP, 79)))

    @Test fun exactly80MsCounts() = assertEquals(Press.PRESSED, press(ButtonGuard(), touch(TouchAction.DOWN, 0), touch(TouchAction.UP, 80)))

    @Test fun aDownFlaggedObscuredIsDroppedAndTheReleaseDoesNothing() {
        val g = ButtonGuard()
        assertEquals(Press.DROPPED, g.on(touch(TouchAction.DOWN, 0, obscured = true)))
        assertEquals(Press.DROPPED, g.on(touch(TouchAction.UP, 200)))
        assertEquals(2, g.dropped)
    }

    @Test fun aReleaseFlaggedObscuredIsDroppedEvenAfterAGoodDown() =
        assertEquals(Press.DROPPED, press(ButtonGuard(), touch(TouchAction.DOWN, 0), touch(TouchAction.UP, 200, obscured = true)))

    @Test fun aMoveFlaggedObscuredBreaksThePress() {
        val g = ButtonGuard()
        g.on(touch(TouchAction.DOWN, 0))
        assertEquals(Press.DROPPED, g.on(touch(TouchAction.MOVE, 50, obscured = true)))
        assertEquals(Press.DROPPED, g.on(touch(TouchAction.UP, 200)))
    }

    @Test fun aMouseIsNotATouch() =
        assertEquals(Press.DROPPED, ButtonGuard().on(touch(TouchAction.DOWN, 0, source = TouchSource.OTHER, tool = ToolType.MOUSE)))

    @Test fun aFingerToolOnANonTouchSourceIsDropped() =
        assertEquals(Press.DROPPED, ButtonGuard().on(touch(TouchAction.DOWN, 0, source = TouchSource.OTHER)))

    @Test fun anEventOfAVirtualDeviceIsDropped() {
        val g = ButtonGuard()
        assertEquals(Press.DROPPED, g.on(touch(TouchAction.DOWN, 0, device = -1)))
        assertEquals(Press.DROPPED, press(ButtonGuard(), touch(TouchAction.DOWN, 0), touch(TouchAction.UP, 200, device = -1)))
    }

    @Test fun anEraserToolIsDropped() = assertEquals(Press.DROPPED, ButtonGuard().on(touch(TouchAction.DOWN, 0, tool = ToolType.ERASER)))

    @Test fun aReleaseWithoutADownIsDropped() = assertEquals(Press.DROPPED, ButtonGuard().on(touch(TouchAction.UP, 500)))

    @Test fun aSecondFingerEndsThePress() {
        val g = ButtonGuard()
        g.on(touch(TouchAction.DOWN, 0))
        assertEquals(Press.DROPPED, g.on(TouchSample(TouchAction.OTHER, 20)))
        assertEquals(Press.DROPPED, g.on(touch(TouchAction.UP, 200)))
    }

    @Test fun aCancelEventEndsThePressWithoutCountingAsADrop() {
        val g = ButtonGuard()
        g.on(touch(TouchAction.DOWN, 0))
        assertEquals(Press.NONE, g.on(touch(TouchAction.CANCEL, 30)))
        assertEquals(Press.DROPPED, g.on(touch(TouchAction.UP, 200)))
    }

    @Test fun theCancelButtonAcceptsAnObscuredPressBecauseCancellingIsAlwaysSafe() {
        val g = ButtonGuard(dropObscured = false)
        assertEquals(Press.PRESSED, press(g, touch(TouchAction.DOWN, 0, obscured = true), touch(TouchAction.UP, 100, obscured = true)))
    }

    @Test fun theCancelButtonStillWantsARealTouch() =
        assertEquals(Press.DROPPED, ButtonGuard(dropObscured = false).on(touch(TouchAction.DOWN, 0, tool = ToolType.MOUSE)))

    @Test fun aGoodPressAfterABadOneStillWorks() {
        val g = ButtonGuard()
        g.on(touch(TouchAction.DOWN, 0, obscured = true)); g.on(touch(TouchAction.UP, 100))
        assertEquals(Press.PRESSED, press(g, touch(TouchAction.DOWN, 1000), touch(TouchAction.UP, 1100)))
        assertTrue(g.dropped >= 2)
    }
}
