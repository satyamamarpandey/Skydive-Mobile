package dev.updraft.core.screen

import dev.updraft.core.driver.Screen
import dev.updraft.core.policy.DeviceWorld

/** Test support: build one node, one window, one reader in a line. */
object T {
    const val CHAT = "com.example.chat"
    val FULL = Rect(0, 0, 1080, 2400)

    fun n(
        cls: String = "android.view.View", t: String? = null, d: String? = null, h: String? = null, id: String? = null,
        b: Rect = Rect(0, 100, 1080, 200), f: NodeFlags = NodeFlags(), k: List<UiNode> = emptyList(), pkg: String? = CHAT,
        inType: Int = 0, ime: Int? = null, tt: String? = null, pane: String? = null, wid: Int = 1,
    ): FakeUiNode = FakeUiNode(pkg, cls, id, t, d, h, tt, pane, b, f, inType, wid, ime, k)

    fun btn(name: String, b: Rect = Rect(0, 100, 1080, 200), id: String? = null, pkg: String? = CHAT, f: NodeFlags = NodeFlags(clickable = true)) =
        n("android.widget.Button", t = name, b = b, id = id, f = f, pkg = pkg)

    fun text(s: String, b: Rect = Rect(0, 300, 1080, 400), pkg: String? = CHAT) = n("android.widget.TextView", t = s, b = b, pkg = pkg)

    fun root(vararg kids: UiNode, pkg: String? = CHAT): FakeUiNode = n("android.widget.FrameLayout", b = FULL, k = kids.toList(), pkg = pkg)

    fun window(
        root: UiNode, pkg: String? = CHAT, id: Int = 1, type: WindowType = WindowType.APPLICATION, layer: Int = 1, active: Boolean = true,
        secure: Boolean = false, bounds: Rect = FULL,
    ) = FakeUiWindow(id, type, layer, pkg, bounds, active, secure, root)

    fun windows(vararg w: FakeUiWindow) = FakeUiWindows(w.toList())

    fun reader(
        w: FakeUiWindows, world: DeviceWorld? = ScreenFx.world, state: ScreenState = ScreenState.Awake, budget: ReaderBudget = ReaderBudget(cacheMillis = 0),
        nanos: () -> Long = System::nanoTime,
    ) = ScreenReader(w, { world }, state, NodeLabeller(), budget, nanos = nanos)

    /** Reads a one-window screen of the chat app whose root holds [kids]. */
    fun read(vararg kids: UiNode, budget: ReaderBudget = ReaderBudget(cacheMillis = 0)): Screen =
        reader(windows(window(root(*kids))), budget = budget).read().screen

    fun names(s: Screen): List<String> = s.elements.map { it.name }
}
