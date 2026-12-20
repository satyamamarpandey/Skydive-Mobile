package dev.updraft.core.act

import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.screen.ProtectedSurfaces
import dev.updraft.core.screen.Rect
import dev.updraft.core.screen.UiWindow
import dev.updraft.core.screen.WindowType

/** Whether a gesture may touch down at, pass through or lift at a point. */
sealed interface Landing {
    data object Ok : Landing

    /** [why]: `outside` (not on the display), `protected` (a protected surface is there), `secure` (the OS says the window is secure), `obscured` (another window is on top). */
    data class Refused(val why: String) : Landing
}

/**
 * Updraft's own ink layer (A9): full screen, in the window list, passes every touch. The one window the hit-test and the reader may look
 * through, and only when it is unmistakably ours: the id Updraft was given when it added the window, Updraft's own package (the OS vouches
 * for it) and the accessibility-overlay type that no application window has. Both the hit-test and the screen reader use this one test, so
 * they cannot disagree about it.
 */
object InkLayer {
    fun isInk(w: UiWindow, ignored: Set<Int>, ownPackage: String): Boolean =
        w.id in ignored && w.pkg == ownPackage && w.type == WindowType.ACCESSIBILITY_OVERLAY
}

/**
 * The gesture hit-test of docs/NATIVE-APPS-SPEC.md 6.6 rule 5, against the live window list by layer. For every point the topmost window
 * must be the token's own window; any other window there (an overlay, a dialog, the keyboard, a heads-up notification) is `obscured`;
 * a protected surface or a secure window anywhere under the point, topmost or not, is refused (A3: no gesture may end inside one).
 *
 * [ignored] holds window ids of Updraft's own non-touchable ink layer (A9): it is full screen and in the window list, but passes touches.
 * Only a window of Updraft's own package can be ignored.
 */
object HitTest {
    fun points(x1: Int, y1: Int, x2: Int = x1, y2: Int = y1): List<Pair<Int, Int>> =
        if (x1 == x2 && y1 == y2) listOf(x1 to y1) else listOf(x1 to y1, (x1 + x2) / 2 to (y1 + y2) / 2, x2 to y2)

    fun check(
        points: List<Pair<Int, Int>>,
        windows: List<UiWindow>,
        windowId: Int,
        display: Rect,
        world: DeviceWorld,
        ignored: Set<Int> = emptySet(),
    ): Landing {
        // The ink layer is the only window that may be looked through, and only when it is unmistakably Updraft's own: the id Updraft
        // was given for it, Updraft's package (the OS vouches for it) and the accessibility-overlay type no other app's window can have.
        val live = windows.filter { w -> !w.bounds.isEmpty && !InkLayer.isInk(w, ignored, world.registry.ownPackage) }
        val own = live.firstOrNull { it.id == windowId } ?: return Landing.Refused("obscured")
        for ((x, y) in points) {
            if (!display.contains(x, y)) return Landing.Refused("outside")
            val here = live.filter { it.bounds.contains(x, y) }
            for (w in here) {
                if (w.secure) return Landing.Refused("secure")
                if (ProtectedSurfaces.reason(w, w.root, world) != null) return Landing.Refused("protected")
            }
            val top = here.maxWithOrNull(compareBy<UiWindow> { it.layer }.thenBy { if (it.id == own.id) 0 else 1 }) ?: return Landing.Refused("obscured")
            if (top.id != own.id) return Landing.Refused("obscured")
        }
        return Landing.Ok
    }
}
