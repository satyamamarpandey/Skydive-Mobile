package dev.updraft.android.service

import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.Settle
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.policy.Permissions
import dev.updraft.core.provider.ModelStream
import dev.updraft.core.settings.AskLevel

/** `full`: the session of the host is a [ModelDriveSession], whose surface lets a model-planned run act through the same gates, token and hands (N6). */
internal object RunSessions {
    /** The tail of a sentence (REALTIME-VOICE-SPEC 6.2) may be planned by the model, with a prelude of what already ran (A-S4). */
    const val TAIL = true

    fun build(
        host: ServiceHost, ask: () -> AskLevel, base: AgentUi, config: () -> RunConfig, model: ModelStream, policy: () -> Permissions?, audit: AuditLog?, settle: Settle,
    ): DeviceSession {
        val surface = host.surface(ask, modelMayAct = true)
        val ui = host.sessionUi(surface, base)
        return host.bind(ModelDriveSession.create(surface, ui, config, model, policy, audit, settle, null, host.ink, host.labels, host::onRunState, host.followUp).device)
    }
}
