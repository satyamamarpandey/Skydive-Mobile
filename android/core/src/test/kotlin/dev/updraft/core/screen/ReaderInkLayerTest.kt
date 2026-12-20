package dev.updraft.core.screen

import dev.updraft.core.screen.T.btn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review note 1 of A9: the full-screen ink layer must not make every row `covered`, and only Updraft's own ink layer is looked through. */
class ReaderInkLayerTest {
    private val own = ScreenFx.world.registry.ownPackage
    private val app = T.window(T.root(btn("Top", Rect(0, 100, 500, 200)), btn("Bottom", Rect(0, 1000, 500, 1100))), layer = 1)

    private fun ink(id: Int = 7, pkg: String? = own, type: WindowType = WindowType.ACCESSIBILITY_OVERLAY, layer: Int = 9) =
        FakeUiWindow(id, type, layer, pkg, T.FULL, false, false, null)

    private fun covered(vararg others: FakeUiWindow, ignored: Set<Int> = setOf(7)): List<Boolean> {
        val r = ScreenReader(T.windows(app, *others), { ScreenFx.world }, ScreenState.Awake, NodeLabeller(), ReaderBudget(cacheMillis = 0), inkWindows = { ignored })
        return r.read().screen.elements.map { it.json["covered"] != null }
    }

    @Test fun withoutTheInkExemptionAFullScreenLayerCoversEveryRow() = assertEquals(listOf(true, true), covered(ink(), ignored = emptySet()))

    @Test fun updraftsOwnInkLayerCoversNothing() = assertEquals(listOf(false, false), covered(ink()))

    @Test fun theDefaultReaderHasNoInkWindowsAndSoDoesNotExemptAnything() {
        val r = ScreenReader(T.windows(app, ink()), { ScreenFx.world }, ScreenState.Awake, NodeLabeller(), ReaderBudget(cacheMillis = 0))
        assertTrue(r.read().screen.elements.all { it.json["covered"] != null })
    }

    @Test fun anotherAppsWindowWithTheSameIdIsNotExempt() = assertEquals(listOf(true, true), covered(ink(pkg = "com.example.thing")))

    @Test fun anotherAppsAccessibilityOverlayWithTheSameIdStillCovers() = assertEquals(listOf(true, true), covered(ink(pkg = "com.example.chat")))

    @Test fun aWindowWithNoKnownPackageIsNotExempt() = assertEquals(listOf(true, true), covered(ink(pkg = null)))

    @Test fun updraftsOwnWindowOfAnotherTypeIsNotExempt() {
        assertEquals(listOf(true, true), covered(ink(type = WindowType.APPLICATION)))
        assertEquals(listOf(true, true), covered(ink(type = WindowType.SYSTEM)))
    }

    @Test fun anOwnOverlayWindowWhoseIdUpdraftDidNotListAsInkStillCovers() = assertEquals(listOf(true, true), covered(ink(id = 8)))

    @Test fun updraftsPillOverCoversOnlyTheRowsUnderIt() {
        val pill = FakeUiWindow(9, WindowType.ACCESSIBILITY_OVERLAY, 10, own, Rect(0, 0, 1080, 300), false, false, null)
        val c = covered(ink(), pill, ignored = setOf(7))
        assertEquals(listOf(true, false), c)
    }

    @Test fun theInkLayerBelowAnotherAppsDialogDoesNotHideTheDialogsCover() {
        val dialog = FakeUiWindow(5, WindowType.APPLICATION, 5, "com.example.thing", Rect(0, 0, 1080, 300), false, false, null)
        assertEquals(listOf(true, false), covered(ink(), dialog))
    }

    @Test fun aRowIsNotCoveredByTheInkLayerWhileTheHandsAndTheReaderAgree() {
        // The same predicate is used by the hit-test: both look through exactly the same windows.
        val w = ink()
        assertTrue(dev.updraft.core.act.InkLayer.isInk(w, setOf(7), own))
        assertEquals(false, dev.updraft.core.act.InkLayer.isInk(ink(pkg = "x"), setOf(7), own))
        assertEquals(false, dev.updraft.core.act.InkLayer.isInk(w, emptySet(), own))
        assertNull(covered(ink()).firstOrNull { it })
    }
}
