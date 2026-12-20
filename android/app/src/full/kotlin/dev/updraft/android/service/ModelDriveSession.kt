package dev.updraft.android.service

import dev.updraft.core.act.DeviceSurface
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.RunResult
import dev.updraft.core.agent.Settle
import dev.updraft.core.agent.Utterance
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.gate.Mode
import dev.updraft.core.i18n.I18n
import dev.updraft.core.policy.Permissions
import dev.updraft.core.provider.ModelStream

/**
 * Model-planned Drive (docs/NATIVE-APPS-SPEC.md N6, 7.7). This class exists only in `src/full`: the `play` flavor has no class, no
 * constructor call and no flag that can make the model's output reach the executor. A run is still gated like any other: the ported gate,
 * `deviceGate`, the confirmation, and the token checked by the hands right before it acts.
 */
class ModelDriveSession private constructor(private val session: DeviceSession) {
    suspend fun run(task: Utterance, tag: String? = null): RunResult = session.run(task, Mode.DRIVE, tag)

    fun stop() = session.stop()

    val surface: DeviceSurface get() = session.surface

    /** The underlying session, for the host's kill switch to know it. */
    internal val device: DeviceSession get() = session

    companion object {
        /** [surface] must have been built with `modelMayAct = true` (the host's `surface(ask, modelMayAct = true)`). */
        internal fun create(
            surface: DeviceSurface, ui: AgentUi, config: () -> RunConfig, model: ModelStream, policy: () -> Permissions?, audit: AuditLog?, settle: Settle, i18n: I18n? = null,
            overlay: dev.updraft.core.agent.Overlay? = null, numbered: dev.updraft.core.overlay.NumberResolver? = null, onRunState: (Boolean) -> Unit = {},
            memory: dev.updraft.core.agent.FollowUpMemory? = null,
        ): ModelDriveSession = ModelDriveSession(DeviceSession(surface, ui, config, model, policy, audit, settle, i18n, modelDrives = true, overlay = overlay, numbered = numbered, onRunState = onRunState, memory = memory))
    }
}
