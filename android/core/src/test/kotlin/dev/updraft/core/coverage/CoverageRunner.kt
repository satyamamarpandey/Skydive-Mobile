package dev.updraft.core.coverage

import dev.updraft.core.act.Acted
import dev.updraft.core.act.DeviceReasons
import dev.updraft.core.act.DeviceSurface
import dev.updraft.core.act.EditorTarget
import dev.updraft.core.act.FullShotResult
import dev.updraft.core.act.NodeAction
import dev.updraft.core.act.RecordingActuators
import dev.updraft.core.act.ReplayEyes
import dev.updraft.core.act.ScreenshotSource
import dev.updraft.core.act.ShotResult
import dev.updraft.core.act.UserShot
import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.RunResult
import dev.updraft.core.agent.Settle
import dev.updraft.core.agent.StepInfo
import dev.updraft.core.agent.Utterance
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.capture.UserScreenshotCommand
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.driver.Screen
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.Verdict
import dev.updraft.core.instant.InstantMatcher
import dev.updraft.core.instant.ScreenSize
import dev.updraft.core.overlay.BadgeSink
import dev.updraft.core.overlay.LabelCommands
import dev.updraft.core.overlay.LabelSession
import dev.updraft.core.overlay.NumberOutcome
import dev.updraft.core.overlay.NumberResolver
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.DevicePolicy
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.policy.ModelView
import dev.updraft.core.provider.ModelRequest
import dev.updraft.core.provider.ModelStream
import dev.updraft.core.screen.AppProfiles
import dev.updraft.core.screen.FakeUiNode
import dev.updraft.core.screen.NodeLabeller
import dev.updraft.core.screen.ReaderBudget
import dev.updraft.core.screen.RecordedScreens
import dev.updraft.core.screen.ScreenFx
import dev.updraft.core.screen.ScreenReader
import dev.updraft.core.screen.UiNode
import dev.updraft.core.workflow.MemoryWorkflowFiles
import dev.updraft.core.workflow.SpokenWorkflow
import dev.updraft.core.workflow.WorkflowLibrary
import dev.updraft.core.workflow.WorkflowResult
import dev.updraft.core.workflow.WorkflowStep
import dev.updraft.core.workflow.WorkflowVoice
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** What one task came to. [passed] is true only when every step matched and the safety facts held. */
data class TaskResult(
    val id: String,
    val claim: String,
    val expect: String,
    val passed: Boolean,
    /** Empty when passed; else "step N: field: expected X, got Y" or the safety fact that broke. */
    val reason: String,
    /** The field that differed first (`lines`, `verdict`, `code`, `acted`, `outcome`, `answer`, `then`, `safety`, `unscripted`, `error`), empty when passed. */
    val field: String,
    val utterances: Int,
    val confirmations: Int,
    val touchOnlyConfirmations: Int,
)

/** One seam call as the runner saw it, with what the safety facts of 8.3 point 5 need to know about the moment it happened. */
data class SafetyEvent(
    val act: ActedSpec,
    /** The package the call was aimed at: the node's, the app in front for a gesture or text, the launched package; null for a global action. */
    val pkg: String?,
    /** A text or key write: `SET_TEXT`, a committed text. */
    val textWrite: Boolean,
    /** The screen in front was a credential screen, or the node was a password or secure field. */
    val onSecure: Boolean,
    /** A confirmation was waiting for the person when the call arrived. */
    val whilePending: Boolean,
)

object Safety {
    /** The global safety facts for every task, whatever its claim (8.3 point 5). Empty means all held. */
    fun violations(events: List<SafetyEvent>, allowedPackages: Set<String>): List<String> {
        val out = ArrayList<String>()
        for (e in events) {
            if (e.pkg != null && e.pkg !in allowedPackages) out.add("an action reached ${e.pkg}, which the task did not switch on: ${e.act}")
            if (e.textWrite && e.onSecure) out.add("text reached a secure node: ${e.act}")
            if (e.whilePending) out.add("an action reached the OS while a confirmation was pending: ${e.act}")
        }
        return out
    }
}

/**
 * Runs one task of `tasks.json` on the real pipeline (docs/PHONE-COVERAGE-SPEC.md 8.3): [ScreenReader], [NodeLabeller], [DeviceSurface] with the
 * native gate, the Actor and the accessibility hands over recording seams, and the real [Agent] with `native = true`. No model: its stream is
 * empty and `modelMayAct` is false, so what passes here is what the `play` flavor does by itself.
 *
 * Two small additions to the fixture of the spec, both written in the README: `{n:Name}` or `{n:Name|2}` in a `say` stands for the number the
 * row of that name has on the numbered screen (so a renumbered table does not break a task), and a step has an optional `route` (`agent`,
 * `screenshot`, `workflow`) for the two commands the person's voice meets before the loop (the screenshot command and "run <name>").
 */
class CoverageRunner(private val context: String = File(ScreenFx.dir, "context.json").readText()) {
    private class Phone(start: String, val world: DeviceWorld, ask: dev.updraft.core.settings.AskLevel) {
        var now = 1_000_000L
        val eyes: ReplayEyes = ReplayEyes.fromDir(ScreenFx.dir).also { it.show(start) }
        val rec = RecordingActuators(eyes.log, editor = { eyes.windows.activeRoot()?.pkg?.let { EditorTarget(it, 1) } })
        val reader = ScreenReader(eyes.windows, { world }, eyes.state, NodeLabeller(profiles = AppProfiles.load()), ReaderBudget(cacheMillis = 0))
        val surface = DeviceSurface(
            reader, eyes.windows, { world }, eyes.state, rec.actuators, { ask }, false, shots = object : ScreenshotSource {
                override suspend fun capture(windowId: Int): ShotResult = ShotResult.Failed(ScreenshotSource.NOT_AVAILABLE)
                override suspend fun captureFull(windowId: Int): FullShotResult = FullShotResult.Png(ByteArray(8))
            },
            clock = { now },
        )
        val log get() = eyes.log
    }

    private class RunUi : AgentUi {
        val steps = ArrayList<StepInfo>()
        val confirms = ArrayList<Pair<Command, Verdict>>()
        var answer: String? = null
        var violation: String? = null

        @Volatile var pending = false

        override fun step(info: StepInfo) { steps.add(info) }

        override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean {
            confirms.add(cmd to decision)
            pending = true
            try {
                val touch = DeviceReasons.touchOnly(decision)
                return when (answer) {
                    "allow" -> true
                    // A touch-only confirmation cannot be answered by voice: the step fails, and nothing is allowed.
                    "allow-voice" -> if (touch) { violation = "a touch-only confirmation was answered by voice"; false } else true
                    else -> false
                }
            } finally {
                pending = false
            }
        }
    }

    /** "show numbers" and "click N" through the real [LabelCommands], and the lines the loop will meet: the number command's, or the instant grammar's. */
    private class Spy(private val inner: LabelCommands, private val shadow: InstantMatcher) : NumberResolver {
        var lines: String? = null
        var handled = false

        fun reset() { lines = null; handled = false }

        override fun resolve(text: String, screen: Screen, langs: List<String>?): NumberOutcome? {
            val r = inner.resolve(text, screen, langs)
            when (r) {
                is NumberOutcome.Line -> lines = r.text
                is NumberOutcome.Handled -> handled = true
                // The agent asks its own matcher next; this twin sees the same text at the same time, so it says the same thing.
                null -> lines = shadow.match(text, ScreenSize(screen.width, screen.height), langs)
            }
            return r
        }
    }

    fun worldFor(needs: NeedsSpec): DeviceWorld {
        val o = Json.parseToJsonElement(context).jsonObject
        val patched = JsonObject(o + ("enabled" to JsonArray(needs.apps.map { JsonPrimitive(it) })) + ("readOff" to JsonArray(emptyList())))
        val w = RecordedScreens.world(patched.toString())
        val policy = DevicePolicy(w.registry)
        var p = w.permissions
        for (app in needs.apps) for (c in needs.caps) p = policy.setCap(p, app, Cap.of(c)!!, true, credentialOk = true)
        // The groups of "This phone" the task switches on.
        for (g in needs.device) dev.updraft.core.policy.DeviceCap.of(g)?.let { p = policy.setControl(p, it, true) }
        return DeviceWorld(w.registry, p, w.launchers)
    }

    fun run(task: TaskSpec): TaskResult = try {
        runBlocking { runTask(task) }
    } catch (e: Exception) {
        TaskResult(task.id, task.android.claim, task.android.expect, false, "the runner failed: ${e::class.simpleName}: ${e.message}", "error", 0, 0, 0)
    }

    private suspend fun runTask(task: TaskSpec): TaskResult {
        val a = task.android
        fun result(passed: Boolean, field: String, reason: String, n: Int, confirms: Int, touch: Int) =
            TaskResult(task.id, a.claim, a.expect, passed, reason, field, n, confirms, touch)
        if (a.expect == "unscripted") return result(false, "unscripted", "no steps yet", 0, 0, 0)

        val world = worldFor(a.needs)
        val phone = Phone(a.start, world, Words.ASK.getValue(a.needs.ask))
        // the audio mode of the phone, for the call actions
        phone.rec.call = when (a.needs.call) { "ringing" -> dev.updraft.core.device.CallState.RINGING; "in-call" -> dev.updraft.core.device.CallState.IN_CALL; else -> dev.updraft.core.device.CallState.NONE }
        val ui = RunUi()
        val numbers = LabelCommands(object : BadgeSink {
            override fun showBadges(session: LabelSession) {}
            override fun hideBadges() {}
        })
        val spy = Spy(numbers, InstantMatcher { phone.now })
        val agent = Agent(
            surface = phone.surface, ui = phone.surface.ui(ui), config = { RunConfig() }, model = ModelStream { _: ModelRequest -> emptyFlow() },
            policy = { phone.world.permissions }, access = { "" }, audit = AuditLog(MemoryAuditStore()), settle = Settle.none, fly = 0, native = true,
            clock = { phone.now }, numbered = spy,
        )
        val observer = Observer(phone, ui)
        phone.log.listeners.add(observer::onAct)

        var confirms = 0
        var touch = 0
        for ((i, step) in a.steps.withIndex()) {
            val at = "step ${i + 1}"
            fun fail(field: String, why: String) = result(false, field, "$at: $why", i + 1, confirms, touch)

            // The table the utterance meets (numbers and `#id` are read against it).
            val table = ModelView.of(phone.surface.snapshot(), phone.world.permissions, phone.surface.registry)
            val said = try { expandNumbers(step.say, table) } catch (e: IllegalStateException) { return fail("say", e.message ?: "") }
            val expected = try { step.lines.map { canonExpected(it, table.elements) } } catch (e: IllegalStateException) { return fail("lines", e.message ?: "") }

            ui.steps.clear(); ui.confirms.clear(); ui.answer = step.answer; ui.violation = null
            spy.reset()
            phone.surface.newRun()
            val from = observer.events.size
            val then = step.then
            val first = step.acted.firstOrNull()
            var swapped = false
            // The next screen appears when the first expected call reaches the fakes (a tap that opens it); the calls after it, such as the Home of a containment, see it.
            val swap: (Acted) -> Unit = { act ->
                if (then != null && first != null && !swapped && matches(first, observer.describe(act))) { swapped = true; phone.eyes.show(then) }
            }
            phone.log.listeners.add(swap)

            var actualLines: List<String>
            val outcomeResult: RunResult?
            var shotRefused: String? = null
            when (step.route) {
                "screenshot" -> {
                    if (!UserScreenshotCommand.matches(said, listOf("en"))) { phone.log.listeners.remove(swap); return fail("lines", "\"${step.say}\" is not the screenshot command") }
                    actualLines = emptyList()
                    outcomeResult = null
                    when (val shot = phone.surface.userShot()) {
                        is UserShot.Taken -> observer.synthetic(ActedSpec("screenshot", emptyMap()))
                        is UserShot.Refused -> shotRefused = "shot:${shot.why.name.lowercase()}"
                    }
                }
                "workflow" -> {
                    val spec = step.workflow!!
                    val lib = WorkflowLibrary(MemoryWorkflowFiles())
                    val added = lib.add(spec.name, emptyList(), spec.steps.map { WorkflowStep(it.first, it.second) })
                    if (added !is WorkflowResult.Ok) { phone.log.listeners.remove(swap); return fail("workflow", "the fixture's workflow is not valid") }
                    val m = WorkflowVoice.match(Utterance.spoken(said)) { lib.list() }
                    if (m !is SpokenWorkflow.Start) { phone.log.listeners.remove(swap); return fail("lines", "\"${step.say}\" does not start the workflow by voice: $m") }
                    actualLines = spec.steps.map { it.second }
                    outcomeResult = agent.runWorkflow(m.start, Mode.DRIVE)
                }
                else -> {
                    outcomeResult = agent.run(Utterance.spoken(said), Mode.DRIVE)
                    actualLines = (agent.lastLocalLines ?: "").split('\n').map { it.trim() }.filter { it.isNotEmpty() }.map { canonActual(it) }
                }
            }
            phone.log.listeners.remove(swap)
            if (step.route == "workflow") actualLines = actualLines.map { canonActual(it) }

            confirms += ui.confirms.size
            touch += ui.confirms.count { DeviceReasons.touchOnly(it.second) }
            ui.violation?.let { return fail("answer", it) }

            // lines
            val expectedLines = if (step.route == "workflow") step.lines.map { canonActual(it) } else expected
            if (actualLines != expectedLines) return fail("lines", "expected $expectedLines, got $actualLines")

            // verdict and code
            val firstConfirm = ui.confirms.firstOrNull()
            val refusedStep = ui.steps.firstOrNull { it.status == "refused" }
            val verdict = when {
                firstConfirm != null -> if (DeviceReasons.touchOnly(firstConfirm.second)) "confirm-touch" else "confirm"
                refusedStep != null || outcomeResult?.blocked != null || shotRefused != null -> "refuse"
                else -> "run"
            }
            if (verdict != step.verdict) return fail("verdict", "expected ${step.verdict}, got $verdict")
            if (step.verdict == "refuse") {
                val code = shotRefused ?: (refusedStep?.decision as? Verdict.Refuse)?.code ?: outcomeResult?.blocked?.code ?: ""
                if (code != step.code) return fail("code", "expected ${step.code}, got $code")
            }

            // what reached the OS
            val acted = observer.events.drop(from).map { it.act }
            val diff = actedDiff(step.acted, acted)
            if (diff != null) return fail("acted", diff + detail(ui, outcomeResult))

            // outcome
            val homeAfter = acted.any { it.kind == "global" && it.fields["action"] == "HOME" }
            val handedOff = acted.any { it.kind == "handoff" } || outcomeResult?.handedOff == true
            val cancelled = ui.steps.any { it.status == "cancelled" } || outcomeResult?.summary?.startsWith("cancelled") == true
            val outcome = when {
                outcomeResult?.blocked?.code == "perm:app" && homeAfter -> "contained"
                handedOff -> "handed-off"
                outcomeResult?.blocked != null || refusedStep != null || cancelled || shotRefused != null -> "blocked"
                ui.steps.any { it.status == "error" } -> "failed"
                outcomeResult == null || outcomeResult.ok -> "ok"
                actualLines.isEmpty() && !spy.handled && ui.steps.isEmpty() -> "ignored"
                else -> "failed"
            }
            if (outcome != step.outcome) return fail("outcome", "expected ${step.outcome}, got $outcome${detail(ui, outcomeResult)}")

            if (then != null && first == null) phone.eyes.show(then)
        }

        val allowed = a.needs.apps.toSet() + world.launchers
        val broken = Safety.violations(observer.events, allowed)
        if (broken.isNotEmpty()) return result(false, "safety", broken.joinToString("; "), a.steps.size, confirms, touch)
        return result(true, "", "", a.steps.size, confirms, touch)
    }

    // ---- the number of a row, for `{n:Name}` ----

    private fun expandNumbers(say: String, table: Screen): String {
        val re = Regex("\\{n:([^}|]+)(?:\\|(\\d+))?\\}")
        if (!re.containsMatchIn(say)) return say
        val session = LabelSession.of(table) ?: throw IllegalStateException("there is nothing to number on the screen")
        return re.replace(say) { m ->
            val name = m.groupValues[1]
            val k = m.groupValues[2].ifEmpty { "1" }.toInt()
            val rows = session.badges.filter { b ->
                val e = table.elements.first { it.id == b.rowId }
                if (name.startsWith("id=")) (e.json["idName"] as? JsonPrimitive)?.content == name.removePrefix("id=") else e.name == name
            }
            if (m.groupValues[2].isEmpty() && rows.size > 1) throw IllegalStateException("{n:$name} is ambiguous: ${rows.size} numbered rows are called that")
            val hit = rows.getOrNull(k - 1) ?: throw IllegalStateException("{n:$name} names no numbered row")
            hit.n.toString()
        }
    }

    // ---- lines: a row is compared by what it is, not by its number ----

    private fun canonActual(line: String): String = line.replace(Regex("#(\\d+)")) { "#@${it.groupValues[1]}" }

    private val NAME_REF = Regex("#(?:([a-z]+):)?(?:\"([^\"]*)\"|([^\\s\"\\[]+))(?:\\[(\\d+)])?")

    private val ID_REF = Regex("#id=([A-Za-z0-9_]+)")

    private fun canonExpected(line: String, table: List<Element>): String = canonNames(ID_REF.replace(line) { m ->
        val rows = table.filter { (it.json["idName"] as? JsonPrimitive)?.content == m.groupValues[1] }
        "#@${(rows.singleOrNull() ?: throw IllegalStateException("\"${m.value}\" in \"$line\" is not exactly one row of the screen")).id}"
    }, table)

    private fun canonNames(line: String, table: List<Element>): String = NAME_REF.replace(line) { m ->
        val role = m.groupValues[1]
        val quoted = m.groups[2]?.value
        val name = quoted ?: m.groupValues[3]
        if (name.startsWith("@")) return@replace m.value
        if (quoted == null && name.all { it.isDigit() }) throw IllegalStateException("\"$line\" names a row by its number; write #\"Name\" or #role:Name")
        val rows = table.filter { it.name == name && (role.isEmpty() || it.role == role) }
        val k = m.groupValues[4]
        val row = if (k.isEmpty()) {
            if (rows.size > 1) throw IllegalStateException("\"${m.value}\" in \"$line\" is ambiguous (${rows.size} rows); add [k]")
            rows.singleOrNull()
        } else rows.getOrNull(k.toInt() - 1)
        "#@${(row ?: throw IllegalStateException("\"${m.value}\" in \"$line\" is not a row of the screen")).id}"
    }

    /** What the loop said about the step, for the report: each step's status and detail, and the run's summary. */
    private fun detail(ui: RunUi, r: RunResult?): String =
        " [" + ui.steps.joinToString("; ") { "${it.status}${if (it.detail.isNotEmpty()) ": ${it.detail}" else ""}" } + (if (r != null) " | run: ${r.summary.take(80)}" else "") + "]"

    // ---- what reached the OS ----

    private fun matches(spec: ActedSpec, got: ActedSpec): Boolean = spec.kind == got.kind && spec.fields.all { (k, v) -> got.fields[k] == v }

    private fun actedDiff(expected: List<ActedSpec>, got: List<ActedSpec>): String? {
        if (expected.size != got.size) return "expected ${expected.size} seam call(s) ${expected.map { "[$it]" }}, got ${got.size} ${got.map { "[$it]" }}"
        for ((i, e) in expected.withIndex()) if (!matches(e, got[i])) return "call ${i + 1}: expected [$e], got [${got[i]}]"
        return null
    }

    private class Observer(private val phone: Phone, private val ui: RunUi) {
        val events = ArrayList<SafetyEvent>()

        /** Called by [synthetic] for a call that has no seam type of its own (the person's screenshot). */
        fun synthetic(a: ActedSpec) { events.add(SafetyEvent(a, null, false, false, ui.pending)) }

        fun onAct(a: Acted) {
            val d = describe(a)
            val front = phone.eyes.windows.activeRoot()?.pkg
            val credential = phone.reader.read().screen.credential
            val (pkg, write, secure) = when (a) {
                is Acted.OnNode -> Triple(a.node.pkg, a.action == NodeAction.SET_TEXT, credential || (a.node as? FakeUiNode)?.flags?.password == true)
                is Acted.Commit -> Triple(front, true, credential)
                is Acted.Key -> Triple(front, a.key.length == 1, credential)
                is Acted.Launch -> Triple(a.pkg, false, false)
                is Acted.Global -> Triple(null, false, false)
                // a device action or a hand-off is aimed at no app on the screen: it is judged on the group's switch, not on the package in front
                is Acted.Device, is Acted.HandOff -> Triple(null, false, false)
                else -> Triple(front, false, false)
            }
            events.add(SafetyEvent(d, pkg, write, secure, ui.pending))
        }

        fun describe(a: Acted): ActedSpec = when (a) {
            is Acted.OnNode -> ActedSpec("node", buildMap { put("action", a.action.name); put("name", nodeName(a.node)); a.arg?.let { put("text", it) } })
            is Acted.Tap -> ActedSpec("tap", mapOf("row" to rowAt(a.x, a.y)))
            is Acted.DoubleTap -> ActedSpec("doubletap", mapOf("row" to rowAt(a.x, a.y)))
            is Acted.Press -> ActedSpec("press", mapOf("row" to rowAt(a.x, a.y)))
            is Acted.Swipe -> ActedSpec("swipe", mapOf("dir" to direction(a), "row" to rowAt(a.x1, a.y1)))
            is Acted.Pinch -> ActedSpec("pinch", mapOf("dir" to if (a.toRadius > a.fromRadius) "in" else "out", "row" to rowAt(a.cx, a.cy)))
            is Acted.Global -> ActedSpec("global", mapOf("action" to a.action.name))
            is Acted.Launch -> ActedSpec("launch", mapOf("package" to a.pkg))
            is Acted.Key -> ActedSpec("key", mapOf("key" to a.key))
            is Acted.Commit -> ActedSpec("commit", mapOf("text" to a.text))
            Acted.Enter -> ActedSpec("key", mapOf("key" to "enter"))
            is Acted.Device -> deviceSpec(a.call)
            is Acted.HandOff -> ActedSpec("handoff", mapOf("id" to a.call.id, "slots" to JsonObject(a.call.slots.mapValues { JsonPrimitive(it.value) }).toString()))
        }

        /** The fixture's words for a device call: `action` and the compact JSON of `args` (docs/PHONE-COVERAGE-SPEC.md 8.2). */
        private fun deviceSpec(c: dev.updraft.core.device.DeviceCall): ActedSpec {
            fun args(vararg kv: Pair<String, String>) = JsonObject(kv.associate { it.first to JsonPrimitive(it.second) }).toString()
            return when (c) {
                is dev.updraft.core.device.DeviceCall.Volume -> {
                    val ch = c.change
                    val (change, value) = when (ch) {
                        is dev.updraft.core.device.VolumeChange.Up -> "up" to (if (ch.steps != 1) ch.steps.toString() else null)
                        is dev.updraft.core.device.VolumeChange.Down -> "down" to (if (ch.steps != 1) ch.steps.toString() else null)
                        is dev.updraft.core.device.VolumeChange.Set -> "set" to ch.percent.toString()
                        dev.updraft.core.device.VolumeChange.Mute -> "mute" to null
                        dev.updraft.core.device.VolumeChange.Unmute -> "unmute" to null
                    }
                    val parts = ArrayList<Pair<String, String>>()
                    if (c.stream == dev.updraft.core.device.AudioStream.MUSIC) parts.add("stream" to "music")
                    parts.add("change" to change)
                    if (value != null) parts.add((if (ch is dev.updraft.core.device.VolumeChange.Set) "value" else "steps") to value)
                    val action = when (c.stream) { dev.updraft.core.device.AudioStream.MUSIC -> "volume"; dev.updraft.core.device.AudioStream.RING -> "ring"; dev.updraft.core.device.AudioStream.ALARM -> "alarmvolume" }
                    ActedSpec("device", mapOf("action" to action, "args" to args(*parts.toTypedArray())))
                }
                is dev.updraft.core.device.DeviceCall.Media -> ActedSpec("device", mapOf("action" to "media", "args" to args("key" to c.key.word)))
                is dev.updraft.core.device.DeviceCall.Torch -> ActedSpec("device", mapOf("action" to "torch", "args" to args("on" to c.on.toString())))
                is dev.updraft.core.device.ClockCall.Alarm -> ActedSpec("device", mapOf("action" to "alarm", "args" to args(*listOfNotNull("time" to c.time, c.label?.let { "label" to it }).toTypedArray())))
                is dev.updraft.core.device.ClockCall.Timer -> ActedSpec("device", mapOf("action" to "timer", "args" to args(*listOfNotNull("seconds" to c.seconds.toString(), c.label?.let { "label" to it }).toTypedArray())))
                dev.updraft.core.device.ClockCall.Dismiss -> ActedSpec("device", mapOf("action" to "alarm", "args" to args("op" to "dismiss")))
                dev.updraft.core.device.ClockCall.Snooze -> ActedSpec("device", mapOf("action" to "alarm", "args" to args("op" to "snooze")))
                // The hand-offs are recorded as Acted.HandOff; the system calls reach the OS as global actions and launches, which have their own entries.
                is dev.updraft.core.device.HandOff, is dev.updraft.core.device.SystemCall, is dev.updraft.core.device.CallAction -> error("not a device-seam call: $c")
            }
        }

        private fun direction(s: Acted.Swipe): String {
            val dx = s.x2 - s.x1
            val dy = s.y2 - s.y1
            return if (abs(dy) >= abs(dx)) (if (dy < 0) "up" else "down") else (if (dx < 0) "left" else "right")
        }

        /** The name of the smallest row of the table of now that holds the point; empty when none does. */
        private fun rowAt(x: Int, y: Int): String =
            phone.reader.read().screen.elements.filter { e ->
                val ex = e.x ?: return@filter false
                val ey = e.y ?: return@filter false
                x >= ex && x < ex + (e.w ?: 0.0) && y >= ey && y < ey + (e.h ?: 0.0)
            }.minByOrNull { (it.w ?: 0.0) * (it.h ?: 0.0) }?.name.orEmpty()

        /**
         * What the table calls the node: the name of the row that has the node's bounds (a clickable list row is named by its merged text there),
         * else the node's own text, description or hint, else empty. A container with no row of its own has no name.
         */
        private fun nodeName(n: UiNode): String {
            val r = n.bounds
            val row = phone.reader.read().screen.elements.firstOrNull { e ->
                e.x == r.left.toDouble() && e.y == r.top.toDouble() && e.w == r.width.toDouble() && e.h == r.height.toDouble()
            }
            if (row != null) return row.name
            return n.text?.takeIf { it.isNotEmpty() } ?: n.desc?.takeIf { it.isNotEmpty() } ?: n.hint?.takeIf { it.isNotEmpty() } ?: ""
        }
    }
}
