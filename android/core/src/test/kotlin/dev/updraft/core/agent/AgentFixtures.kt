package dev.updraft.core.agent

import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.driver.ExecOpts
import dev.updraft.core.driver.ExecResult
import dev.updraft.core.driver.Frame
import dev.updraft.core.driver.FrontApp
import dev.updraft.core.driver.GateToken
import dev.updraft.core.driver.ImageReason
import dev.updraft.core.driver.Screen
import dev.updraft.core.driver.ScreenKind
import dev.updraft.core.driver.Surface
import dev.updraft.core.gate.Verdict
import dev.updraft.core.policy.AppRegistry
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.Permissions
import dev.updraft.core.policy.PracticePolicy
import dev.updraft.core.policy.PracticeRegistry
import dev.updraft.core.provider.ModelRequest
import dev.updraft.core.provider.ModelStream
import dev.updraft.core.policy.Surface as GateSurface
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** Shared test doubles: the Kotlin twin of `tests/unit/helpers.mjs` (FakeSurface, scripted, memoryStorage). */
object Fx {
    val policy = PracticePolicy()
    val registry: PracticeRegistry = policy.registry

    fun base(): Permissions = policy.reconcile(policy.default(), registry.ids, 1_000L)
    fun on(p: Permissions, vararg ids: String): Permissions = ids.fold(p) { q, id -> policy.setApp(q, id, true) }
    fun cap(p: Permissions, id: String, cap: Cap, on: Boolean): Permissions = policy.setCap(p, id, cap, on)
    fun recommended(): Permissions = policy.applyRecommended(base(), 1_000L)

    private fun j(v: Any?): JsonElement = when (v) {
        is Boolean -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        else -> JsonPrimitive(v.toString())
    }

    /** One row of the element table. `extra` holds the optional flags (`app`, `risk`, `opens`, `sens`, `preview` ...). */
    fun row(id: Int, role: String, name: String, vararg extra: Pair<String, Any>, x: Int = 0, y: Int = 0, w: Int = 8, h: Int = 8): Element =
        Element.of(id, name, role, x, y, w, h, extra.associate { it.first to j(it.second) })

    fun cfg() = RunConfig()
}

/** A scripted model: each call returns the next reply as chunks of nine characters. */
class Scripted(private val replies: List<String>) : ModelStream {
    val calls = ArrayList<ModelRequest>()
    private var i = 0

    constructor(vararg r: String) : this(r.toList())

    override fun stream(req: ModelRequest): Flow<String> = flow {
        calls.add(req)
        val text = replies[minOf(i++, replies.size - 1)]
        var k = 0
        while (k < text.length) { emit(text.substring(k, minOf(text.length, k + 9))); k += 9 }
    }
}

class Executed(val cmd: Command, val opts: ExecOpts, val token: GateToken)

/** An in-memory phone. [resolveOverride] gets the command and how many times `resolve` was called before. */
class FakeSurface(
    var app: String = "home",
    var elements: List<Element> = emptyList(),
    var resolveOverride: ((Command, Int) -> Element?)? = null,
    val kind: ScreenKind = ScreenKind.PHONE,
    val width: Double = 360.0,
    val height: Double = 720.0,
    override val gateSurface: GateSurface? = GateSurface.PHONE,
) : Surface {
    override val registry: AppRegistry = Fx.registry
    val executed = ArrayList<Executed>()
    var resolveCalls = 0
    var homed = 0
    var nextApp: String? = null
    var appKey = ""
    var onExecute: ((FakeSurface) -> Unit)? = null
    var resultText = "ok"
    var focus: Element? = null
    var frames = ArrayList<ImageReason>()
    var snapshots = 0
    var onSnapshot: ((FakeSurface, Int) -> Unit)? = null

    override suspend fun snapshot(): Screen {
        onSnapshot?.invoke(this, snapshots++)
        return snap()
    }

    private fun snap(): Screen =
        if (kind == ScreenKind.PHOTO) Screen(ScreenKind.PHOTO, width, height)
        else Screen(ScreenKind.PHONE, width, height, Fx.registry.appName(app), app, elements)

    override fun currentApp(): FrontApp {
        val id = if (kind == ScreenKind.PHOTO) appKey else app
        return if (id.isEmpty()) FrontApp.Unknown else FrontApp.Known(id)
    }

    override fun resolve(cmd: Command): Element? {
        val n = resolveCalls++
        resolveOverride?.let { return it(cmd, n) }
        val id = cmd.args.element?.id ?: return null
        return elements.firstOrNull { it.id == id }
    }

    override fun focused(): Element? = focus

    override suspend fun execute(cmd: Command, token: GateToken, opts: ExecOpts): ExecResult {
        executed.add(Executed(cmd, opts, token))
        nextApp?.let { app = it }
        onExecute?.invoke(this)
        return ExecResult(true, resultText)
    }

    override suspend fun image(reason: ImageReason): Frame? { frames.add(reason); return Frame("data:image/png;base64,AAAA", "image/png") }

    override suspend fun home() { homed++; app = "home" }
}

class StepLog : AgentUi {
    val steps = ArrayList<StepInfo>()
    val said = ArrayList<String>()
    var confirmHandler: suspend (Command, Verdict, Element?, ConfirmInfo) -> Boolean = { _, _, _, _ -> false }
    var cancelled = 0
    val paused = ArrayList<Boolean>()
    override fun step(info: StepInfo) { steps.add(info) }
    override fun say(text: String, key: String?) { said.add(text) }
    override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean = confirmHandler(cmd, decision, target, info)
    override fun cancelConfirm() { cancelled++ }
    override fun paused(on: Boolean, reason: String) { paused.add(on) }
}

class Rig(
    val surface: FakeSurface,
    val model: Scripted,
    val ui: StepLog = StepLog(),
    var perms: Permissions?,
    val audit: AuditLog = AuditLog(MemoryAuditStore()),
    settle: Settle = Settle.none,
    fly: Int = 0,
    overlay: Overlay? = null,
    native: Boolean = false,
) {
    val agent = Agent(
        surface = surface, ui = ui, config = { Fx.cfg() }, model = model, policy = { perms }, access = { Fx.policy.accessSummary(it) },
        audit = audit, overlay = overlay, settle = settle, fly = fly, native = native,
    )
}
