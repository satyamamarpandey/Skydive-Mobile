package dev.updraft.core.act

import dev.updraft.core.screen.FakeScreenState
import dev.updraft.core.screen.FakeUiNode
import dev.updraft.core.screen.FakeUiWindow
import dev.updraft.core.screen.FakeUiWindows
import dev.updraft.core.screen.NodeFlags
import dev.updraft.core.screen.RecordedScreen
import dev.updraft.core.screen.Rect
import dev.updraft.core.screen.UiNode
import dev.updraft.core.screen.WindowType

/** Screens built in code (the recorded ones cannot say "the same app, another window"). Every node writes into [log]. */
class ActScreens(val log: ActionLog) {
    fun node(
        cls: String = "android.widget.Button", t: String? = null, b: Rect, f: NodeFlags = NodeFlags(clickable = true), pkg: String? = "com.example.chat", wid: Int = 1,
        id: String? = null, k: List<UiNode> = emptyList(), d: String? = null,
    ) = FakeUiNode(pkg, cls, id, t, d, null, null, null, b, f, 0, wid, null, k, log)

    fun window(
        id: Int, pkg: String?, root: UiNode?, layer: Int = 1, type: WindowType = WindowType.APPLICATION, bounds: Rect = Rect(0, 0, 1080, 2400),
        active: Boolean = true, secure: Boolean = false,
    ) = FakeUiWindow(id, type, layer, pkg, bounds, active, secure, root)

    fun screen(id: String, vararg w: FakeUiWindow, state: FakeScreenState = FakeScreenState()) = RecordedScreen(id, "", FakeUiWindows(w.toList()), state, log)

    /** The chat app: one window holding a button "Attach" and a field "Message" (focus on [focusField]). */
    fun chat(id: String, wid: Int = 1, attach: Rect = Rect(20, 2080, 140, 2200), focusField: Boolean = true, extra: List<FakeUiWindow> = emptyList(), pkg: String = "com.example.chat"): RecordedScreen {
        val kids = listOf(
            node(t = "Attach", b = attach, wid = wid, pkg = pkg, id = "$pkg:id/attach"),
            node("android.widget.EditText", t = "Message", b = Rect(160, 2080, 800, 2200), f = NodeFlags(editable = true, focused = focusField), wid = wid, pkg = pkg, id = "$pkg:id/entry"),
            node("android.widget.EditText", t = "Search", b = Rect(160, 300, 800, 420), f = NodeFlags(editable = true, focused = !focusField), wid = wid, pkg = pkg, id = "$pkg:id/search"),
        )
        val root = node("android.widget.FrameLayout", b = Rect(0, 0, 1080, 2400), f = NodeFlags(), k = kids, wid = wid, pkg = pkg)
        return screen(id, window(wid, pkg, root), *extra.toTypedArray())
    }
}
