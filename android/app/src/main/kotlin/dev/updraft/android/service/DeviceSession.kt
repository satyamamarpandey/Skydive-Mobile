package dev.updraft.android.service

import dev.updraft.core.act.DeviceSurface
import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.RunResult
import dev.updraft.core.agent.Settle
import dev.updraft.core.agent.Utterance
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.gate.Mode
import dev.updraft.core.i18n.I18n
import dev.updraft.core.policy.Permissions
import dev.updraft.core.provider.ModelRequest
import dev.updraft.core.provider.ModelStream
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * One planner loop over the phone (docs/NATIVE-APPS-SPEC.md 3.2, 4.14): an [Agent] on a [DeviceSurface] whose confirmations are known to
 * the Actor. Instant commands, numbers and workflows reach the Actor through the loop as the person's own words, in every mode.
 *
 * What the model may do depends on how the session was built, not on a setting. A session made by [DeviceSessions.standard] (every
 * flavor) lets the model explain, point, draw and plan a dry run, and nothing it writes can reach the executor: in Drive the stream the
 * agent reads from is empty, and the surface's `deviceGate` refuses a model-written action (two independent layers, 7.7). Only
 * `ModelDriveSession` of the `full` flavor builds one with [modelDrives].
 */
class DeviceSession internal constructor(
    val surface: DeviceSurface,
    ui: AgentUi,
    config: () -> RunConfig,
    private val model: ModelStream,
    policy: () -> Permissions?,
    audit: AuditLog?,
    settle: Settle,
    i18n: I18n?,
    private val modelDrives: Boolean,
    /** The ink layer's hand (pointer, marks) and the spoken-number commands; null in a session with no overlay (tests, a headless run). */
    overlay: dev.updraft.core.agent.Overlay? = null,
    numbered: dev.updraft.core.overlay.NumberResolver? = null,
    /** Told when a run starts (true) and ends (false): the service is Running while it is, which is what asks the OS for key events (4.6). */
    private val onRunState: (Boolean) -> Unit = {},
) {
    @Volatile private var mode: Mode = Mode.DRY_RUN

    private val guarded = ModelStream { req: ModelRequest ->
        val flow: Flow<String> = if (mode == Mode.DRIVE && !modelDrives) emptyFlow() else model.stream(req)
        flow
    }

    val agent = Agent(
        surface = surface, ui = surface.ui(ui), config = config, model = guarded, policy = policy, audit = audit, settle = settle, i18n = i18n,
        native = true,
        access = { p -> surface.deviceAccess(p) },
        overlay = overlay,
        numbered = numbered,
    )

    /** Starts a run for what the person said or typed in Updraft's own UI (A14): the type has no other way to be made. */
    suspend fun run(task: Utterance, runMode: Mode, tag: String? = null): RunResult {
        mode = runMode
        surface.newRun()
        onRunState(true)
        try {
            return agent.run(task, runMode, tag)
        } finally {
            onRunState(false)
        }
    }

    fun stop() {
        agent.stop()
        surface.stop()
    }
}

object DeviceSessions {
    /** A session in which model output can never be carried out: every flavor may build it. */
    internal fun standard(
        surface: DeviceSurface, ui: AgentUi, config: () -> RunConfig, model: ModelStream, policy: () -> Permissions?, audit: AuditLog?, settle: Settle, i18n: I18n? = null,
        overlay: dev.updraft.core.agent.Overlay? = null, numbered: dev.updraft.core.overlay.NumberResolver? = null, onRunState: (Boolean) -> Unit = {},
    ): DeviceSession = DeviceSession(surface, ui, config, model, policy, audit, settle, i18n, modelDrives = false, overlay = overlay, numbered = numbered, onRunState = onRunState)
}
