package dev.updraft.android.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.updraft.core.act.ActableNode
import dev.updraft.core.act.Ancestor
import dev.updraft.core.act.NodeAction
import dev.updraft.core.screen.NodeFlags
import dev.updraft.core.screen.NodeLabeller
import dev.updraft.core.screen.Rect
import dev.updraft.core.screen.UiNode
import dev.updraft.core.screen.UiWindow
import dev.updraft.core.screen.UiWindows
import dev.updraft.core.screen.WindowType

/**
 * An `AccessibilityNodeInfo`: the read side (docs/NATIVE-APPS-SPEC.md 11), and the acting side as [ActableNode] whose [perform] goes through
 * `NodeActuator` of `ActionExecutor.kt`, the only place a node action is made. Only `AccessibilityHands` of the core calls it. A password node's text is never asked for from the OS (invariant A4), whether the
 * node says so itself or only through its input type. Children are fetched once and kept, so the node objects the reader keeps in
 * its side map are the same objects it walked.
 */
class AndroidUiNode(private val node: AccessibilityNodeInfo) : ActableNode {
    private val passwordNode: Boolean = node.isPassword || NodeLabeller.isPasswordInputType(node.inputType)

    override val pkg: String? get() = node.packageName?.toString()
    override val className: String get() = node.className?.toString() ?: ""
    override val viewId: String? get() = node.viewIdResourceName
    override val text: String? get() = if (passwordNode) null else node.text?.toString()
    override val desc: String? get() = node.contentDescription?.toString()
    override val hint: String? get() = node.hintText?.toString()
    override val tooltip: String? get() = node.tooltipText?.toString()
    override val paneTitle: String? get() = node.paneTitle?.toString()
    override val bounds: Rect
        get() {
            val r = android.graphics.Rect()
            node.getBoundsInScreen(r)
            return Rect(r.left, r.top, r.right, r.bottom)
        }
    @Suppress("DEPRECATION") // isChecked: the tri-state getter is API 36 only and minSdk is 31
    override val flags: NodeFlags
        get() = NodeFlags(
            visible = node.isVisibleToUser,
            enabled = node.isEnabled,
            clickable = node.isClickable,
            longClickable = node.isLongClickable,
            editable = node.isEditable,
            checkable = node.isCheckable,
            checked = node.isChecked,
            scrollable = node.isScrollable,
            focused = node.isFocused,
            selected = node.isSelected,
            password = passwordNode,
            showingHint = node.isShowingHintText,
            listItem = node.collectionItemInfo != null,
            collection = node.collectionInfo != null,
            range = node.rangeInfo != null,
        )
    override val inputType: Int get() = node.inputType
    override val windowId: Int get() = node.windowId

    /** The range of a slider (`rangeInfo`): what `set` maps a percentage onto. */
    override val rangeInfo: dev.updraft.core.screen.RangeInfo? get() = node.rangeInfo?.let { dev.updraft.core.screen.RangeInfo(it.min, it.max, it.current) }

    /** The framework does not expose the IME action of a field in the tree. A phone that does is a device finding (checklist). */
    override val imeAction: Int? get() = null

    override val children: List<UiNode> by lazy {
        val out = ArrayList<UiNode>(node.childCount)
        for (i in 0 until node.childCount) node.getChild(i)?.let { out.add(AndroidUiNode(it)) }
        out
    }

    override fun refresh(): Boolean = node.refresh()

    override fun perform(action: NodeAction, arg: String?): Boolean = NodeActuator.perform(node, action, arg)

    override fun selfOrAncestor(kind: Ancestor): ActableNode? {
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && depth++ < MAX_ANCESTORS) {
            val has = when (kind) {
                Ancestor.CLICKABLE -> n.isClickable
                Ancestor.LONG_CLICKABLE -> n.isLongClickable
                Ancestor.SCROLLABLE -> n.isScrollable
            }
            if (has) return if (n === node) this else AndroidUiNode(n)
            n = n.parent
        }
        return null
    }

    private companion object {
        const val MAX_ANCESTORS = 12
    }
}

/** One window of the display. The package and the root are fetched when asked for, because each is a call to the OS. */
class AndroidUiWindow(private val info: AccessibilityWindowInfo, private val secureProbe: (Int) -> Boolean) : UiWindow {
    override val id: Int get() = info.id
    override val type: WindowType
        get() = when (info.type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> WindowType.APPLICATION
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> WindowType.INPUT_METHOD
            AccessibilityWindowInfo.TYPE_SYSTEM -> WindowType.SYSTEM
            AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> WindowType.ACCESSIBILITY_OVERLAY
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> WindowType.SPLIT_SCREEN_DIVIDER
            else -> WindowType.OTHER
        }
    override val layer: Int get() = info.layer
    override val root: UiNode? by lazy { info.root?.let { AndroidUiNode(it) } }
    override val pkg: String? by lazy { root?.pkg }
    override val bounds: Rect
        get() {
            val r = android.graphics.Rect()
            info.getBoundsInScreen(r)
            return Rect(r.left, r.top, r.right, r.bottom)
        }
    override val active: Boolean get() = info.isActive
    override val title: String? get() = info.title?.toString()

    /** `FLAG_SECURE` is not in the window info. The probe says what is known (a refused screenshot, phase A12); until then it is false. */
    override val secure: Boolean get() = secureProbe(info.id)
}

/** The windows of the default display and the root of the active one, from the running service. */
class AndroidUiWindows(
    private val service: AccessibilityService,
    private val size: () -> Pair<Int, Int>,
    private val secureProbe: (Int) -> Boolean = { false },
) : UiWindows {
    override fun windows(): List<UiWindow> = service.windows.map { AndroidUiWindow(it, secureProbe) }

    override fun activeRoot(): UiNode? = service.rootInActiveWindow?.let { AndroidUiNode(it) }

    override fun displaySize(): Pair<Int, Int> = size()
}
