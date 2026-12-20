package dev.updraft.core.act

import dev.updraft.core.driver.ImageReason
import dev.updraft.core.driver.Screen
import dev.updraft.core.driver.ScreenKind
import dev.updraft.core.overlay.LabelSession

/**
 * When the planner asks for a frame by itself (docs/NATIVE-APPS-SPEC.md 4.12): the element table is the rule and a frame the exception. A frame is
 * asked for when the table has fewer than [MIN_NAMED] named actionable rows, when more than 40% of the window is covered by nameless rows (a
 * canvas, a game, an inaccessible web view), or when the task is a Guide question. (The model's `look` and a photo screen are asked for by the loop
 * itself.) Whether a frame is then taken is [DeviceSurface.image]'s decision alone; this only says whether to ask.
 */
object FramePolicy {
    const val MIN_NAMED = 3
    const val NAMELESS_SHARE = 0.40

    fun autoReason(screen: Screen, guide: Boolean): ImageReason? {
        if (screen.kind != ScreenKind.PHONE) return null
        if (guide) return ImageReason.GUIDE_QUESTION
        // Nothing to look at when the app may not be read: the surface would refuse anyway, and a refusal is not an excuse to ask again.
        if (screen.blocked || screen.redacted || screen.credential) return null
        val named = screen.elements.count { LabelSession.actionable(it) && it.name.isNotBlank() }
        if (named < MIN_NAMED) return ImageReason.SPARSE_TABLE
        val area = screen.width * screen.height
        if (area <= 0.0) return null
        val nameless = screen.elements.filter { it.name.isBlank() }.sumOf { (it.w ?: 0.0).coerceAtLeast(0.0) * (it.h ?: 0.0).coerceAtLeast(0.0) }
        return if (nameless / area > NAMELESS_SHARE) ImageReason.SPARSE_TABLE else null
    }
}
