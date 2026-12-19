package dev.updraft.core.act

import dev.updraft.core.agent.signature
import dev.updraft.core.commands.Bounds
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.LineParser
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.driver.ExecOpts
import dev.updraft.core.driver.ExecResult
import dev.updraft.core.driver.GateToken
import dev.updraft.core.gate.Verdict
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.screen.AppProfiles
import dev.updraft.core.screen.FakeUiNode
import dev.updraft.core.screen.NodeLabeller
import dev.updraft.core.screen.ReaderBudget
import dev.updraft.core.screen.ScreenFx
import dev.updraft.core.screen.ScreenReader
import dev.updraft.core.settings.AskLevel

/** A phone made of recorded screens, with a device surface over it and fakes underneath that write down what reaches the OS. */
class ActRig(
    start: String,
    var world: DeviceWorld = ScreenFx.world,
    ask: AskLevel = AskLevel.WHEN_IT_MATTERS,
    modelMayAct: Boolean = true,
    val clock: Clock = Clock(),
) {
    class Clock(var now: Long = 1_000_000L)

    val eyes: ReplayEyes = ReplayEyes.fromDir(ScreenFx.dir).also { it.show(start) }
    // The input method is connected to an ordinary text editor of whatever app is in front, unless a test says otherwise.
    val rec = RecordingActuators(eyes.log, editor = { eyes.windows.activeRoot()?.pkg?.let { EditorTarget(it, 1) } })
    var askLevel = ask
    val reader = ScreenReader(eyes.windows, { world }, eyes.state, NodeLabeller(profiles = AppProfiles.load()), ReaderBudget(cacheMillis = 0))
    val surface = DeviceSurface(reader, eyes.windows, { world }, eyes.state, rec.actuators, { askLevel }, modelMayAct, clock = { clock.now })
    val log get() = eyes.log

    fun elements() = reader.read().screen.elements

    /** Parses one line of the native grammar against the table that is on screen now. */
    fun cmd(line: String): Command {
        val s = reader.read().screen
        val p = LineParser(ParseOptions(s.elements, Bounds(s.width, s.height), true))
        return (p.feed(line + "\n") + p.flush()).single() as Command
    }

    fun token(cmd: Command, target: dev.updraft.core.commands.Element?, app: String = surface.currentApp().id, rev: Long = world.permissions.rev, deadlineMs: Long = clock.now + 400, v: Verdict = Verdict.Run()) =
        GateToken(app, cmd.verb.word, signature(target), rev, deadlineMs, v)

    /** Resolve, then execute with the token the planner loop would issue. [between] runs after the resolve (the screen may change there). */
    suspend fun run(line: String, between: () -> Unit = {}, deadline: Long? = null, rev: Long? = null): ExecResult {
        val c = cmd(line)
        val t = surface.resolve(c)
        val tok = token(c, t, deadlineMs = deadline ?: (clock.now + 400), rev = rev ?: world.permissions.rev)
        between()
        return surface.execute(c, tok, ExecOpts())
    }

    /** The fake node whose text or description is [label], searched in the screen that is in front now. */
    fun node(label: String): FakeUiNode? {
        fun walk(n: dev.updraft.core.screen.UiNode): FakeUiNode? {
            if (n is FakeUiNode && (n.text == label || n.desc == label || n.hint == label)) return n
            for (c in n.children) walk(c)?.let { return it }
            return null
        }
        return eyes.windows.activeRoot()?.let { walk(it) }
    }

    fun nodeActions() = log.all.filterIsInstance<Acted.OnNode>()
    fun nothingActed() = log.all.isEmpty()
}
