package dev.updraft.core.realtime

import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.MAX_CONFIRMS_PER_RUN
import dev.updraft.core.gate.Mode
import dev.updraft.core.provider.redact

/** What one `act` call came to, for the model and for the controller. */
class ActOutcome(val text: String, val confirms: Int, val frameWanted: Boolean)

/** The only thing the realtime tool can reach. The one implementation is [AgentActRunner]: the Agent's own loop. */
fun interface ActRunner {
    suspend fun run(lines: String, confirmsBefore: Int): ActOutcome
}

/** Feeds `act(lines)` to the Agent exactly as a typed model's output: LineParser, `gate`, `deviceGate`, confirmation, token, Actor. */
class AgentActRunner(private val agent: Agent, private val mode: Mode = Mode.DRIVE) : ActRunner {
    override suspend fun run(lines: String, confirmsBefore: Int): ActOutcome {
        val r = agent.runToolLines(lines, confirmsBefore, mode)
        return ActOutcome(r.text, r.confirms, r.looked)
    }

    /** The screen as the realtime model sees it (the model view). */
    suspend fun screen(): String? = agent.modelScreenText()
}

class RealtimeLimits(
    /** The whole session. */
    val maxSessionMs: Long = 30 * 60_000L,
    /** No speech from either side (spec 4.9: 10 minutes). */
    val idleMs: Long = 10 * 60_000L,
    /** Calls of `act` between one thing the person said and the next. */
    val maxToolCallsPerTurn: Int = 4,
    /**
     * Calls of `act` in the whole session. The per-turn count is reset by a transcript, and a transcript is a message of the provider (or the echo of the
     * model's own voice), so it cannot be the only limit on a model that keeps calling.
     */
    val maxToolCalls: Int = 60,
    /** Frames the session may send (each needs a `look` and passes [dev.updraft.core.act.DeviceSurface.image]). */
    val maxFrames: Int = 5,
    /** Screen context pushes are at least this far apart. */
    val minContextGapMs: Long = 1_500L,
)

/**
 * The `act` tool of a realtime session. [allowed] false (the `play` flavor) means the tool is not even declared to the provider, and a call that
 * arrives anyway is refused without reaching [runner]; in the `full` flavor a call runs [runner] with `Origin.MODEL`, so `play`'s device gate
 * would refuse it again even if this class were wrong. The output text is data and passes [redact] before it leaves.
 */
class ActToolHandler(
    val allowed: Boolean,
    private val runner: ActRunner,
    private val limits: RealtimeLimits = RealtimeLimits(),
    private val key: String = "",
) {
    private var callsThisTurn = 0

    @Volatile var confirms = 0
        private set

    @Volatile var calls = 0
        private set

    @Volatile var lastFrameWanted = false
        private set

    /**
     * The provider reported words from the microphone. They open a new turn (the per-turn tool-call count starts again) and nothing else: the text is
     * not kept and is never the gate's task. It comes from the provider's server, and the microphone it was made from also hears the model's own
     * voice and whatever plays nearby, so it does not prove what the person said (driver.md section 16 rule 2).
     */
    @Synchronized
    fun userSaid(text: String) {
        if (text.isBlank()) return
        callsThisTurn = 0
    }

    /** The person touched the screen or the pill: a new turn. */
    @Synchronized fun newTurn() { callsThisTurn = 0 }

    @Synchronized fun forget() { callsThisTurn = 0; confirms = 0; calls = 0 }

    suspend fun handle(call: RealtimeEvent.ToolCall): String {
        lastFrameWanted = false
        if (call.name != ActToolSpec.NAME) return out("refused: there is no tool called that")
        if (!allowed) return out("refused: Updraft in this build does not act on what a model plans. Explain instead, and the person can do it themselves.")
        val lines = call.lines ?: return out("not run: the arguments must be one string called lines")
        if (lines.isBlank()) return out("not run: no command lines were written")
        synchronized(this) {
            if (calls >= limits.maxToolCalls) return out("refused: this conversation has acted as often as one conversation may. Start a new one to continue.")
            if (callsThisTurn >= limits.maxToolCallsPerTurn) return out("refused: too many actions without the person speaking; wait for them")
            if (confirms >= MAX_CONFIRMS_PER_RUN) return out("refused: Updraft already asked the person $MAX_CONFIRMS_PER_RUN times in this session. Start a new one to continue.")
            callsThisTurn++
            calls++
        }
        val r = try { runner.run(lines, confirms) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { return out("failed: the action could not be run") }
        confirms = r.confirms
        lastFrameWanted = r.frameWanted
        return out(r.text)
    }

    private fun out(text: String) = redact(text, key)
}
