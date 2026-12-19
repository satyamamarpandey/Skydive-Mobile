package dev.updraft.android.service

import dev.updraft.core.act.DeviceSurface
import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.RunResult
import dev.updraft.core.agent.Settle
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
    )

    suspend fun run(task: String, runMode: Mode, tag: String? = null): RunResult {
        mode = runMode
        surface.newRun()
        return agent.run(task, runMode, tag)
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
    ): DeviceSession = DeviceSession(surface, ui, config, model, policy, audit, settle, i18n, modelDrives = false)
}
