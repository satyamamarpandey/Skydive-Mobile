package dev.updraft.core.confirm

import dev.updraft.core.act.ActRig
import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.Blocked
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.RunResult
import dev.updraft.core.agent.Scripted
import dev.updraft.core.agent.Settle
import dev.updraft.core.agent.StepInfo
import dev.updraft.core.agent.Utterance
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.gate.Mode
import dev.updraft.core.overlay.Badge
import dev.updraft.core.overlay.BadgeSink
import dev.updraft.core.overlay.LabelCommands
import dev.updraft.core.overlay.LabelSession
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.DevicePolicy
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.provider.ModelRequest
import dev.updraft.core.provider.ModelStream
import dev.updraft.core.screen.ScreenFx
import dev.updraft.core.settings.AskLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

/** Chat may send (a hands-free session and the pill need a send to be about). */
fun sendWorld(): DeviceWorld {
    val w = ScreenFx.world
    return DeviceWorld(w.registry, DevicePolicy(w.registry).setCap(w.permissions, "com.example.chat", Cap.SEND, true, credentialOk = true), w.launchers)
}

class BadgeLog : BadgeSink {
    val shown = ArrayList<LabelSession>()
    var hidden = 0
    override fun showBadges(session: LabelSession) { shown.add(session) }
    override fun hideBadges() { hidden++ }
    val last: List<Badge>? get() = shown.lastOrNull()?.badges
}

/** The whole chain of A9 over the recorded screens: the loop, the gates, the Actor, the pill, the number commands. */
class PillRig(
    start: String,
    model: ModelStream = ModelStream { _: ModelRequest -> emptyFlow() },
    world: DeviceWorld = sendWorld(),
    val mode: Mode = Mode.DRIVE,
    ask: AskLevel = AskLevel.WHEN_IT_MATTERS,
    handsFree: HandsFreeSession? = null,
    timeoutMs: Long = 24_000,
) {
    val rig = ActRig(start, world = world, ask = ask)
    var now = 0L
    val sink = RecordingSink()
    val badges = BadgeLog()
    val labels = LabelCommands(badges)
    val said = ArrayList<Pair<String?, String>>()
    val steps = ArrayList<StepInfo>()
    val announced = ArrayList<String>()
    val audit = AuditLog(MemoryAuditStore())
    var blocked: Blocked? = null
    val controller = ConfirmationController(
        sink, { rig.surface.actor.awaitingUser }, clock = { now }, random = { _, _ -> 47 }, handsFree = handsFree, announcer = Announcer { announced.add(it) },
        audit = audit, timeoutMs = timeoutMs, armDelayMs = 20,
    )
    private val base = object : AgentUi {
        override fun step(info: StepInfo) { steps.add(info) }
        override fun say(text: String, key: String?) { said.add(key to text) }
        override fun blocked(blocked: Blocked, result: RunResult) { this@PillRig.blocked = blocked }
    }
    val agent = Agent(
        rig.surface, rig.surface.ui(PillAgentUi(base, controller)), { RunConfig() }, model, { rig.world.permissions }, access = { "" }, audit = audit,
        settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now }, numbered = labels,
    )

    fun run(scope: CoroutineScope, text: String): Deferred<RunResult> = scope.async {
        rig.surface.newRun()
        agent.run(Utterance.spoken(text), mode)
    }

    /** Waits until the pill is up. */
    suspend fun pill(): ConfirmView {
        withTimeout(5_000) { while (controller.view == null) yield() }
        return controller.view!!
    }

    /** A real press on Allow, long after the arm delay. */
    fun allow(): Boolean { now += 10_000; return PillFx.press(controller, now) }

    fun cancelByTouch(): Boolean { now += 10_000; return PillFx.press(controller, now, allow = false) }

    fun script(vararg replies: String) = Scripted(*replies)
}
