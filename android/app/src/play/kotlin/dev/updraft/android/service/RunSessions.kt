package dev.updraft.android.service

import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.Settle
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.policy.Permissions
import dev.updraft.core.provider.ModelStream
import dev.updraft.core.settings.AskLevel

/** `play`: the session of the host is a standard one. There is no class in this flavor that lets the model's output reach the executor (N6, 7.7). */
internal object RunSessions {
    /** No tail is planned in this flavor (REALTIME-VOICE-SPEC 6.2): what the instant grammar cannot do is said, not asked of a model, and a prelude is dropped. */
    const val TAIL = false

    fun build(
        host: ServiceHost, ask: () -> AskLevel, base: AgentUi, config: () -> RunConfig, model: ModelStream, policy: () -> Permissions?, audit: AuditLog?, settle: Settle,
    ): DeviceSession = host.standardSession(host.surface(ask, modelMayAct = false), base, config, model, policy, audit, settle)
}
