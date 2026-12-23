package dev.updraft.core.screen

/**
 * The read side of the accessibility tree, and nothing more (docs/NATIVE-APPS-SPEC.md 11). `AndroidUiNode` (the app) wraps the real
 * `AccessibilityNodeInfo`; [RecordedScreens] builds fakes from JSON. Everything that reads a screen is written against this file,
 * so it runs on the JVM. There is deliberately no `perform` here: acting is phase A8 and lives in `ActionExecutor` only.
 */
data class Rect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = right <= left || bottom <= top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2

    fun intersects(o: Rect): Boolean = left < o.right && o.left < right && top < o.bottom && o.top < bottom

    fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom

    /** The part inside [o]; an empty rectangle when they do not meet. */
    fun clip(o: Rect): Rect =
        if (!intersects(o)) Rect(0, 0, 0, 0) else Rect(maxOf(left, o.left), maxOf(top, o.top), minOf(right, o.right), minOf(bottom, o.bottom))
}

/** The boolean properties of one node. Defaults are those of an ordinary visible, enabled, inert view. */
data class NodeFlags(
    val visible: Boolean = true,
    val enabled: Boolean = true,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val scrollable: Boolean = false,
    val focused: Boolean = false,
    val selected: Boolean = false,
    /** `isPassword`: the node never gives its text to anyone (spec 7.2 A4). */
    val password: Boolean = false,
    /** The text shown is the hint, not something typed. */
    val showingHint: Boolean = false,
    /** The node is a row or cell of a collection (`collectionItemInfo != null`). */
    val listItem: Boolean = false,
    /** The node is a collection (`collectionInfo != null`). */
    val collection: Boolean = false,
    /** A value with a range (`rangeInfo != null`): a slider. */
    val range: Boolean = false,
) {
    val actionable: Boolean get() = clickable || longClickable || editable || checkable || scrollable
}

/** The range of a node that has one (`RangeInfo`): a slider. */
data class RangeInfo(val min: Float, val max: Float, val current: Float)

/** One node. Every string is another app's text: untrusted. */
interface UiNode {
    val pkg: String?
    val className: String
    val viewId: String?
    val text: String?
    val desc: String?
    val hint: String?
    val tooltip: String?
    val paneTitle: String?
    val bounds: Rect
    val flags: NodeFlags

    /** `android.text.InputType` bits; 0 when the node is no field. */
    val inputType: Int
    val windowId: Int

    /** `EditorInfo.IME_ACTION_*` when the platform tells it, else null. The tree does not expose it on current releases. */
    val imeAction: Int?
    val children: List<UiNode>

    /** The range and the value of a slider (`rangeInfo`), or null when the node has none. */
    val rangeInfo: RangeInfo? get() = null

    /** Re-reads the node from the OS; false when it is gone or changed so that it cannot be trusted any more. */
    fun refresh(): Boolean
}

/** What kind of window it is (`AccessibilityWindowInfo.TYPE_*`). */
enum class WindowType(val id: String) {
    APPLICATION("application"), INPUT_METHOD("input_method"), SYSTEM("system"), ACCESSIBILITY_OVERLAY("accessibility_overlay"),
    SPLIT_SCREEN_DIVIDER("split_screen_divider"), OTHER("other"),
    ;

    companion object {
        fun of(id: String?): WindowType = entries.firstOrNull { it.id == id } ?: OTHER
    }
}

/** One window of the display: geometry and ownership, read for the table's `covered` mark and the protected-surface check. */
interface UiWindow {
    val id: Int
    val type: WindowType

    /** Higher is nearer the user. */
    val layer: Int
    val pkg: String?
    val bounds: Rect
    val active: Boolean

    /** The OS reports the window as secure (`FLAG_SECURE`), when it can tell. */
    val secure: Boolean
    val root: UiNode?

    /** The title the window's owner gave it (`AccessibilityWindowInfo.getTitle`); only a label, never a proof of who owns it. */
    val title: String? get() = null
}

interface UiWindows {
    fun windows(): List<UiWindow>

    /** The root of the window that has input focus, or null (nothing to read, or the OS would not say). */
    fun activeRoot(): UiNode?

    /** The size of the default display in physical pixels. */
    fun displaySize(): Pair<Int, Int>
}

/** Whether the phone is in a state where anything may be read or done (spec 7.2 A7). */
interface ScreenState {
    val awake: Boolean
    val locked: Boolean

    companion object {
        val Awake: ScreenState = object : ScreenState {
            override val awake = true
            override val locked = false
        }
    }
}
