package dev.updraft.core.act

import dev.updraft.core.agent.Settle
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Verb
import dev.updraft.core.driver.ExecResult
import kotlinx.coroutines.delay

/**
 * The settle hook of docs/NATIVE-APPS-SPEC.md 4.4: after an acting command, wait until [quietMs] pass with no content event, at most
 * [maxMs] ([openMaxMs] after `open`). After a show verb or a dry-run step (`result` null) nothing changed, so it returns at once.
 * [note] is called for every admitted accessibility event (the service does it); the events themselves are never looked at.
 */
class EventSettle(
    private val clock: () -> Long = System::currentTimeMillis,
    private val quietMs: Long = 120,
    private val maxMs: Long = 600,
    private val openMaxMs: Long = 1500,
    private val stepMs: Long = 20,
) : Settle {
    @Volatile private var lastEvent = 0L

    fun note() { lastEvent = clock() }

    override suspend fun settle(cmd: Command, result: ExecResult?) {
        if (result == null) return
        val start = clock()
        lastEvent = maxOf(lastEvent, start)
        val limit = if (cmd.verb == Verb.OPEN) openMaxMs else maxMs
        while (true) {
            val now = clock()
            if (now - start >= limit || now - lastEvent >= quietMs) return
            delay(stepMs)
        }
    }
}
