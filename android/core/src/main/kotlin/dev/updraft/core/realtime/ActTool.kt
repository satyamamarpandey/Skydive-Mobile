package dev.updraft.core.realtime

import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.MAX_CONFIRMS_PER_RUN
import dev.updraft.core.gate.Mode
import dev.updraft.core.provider.redact

/** What one `act` call came to, for the model and for the controller. */
class ActOutcome(val text: String, val confirms: Int, val frameWanted: Boolean)

/** The only thing the realtime tool can reach. The one implementation is [AgentActRunner]: the Agent's own loop. */
fun interface ActRunner {
    suspend fun run(said: String, lines: String, confirmsBefore: Int): ActOutcome
}

/** Feeds `act(lines)` to the Agent exactly as a typed model's output: LineParser, `gate`, `deviceGate`, confirmation, token, Actor. */
class AgentActRunner(private val agent: Agent, private val mode: Mode = Mode.DRIVE) : ActRunner {
    override suspend fun run(said: String, lines: String, confirmsBefore: Int): ActOutcome {
        val r = agent.runToolLines(said, lines, confirmsBefore, mode)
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
    /** Frames the session may send (each needs a `look` and passes [dev.updraft.core.act.DeviceSurface.image]). */
    val maxFrames: Int = 5,
    /** The most the person's recent words kept as the gate's task. */
    val saidChars: Int = 300,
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
    private val said = ArrayDeque<String>()
    private var callsThisTurn = 0

    @Volatile var confirms = 0
        private set

    @Volatile var calls = 0
        private set

    @Volatile var lastFrameWanted = false
        private set

    /** The person's own words (the provider's transcript of the microphone), newest last. Resets the per-turn tool-call count. */
    @Synchronized
    fun userSaid(text: String) {
        callsThisTurn = 0
        val t = text.trim()
        if (t.isEmpty()) return
        said.addLast(t.take(limits.saidChars))
        while (said.size > 3) said.removeFirst()
    }

    /** The person started speaking: a new turn. */
    @Synchronized fun newTurn() { callsThisTurn = 0 }

    @Synchronized fun task(): String = said.joinToString(" ").takeLast(limits.saidChars)

    @Synchronized fun forget() { said.clear(); callsThisTurn = 0; confirms = 0 }

    suspend fun handle(call: RealtimeEvent.ToolCall): String {
        lastFrameWanted = false
        if (call.name != ActToolSpec.NAME) return out("refused: there is no tool called that")
        if (!allowed) return out("refused: Updraft in this build does not act on what a model plans. Explain instead, and the person can do it themselves.")
        val lines = call.lines ?: return out("not run: the arguments must be one string called lines")
        if (lines.isBlank()) return out("not run: no command lines were written")
        val task: String
        synchronized(this) {
            if (callsThisTurn >= limits.maxToolCallsPerTurn) return out("refused: too many actions without the person speaking; wait for them")
            if (confirms >= MAX_CONFIRMS_PER_RUN) return out("refused: Updraft already asked the person $MAX_CONFIRMS_PER_RUN times in this session. Start a new one to continue.")
            callsThisTurn++
            calls++
            task = task()
        }
        val r = try { runner.run(task, lines, confirms) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { return out("failed: the action could not be run") }
        confirms = r.confirms
        lastFrameWanted = r.frameWanted
        return out(r.text)
    }

    private fun out(text: String) = redact(text, key)
}
