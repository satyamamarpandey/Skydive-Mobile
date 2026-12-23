package dev.updraft.core.screen

import dev.updraft.core.act.Acted
import dev.updraft.core.act.ActableNode
import dev.updraft.core.act.ActionLog
import dev.updraft.core.act.Ancestor
import dev.updraft.core.act.NodeAction
import dev.updraft.core.policy.AndroidCategory
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.DevicePolicy
import dev.updraft.core.policy.DeviceRegistry
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.policy.InstalledApp
import dev.updraft.core.policy.SensitiveRules
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A node tree written as data (docs/NATIVE-APPS-SPEC.md 11): the fake of [UiNode] that the recorded-screen harness plays back. The
 * recorded files under `android/screens/` are synthetic, written by hand from the public layouts of AOSP apps; nobody's data is in them.
 *
 * Node: `{ "c": class, "id": view id, "t": text, "d": description, "h": hint, "tt": tooltip, "p": pane title, "b": [l,t,r,b],
 * "f": [flag names], "in": input type, "ime": action, "pkg": package, "k": [children] }`. A node takes the package of its window
 * unless it names one. Flags are the names of [NodeFlags] fields; `invisible` and `disabled` switch the two that default on.
 */
class FakeUiNode(
    override val pkg: String?,
    override val className: String,
    override val viewId: String?,
    override val text: String?,
    override val desc: String?,
    override val hint: String?,
    override val tooltip: String?,
    override val paneTitle: String?,
    override val bounds: Rect,
    override val flags: NodeFlags,
    override val inputType: Int,
    override val windowId: Int,
    override val imeAction: Int?,
    kids: List<UiNode> = emptyList(),
    /** Where the actions done on this node (and its whole tree) are written down: the fake of [ActableNode] (phase A8). */
    val log: ActionLog = ActionLog(),
    override val rangeInfo: RangeInfo? = null,
) : ActableNode {
    private val kidList = ArrayList(kids)
    override val children: List<UiNode> get() = kidList
    private var parentNode: FakeUiNode? = null

    init { for (k in kids) (k as? FakeUiNode)?.parentNode = this }

    /** What the "OS" answers to an action; a test sets it to make an action fail. */
    var allow: (NodeAction) -> Boolean = { true }

    override fun perform(action: NodeAction, arg: String?): Boolean {
        log.add(Acted.OnNode(this, action, arg))
        return allow(action)
    }

    override fun selfOrAncestor(kind: Ancestor): ActableNode? {
        var n: FakeUiNode? = this
        var depth = 0
        while (n != null && depth++ < 12) {
            val f = n.flags
            if (when (kind) { Ancestor.CLICKABLE -> f.clickable; Ancestor.LONG_CLICKABLE -> f.longClickable; Ancestor.SCROLLABLE -> f.scrollable }) return n
            n = n.parentNode
        }
        return null
    }

    /** The node is still there; a test sets it to simulate the OS saying the node is gone. */
    var alive = true
    var refreshes = 0
    override fun refresh(): Boolean { refreshes++; return alive }

    fun add(child: UiNode): FakeUiNode { kidList.add(child); (child as? FakeUiNode)?.parentNode = this; return this }

    fun copyWith(
        text: String? = this.text, bounds: Rect = this.bounds, flags: NodeFlags = this.flags, pkg: String? = this.pkg,
    ): FakeUiNode = FakeUiNode(pkg, className, viewId, text, desc, hint, tooltip, paneTitle, bounds, flags, inputType, windowId, imeAction, kidList.map { it }, log, rangeInfo)
}

class FakeUiWindow(
    override val id: Int,
    override val type: WindowType,
    override val layer: Int,
    override val pkg: String?,
    override val bounds: Rect,
    override val active: Boolean,
    override val secure: Boolean,
    override val root: UiNode?,
) : UiWindow

/** A list of windows that a test can change between two reads. */
class FakeUiWindows(
    var list: List<UiWindow>,
    var size: Pair<Int, Int> = 1080 to 2400,
) : UiWindows {
    var activeReads = 0
    var windowReads = 0
    override fun windows(): List<UiWindow> { windowReads++; return list }
    override fun activeRoot(): UiNode? { activeReads++; return list.firstOrNull { it.active }?.root }
    override fun displaySize(): Pair<Int, Int> = size
}

class FakeScreenState(override var awake: Boolean = true, override var locked: Boolean = false) : ScreenState

/** One recorded screen: the windows, the display and the device state it was recorded in. */
class RecordedScreen(val id: String, val description: String, val windows: FakeUiWindows, val state: FakeScreenState, val log: ActionLog = ActionLog())

object RecordedScreens {
    private val INPUT_FLAGS = setOf(
        "clickable", "longClickable", "editable", "checkable", "checked", "scrollable", "focused", "selected", "password", "showingHint",
        "listItem", "collection", "range",
    )

    fun parse(text: String, log: ActionLog = ActionLog()): RecordedScreen {
        val root = Json.parseToJsonElement(text).jsonObject
        val id = root.str("id") ?: error("a recorded screen has an id")
        val display = root["display"]?.jsonArray?.map { it.jsonPrimitive.intOrNull ?: error("display") } ?: listOf(1080, 2400)
        val wins = (root["windows"] as? JsonArray ?: JsonArray(emptyList())).map { window(it.jsonObject, log) }
        val device = root["device"] as? JsonObject
        return RecordedScreen(
            id, root.str("desc") ?: "", FakeUiWindows(wins, display[0] to display[1]),
            FakeScreenState(awake = device?.get("awake")?.jsonPrimitive?.booleanOrNull ?: true, locked = device?.get("locked")?.jsonPrimitive?.booleanOrNull ?: false),
            log,
        )
    }

    private fun window(o: JsonObject, log: ActionLog): FakeUiWindow {
        val wid = o["id"]!!.jsonPrimitive.int()
        val pkg = o.str("pkg")
        val b = rect(o["bounds"])
        val rootNode = (o["root"] as? JsonObject)?.let { node(it, pkg, wid, log) }
        return FakeUiWindow(
            wid, WindowType.of(o.str("type")), o["layer"]?.jsonPrimitive?.intOrNull ?: 0, pkg, b,
            o["active"]?.jsonPrimitive?.booleanOrNull ?: false, o["secure"]?.jsonPrimitive?.booleanOrNull ?: false, rootNode,
        )
    }

    private fun node(o: JsonObject, windowPkg: String?, wid: Int, log: ActionLog): FakeUiNode {
        val names = (o["f"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet() ?: emptySet()
        require(names.all { it in INPUT_FLAGS || it == "invisible" || it == "disabled" }) { "unknown flag in ${names - INPUT_FLAGS}" }
        val flags = NodeFlags(
            visible = "invisible" !in names, enabled = "disabled" !in names, clickable = "clickable" in names,
            longClickable = "longClickable" in names, editable = "editable" in names, checkable = "checkable" in names,
            checked = "checked" in names, scrollable = "scrollable" in names, focused = "focused" in names, selected = "selected" in names,
            password = "password" in names, showingHint = "showingHint" in names, listItem = "listItem" in names,
            collection = "collection" in names, range = "range" in names,
        )
        val pkg = o.str("pkg") ?: windowPkg
        val kids = (o["k"] as? JsonArray)?.map { node(it.jsonObject, pkg, wid, log) } ?: emptyList()
        return FakeUiNode(
            pkg, o.str("c") ?: "android.view.View", o.str("id"), o.str("t"), o.str("d"), o.str("h"), o.str("tt"), o.str("p"),
            rect(o["b"]), flags, o["in"]?.jsonPrimitive?.intOrNull ?: 0, wid, o["ime"]?.jsonPrimitive?.intOrNull, kids, log,
            (o["r"] as? JsonArray)?.map { it.jsonPrimitive.content.toFloat() }?.let { RangeInfo(it[0], it[1], it[2]) },
        )
    }

    private fun rect(e: JsonElement?): Rect {
        val a = (e as? JsonArray)?.map { it.jsonPrimitive.intOrNull ?: 0 } ?: return Rect(0, 0, 0, 0)
        return Rect(a[0], a[1], a[2], a[3])
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonPrimitive.int(): Int = intOrNull ?: error("not an integer: $content")

    // ---------- the world the recorded screens are read in ----------

    /**
     * `{ "own": pkg, "launchers": [pkg], "apps": [{ "pkg", "label", "category" }], "enabled": [pkg], "readOff": [pkg] }`. Enabled apps
     * are switched on as the panel would (a sensitive one with the device credential); `readOff` removes `read`.
     */
    fun world(text: String, rules: SensitiveRules = SensitiveRules.load(), userSensitive: Set<String> = emptySet()): DeviceWorld {
        val o = Json.parseToJsonElement(text).jsonObject
        val own = o["own"]!!.jsonPrimitive.content
        val apps = (o["apps"] as JsonArray).map {
            val a = it.jsonObject
            val cat = AndroidCategory.entries.firstOrNull { c -> c.id == a.str("category") } ?: AndroidCategory.UNDEFINED
            InstalledApp(a.str("pkg")!!, a.str("label")!!, cat)
        }
        val registry = DeviceRegistry(apps, rules, own, userSensitive)
        val policy = DevicePolicy(registry)
        var p = policy.reconcile(dev.updraft.core.policy.Permissions(), 1_000L)
        for (e in (o["enabled"] as? JsonArray) ?: JsonArray(emptyList())) p = policy.setApp(p, e.jsonPrimitive.content, true, credentialOk = true)
        for (e in (o["readOff"] as? JsonArray) ?: JsonArray(emptyList())) p = policy.setCap(p, e.jsonPrimitive.content, Cap.READ, false)
        val launchers = (o["launchers"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet() ?: emptySet()
        return DeviceWorld(registry, p, launchers)
    }
}
