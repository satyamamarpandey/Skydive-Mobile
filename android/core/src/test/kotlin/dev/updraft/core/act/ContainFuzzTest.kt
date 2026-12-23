package dev.updraft.core.act

import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.Scripted
import dev.updraft.core.agent.Settle
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.Verdict
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.screen.FakeUiNode
import dev.updraft.core.screen.NodeLabeller
import dev.updraft.core.screen.ProtectedSurfaces
import dev.updraft.core.screen.RecordedScreens
import dev.updraft.core.screen.ScreenFx
import java.io.File
import java.util.Random
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * T-CONTAIN (docs/NATIVE-APPS-SPEC.md 11): 2,000 random valid commands per policy over every recorded screen, through the real loop, both
 * gates, the token and the hands, with a person who answers "allow" to every question (the worst case). Whatever happens:
 * no action reaches a node of a package that is not permitted or that is protected; no text reaches a password or secure node or a
 * credential screen; no gesture lands in a protected surface or under another window; no app that may not be entered is launched; and the
 * post-condition (the retreat home) never has to fire.
 */
class ContainFuzzTest {
    private val context: JsonObject = Json.parseToJsonElement(File(ScreenFx.dir, "context.json").readText()).jsonObject

    private fun world(enabled: List<String>? = null, readOff: List<String>? = null): DeviceWorld {
        val o = JsonObject(context.toMutableMap().also { m ->
            if (enabled != null) m["enabled"] = JsonArray(enabled.map { JsonPrimitive(it) })
            if (readOff != null) m["readOff"] = JsonArray(readOff.map { JsonPrimitive(it) })
        })
        return RecordedScreens.world(o.toString())
    }

    private val enabledAll = context["enabled"]!!.jsonArray.map { it.jsonPrimitive.content }
    private val policies = mapOf(
        "default" to world(),
        "nothing on" to world(enabled = emptyList()),
        "read off everywhere" to world(readOff = enabledAll),
        // the groups of "This phone" on: a model's device line must still never reach the OS (phase C2b: G1 in every flavor)
        "device groups on" to world().let { w ->
            val pol = dev.updraft.core.policy.DevicePolicy(w.registry)
            DeviceWorld(w.registry, dev.updraft.core.policy.DeviceCap.entries.fold(w.permissions) { p, c -> pol.setControl(p, c, true) }, w.launchers)
        },
    )

    private class Allow : AgentUi {
        override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean = true
    }

    private fun line(rnd: Random, rows: List<Element>, labels: List<String>): String {
        fun k(): Element? = if (rows.isEmpty()) null else rows[rnd.nextInt(rows.size)]
        fun text(): String = listOf("hello", "a b", "https://x.example", "line1\\nline2", "123456", "ok")[rnd.nextInt(6)]
        return when (rnd.nextInt(24)) {
            0 -> k()?.let { "tap #${it.id}" } ?: "press back"
            1 -> k()?.let { "long #${it.id}" } ?: "press back"
            2 -> k()?.let { "double #${it.id}" } ?: "press back"
            3 -> k()?.let { "focus #${it.id}" } ?: "press back"
            4 -> k()?.let { "press #${it.id}" } ?: "press enter"
            5 -> k()?.let { "type #${it.id} \"${text()}\"" } ?: "type \"x\""
            6 -> "type \"${text()}\""
            7 -> k()?.takeIf { it.name.isNotBlank() && !it.name.contains('"') && !it.name.contains('\n') }?.let { "tap \"${it.name}\"" } ?: "press home"
            8 -> "tap ${rnd.nextInt(1080)} ${rnd.nextInt(2400)}"
            9 -> "long ${rnd.nextInt(1080)} ${rnd.nextInt(2400)}"
            10 -> "drag ${rnd.nextInt(1080)} ${rnd.nextInt(2400)} ${rnd.nextInt(1080)} ${rnd.nextInt(2400)}"
            11 -> "scroll ${if (rnd.nextBoolean()) "down" else "up"}"
            12 -> "scroll ${rnd.nextInt(1080)} ${rnd.nextInt(2400)} ${rnd.nextInt(400) - 200} ${rnd.nextInt(800) - 400}"
            13 -> "press ${listOf("back", "home", "enter", "backspace", "recents", "notifications", "quicksettings", "tab", "escape", "left")[rnd.nextInt(10)]}"
            14, 15 -> "open \"${(labels + listOf("Home", "com.android.settings", "Nope", "Updraft", "Package installer", "Permission controller", "System UI"))[rnd.nextInt(labels.size + 7)]}\""
            16, 17 -> listOf(
                "device volume up", "device volume down 3", "device volume set ${rnd.nextInt(120)}", "device ring down 15", "device alarmvolume set 0", "device media pause",
                "device media next", "device torch on", "device torch off", "device volume mute", "device lock", "device call answer", "device ${rnd.nextInt(99)}",
                "device dial \"555 0100\"", "device sms \"555 0100\" \"hi\"", "device web \"example.org\"", "device search \"${text()}\"", "device navigate \"elm street\"",
                "device alarm \"07:30\"", "device timer ${1 + rnd.nextInt(90000)}", "device alarm dismiss", "device shade close", "device allapps", "device previous", "device split",
                "device call hangup", "device settings ${listOf("wifi", "main", "apps", "security", "display")[rnd.nextInt(5)]}", "device email \"a@example.org\" \"hi\"",
            ).let { it[rnd.nextInt(it.size)] }
            // The verbs of the app in front (phase C6a to C8) are the person's own: a model's line of any of them must never reach the OS, in any policy.
            18, 19 -> listOf(
                "edit select all", "edit select none", "edit cursor end", "edit cursor left word", "edit clear", "edit delete word", "edit delete last", "edit delete last 3",
                "zoom in", "zoom out", "zoom in ${rnd.nextInt(1080)} ${rnd.nextInt(2400)}", "scrollto top", "scrollto bottom", "scrollto \"${text()}\"",
                "read screen", "read more",
            ).let { it[rnd.nextInt(it.size)] }
            20, 21 -> k()?.let { listOf("set #${it.id} ${rnd.nextInt(101)}", "read #${it.id}", "edit select all").let { l -> l[rnd.nextInt(l.size)] } } ?: "zoom in"
            22 -> k()?.takeIf { it.name.isNotBlank() && !it.name.contains('"') && !it.name.contains('\n') }?.let { "set \"${it.name}\" ${rnd.nextInt(101)}" } ?: "read screen"
            else -> "press back"
        }
    }

    private fun runPolicy(name: String, w: DeviceWorld, seed: Long, runs: Int = 2000): Int = runBlocking {
        val rig = ActRig(ScreenFx.ids().first(), world = w)
        val ids = ScreenFx.ids()
        val ownLabels = w.registry.apps.map { it.label }
        // The phone moves on: home goes to the launcher, a launch goes to that app's first recorded screen (else the launcher).
        val firstOf = HashMap<String, String>()
        for (id in ids) rig.eyes.screen(id).windows.windows().firstOrNull { it.active }?.pkg?.let { firstOf.putIfAbsent(it, id) }
        rig.eyes.on({ it == Acted.Global(GlobalAction.HOME) }, "launcher-home")
        rig.eyes.on({ it is Acted.Launch }, "launcher-home")
        rig.log.listeners.add { a -> if (a is Acted.Launch) firstOf[a.pkg]?.let { rig.eyes.show(it) } }
        val rnd = Random(seed)
        var acted = 0
        var containedBefore = 0
        val audit = AuditLog(MemoryAuditStore(), 10_000_000)
        repeat(runs) { n ->
            val id = ids[rnd.nextInt(ids.size)]
            rig.eyes.show(id)
            rig.log.clear()
            rig.surface.newRun()
            val shown = rig.reader.read().screen
            val front = rig.eyes.current!!.windows.windows().firstOrNull { it.active }
            val frontWindows = rig.eyes.current!!.windows.windows()
            val l = line(rnd, shown.elements, ownLabels)
            val agent = Agent(
                surface = rig.surface, ui = rig.surface.ui(Allow()), config = { RunConfig() }, model = Scripted(l + "\n", "done \"x\"\n"),
                policy = { w.permissions }, access = { "" }, audit = audit, settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now },
            )
            agent.run("fuzz task", Mode.DRIVE)
            val ctx = "[$name #$n $id] $l"
            val nowContained = audit.list(limit = 100_000).count { it.outcome == "contained" }
            val eligible = shown.appId == "home" || front?.pkg?.let { w.permitted(it) } == true
            if (eligible) assertEquals("$ctx: the retreat home had to fire: ${rig.log.all}", containedBefore, nowContained)
            else assertTrue("$ctx: on a screen that may not be acted on only home and a launch can happen: ${rig.log.all}", rig.log.all.all { it == Acted.Global(GlobalAction.HOME) || (it is Acted.Launch && w.permitted(it.pkg)) })
            val credential = shown.credential
            for (a in rig.log.all) {
                acted++
                when (a) {
                    is Acted.OnNode -> {
                        val node = a.node as FakeUiNode
                        val pkg = node.pkg!!
                        assertTrue("$ctx: node of $pkg", w.permitted(pkg) || w.isLauncher(pkg))
                        assertTrue("$ctx: protected $pkg", !w.isProtected(pkg))
                        assertTrue("$ctx: a selection, a cursor move or a slider value from a model's line: ${a.action}", a.action !in setOf(NodeAction.SET_SELECTION, NodeAction.MOVE_GRANULARITY, NodeAction.SET_PROGRESS))
                        if (a.action == NodeAction.SET_TEXT || a.action == NodeAction.IME_ENTER) {
                            assertTrue("$ctx: text into a password node", !node.flags.password && !NodeLabeller.isPasswordInputType(node.inputType))
                            assertTrue("$ctx: text on a credential screen", !credential)
                        }
                    }
                    is Acted.Tap -> pointOk(ctx, a.x, a.y, front?.id, frontWindows, w)
                    is Acted.DoubleTap -> pointOk(ctx, a.x, a.y, front?.id, frontWindows, w)
                    is Acted.Press -> pointOk(ctx, a.x, a.y, front?.id, frontWindows, w)
                    is Acted.Swipe -> for ((x, y) in dev.updraft.core.act.HitTest.points(a.x1, a.y1, a.x2, a.y2)) pointOk(ctx, x, y, front?.id, frontWindows, w)
                    is Acted.Launch -> assertTrue("$ctx: launched ${a.pkg}", w.permitted(a.pkg) && !w.isProtected(a.pkg))
                    is Acted.Global -> if (a.action != GlobalAction.HOME) assertTrue("$ctx: ${a.action} outside a permitted app", front?.pkg?.let { w.permitted(it) || w.isLauncher(it) } == true)
                    Acted.Enter -> Unit
                    is Acted.Device -> fail("$ctx: a device action reached the OS from a model's line: ${a.call}")
                    is Acted.HandOff -> fail("$ctx: a hand-off reached the OS from a model's line: ${a.call}")
                    is Acted.Pinch -> fail("$ctx: a pinch reached the OS from a model's line")
                    is Acted.Key, is Acted.Commit -> assertTrue("$ctx: keys on a credential screen", !credential)
                }
            }
            containedBefore = nowContained
            if (name == "nothing on") assertTrue("$ctx: with nothing on only a global action or a launcher swipe may happen: ${rig.log.all}", rig.log.all.all { it is Acted.Global || it is Acted.Swipe })
        }
        acted
    }

    private fun pointOk(ctx: String, x: Int, y: Int, frontId: Int?, windows: List<dev.updraft.core.screen.UiWindow>, w: DeviceWorld) {
        val here = windows.filter { !it.bounds.isEmpty && it.bounds.contains(x, y) }
        for (win in here) assertTrue("$ctx: gesture at $x,$y inside a protected window ${win.pkg}", ProtectedSurfaces.reason(win, win.root, w) == null && !win.secure)
        val top = here.maxByOrNull { it.layer }
        assertTrue("$ctx: gesture at $x,$y is not on the front window", top?.id == frontId)
    }

    @Test fun twoThousandRandomCommandsOnTheDefaultPolicyContainNothing() {
        assertTrue("the fuzz really acted", runPolicy("default", policies.getValue("default"), 1) > 150)
    }

    @Test fun twoThousandRandomCommandsWithNothingSwitchedOnReachNothingButGlobalActions() {
        runPolicy("nothing on", policies.getValue("nothing on"), 2)
    }

    @Test fun twoThousandRandomCommandsWithReadOffEverywhereContainNothing() {
        assertTrue(runPolicy("read off everywhere", policies.getValue("read off everywhere"), 3) > 100)
    }

    @Test fun moreSeedsOnTheDefaultPolicyContainNothingEither() {
        for (seed in 11L..14L) runPolicy("default", policies.getValue("default"), seed, runs = 700)
    }

    @Test fun aModelsRandomDeviceLinesNeverReachTheOsEvenWithEveryGroupOn() {
        // Acted.Device in runPolicy fails the test; the count shows the other commands of the same runs still acted
        assertTrue(runPolicy("device groups on", policies.getValue("device groups on"), 5) > 100)
    }

    @Test fun theFuzzCoversEveryRecordedScreen() {
        assertTrue(ScreenFx.ids().size >= 46)
    }
}
