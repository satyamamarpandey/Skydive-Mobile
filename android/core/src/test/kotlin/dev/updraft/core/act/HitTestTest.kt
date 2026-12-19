package dev.updraft.core.act

import dev.updraft.core.screen.Rect
import dev.updraft.core.screen.ScreenFx
import dev.updraft.core.screen.UiWindow
import dev.updraft.core.screen.WindowType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 6.6 rule 5: the topmost window at every point of a gesture must be the token's own, and no gesture may land in a protected surface. */
class HitTestTest {
    private val s = ActScreens(ActionLog())
    private val display = Rect(0, 0, 1080, 2400)
    private val world = ScreenFx.world

    private fun app(id: Int = 1, layer: Int = 1, pkg: String = "com.example.chat") = s.window(id, pkg, null, layer = layer)

    private fun check(pts: List<Pair<Int, Int>>, vararg w: UiWindow, win: Int = 1, ignored: Set<Int> = emptySet()) = HitTest.check(pts, w.toList(), win, display, world, ignored)

    private fun refused(l: Landing) = (l as? Landing.Refused)?.why

    @Test fun aSingleAppWindowIsFine() = assertEquals(Landing.Ok, check(listOf(500 to 500), app()))

    @Test fun aPointOutsideTheDisplayIsRefused() = assertEquals("outside", refused(check(listOf(2000 to 500), app())))

    @Test fun aNegativePointIsRefused() = assertEquals("outside", refused(check(listOf(-1 to 5), app())))

    @Test fun anotherAppsWindowOnTopIsObscured() {
        val dialog = s.window(2, "com.example.shop", null, layer = 5, bounds = Rect(100, 800, 980, 1600))
        assertEquals("obscured", refused(check(listOf(500 to 1000), app(), dialog)))
        assertEquals(Landing.Ok, check(listOf(500 to 300), app(), dialog))
    }

    @Test fun theKeyboardOnTopIsObscured() {
        val ime = s.window(3, "com.example.keyboard", null, layer = 4, type = WindowType.INPUT_METHOD, bounds = Rect(0, 1500, 1080, 2400))
        assertEquals("obscured", refused(check(listOf(500 to 2000), app(), ime)))
    }

    @Test fun aWindowBelowTheAppDoesNotMatter() {
        val under = s.window(2, "com.example.launcher", null, layer = 0)
        assertEquals(Landing.Ok, check(listOf(500 to 500), app(), under))
    }

    @Test fun aProtectedSurfaceUnderThePointIsRefusedEvenIfNotOnTop() {
        val installer = s.window(2, "com.android.packageinstaller", null, layer = 0, bounds = Rect(0, 0, 1080, 1200))
        assertEquals("protected", refused(check(listOf(500 to 500), app(layer = 3), installer)))
    }

    @Test fun updraftsOwnWindowIsProtected() {
        val own = s.window(2, "dev.updraft.android", null, layer = 9, type = WindowType.ACCESSIBILITY_OVERLAY, bounds = Rect(300, 2000, 800, 2200))
        assertEquals("protected", refused(check(listOf(500 to 2100), app(), own)))
        assertEquals(Landing.Ok, check(listOf(500 to 500), app(), own))
    }

    @Test fun anInkLayerOfUpdraftThatPassesTouchesCanBeIgnoredButOnlyIfItIsUpdrafts() {
        val ink = s.window(7, "dev.updraft.android", null, layer = 9, type = WindowType.ACCESSIBILITY_OVERLAY)
        assertEquals("protected", refused(check(listOf(500 to 500), app(), ink)))
        assertEquals(Landing.Ok, check(listOf(500 to 500), app(), ink, ignored = setOf(7)))
        val foreign = s.window(7, "com.example.shop", null, layer = 9, type = WindowType.ACCESSIBILITY_OVERLAY)
        assertTrue(refused(check(listOf(500 to 500), app(), foreign, ignored = setOf(7))) != null)
    }

    @Test fun aForeignOverlayWindowIsRefused() {
        val overlay = s.window(2, "com.example.shop", null, layer = 9, type = WindowType.ACCESSIBILITY_OVERLAY, bounds = Rect(0, 0, 1080, 400))
        assertTrue(refused(check(listOf(500 to 100), app(), overlay)) != null)
    }

    @Test fun aSecureWindowIsRefused() {
        val sec = s.window(2, "com.example.chat", null, layer = 2, secure = true, bounds = Rect(0, 0, 1080, 800))
        assertEquals("secure", refused(check(listOf(500 to 400), app(), sec)))
    }

    @Test fun aSwipeIsCheckedAtStartMiddleAndEnd() {
        val dialog = s.window(2, "com.example.shop", null, layer = 5, bounds = Rect(0, 1000, 1080, 1400))
        assertEquals(3, HitTest.points(500, 300, 500, 1900).size)
        assertEquals(Landing.Ok, check(HitTest.points(500, 300, 500, 900), app(), dialog))
        assertEquals("obscured", refused(check(HitTest.points(500, 300, 500, 1900), app(), dialog))) // the middle lands in the dialog
        assertEquals("obscured", refused(check(HitTest.points(500, 300, 500, 1200), app(), dialog))) // the end
        assertEquals("obscured", refused(check(HitTest.points(500, 1200, 500, 1900), app(), dialog))) // the start
    }

    @Test fun aSwipeThatEndsInAProtectedSurfaceIsRefused() {
        val installer = s.window(2, "com.android.packageinstaller", null, layer = 0, bounds = Rect(0, 2000, 1080, 2400))
        assertEquals("protected", refused(check(HitTest.points(500, 300, 500, 2200), app(), installer)))
    }

    @Test fun twoWindowsOnTheSameLayerFailClosed() {
        val other = s.window(2, "com.example.shop", null, layer = 1)
        assertEquals("obscured", refused(check(listOf(500 to 500), app(), other)))
    }

    @Test fun aTokenWindowThatIsGoneIsObscured() = assertEquals("obscured", refused(check(listOf(500 to 500), app(id = 9), win = 1)))

    @Test fun aWindowWithNoAreaIsIgnored() {
        val ghost = s.window(2, "com.example.shop", null, layer = 9, bounds = Rect(0, 0, 0, 0))
        assertEquals(Landing.Ok, check(listOf(500 to 500), app(), ghost))
    }

    @Test fun aTapOnTheRecordedForeignOverlayIsRefusedOnTheRealFixture() = runBlocking {
        val r = ActRig("messenger-foreign-overlay")
        val res = r.run("tap 960 2140")
        assertFalse(res.text, res.ok)
        assertTrue(r.nothingActed())
    }

    @Test fun aTapOnThePictureInPictureWindowIsRefused() = runBlocking {
        val r = ActRig("own-and-foreign-pip")
        val pip = r.eyes.current!!.windows.windows().first { it.pkg == "com.example.video" }
        val res = r.run("tap ${pip.bounds.centerX} ${pip.bounds.centerY}")
        assertFalse(res.text, res.ok)
        assertTrue(r.nothingActed())
    }

    @Test fun aGestureOnThePermissionDialogIsRefused() = runBlocking {
        val r = ActRig("permission-dialog")
        assertFalse(r.run("tap 540 1200").ok)
        assertTrue(r.nothingActed())
    }
}
