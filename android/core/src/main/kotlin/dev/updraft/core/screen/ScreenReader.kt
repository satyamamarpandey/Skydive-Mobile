package dev.updraft.core.screen

import dev.updraft.core.act.InkLayer
import dev.updraft.core.agent.signature
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.NameMatch
import dev.updraft.core.commands.NameResolver
import dev.updraft.core.driver.Eyes
import dev.updraft.core.driver.Fidelity
import dev.updraft.core.driver.FrontApp
import dev.updraft.core.driver.Observation
import dev.updraft.core.driver.Screen
import dev.updraft.core.driver.ScreenKind
import dev.updraft.core.driver.Target
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.policy.HOME
import dev.updraft.core.prompt.formatElements
import dev.updraft.core.text.fold
import dev.updraft.core.text.isTruthy
import java.util.IdentityHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The limits of one read (docs/NATIVE-APPS-SPEC.md 4.2 and 6.7). When one is hit the screen is marked `truncated`. */
data class ReaderBudget(
    val maxNodes: Int = 1500,
    val maxMillis: Long = 50,
    val maxRows: Int = 120,
    val maxChars: Int = 8000,
    val nameCut: Int = 80,
    /** How long a table built ahead of a command may be handed out again, when no event said the screen changed. */
    val cacheMillis: Long = 250,
)

/** One finished read: the raw [screen], the live node of every row (never leaves the service) and what it was built from. */
class ReaderSnapshot internal constructor(
    val screen: Screen,
    private val nodes: Map<Int, UiNode>,
    val windowId: Int,
    val pkg: String?,
    val builtAtMs: Long,
    internal val world: DeviceWorld?,
    internal val generation: Int,
    /** How many nodes the walk looked at. */
    val visited: Int,
    /** Why nothing was read (the table is empty on purpose), or null when the screen was parsed. */
    val unread: Unread? = null,
) {
    fun node(id: Int): UiNode? = nodes[id]
}

/**
 * Why a screen was not parsed. The hands do nothing but `press home` on an unread screen: a command that names no row (a key, typed text for
 * "the focused field") would otherwise land on something nobody looked at (A3, A4).
 */
enum class Unread { ASLEEP, NO_WINDOW, NO_WORLD, PROTECTED, NOT_PERMITTED }

/**
 * Node tree to element table (docs/NATIVE-APPS-SPEC.md 4.2, 4.3), the [Eyes] of an Android driver (`AccessibilityEyes`).
 *
 * It reads only the root of the active window, and only when the app in front is the launcher or an enabled app that is not a protected
 * surface; for anything else the screen holds no rows and nothing is parsed (6.6 rule 7, A3). It never reads a password field's text
 * (A4); a screen with a password field, or a window the OS reports as secure, is a credential screen whose names and values are hidden
 * (6.2). It never takes a frame. Other windows are read for geometry and ownership only: a row under another app's window, an overlay
 * or the keyboard is marked `covered`.
 *
 * A row is `{id role name x y w h app ...}`; `app` is the id the gate knows (`home` for the launcher, else the package). All text
 * goes through `displayText` and is cut to 80 characters before it is a name. Ids are 1, 2, 3 ... in table order and stable only
 * within one snapshot: [resolve] finds a row again by its signature, never by its id alone.
 */
class ScreenReader(
    private val windows: UiWindows,
    private val world: () -> DeviceWorld?,
    private val state: ScreenState = ScreenState.Awake,
    private val labeller: NodeLabeller = NodeLabeller(),
    private val budget: ReaderBudget = ReaderBudget(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nanos: () -> Long = System::nanoTime,
    private val millis: () -> Long = System::currentTimeMillis,
    /** Window ids of Updraft's own ink layer (A9). It is full screen and passes every touch, so it never covers a row (see [InkLayer]). */
    private val inkWindows: () -> Set<Int> = { emptySet() },
) : Eyes {
    override val fidelity: Fidelity get() = Fidelity.TREE

    @Volatile private var generation = 0

    @Volatile private var cached: ReaderSnapshot? = null

    /** The last snapshot built, for the Actor that wants the node behind a row it was told about. */
    val last: ReaderSnapshot? get() = cached

    /** An accessibility event said the screen may have changed (a hint only: never the authority for the front app). */
    fun invalidate() {
        generation++
        cached = null
    }

    override suspend fun observe(): Observation = Observation(snapshot().screen)

    /** A fresh table, or the one built a moment ago when nothing says it changed and the same window is still in front. */
    suspend fun snapshot(): ReaderSnapshot {
        val c = cached
        if (c != null && usable(c)) return c
        return withContext(dispatcher) { read() }
    }

    private fun usable(c: ReaderSnapshot): Boolean {
        if (budget.cacheMillis <= 0 || c.generation != generation || c.world !== world()) return false
        if (millis() - c.builtAtMs > budget.cacheMillis) return false
        val root = if (state.awake && !state.locked) windows.activeRoot() else null
        return root != null && root.pkg == c.pkg && root.windowId == c.windowId
    }

    /** Builds the table now, on the calling thread. */
    fun read(): ReaderSnapshot = build().also { cached = it }

    private fun build(): ReaderSnapshot {
        val w = world()
        val gen = generation
        val started = nanos()
        val at = millis()
        val (dw, dh) = windows.displaySize()
        fun blank(appId: String, app: String, pkg: String?, win: Int, why: Unread) = ReaderSnapshot(
            Screen(ScreenKind.PHONE, dw.toDouble(), dh.toDouble(), app, appId, emptyList()), emptyMap(), win, pkg, at, w, gen, 0, why,
        )
        if (!state.awake || state.locked) return blank("", "", null, -1, Unread.ASLEEP)
        val root = windows.activeRoot() ?: return blank("", "", null, -1, Unread.NO_WINDOW)
        val pkg = root.pkg?.takeIf { it.isNotBlank() } ?: return blank("", "", null, root.windowId, Unread.NO_WINDOW)
        if (w == null) return blank(pkg, pkg, pkg, root.windowId, Unread.NO_WORLD)
        val appId = w.appIdOf(pkg)
        val label = w.registry.label(appId)
        val all = windows.windows()
        val win = all.firstOrNull { it.id == root.windowId }
        // Protected surfaces and apps that are not permitted are never parsed (A3, 6.6 rule 7).
        val protectedReason = if (win != null) ProtectedSurfaces.reason(win, root, w) else if (w.isProtected(pkg)) ProtectedReason.PACKAGE else null
        if (protectedReason != null) return blank(appId, label, pkg, root.windowId, Unread.PROTECTED)
        if (appId != HOME && !w.permitted(pkg)) return blank(appId, label, pkg, root.windowId, Unread.NOT_PERMITTED)

        val display = Rect(0, 0, dw, dh)
        val ink = inkWindows()
        val own = w.registry.ownPackage
        val above = all.filter { o ->
            win != null && o.id != win.id && o.layer >= win.layer && o.type != WindowType.SPLIT_SCREEN_DIVIDER && !o.bounds.isEmpty &&
                !InkLayer.isInk(o, ink, own)
        }.map { it.bounds }
        val walk = Walk(root, pkg, display, started)
        walk.run()
        // A pop-up window of the same app that is on top of it, such as the text toolbar (Cut, Copy, Paste) that appears over a field with text selected, is
        // part of the app's screen (docs/PHONE-COVERAGE-SPEC.md 5.7, phase C6b). Only a window that is an application window, whose root the OS says is this
        // package, above the active one, not secure and not a protected surface; nodes of any other package inside it are skipped like everywhere. A window of
        // another package stays geometry only, whatever title it claims. Its rows carry their own `windowId`, and a token made for one window does not act in the other.
        val extras = if (win == null || appId == HOME) emptyList() else all.filter { o ->
            o.id != win.id && !o.active && o.type == WindowType.APPLICATION && o.pkg == pkg && o.layer > win.layer && !o.bounds.isEmpty && !o.secure &&
                o.root != null && o.root?.pkg == pkg && !InkLayer.isInk(o, ink, own) && ProtectedSurfaces.reason(o, o.root, w) == null
        }.sortedBy { it.layer }.take(MAX_SUBWINDOWS)
        val extraWalks = extras.map { o -> Walk(o.root!!, pkg, display, started).also { it.run() } }
        val aboveByWindow = HashMap<Int, List<Rect>>()
        aboveByWindow[root.windowId] = above
        for (o in extras) aboveByWindow[o.root!!.windowId] = all.filter { x ->
            x.id != o.id && x.layer >= o.layer && x.type != WindowType.SPLIT_SCREEN_DIVIDER && !x.bounds.isEmpty && !InkLayer.isInk(x, ink, own)
        }.map { it.bounds }
        val secureWindow = win?.secure == true
        val credential = appId != HOME && (walk.sawPassword || secureWindow || extraWalks.any { it.sawPassword })
        val rows = if (appId == HOME) launcherRows(walk.cands, w) else walk.cands + extraWalks.flatMap { it.cands }
        // The title of a dialog is text of the app. It rides on every row inside the dialog, also on a plain "OK" that keeps its name when
        // reading is off, so without `read` it is withheld from the table altogether (its risk words are already in the row's `risk`).
        val readable = appId == HOME || w.canRead(appId)
        val ordered = order(rows)
        val nodes = HashMap<Int, UiNode>()
        val elements = ArrayList<Element>()
        var chars = 0
        var capped = false
        for (c in ordered) {
            if (elements.size >= budget.maxRows) { capped = true; break }
            val id = elements.size + 1
            val el = element(id, c, appId, credential, aboveByWindow[c.node.windowId] ?: above, readable)
            val len = formatElements(listOf(el)).length + 1
            if (chars + len > budget.maxChars) { capped = true; break }
            chars += len
            elements.add(el)
            nodes[id] = c.node
        }
        val screen = Screen(
            ScreenKind.PHONE, dw.toDouble(), dh.toDouble(), label, appId, elements,
            credential = credential, truncated = walk.truncated || capped || extraWalks.any { it.truncated },
        )
        return ReaderSnapshot(screen, nodes, root.windowId, pkg, at, w, gen, walk.visited)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // the walk
    // ---------------------------------------------------------------------------------------------------------------

    private class Cand(
        val node: UiNode,
        val rect: Rect,
        val role: String,
        val name: String,
        val value: String,
        val actionable: Boolean,
        val merged: Boolean,
        val web: Boolean,
        val dialog: String,
        val labels: Labels,
        val idName: String,
        val opens: String? = null,
    )

    private class Item(val node: UiNode, val web: Boolean, val dialog: String, val inDialog: Boolean)

    private inner class Walk(val root: UiNode, val pkg: String, val display: Rect, val started: Long) {
        val cands = ArrayList<Cand>()
        val consumed: MutableMap<UiNode, Boolean> = IdentityHashMap()
        var visited = 0
        private var ticks = 0
        var truncated = false
        var sawPassword = false

        private fun overBudget(): Boolean {
            if (visited >= budget.maxNodes) return true
            // Reading the clock for every node would cost more than it saves.
            return (ticks++ and 15) == 0 && (nanos() - started) / 1_000_000 >= budget.maxMillis
        }

        fun run() {
            val queue = ArrayDeque<Item>()
            queue.add(Item(root, web = false, dialog = "", inDialog = false))
            while (queue.isNotEmpty()) {
                if (overBudget()) { truncated = true; return }
                val item = queue.removeFirst()
                val n = item.node
                visited++
                if (n.pkg != pkg) continue
                val f = n.flags
                if (!f.visible) continue
                val rect = n.bounds.clip(display)
                if (rect.isEmpty) continue
                val isPassword = f.password || NodeLabeller.isPasswordInputType(n.inputType)
                if (isPassword) sawPassword = true
                var web = item.web
                var dialog = item.dialog
                var inDialog = item.inDialog
                if (n.className.contains("WebView")) web = true
                if (!inDialog && isDialogContainer(n)) {
                    inDialog = true
                    dialog = dialogTitle(n)
                }
                if (n in consumed) {
                    for (c in n.children) queue.add(Item(c, web, dialog, inDialog))
                    continue
                }
                consider(n, rect, web, dialog, f, isPassword)
                for (c in n.children) queue.add(Item(c, web, dialog, inDialog))
            }
        }

        private fun isDialogContainer(n: UiNode): Boolean =
            n.className.contains("Dialog") || n.className.contains("AlertController") || !n.paneTitle.isNullOrBlank()

        private fun dialogTitle(n: UiNode): String {
            n.paneTitle?.let { t -> displayText(t).let { if (it.isNotEmpty()) return cut(it) } }
            var left = 40
            val stack = ArrayDeque<UiNode>()
            stack.addAll(n.children.asReversed())
            while (stack.isNotEmpty() && left-- > 0) {
                val c = stack.removeLast()
                if (!c.flags.visible) continue
                if (!c.flags.actionable) textOf(c, false)?.let { return it }
                stack.addAll(c.children.asReversed())
            }
            return ""
        }

        private fun consider(n: UiNode, rect: Rect, web: Boolean, dialog: String, f: NodeFlags, isPassword: Boolean) {
            val name0 = nameOf(n, f, isPassword)
            val value = if (f.editable && !isPassword && !f.showingHint) cut(displayText(n.text ?: ""), 200) else ""
            var name = name0
            var merged = false
            if (name.isEmpty() && f.clickable && !f.editable) {
                val joined = gather(n)
                if (joined.isNotEmpty()) { name = cut(joined); merged = true }
            }
            val actionable = f.actionable
            if (!actionable && name.isEmpty()) return
            val role = roleOf(n, f, web, isPassword)
            val idName = idTail(n.viewId)
            val facts = RowFacts(
                pkg = pkg, role = role, name = name, idName = idName, value = value, editable = f.editable, password = isPassword,
                inputType = n.inputType, imeAction = n.imeAction, merged = merged, listItem = f.listItem, web = web, dialogText = dialog,
                actionable = actionable,
            )
            val labels = if (actionable) labeller.label(facts) else Labels(labeller.secure(facts), null, null, labeller.sens(facts))
            cands.add(Cand(n, rect, role, name, value, actionable, merged, web, dialog, labels, idName))
        }

        /** The joined text of the non-actionable descendants, in tree order. They are consumed: they get no row of their own. */
        private fun gather(n: UiNode): String {
            val parts = ArrayList<String>()
            val stack = ArrayDeque<UiNode>()
            stack.addAll(n.children.asReversed())
            while (stack.isNotEmpty()) {
                val c = stack.removeLast()
                visited++
                if (visited > budget.maxNodes) { truncated = true; break }
                if (c.pkg != pkg || !c.flags.visible || c.bounds.clip(display).isEmpty) continue
                if (c.flags.actionable) continue
                consumed[c] = true
                val pw = c.flags.password || NodeLabeller.isPasswordInputType(c.inputType)
                if (pw) { sawPassword = true; continue }
                textOf(c, false)?.let { parts.add(it) }
                stack.addAll(c.children.asReversed())
            }
            return parts.joinToString(" ")
        }
    }

    private fun cut(s: String, n: Int = budget.nameCut): String {
        if (s.length <= n) return s
        var end = n
        if (Character.isHighSurrogate(s[end - 1])) end--
        return s.substring(0, end)
    }

    private fun displayText(s: String): String = dev.updraft.core.text.displayText(s)

    /** Content description, text, hint, tooltip, pane title (4.2 rule 5). An editable's text is its value and a password's text is never read. */
    private fun nameOf(n: UiNode, f: NodeFlags, isPassword: Boolean): String {
        val sources = if (f.editable || isPassword) listOf(n.desc, n.hint, n.tooltip, n.paneTitle) else listOf(n.desc, n.text, n.hint, n.tooltip, n.paneTitle)
        for (s in sources) {
            if (s == null) continue
            val t = displayText(s)
            if (t.isNotEmpty()) return cut(t)
        }
        return ""
    }

    private fun textOf(n: UiNode, password: Boolean): String? {
        if (password) return null
        val sources = listOf(n.desc, n.text, n.hint)
        for (s in sources) {
            if (s == null) continue
            val t = displayText(s)
            if (t.isNotEmpty()) return cut(t)
        }
        return null
    }

    private fun idTail(viewId: String?): String {
        if (viewId.isNullOrEmpty()) return ""
        val tail = viewId.substringAfterLast('/').substringAfterLast(':')
        return cut(displayText(tail), 60)
    }

    private fun roleOf(n: UiNode, f: NodeFlags, web: Boolean, isPassword: Boolean): String {
        val c = n.className
        return when {
            f.editable || isPassword || c.contains("EditText") || c.contains("AutoCompleteTextView") -> "textfield"
            c.contains("WebView") -> "web"
            c.contains("Switch") || c.contains("ToggleButton") -> "switch"
            c.contains("CheckBox") || c.contains("CheckedTextView") && f.checkable -> "checkbox"
            c.contains("RadioButton") -> "radio"
            c.contains("SeekBar") || c.contains("Slider") || f.range -> "slider"
            c.contains("Tab") && !c.contains("Table") && !c.contains("Tablet") && (f.clickable || f.selected) -> "tab"
            f.collection || c.contains("RecyclerView") || c.contains("ListView") || c.contains("GridView") -> "list"
            f.checkable -> "checkbox"
            web && f.clickable && !c.contains("Button") && !c.contains("Image") -> "link"
            c.contains("Button") -> "button"
            c.contains("ImageView") -> if (f.clickable || f.longClickable) "button" else "image"
            f.clickable || f.longClickable -> "button"
            c.contains("Text") || n.text != null -> "text"
            else -> "other"
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // order, rows, launcher
    // ---------------------------------------------------------------------------------------------------------------

    /** Actionable rows in reading order first, then text rows (4.2). Reading order is top to bottom, then left to right (right to left on an RTL screen). */
    private fun order(rows: List<Cand>): List<Cand> {
        val rtl = isRtl(rows)
        val cmp = Comparator<Cand> { a, b ->
            val t = a.rect.top.compareTo(b.rect.top)
            if (t != 0) t else if (rtl) b.rect.right.compareTo(a.rect.right) else a.rect.left.compareTo(b.rect.left)
        }
        val (act, rest) = rows.partition { it.actionable }
        return act.sortedWith(cmp) + rest.sortedWith(cmp)
    }

    private fun isRtl(rows: List<Cand>): Boolean {
        var rtl = 0
        var letters = 0
        for (c in rows) {
            var i = 0
            while (i < c.name.length) {
                val cp = c.name.codePointAt(i)
                i += Character.charCount(cp)
                if (!Character.isLetter(cp)) continue
                letters++
                if (cp in 0x590..0x6FF || cp in 0x750..0x77F || cp in 0xFB1D..0xFDFF || cp in 0xFE70..0xFEFF) rtl++
            }
        }
        return letters > 0 && rtl * 2 > letters
    }

    /**
     * The launcher shows only the icons of apps that are on (6.2). Everything else on it, widgets, the search bar, folder names, the
     * icons of apps that are off, is withheld. An icon is found by its label, and only when exactly one enabled app has that label.
     */
    private fun launcherRows(all: List<Cand>, w: DeviceWorld): List<Cand> {
        val byLabel = w.enabledByLabel()
        val seen = HashSet<String>()
        val out = ArrayList<Cand>()
        for (c in all) {
            if (c.name.isEmpty()) continue
            val key = fold(c.name)
            val pkg = byLabel[key] ?: byLabel[fold(c.name.substringBefore(','))] ?: continue
            if (!seen.add(pkg)) continue
            out.add(
                Cand(c.node, c.rect, "button", w.registry.label(pkg), "", true, false, false, "", Labels(false, null, null, false), "", pkg),
            )
        }
        return out
    }

    private fun element(id: Int, c: Cand, appId: String, credential: Boolean, above: List<Rect>, readable: Boolean): Element {
        val hide = credential
        val obj: JsonObject = buildJsonObject {
            put("id", id)
            put("role", c.role)
            put("name", if (hide) HIDDEN else c.name)
            put("x", c.rect.left)
            put("y", c.rect.top)
            put("w", c.rect.width)
            put("h", c.rect.height)
            put("app", appId)
            if (c.value.isNotEmpty() && !hide) put("value", c.value)
            val f = c.node.flags
            if (f.checkable) put("checked", f.checked)
            if (f.focused) put("focused", true)
            if (!f.enabled) put("disabled", true)
            if (f.scrollable) put("scrollable", true)
            if (c.labels.secure) put("secure", true)
            if (c.dialog.isNotEmpty() && !hide && readable) put("dialog", c.dialog)
            c.labels.risk?.let { put("risk", it) }
            c.labels.enterRisk?.let { put("enterRisk", it) }
            if (c.labels.sens) put("sens", true)
            if (c.merged) put("merged", true)
            if (c.node.flags.listItem) put("listItem", true)
            if (c.role == "textfield" && NodeLabeller.isMultiLine(c.node.inputType)) put("multiline", true)
            if (c.web) put("web", true)
            if (c.idName.isNotEmpty()) put("idName", c.idName)
            put("windowId", c.node.windowId)
            c.opens?.let { put("opens", it) }
            if (above.any { it.contains(c.rect.centerX, c.rect.centerY) }) put("covered", true)
            if (hide) put("hidden", JsonPrimitive(true))
        }
        return Element(obj)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Eyes
    // ---------------------------------------------------------------------------------------------------------------

    /** Live and never cached: the package of the root of the active window, `home` for a launcher, Unknown when nothing may be said. */
    override fun frontApp(): FrontApp {
        if (!state.awake || state.locked) return FrontApp.Unknown
        val root = windows.activeRoot() ?: return FrontApp.Unknown
        val pkg = root.pkg?.takeIf { it.isNotBlank() } ?: return FrontApp.Unknown
        val w = world()
        return FrontApp.Known(if (w != null && w.isLauncher(pkg)) HOME else pkg)
    }

    /** The row, in a table built now, that a command points at: by its row (same signature, nearest), or by `tap "Name"`. Null when none or when more than one fits. */
    override fun resolve(cmd: Command): Target? = resolveIn(read(), cmd)

    /** [resolve] against a table that was already read, so the caller can keep the live node of the row it gets (phase A8). */
    fun resolveIn(snap: ReaderSnapshot, cmd: Command): Element? {
        val rows = snap.screen.elements
        val el = cmd.args.element
        if (el != null) return matchRow(el, rows)
        val name = cmd.args.target ?: return null
        // A name is matched only against what the model view shows. With `read` off a `sens` row has no name there, and if `tap "Name"`
        // could still find it the answer (ran, or "not matched") would tell a plan whether a hidden text is on the screen.
        val appId = snap.screen.appId
        val readable = appId == HOME || snap.world?.canRead(appId) == true
        // `read "Name"` names a line of text, so text rows may be found by it; no other command can point at one (they are not controls).
        val textOk = cmd.verb == dev.updraft.core.commands.Verb.READ
        val candidates = rows.filter { (textOk || it.role != "text") && it.json["hidden"] == null && (readable || !it.json["sens"].isTruthy()) }
        return (NameResolver.resolve(name, candidates) as? NameMatch.Found)?.element
    }

    private fun matchRow(el: Element, rows: List<Element>): Element? {
        // A row the model was shown with its name hidden (read is off, 6.2) cannot be found by its name: it is found by what the model
        // view kept, its role and app and where it is. The live row it finds is the raw one, with its real name and risk, which is what
        // the gate judges and the token is made of; the model never sees it.
        if (el.json["hidden"].isTruthy()) {
            val at = rows.filter { it.role == el.role && it.json["app"] == el.json["app"] && it.json["hidden"] == null && dist(it, el) < 4 }
            return at.singleOrNull()
        }
        val sig = signature(el)
        val same = rows.filter { signature(it) == sig }
        if (same.isEmpty()) return null
        if (same.size == 1) return same[0]
        val sameId = same.firstOrNull { it.id == el.id }
        if (sameId != null && near(sameId, el)) return sameId
        return same.minByOrNull { dist(it, el) }?.takeIf { s -> same.count { dist(it, el) == dist(s, el) } == 1 }
    }

    private fun dist(a: Element, b: Element): Double {
        val ax = (a.x ?: 0.0) + (a.w ?: 0.0) / 2
        val ay = (a.y ?: 0.0) + (a.h ?: 0.0) / 2
        val bx = (b.x ?: 0.0) + (b.w ?: 0.0) / 2
        val by = (b.y ?: 0.0) + (b.h ?: 0.0) / 2
        return Math.abs(ax - bx) + Math.abs(ay - by)
    }

    private fun near(a: Element, b: Element): Boolean = dist(a, b) < 4

    /** The row of the field that has input focus now, or the focused row, or null. */
    override fun focused(): Target? = focusedIn(read())

    fun focusedIn(snap: ReaderSnapshot): Element? {
        val rows = snap.screen.elements
        return rows.firstOrNull { it.json["focused"] != null && it.role == "textfield" } ?: rows.firstOrNull { it.json["focused"] != null }
    }

    companion object {
        /** What a hidden row's name is (the same marker the model view uses when reading is off). */
        const val HIDDEN = "[hidden]"

        /** At most this many pop-up windows of the app in front are added to its table. */
        const val MAX_SUBWINDOWS = 3
    }
}

/** The name the spec uses for the Android driver's eyes. */
typealias AccessibilityEyes = ScreenReader
