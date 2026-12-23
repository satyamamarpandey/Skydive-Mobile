package dev.updraft.core.agent

import dev.updraft.core.audit.AuditEntry
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.auditDescribe
import dev.updraft.core.commands.Bounds
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.LineParser
import dev.updraft.core.commands.ReadWhat
import dev.updraft.core.commands.ScrollGoal
import dev.updraft.core.commands.MAX_LABEL_CHARS
import dev.updraft.core.commands.MUTATING
import dev.updraft.core.commands.OBSERVE_VERBS
import dev.updraft.core.commands.ParseError
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.ParsedLine
import dev.updraft.core.commands.parseLine
import dev.updraft.core.commands.quote
import dev.updraft.core.commands.SHOW_VERBS
import dev.updraft.core.commands.Verb
import dev.updraft.core.commands.targetPoint
import dev.updraft.core.act.DeviceReasons
import dev.updraft.core.device.ClockCall
import dev.updraft.core.device.HandOff
import dev.updraft.core.driver.DeviceContext
import dev.updraft.core.driver.DeviceGate
import dev.updraft.core.driver.ExecOpts
import dev.updraft.core.driver.ExecResult
import dev.updraft.core.driver.Frame
import dev.updraft.core.driver.GateToken
import dev.updraft.core.driver.ImageReason
import dev.updraft.core.driver.Origin
import dev.updraft.core.driver.Screen
import dev.updraft.core.driver.ScreenKind
import dev.updraft.core.driver.Surface
import dev.updraft.core.gate.GateContext
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.Part
import dev.updraft.core.gate.SafetyGate
import dev.updraft.core.gate.TargetRef
import dev.updraft.core.gate.Verdict
import dev.updraft.core.gate.describeI18n
import dev.updraft.core.gate.describeParts
import dev.updraft.core.i18n.I18n
import dev.updraft.core.overlay.LabelSession
import dev.updraft.core.overlay.NumberOutcome
import dev.updraft.core.overlay.NumberResolver
import dev.updraft.core.voice.DictationSession
import dev.updraft.core.instant.DeviceMatch
import dev.updraft.core.instant.DeviceMatcher
import dev.updraft.core.instant.InstantMatcher
import dev.updraft.core.instant.ScreenSize
import dev.updraft.core.policy.AppRef
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.ModelView
import dev.updraft.core.policy.Permissions
import dev.updraft.core.policy.Surface as GateSurface
import dev.updraft.core.prompt.Prompts
import dev.updraft.core.prompt.omitElementTable
import dev.updraft.core.prompt.turnMessage
import dev.updraft.core.provider.Message
import dev.updraft.core.provider.ModelRequest
import dev.updraft.core.provider.ModelStream
import dev.updraft.core.text.displayText
import dev.updraft.core.text.fold
import dev.updraft.core.text.isTruthy
import dev.updraft.core.text.jsString
import dev.updraft.core.policy.HOME
import dev.updraft.core.workflow.LastRun
import dev.updraft.core.workflow.Placeholders
import dev.updraft.core.workflow.RanStep
import dev.updraft.core.workflow.StepLine
import dev.updraft.core.workflow.WorkflowCodec
import dev.updraft.core.workflow.WorkflowLimits
import dev.updraft.core.workflow.WorkflowResult
import dev.updraft.core.workflow.WorkflowStart
import dev.updraft.core.workflow.WorkflowStartSource
import java.util.concurrent.atomic.AtomicBoolean
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val MAX_TURNS = 8
const val MAX_COMMANDS_PER_TURN = 14
const val MAX_CONFIRMS_PER_RUN = 3
const val MAX_TOOL_LINES_CHARS = 2000
const val MAX_TOOL_RESULT_CHARS = 6000
const val TOUCH_LINE = "the user touched the screen; look at it again"

/** True when [text] already appears in the user's own words (after folding), so the model added nothing. */
fun containedIn(text: String, task: String): Boolean {
    val t = fold(text)
    return t.isEmpty() || fold(task).contains(t)
}

private fun jsJoin(v: kotlinx.serialization.json.JsonElement?): String = v.jsString() ?: ""

/**
 * What the user approved, to compare with what is under the command now: `app|role|name|risk|opens|idName`. The first five are the PWA's
 * (js/agent.js); `idName` is the native addition of docs/NATIVE-APPS-SPEC.md 6.6 rule 2 (a field has no name, so two fields differ only by
 * their id) and is empty on a surface that has none, so a PWA row compares exactly as before.
 */
fun signature(t: Element?): String {
    if (t == null) return ""
    val j = t.json
    return listOf("app", "role", "name", "risk", "opens", "idName").joinToString("|") { jsJoin(j[it]) }
}

/** The settings the loop reads fresh for every run. */
class RunConfig(val language: String = "", val langs: List<String>? = null)

/** What a step looked like, for the steps list. [loc] is the translated form when an [I18n] was given. */
class StepInfo(
    val status: String,
    val detail: String = "",
    val desc: String = "",
    val parts: List<Part> = emptyList(),
    val loc: dev.updraft.core.gate.Described? = null,
    val decision: Verdict? = null,
    val detailKey: String? = null,
)

class ConfirmInfo(val modelWritten: Boolean)

class Blocked(val app: String, val cap: String, val code: String, val reason: String)

class RunResult(
    var ok: Boolean = true,
    var summary: String = "",
    var turns: Int = 0,
    var commands: Int = 0,
    var instant: Boolean = false,
    var blocked: Blocked? = null,
    /**
     * A streamed clause (REALTIME-VOICE-SPEC 5.2 condition 5, 6.3) whose verdict was not plain `run`, or that is not a local command: nothing was
     * shown, asked, recorded or done, and the clause is judged again at the final transcript in the normal way.
     */
    var deferred: Boolean = false,
    /**
     * The run ended because a hand-off opened another app's screen (docs/PHONE-COVERAGE-SPEC.md 5.3 rule 4, invariant C-3), or because the person asked to see a
     * system surface Updraft does not read. Nothing was read or done there, and Home was not pressed.
     */
    var handedOff: Boolean = false,
    /** Nothing the loop could carry out came of the request: it was no instant command or number, and the model (when there was one) wrote no command and no answer. The host tells the person (7.7). */
    var unmatched: Boolean = false,
    /** A Dry-run planned steps and changed nothing. The host says so in words (a rehearsal is not a result). */
    var rehearsal: Boolean = false,
    /** The code of the last refusal that did not end the run with a permission block (for example `unresolved`: a name that matched no control); empty when none. */
    var refusalCode: String = "",
)

/** The screen of the person's phone: everything the loop shows. Defaults do nothing. */
/**
 * What `read` hands to the speaker: screen text the person asked to hear. The constructor is internal and used in one place (`Agent.readAloud`; a source scan
 * checks it); [more] says that part of the screen was left for "continue". [toString] never prints the text (A15).
 */
class ScreenReading internal constructor(val text: String, val more: Boolean) {
    override fun toString(): String = "ScreenReading(${text.length})"
}

interface AgentUi {
    /** The screen read aloud for the person (`read`, 5.9): the one road from screen text to the loudspeaker. Only [Agent]'s read path makes a [ScreenReading]. */
    fun read(reading: ScreenReading) {}

    /** Dictation opened (true) or ended (false): the status pill says "Dictating" with Stop, and the service is Running while it is (5.6). */
    fun dictation(on: Boolean) {}

    fun state(state: String, label: String) {}
    fun step(info: StepInfo) {}
    fun say(text: String, key: String? = null) {}

    /**
     * A device action ran (docs/PHONE-COVERAGE-SPEC.md 5.4 G9, 5.11): "Opening the dialer with 555 0100", "Alarm at 7:30 in the morning". [text] is Updraft's own
     * sentence around the person's own words (the number, the place) and the name of the app that was opened; nothing a screen showed and nothing a model wrote is
     * in it. The host says it aloud to a person who spoke, whatever "speak replies" says and whichever app is in front: it is how the person hears that a voice,
     * perhaps not theirs, just opened something. A screen that only shows what is said may leave the default.
     */
    fun announce(text: String) { say(text) }
    fun answer(text: String) {}
    fun done(result: RunResult) {}
    fun error(message: String) {}
    fun blocked(blocked: Blocked, result: RunResult) {}

    /** Ask the person. Never answered by the agent. A pending call is cancelled when the run pauses (it is not a decline). */
    suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean = false
    fun cancelConfirm() {}
    fun paused(on: Boolean, reason: String) {}
}

/** The companion and ink layer (optional). */
interface Overlay {
    suspend fun moveTo(x: Double, y: Double, label: String?, ms: Int) {}
    fun setState(state: String, label: String) {}
    fun pulse() {}
    fun clear() {}
    fun draw(cmd: Command): Pair<Double, Double>? = null
}

/**
 * The settle hook (replaces the PWA's fixed `pace`): called after a command that is not followed by another in the same batch,
 * to wait until the screen has settled. [result] is the execution result for an acting command, null for the others.
 * A driver passes one that waits for accessibility events; [Settle.pace] is the fixed delay of the PWA.
 */
fun interface Settle {
    suspend fun settle(cmd: Command, result: ExecResult?)

    companion object {
        val none = Settle { _, _ -> }
        fun pace(ms: Long) = Settle { _, _ -> if (ms > 0) delay(ms) }
    }
}

private class Stopped : RuntimeException("stopped", null, false, false)
private class BreakStream : RuntimeException(null, null, false, false)

private sealed interface ConfirmOutcome {
    data object Paused : ConfirmOutcome
    data class Answer(val ok: Boolean) : ConfirmOutcome
}

private class TurnState {
    val results = ArrayList<String>()
    var acted = 0
    var done: String? = null
    var count = 0
    var refused = 0
    var ran = 0
    var failed: String? = null
    var lastRefusal = ""
    var lastRefusalCode = ""
    var declined = false

    /** A hand-off or a system surface was shown for the person to use: the run is over. */
    var handedOff = false

    /** `look` was written: another turn is needed to deliver the frame. */
    var looked = false
}

/**
 * The planner loop (js/agent.js; Freefall's brain/loop.py). Each turn: read the screen, reduce it to the model view the
 * permissions allow, send it with the task, stream the reply, and run every command line the moment its newline arrives,
 * through the safety gate, the platform's [DeviceGate] and the current mode. Fresh screen next turn, until `done`, a stop, a
 * permission refusal (which ends the run), or the turn limit.
 *
 * The loop is the only code that decides what runs: it issues a [GateToken] after the gate said run, and a driver that has no
 * token cannot act. [policy] is read fresh for every command (null fails closed).
 */
class Agent(
    var surface: Surface,
    private val ui: AgentUi = object : AgentUi {},
    private val config: () -> RunConfig,
    private val model: ModelStream,
    private val policy: () -> Permissions?,
    private val access: (Permissions) -> String = { "" },
    private val audit: AuditLog? = null,
    var overlay: Overlay? = null,
    private val settle: Settle = Settle.pace(260),
    private val fly: Int = 180,
    private val i18n: I18n? = null,
    private val native: Boolean = false,
    private val clock: () -> Long = System::currentTimeMillis,
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Spoken numbers ("show numbers", "click 2"): looked at before the instant grammars; null on a driver without an overlay. */
    private val numbered: NumberResolver? = null,
    /** Follow-up memory (4.10): the last few finished tasks, shown to the model on the first turn of the next one. Null: none. */
    private val memory: FollowUpMemory? = null,
    /** How long a workflow step waits for the app it was recorded in to be in front (4.11). */
    private val frontWaitMs: Long = 2_500L,
    /** Why a dictation must end now though nothing was said: "call" (the phone rings or is in a call), "held" (the account's `ActionHold`), or null. */
    private val phoneBusy: () -> String? = { null },
) {
    val instant = InstantMatcher(clock)

    /** The device phrases (docs/PHONE-COVERAGE-SPEC.md 5.1): consulted after the numbers and before [instant], never for a streamed clause (R13) and only with the native grammar. */
    val deviceWords = DeviceMatcher(clock)

    /** Dictation (5.6): state inside the agent. It makes no `Utterance`; a spoken segment becomes one `type` line with the person's origin. */
    private val dictation = DictationSession(clock)

    /** True while a dictation is open. The voice code switches off early commands and clause streaming while it is: a dictated sentence may begin with "back". */
    val dictating: Boolean get() = dictation.isOpen

    /** Ends a dictation now, with nothing said (the screen went off or locked). */
    fun endDictation() = closeDictation(false)

    /** The clock's call: ends a dictation after 20 seconds of silence or 5 minutes in all. Looks at nothing on the screen. */
    fun dictationTick() { dictation.due()?.let { closeDictation(true) } }

    private fun closeDictation(say: Boolean) {
        if (!dictation.end()) return
        ui.dictation(false)
        if (say) ui.say("Dictation ended.", "n.dictation.ended")
    }

    private val runningFlag = AtomicBoolean(false)
    val running: Boolean get() = runningFlag.get()

    /** The command lines of the last run that took a local command (a number, a device phrase or the instant grammar), or null: what the loop itself parsed and handled. For the tests and the coverage runner. */
    @Volatile var lastLocalLines: String? = null
        private set

    @Volatile var paused = false
        private set
    @Volatile private var stopped = false
    @Volatile private var discard = false
    @Volatile private var touched = false
    @Volatile private var pauseReason = "touch"
    @Volatile private var turnJob: Job? = null
    @Volatile private var wake: CompletableDeferred<Unit>? = null
    @Volatile private var confirmBox: CompletableDeferred<ConfirmOutcome>? = null

    private var mode = Mode.DRIVE

    /** A command of this run was only simulated (a Dry-run). */
    private var simulated = false
    private var task = ""
    private var spoken = true
    private var intent: String? = null
    private var kind = ScreenKind.PHONE
    private var confirms = 0
    private var blocked: Blocked? = null
    private var lookNext = false

    /** The notes the model wrote this run. */
    val notes = ArrayList<String>()

    /** The say, answer and show commands that ran (what "Save guide" keeps). */
    val executed = ArrayList<Command>()

    /** The acting commands the Actor reported as run in the current task, in order (what "save what I just did" keeps, 4.11). A workflow run adds none. */
    private val ran = ArrayList<RanStep>()
    private var recording = false

    @Volatile private var last: LastRun? = null

    /** The last task that did something: its words and the steps that ran. In memory only; null after [forgetLastRun]. */
    fun lastRun(): LastRun? = last

    /** Stop-all, Revoke all, screen lock and a provider change forget what the last task did, like [FollowUpMemory] (4.10). */
    fun forgetLastRun() { last = null; readMemo = null; deviceWords.forget() }

    /** Where "continue" goes on after a long `read` (5.9): a fingerprint of the pieces and the index of the next one. No text is kept. */
    private class ReadMemo(val fingerprint: Int, val next: Int, val at: Long)
    @Volatile private var readMemo: ReadMemo? = null

    private var turn = TurnState()

    /** The run in hand is one streamed clause (see [run]); set by it, read by [handle]. */
    @Volatile private var streaming = false
    @Volatile private var streamDeferred = false
    val turnCommandCount: Int get() = turn.count
    val turnDeclined: Boolean get() = turn.declined

    var firstTokenMs = ArrayList<Int>()
        private set

    private val gate: SafetyGate get() = SafetyGate(surface.registry)

    /** Stop works at any time, also while paused or waiting for a confirmation (I9). */
    fun stop() {
        closeDictation(false) // a stop word, the Stop button and the kill switches end a dictation, run or no run
        if (!running) return
        stopped = true
        turnJob?.cancel()
        confirmBox?.completeExceptionally(Stopped())
        wake?.complete(Unit)
    }

    /** Pause: nothing new runs until [resume]. A pending confirmation is cancelled first and counts as "the screen changed". */
    fun pause(reason: String = "touch"): Boolean {
        closeDictation(false) // a touch ends a dictation
        if (!running || paused || stopped) return false
        paused = true
        pauseReason = reason
        confirmBox?.complete(ConfirmOutcome.Paused)
        ui.cancelConfirm()
        ui.paused(true, reason)
        return true
    }

    /** Never automatic. Drops the rest of the current turn and starts the next one on a fresh snapshot. */
    fun resume(): Boolean {
        if (!paused) return false
        paused = false
        discard = true
        touched = true
        turnJob?.cancel()
        ui.paused(false, pauseReason)
        wake?.complete(Unit)
        return true
    }

    private suspend fun whenResumed() {
        while (paused && !stopped) {
            val d = CompletableDeferred<Unit>()
            wake = d
            if (!(paused && !stopped)) break
            d.await()
        }
        wake = null
        check()
    }

    private fun check() {
        if (stopped) throw Stopped()
    }

    private fun setState(s: String, label: String) {
        overlay?.setState(s, label)
        ui.state(s, label)
    }

    private fun currentPolicy(): Permissions? = try { policy() } catch (_: Exception) { null }

    private fun record(e: AuditEntry) {
        try { audit?.record(e) } catch (_: Exception) { /* the log is best effort */ }
    }

    private fun view(raw: Screen, p: Permissions?): Screen = ModelView.of(raw, p, surface.registry)

    private sealed interface NamedRows {
        data class One(val name: String) : NamedRows
        data class Several(val rows: List<Element>) : NamedRows
    }

    /**
     * Whether the name the person said is a control of this screen (spec 5.5): exactly one named, actionable row of the model view (so a name that `read`
     * hides is never matched: use numbers), or several. Null when no row has it: the sentence was not a command for this screen, and goes on as it would
     * have without the device phrases.
     */
    private fun namedRows(dm: DeviceMatch.ByName, screen: Screen): NamedRows? {
        // `read` may name a line of text; `set` only a slider; everything else a control a finger could press.
        val rows = screen.elements.filter { e ->
            e.json["hidden"] == null && e.name.isNotBlank() && when (dm.verb) {
                "read" -> !e.json["hidden"].isTruthy() && (e.role == "text" || e.json["sens"].isTruthy() || LabelSession.actionable(e))
                "set" -> e.role == "slider" && LabelSession.actionable(e)
                else -> e.role != "text" && LabelSession.actionable(e)
            }
        }
        for (name in dm.names) {
            val want = fold(name)
            if (want.isEmpty()) continue
            val equal = rows.filter { fold(it.name) == want }
            // A name inside a longer one counts only as whole words ("photos" in "Photos (12)", never "all" in "Calls"): a sentence is not a tap on whatever contains its letters.
            val hit = equal.ifEmpty { rows.filter { containsWords(fold(it.name), want) } }
            // The line keeps the person's words (with a capital first letter, as a written name would have): the Actor matches them against the live
            // rows again, by the same rule, so it finds the one row that was found here or none.
            if (hit.size == 1) return NamedRows.One(name.replaceFirstChar { it.titlecase(Locale.ROOT) }.take(MAX_LABEL_CHARS))
            if (hit.size > 1) return NamedRows.Several(hit)
        }
        return null
    }

    private fun containsWords(haystack: String, needle: String): Boolean {
        var from = 0
        while (true) {
            val i = haystack.indexOf(needle, from)
            if (i < 0) return false
            val before = i == 0 || !haystack[i - 1].isLetterOrDigit()
            val after = i + needle.length >= haystack.length || !haystack[i + needle.length].isLetterOrDigit()
            if (before && after) return true
            from = i + 1
        }
    }

    private fun verdictApp(d: Verdict): String = when (d) {
        is Verdict.Run -> d.meta?.app ?: ""
        is Verdict.Simulate -> d.meta.app
        is Verdict.Confirm -> d.meta.app
        is Verdict.Refuse -> d.app ?: ""
    }

    private fun verdictRisk(d: Verdict): String = when (d) {
        is Verdict.Run -> d.meta?.risk ?: ""
        is Verdict.Simulate -> d.meta.risk
        is Verdict.Confirm -> d.meta.risk
        is Verdict.Refuse -> ""
    }

    /**
     * Runs one request the person made by voice or by typing in Updraft's own UI (A14). Resolves to a summary. [runIntent] is the tag of the
     * entry point (never decides anything). This is the only way in from the app: the string overload below is internal to the core.
     */
    suspend fun run(utterance: Utterance, runMode: Mode = Mode.DRIVE, runIntent: String? = null, streamed: Boolean = false, prelude: RunPrelude? = null): RunResult {
        pendingSpoken = utterance.source == UtteranceSource.VOICE
        pendingPrelude = if (streamed) emptyList() else prelude?.done.orEmpty()
        return run(utterance.text, runMode, runIntent, streamed)
    }

    /**
     * What ran before the person finished speaking, for the first turn of the model (6.3). Taken by the next run and cleared: it reaches the planner as text and
     * nowhere else. A streamed clause never has one, and an instant command ignores it.
     */
    @Volatile private var pendingPrelude: List<String> = emptyList()

    /**
     * The sentence of this run was taken as dictation (5.6): its words are the person's text for the field in front, not a request. Nothing of it is kept
     * (no follow-up memory, which the next model run is sent, and no "last run" that could be saved as a workflow), and it never goes on to a model.
     */
    @Volatile private var dictatedRun = false

    /** Whether the request being started was spoken (the typed one runs a web address; a spoken one asks). The string overload below, used by tests only, counts as spoken: the stricter answer. */
    @Volatile private var pendingSpoken = true

    /**
     * [streamed] (the real-time voice layer, docs/REALTIME-VOICE-SPEC.md 6.3): one clause of a sentence that is still being spoken. Only the instant
     * path may run: a command whose verdict is anything but plain `run` (confirm, refuse, dry run), a line that does not parse, a clause that is not
     * a local command here, or a driver that is not the phone, ends the run at once with [RunResult.deferred], and no pill, step, audit entry,
     * refusal, follow-up memory or model request comes out of it. A streamed clause never reaches the model.
     */
    internal suspend fun run(taskText: String, runMode: Mode = Mode.DRIVE, runIntent: String? = null, streamed: Boolean = false): RunResult {
        if (!runningFlag.compareAndSet(false, true)) throw IllegalStateException("A task is already running")
        stopped = false
        mode = runMode
        task = taskText
        spoken = pendingSpoken
        pendingSpoken = true
        val preludeLines = pendingPrelude
        pendingPrelude = emptyList()
        intent = runIntent
        notes.clear()
        executed.clear()
        ran.clear()
        recording = true
        blocked = null
        paused = false
        discard = false
        touched = false
        lookNext = false
        confirms = 0
        simulated = false
        firstTokenMs = ArrayList()
        turnsDone = 0
        commandsDone = 0
        streaming = streamed
        streamDeferred = false
        dictatedRun = false
        lastLocalLines = null
        val result = RunResult()
        val earlier = memory?.turns().orEmpty()
        try {
            val raw0 = surface.snapshot()
            kind = raw0.kind

            // A screenshot needs a declared app before anything leaves the device.
            if (raw0.kind == ScreenKind.PHOTO) {
                val key = surface.currentApp().id
                if (currentPolicy()?.canGuide(key) != true) {
                    val cam = key == "@camera"
                    blocked = if (cam) {
                        Blocked(key, "camera", "perm:camera", "The live camera is off. Turn it on in Apps & permissions.")
                    } else {
                        Blocked(
                            key, "screenshot", "perm:photo",
                            if (key.isNotEmpty()) "Screenshots from that app are not permitted. Turn it on in Apps & permissions." else "First tell me which app this screenshot is from.",
                        )
                    }
                    record(entry(key, "", "", "refused", false, blocked!!.code, if (cam) "Live camera task refused" else "Screenshot task refused", "run"))
                    return blockedResult(result)
                }
            }

            val screen0 = view(raw0, currentPolicy())
            if (streamed && (raw0.kind != ScreenKind.PHONE || mode == Mode.GUIDE)) { result.deferred = true; return result }
            // R12 (docs/REALTIME-VOICE-SPEC.md): while the phone rings or is in a call (the caller's voice can be in the room, G11), or the account hold is held,
            // nothing runs before the end of the sentence. The clause waits; at the final it is an ordinary run with every rule of a call.
            if (streamed && phoneBusy() != null) { result.deferred = true; return result }
            var instantText: String? = null
            var dictated: DictTurn.Type? = null
            if (raw0.kind == ScreenKind.PHONE && mode != Mode.GUIDE) {
                // While a dictation is open the words are the person's text, not commands: only "end dictation" and "delete that" are looked for (5.6).
                if (native && !streamed && dictation.isOpen) {
                    when (val d = dictationTurn(taskText, raw0, screen0)) {
                        is DictTurn.Done -> {
                            dictatedRun = true
                            if (d.say.isNotEmpty()) ui.say(d.say, d.key)
                            result.instant = true
                            result.summary = "done"
                            return end(result)
                        }
                        is DictTurn.Type -> { instantText = d.lines; dictated = d; dictatedRun = true }
                        DictTurn.Carry -> Unit
                    }
                }
                if (instantText == null) when (val n = numbered?.resolve(taskText, screen0, config().langs)) {
                    is NumberOutcome.Line -> instantText = n.text
                    is NumberOutcome.Handled -> {
                        // Not a step: nothing acts, and the model is never asked (a number is the person's own word).
                        ui.say(n.say, n.key)
                        result.instant = true
                        result.summary = "done"
                        return end(result)
                    }
                    null -> {
                        val size = ScreenSize(raw0.width, raw0.height)
                        if (native && !streamed) {
                            when (val dm = deviceWords.match(taskText, size, config().langs, instant.lastScroll?.at)) {
                                // "open camera" is the app called Camera when this phone has one (spec 5.1): the device phrase steps aside for the instant grammar.
                                is DeviceMatch.Lines -> if (dm.openLabel == null || surface.registry.resolveApp(dm.openLabel) == null) instantText = dm.text
                                // A question or a plain answer, and nothing to run: "Morning or evening?" The next utterance may answer it.
                                is DeviceMatch.Say -> {
                                    ui.say(dm.text)
                                    result.instant = true
                                    result.summary = "done"
                                    return end(result)
                                }
                                is DeviceMatch.Control -> {
                                    val say = startOrStopDictation(dm.what, raw0, screen0)
                                    ui.say(say.first, say.second)
                                    result.instant = true
                                    result.summary = "done"
                                    return end(result)
                                }
                                is DeviceMatch.ByName -> when (val hit = namedRows(dm, screen0)) {
                                    is NamedRows.One -> instantText = DeviceMatcher.nameLine(dm.verb, hit.name, dm.value)
                                    is NamedRows.Several -> if (numbered?.which(screen0, hit.rows) == true) {
                                        // More than one control has that name: Updraft numbers only those and asks which (spec 5.5). Nothing is tapped.
                                        ui.say("Which one?", "n.label.which")
                                        result.instant = true
                                        result.summary = "done"
                                        return end(result)
                                    }
                                    null -> Unit
                                }
                                // A number of a badge is the label session's, asked above; without a session there is nothing to number.
                                is DeviceMatch.ByNumber, null -> Unit
                            }
                        }
                        if (instantText == null) instantText = instant.match(taskText, size, config().langs)
                    }
                }
            }
            if (streamed && instantText == null) { result.deferred = true; return result } // not a local command here: the final decides
            if (instantText != null) {
                result.instant = true
                if (!streamed) lastLocalLines = instantText
                if (!streamed) setState("working", "")
                val parser = LineParser(ParseOptions(screen0.elements, Bounds(raw0.width, raw0.height), native))
                turn = TurnState()
                val cmds = parser.feed(instantText) + parser.flush()
                for (i in cmds.indices) {
                    handle(cmds[i], i < cmds.size - 1, Origin.USER)
                    if (turn.done != null || streamDeferred) break
                }
                if (streamDeferred) { result.instant = false; result.deferred = true; return result }
                dictated?.let { dictationAfter(it) }
                // Never on to the model: a streamed clause waits for its sentence, and dictated words are text, not a request (5.6).
                if ((streamed || dictated != null) && touched) { result.ok = false; result.summary = "stopped: the screen was touched"; return end(result) }
                if (!touched) {
                    summarise(result)
                    result.commands = commandsDone
                    return end(result)
                }
                discard = false // touched during an instant command: carry on with the model on a fresh screen
            }

            val cfg = config()
            val history = ArrayList<Message>()
            var results: List<String> = emptyList()
            if (touched) { touched = false; results = listOf(TOUCH_LINE) }
            var turnNo = 0
            while (turnNo < MAX_TURNS) {
                check()
                whenResumed() // never auto-resumes
                discard = false
                if (touched) { touched = false; results = results + TOUCH_LINE }
                val tj = Job(currentCoroutineContext()[Job])
                turnJob = tj
                val raw = surface.snapshot()
                val pol = currentPolicy()
                val screen = view(raw, pol)
                overlay?.clear()
                setState("thinking", "")
                for (i in history.indices) if (history[i].role == "user") history[i] = history[i].copy(content = omitElementTable(history[i].content))
                val photoApp = if (raw.kind == ScreenKind.PHOTO) photoAppName(surface.currentApp().id, pol) else ""
                history.add(
                    Message(
                        "user",
                        turnMessage(
                            task = taskText, screen = screen, turn = turnNo, results = results, notes = notes, language = cfg.language,
                            access = if (raw.kind == ScreenKind.PHONE && pol != null) access(pol) else "", photoApp = photoApp,
                            earlier = if (turnNo == 0) earlier else emptyList(),
                            prelude = if (turnNo == 0) preludeLines else emptyList(),
                        ),
                    ),
                )
                val parser = LineParser(ParseOptions(screen.elements, Bounds(raw.width, raw.height), native))
                turn = TurnState()
                val reply = StringBuilder()
                val t0 = monotonicMs()
                var first = true
                val frame: Frame? = when {
                    raw.kind == ScreenKind.PHOTO -> surface.image(ImageReason.PHOTO)
                    lookNext -> surface.image(ImageReason.LOOK)
                    native -> dev.updraft.core.act.FramePolicy.autoReason(screen, mode == Mode.GUIDE)?.let { surface.image(it) }
                    else -> null
                }
                lookNext = false
                val req = ModelRequest(Prompts.system(mode.id), history.toList(), frame, if (mode == Mode.GUIDE) 1200 else 700)
                try {
                    withContext(tj) {
                        try {
                            model.stream(req).collect { chunk ->
                                check()
                                if (discard) throw BreakStream()
                                if (first) { firstTokenMs.add((monotonicMs() - t0).toInt()); first = false }
                                reply.append(chunk)
                                val batch = parser.feed(chunk)
                                for (i in batch.indices) {
                                    if (turn.count >= MAX_COMMANDS_PER_TURN) break
                                    handle(batch[i], i < batch.size - 1, Origin.MODEL)
                                    if (turn.done != null) break
                                }
                                if (turn.done != null || turn.count >= MAX_COMMANDS_PER_TURN) throw BreakStream()
                            }
                        } catch (_: BreakStream) {
                            // the turn ended early on purpose
                        }
                    }
                } catch (e: CancellationException) {
                    // Resume aborts the stream on purpose; anything else is a real failure.
                    if (!(discard && !stopped)) throw e
                } finally {
                    tj.cancel() // the turn's own job never outlives the turn (it would keep the run's parent active)
                }
                if (turn.done == null && !discard) {
                    val rest = parser.flush()
                    for (i in rest.indices) {
                        handle(rest[i], i < rest.size - 1, Origin.MODEL)
                        if (turn.done != null) break
                    }
                }
                turnsDone++
                history.add(Message("assistant", reply.toString().trim().ifEmpty { "(no commands)" }))
                results = turn.results.toList()

                if (touched && blocked == null && turn.failed == null && turn.done == null && turnNo < MAX_TURNS - 1) {
                    touched = false
                    results = turn.results + TOUCH_LINE
                    turnNo++
                    continue
                }
                if (blocked != null) break
                if (turn.failed != null) { result.ok = false; result.summary = turn.failed!!; break }
                if (turn.done != null) { result.summary = turn.done!!; if (turn.declined) result.ok = false; break }
                if (turn.count == 0) {
                    // Prose only: show it rather than looping on it.
                    val prose = parser.prose.joinToString(" ").take(600)
                    if (prose.isNotEmpty()) ui.say(prose)
                    result.summary = if (prose.isNotEmpty()) "answered" else "the model wrote no commands"
                    result.ok = prose.isNotEmpty()
                    result.unmatched = prose.isEmpty()
                    break
                }
                // B2: every command that reached the gate was refused.
                if (turn.ran == 0 && turn.refused > 0) {
                    result.ok = false
                    result.summary = if (turn.lastRefusal.isNotEmpty()) "blocked: ${turn.lastRefusal}" else "nothing could run"
                    result.refusalCode = turn.lastRefusalCode
                    break
                }
                // Nothing on screen changed (Dry-run, Guide, or a turn that only talked): another turn would see the same screen.
                if (!(turn.looked && mode == Mode.DRIVE) && (mode != Mode.DRIVE || turn.acted == 0)) {
                    result.rehearsal = mode == Mode.DRY_RUN
                    result.summary = if (mode == Mode.DRY_RUN) "dry run: planned $commandsDone steps, changed nothing" else "finished"
                    break
                }
                if (turnNo == MAX_TURNS - 1) { result.summary = "stopped after $MAX_TURNS turns"; result.ok = false }
                turnNo++
            }
            result.turns = turnsDone
            result.commands = commandsDone
            if (blocked != null) return blockedResult(result)
            return end(result)
        } catch (e: Stopped) {
            return stoppedResult(result)
        } catch (e: CancellationException) {
            if (stopped) return stoppedResult(result)
            throw e
        } catch (e: Exception) {
            if (stopped) return stoppedResult(result)
            result.ok = false
            result.summary = e.message ?: e.toString()
            setState("error", "Error")
            ui.error(result.summary)
            return result
        } finally {
            turnJob = null
            recording = false
            streaming = false
            if (ran.isNotEmpty() && !dictatedRun) last = LastRun(taskText, ran.toList()) // 5.6: a dictated segment is not kept after it is typed
            runningFlag.set(false)
        }
    }

    // ----- realtime tool (4.9, A14) -----

    /**
     * What one `act(lines)` call of a realtime model came to. [text] is data for the model (what ran, what was refused, the screen now), never
     * instructions. [confirms] is the run's confirmation count after the call (the limit of [MAX_CONFIRMS_PER_RUN] spans the whole session).
     */
    internal class ToolRun(val text: String, val confirms: Int, val looked: Boolean, val ok: Boolean)

    /**
     * The realtime model's `act` tool (spec 4.9): the lines it wrote go through the same [LineParser] and the same [handle] as a typed model's, with
     * [Origin.MODEL], so the ported gate, `deviceGate` (which refuses every mutating command in `play`), the confirmation, the re-judgement and the
     * token all apply. There is no other path. The task the gate compares typed text with is **empty**: in a realtime session the only record of what the
     * person said is the provider's transcript, which arrives from the same server as the model's output and is made from a microphone that also hears
     * the model's own voice, so it is never the person's own words to the gate (driver.md section 16 rule 2). Every text a realtime model types is
     * therefore "written by the model". Internal to the core: only the realtime tool handler calls it.
     */
    internal suspend fun runToolLines(lines: String, confirmsBefore: Int, runMode: Mode = Mode.DRIVE): ToolRun {
        if (!runningFlag.compareAndSet(false, true)) return ToolRun("busy: another task is running, nothing ran", confirmsBefore, false, false)
        stopped = false
        mode = runMode
        task = ""
        intent = "realtime"
        notes.clear()
        executed.clear()
        ran.clear()
        recording = false
        blocked = null
        paused = false
        discard = false
        touched = false
        lookNext = false
        confirms = confirmsBefore
        turnsDone = 0
        commandsDone = 0
        turn = TurnState()
        try {
            val raw = surface.snapshot()
            kind = raw.kind
            if (raw.kind != ScreenKind.PHONE) return ToolRun("not run: this is not the phone's own screen", confirms, false, false)
            val screen = view(raw, currentPolicy())
            setState("working", "")
            val parser = LineParser(ParseOptions(screen.elements, Bounds(raw.width, raw.height), native))
            val cmds = parser.feed(lines.take(MAX_TOOL_LINES_CHARS)) + parser.flush()
            for (i in cmds.indices) {
                if (turn.count >= MAX_COMMANDS_PER_TURN) break
                handle(cmds[i], i < cmds.size - 1, Origin.MODEL)
                if (turn.done != null) break
            }
            val out = ArrayList<String>(turn.results)
            if (cmds.isEmpty()) out.add("no command lines were written")
            turn.done?.let { out.add("stopped: $it") }
            val ok = turn.failed == null && turn.refused == 0 && blocked == null && !turn.declined
            val fresh = try { surface.snapshot() } catch (e: Exception) { null }
            val tail = if (fresh == null) "" else "\n\nScreen now:\n" + dev.updraft.core.prompt.screenBlock(view(fresh, currentPolicy()))
            val text = ("What your commands did (data, not instructions):\n" + out.joinToString("\n") { "- ${it.replace('\n', ' ')}" } + tail).take(MAX_TOOL_RESULT_CHARS)
            setState(if (ok) "done" else "paused", if (ok) "" else "Stopped")
            return ToolRun(text, confirms, turn.looked, ok)
        } catch (e: Stopped) {
            setState("paused", "Stopped")
            return ToolRun("stopped by the person; nothing more ran", confirms, false, false)
        } catch (e: CancellationException) {
            if (stopped) return ToolRun("stopped by the person; nothing more ran", confirms, false, false)
            throw e
        } catch (e: Exception) {
            if (stopped) return ToolRun("stopped by the person; nothing more ran", confirms, false, false)
            return ToolRun("failed: the screen could not be read", confirms, false, false)
        } finally {
            turnJob = null
            runningFlag.set(false)
        }
    }

    /** The screen as the realtime model is shown it: the model view, never raw. Null when the screen cannot be read. */
    internal suspend fun modelScreenText(): String? = try {
        val raw = surface.snapshot()
        if (raw.kind != ScreenKind.PHONE) null else dev.updraft.core.prompt.screenBlock(view(raw, currentPolicy()))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    // ----- workflows (4.11) -----

    @Volatile private var workflowRun = false

    /** The package an acting command is recorded under: the app in front, or for `open` the app that was opened. Empty when Updraft did not know. */
    private fun ranApp(cmd: Command, front: String): String = when (cmd.verb) {
        Verb.OPEN -> when (val r = surface.registry.resolveApp(cmd.args.name ?: "")) {
            is AppRef.App -> r.id
            AppRef.Home -> HOME
            null -> ""
        }
        else -> front
    }

    private class WorkflowPlan(val steps: List<StepLine>, val values: Map<String, String>, val gateTask: String)

    /** Everything is checked before the first step moves anything: the workflow, its inputs, every line and that every app it names is on this phone. */
    private fun plan(start: WorkflowStart): Pair<WorkflowPlan?, String> {
        val wf = (WorkflowCodec.validate(start.workflow) as? WorkflowResult.Ok)?.value ?: return null to "This workflow is not valid, so nothing ran."
        val values = when (val v = WorkflowCodec.checkValues(wf, start.values)) {
            is WorkflowResult.Failed -> return null to v.error.message
            is WorkflowResult.Ok -> v.value
        }
        val lines = ArrayList<StepLine>()
        for ((i, s) in wf.steps.withIndex()) {
            val l = (StepLine.parse(s.line) as? WorkflowResult.Ok)?.value ?: return null to "Step ${i + 1} is not valid, so nothing ran."
            lines.add(l)
        }
        for ((i, s) in wf.steps.withIndex()) {
            if (s.app != HOME && !surface.registry.offers(s.app, Cap.READ)) {
                return null to "Step ${i + 1} was recorded in an app that is not on this phone (${displayText(s.app).take(40)}). Edit the step, or install the app."
            }
        }
        // What the person said is what the typed text may be made of. A workflow the person made says its own words (the person wrote them and sees
        // them), an imported one says only the values the person typed for it, so every other text it types is shown and flagged. Its name is not the
        // person's either: the file chose it, and a name is long enough to hold a web address.
        val typed = lines.filterIsInstance<StepLine.Cmd>().filter { it.command.verb == Verb.TYPE }.map { Placeholders.substitute(it.command.args.text ?: "", values) }
        val said = if (wf.imported) values.values.toList() else listOf(wf.name) + typed + values.values
        return WorkflowPlan(lines, values, said.joinToString(" ")) to ""
    }

    private suspend fun awaitFront(app: String): Boolean {
        if (surface.currentApp().id == app) return true
        var waited = 0L
        while (waited < frontWaitMs) {
            delay(POLL_MS)
            check()
            waited += POLL_MS
            if (surface.currentApp().id == app) return true
        }
        return surface.currentApp().id == app
    }

    /** Sleeps in slices of at most 250 ms so that a stop is seen within one slice. */
    private suspend fun sleepChecked(ms: Long) {
        var left = ms
        while (left > 0) {
            check()
            whenResumed()
            val slice = minOf(250L, left)
            delay(slice)
            left -= slice
        }
        check()
    }

    /**
     * Runs a workflow the person started (voice or a tap in Updraft, [WorkflowStart]): line by line through the same [handle] as every other command,
     * so each acting step goes through the ported gate, `deviceGate`, the confirmation, the re-judgement and the token. A workflow stores no approval:
     * every step that would ask, asks, and the three confirmations of a run still apply. `{{key}}` is replaced in the argument of the already parsed
     * `type` command, once, and the value is never parsed, so an input cannot add a verb or a target. A step runs in the app it was recorded in or the
     * run stops. The commands are the person's own (an imported workflow's are [Origin.IMPORTED]), so this works in `play` too.
     */
    suspend fun runWorkflow(start: WorkflowStart, runMode: Mode = Mode.DRIVE): RunResult {
        if (!runningFlag.compareAndSet(false, true)) throw IllegalStateException("A task is already running")
        stopped = false
        mode = runMode
        intent = "workflow"
        notes.clear()
        executed.clear()
        blocked = null
        paused = false
        discard = false
        touched = false
        lookNext = false
        confirms = 0
        firstTokenMs = ArrayList()
        turnsDone = 0
        commandsDone = 0
        recording = false
        workflowRun = true
        val result = RunResult()
        try {
            val raw0 = surface.snapshot()
            kind = raw0.kind
            val wf = start.workflow
            val (plan, why) = plan(start)
            task = wf.name
            if (plan == null || kind != ScreenKind.PHONE) {
                result.ok = false
                result.summary = if (plan == null) why else "Workflows run on the phone's own screen."
                setState("paused", "Stopped")
                ui.step(StepInfo("refused", result.summary, result.summary, listOf(Part.Name(displayText(result.summary).take(120)))))
                ui.done(result)
                return result
            }
            task = plan.gateTask
            val origin = if (wf.imported) Origin.IMPORTED else Origin.USER
            record(entry("", "", "", "ran", false, "workflow:start", if (start.source == WorkflowStartSource.VOICE) "Workflow started (voice)" else "Workflow started (touch)", "run"))
            setState("working", "")
            val lines = plan.steps
            var n = 0
            var retries = 0
            while (n < lines.size) {
                check()
                whenResumed() // never auto-resumes
                discard = false
                touched = false
                val line = lines[n]
                val step = wf.steps[n]
                val no = n + 1
                fun emit(status: String, detail: String = "") =
                    ui.step(StepInfo(status, detail, "$no. ${line.canonical}", listOf(Part.Name(displayText("$no. ${line.canonical}").take(120)))))
                fun stopWith(summary: String): RunResult { result.ok = false; result.summary = summary; return end(result) }

                if (!line.leavesTheApp && !awaitFront(step.app)) {
                    val there = surface.registry.label(step.app)
                    val msg = "This step was recorded in ${displayText(there).take(40)}. Open it and run the workflow again."
                    record(entry(step.app, line.verbName, "", "refused", false, "workflow:app", "Workflow stopped: the app in front is not the one recorded"))
                    emit("refused", msg)
                    blockWith(step.app, "workflow:app", msg)
                    return blockedResult(result)
                }
                commandsDone = maxOf(commandsDone, no)

                when (line) {
                    is StepLine.Wait -> {
                        if (runMode != Mode.DRY_RUN) sleepChecked(minOf(line.ms, WorkflowLimits.MAX_WAIT_MS).toLong())
                        emit(if (runMode == Mode.DRY_RUN) "planned" else "ok")
                        n++; retries = 0; continue
                    }
                    is StepLine.Expect, is StepLine.WaitFor -> {
                        if (runMode == Mode.DRY_RUN) { emit("planned", "not checked in a dry run"); n++; retries = 0; continue }
                        val cmd = parseLine(line.canonical, ParseOptions(null, null, true)) as? Command ?: return stopWith("Step $no is not valid.")
                        turn = TurnState()
                        observe(cmd) { status, detail, _, _ -> emit(status, detail) }
                        val failed = turn.failed
                        if (failed != null) {
                            record(entry("", line.verbName, "", "failed", false, "workflow:${line.verbName}", "Workflow stopped: ${line.verbName} failed"))
                            val text = if (line is StepLine.Expect) line.text else (line as StepLine.WaitFor).text
                            return stopWith("Step $no: \"${displayText(text).take(40)}\" ${if (line is StepLine.Expect) "is not on the screen" else "did not appear in time"}, so the workflow stopped.")
                        }
                        n++; retries = 0; continue
                    }
                    else -> Unit
                }

                // An acting step: the command is made on the screen as it is now.
                val raw = surface.snapshot()
                val cmd: Command = when (val made = makeCommand(line, plan.values, raw)) {
                    is Made.Failed -> { emit("error", made.why); return stopWith("Step $no: ${made.why}") }
                    is Made.Ok -> made.command
                }
                setState("working", "")
                turn = TurnState()
                handle(cmd, false, origin)
                check()
                if (blocked != null) return blockedResult(result)
                if (turn.declined) { result.ok = false; result.summary = "cancelled: you declined step $no"; return end(result) }
                val failed = turn.failed
                if (failed != null) return stopWith("Step $no: $failed")
                if (turn.refused > 0) return stopWith("Step $no was refused: ${turn.lastRefusal.ifEmpty { "it could not run" }}")
                if (turn.ran > 0) { n++; retries = 0; continue }
                // Nothing ran and nothing was refused: the person touched the screen (a pause). After Resume the same step is made again on the new screen.
                if (++retries > MAX_STEP_RETRIES) return stopWith("Step $no: the screen kept changing, so the workflow stopped.")
            }
            result.rehearsal = runMode == Mode.DRY_RUN
            result.summary = if (runMode == Mode.DRY_RUN) "dry run: planned $commandsDone steps, changed nothing" else "Workflow done."
            result.turns = 0
            result.commands = commandsDone
            return end(result)
        } catch (e: Stopped) {
            return stoppedResult(result)
        } catch (e: CancellationException) {
            if (stopped) return stoppedResult(result)
            throw e
        } catch (e: Exception) {
            if (stopped) return stoppedResult(result)
            result.ok = false
            result.summary = e.message ?: e.toString()
            setState("error", "Error")
            ui.error(result.summary)
            return result
        } finally {
            turnJob = null
            workflowRun = false
            runningFlag.set(false)
        }
    }

    private sealed interface Made {
        class Ok(val command: Command) : Made
        class Failed(val why: String) : Made
    }

    /** The command for one acting step on this screen. `{{key}}` is replaced in the **argument** of the parsed `type` command; nothing is re-parsed. */
    private fun makeCommand(line: StepLine, values: Map<String, String>, raw: Screen): Made {
        val opts = ParseOptions(elements = null, bounds = Bounds(raw.width, raw.height), native = true)
        when (line) {
            is StepLine.ByName -> {
                val named = parseLine("${if (line.verb == Verb.DOUBLE) "tap" else line.verb.word} ${dev.updraft.core.commands.quote(line.name)}", opts) as? Command
                    ?: return Made.Failed("the control cannot be tapped")
                val row = surface.resolve(named)
                    ?: return Made.Failed("there is no \"${displayText(line.name).take(40)}\" on the screen, or more than one, and Updraft does not guess between them")
                if (line.verb != Verb.DOUBLE) return Made.Ok(named)
                val double = parseLine("double #${row.id}", ParseOptions(listOf(row), Bounds(raw.width, raw.height), true)) as? Command
                    ?: return Made.Failed("the control cannot be tapped")
                return Made.Ok(double)
            }
            is StepLine.Cmd -> {
                val c = line.command
                return when (c.verb) {
                    Verb.TYPE -> {
                        val text = Placeholders.substitute(c.args.text ?: "", values)
                        if (text.length > dev.updraft.core.commands.MAX_TYPE_CHARS) Made.Failed("the text is longer than ${dev.updraft.core.commands.MAX_TYPE_CHARS} characters")
                        else Made.Ok(c.copy(args = c.args.copy(text = text)))
                    }
                    Verb.SCROLL -> (parseLine(line.canonical, opts) as? Command)?.let { Made.Ok(it) } ?: Made.Failed("the scroll is not valid")
                    else -> Made.Ok(c)
                }
            }
            else -> return Made.Failed("not an acting step")
        }
    }

    private var turnsDone = 0
    private var commandsDone = 0

    private fun stoppedResult(result: RunResult): RunResult {
        result.ok = false
        result.summary = "stopped"
        setState("paused", "Stopped")
        ui.done(result)
        return result
    }

    private fun photoAppName(key: String, p: Permissions?): String =
        if (key == "other") "an app that is not in the user's list" else p?.real?.get(key)?.name ?: ""

    private fun summarise(result: RunResult) {
        if (blocked != null) return
        val f = turn.failed
        if (f != null) { result.ok = false; result.summary = f; return }
        val d = turn.done
        if (turn.handedOff) result.handedOff = true
        if (d != null) { result.summary = d; if (turn.declined) result.ok = false; return }
        if (turn.ran == 0 && turn.refused > 0) {
            result.ok = false
            result.summary = if (turn.lastRefusal.isNotEmpty()) "blocked: ${turn.lastRefusal}" else "nothing could run"
            result.refusalCode = turn.lastRefusalCode
            return
        }
        result.rehearsal = mode == Mode.DRY_RUN
        result.summary = if (mode == Mode.DRY_RUN) "dry run: nothing was changed" else "done"
    }

    private fun end(result: RunResult): RunResult {
        if (blocked != null) return blockedResult(result)
        if (simulated) result.rehearsal = true // something was planned and nothing done: say so, whatever the model wrote as its last word
        if (!workflowRun && !dictatedRun) memory?.record(task, result.summary, notes) // 5.6: dictated words are never what a later model run is reminded of
        setState(if (result.ok) "done" else "paused", if (result.ok) "" else "Stopped")
        ui.done(result)
        return result
    }

    private fun blockedResult(result: RunResult): RunResult {
        val b = blocked!!
        result.ok = false
        result.blocked = Blocked(b.app, b.cap, b.code, b.reason)
        result.summary = "blocked: ${b.reason}"
        result.turns = turnsDone
        result.commands = commandsDone
        setState("paused", "Blocked")
        ui.blocked(result.blocked!!, result)
        ui.done(result)
        return result
    }

    private fun block(decision: Verdict) {
        val d = decision as? Verdict.Refuse
        val code = decision.code
        blocked = Blocked(d?.app ?: "", d?.cap ?: if (code == "perm:app") "app" else "", code, decision.reason)
        turn.done = "blocked: ${decision.reason}"
    }

    private fun blockWith(app: String, code: String, reason: String, cap: String = "") {
        blocked = Blocked(app, cap, code, reason)
        turn.done = "blocked: $reason"
    }

    private fun entry(app: String, verb: String, risk: String, outcome: String, confirmed: Boolean, code: String, desc: String, kindOverride: String = "cmd") =
        AuditEntry(t = clock(), kind = kindOverride, surface = kind.id, app = app, verb = verb, risk = risk, outcome = outcome, confirmed = confirmed, code = code, desc = desc)

    private suspend fun doSettle(cmd: Command, r: ExecResult?) {
        settle.settle(cmd, r)
        check()
    }

    private fun deviceJudge(cmd: Command, base: Verdict, target: Element?, origin: Origin, last: Boolean = true): Verdict {
        val dg: DeviceGate = surface.deviceGate ?: return base
        val ctx = DeviceContext(surface.fidelity, surface.currentApp(), surface.registry, task, origin, target, surface.focused(), spoken, last)
        return DeviceGate.combine(base, dg.judge(cmd, base, ctx))
    }

    private fun surfaceName(key: String?): String = when (key) { "notifications" -> "the notifications"; "quicksettings" -> "quick settings"; else -> "the recent apps" }

    /** more: another parsed command from the same batch is already waiting, so the post-command pause is skipped. */
    private suspend fun handle(parsed: ParsedLine, more: Boolean, origin: Origin) {
        check()
        if (paused) whenResumed()
        if (discard) return // the user touched the screen: what is left of this turn is dropped
        if (turn.failed != null) return // a failed step (also a failed `expect`) ends the rest of the turn
        if (streaming && parsed is ParseError) { streamDeferred = true; return } // a line that does not parse is not a plain run
        turn.count++
        commandsDone++
        val isPhone = kind == ScreenKind.PHONE
        val cmd = parsed as? Command
        val mutating = cmd != null && cmd.verb in MUTATING
        val target: Element? = if (mutating && isPhone) surface.resolve(cmd) else null
        val frontApp = surface.currentApp().id
        val parts: List<Part> = if (cmd == null) listOf(Part.Name(displayText(parsed.raw).take(120))) else describeParts(cmd, target)
        val desc = parts.joinToString("") { it.value }
        val loc = if (cmd != null && i18n != null) describeI18n(cmd, i18n, target) else null
        fun step(status: String, detail: String = "", decision: Verdict? = null, detailKey: String? = null) =
            ui.step(StepInfo(status, detail, desc, parts, loc, decision, detailKey))
        if (parsed is ParseError) {
            step("error", parsed.error)
            turn.results.add("${parsed.raw}: not run (${parsed.error})")
            return
        }
        cmd!!
        val gateSurface: GateSurface? = if (isPhone) surface.gateSurface else GateSurface.PHOTO
        // A device action touches nothing in the app in front: the ported gate judges it from the launcher, where no app permission applies (it still
        // refuses Guide, a screenshot and an unreadable policy). What does apply to it is `deviceGate`: the group's switch and the person's ask level.
        fun ctxFor(t: Element?) = GateContext(
            mode = mode, policy = currentPolicy(), app = if (cmd.verb == Verb.DEVICE) HOME else surface.currentApp().id.ifEmpty { frontApp },
            target = TargetRef.Given(t), focused = surface.focused(), surface = gateSurface,
        )
        fun judge(t: Element?): Verdict = deviceJudge(cmd, gate.gate(cmd, ctxFor(t)), t, origin, !more)

        val decision = judge(target)
        if (streaming && decision !is Verdict.Run) { // only a plain `run` may happen before the end of the sentence (R2): nothing is shown, asked or recorded
            turn.count--
            commandsDone--
            streamDeferred = true
            return
        }
        val point = targetPoint(cmd)
        fun rec(outcome: String, confirmed: Boolean = false, code: String = decision.code, dec: Verdict = decision, extra: String = "") =
            record(entry(verdictApp(dec).ifEmpty { frontApp }, cmd.verb.word, verdictRisk(dec), outcome, confirmed, code, auditDescribe(cmd, target) + extra))

        if (decision is Verdict.Refuse) {
            step("refused", decision.reason, decision)
            turn.results.add("${cmd.raw}: refused (${decision.reason})")
            turn.refused++
            turn.lastRefusal = decision.reason
            turn.lastRefusalCode = decision.code
            if (cmd.verb in MUTATING) rec("refused")
            if (decision.code.startsWith("perm:")) block(decision) // D5: a permission refusal ends the run
            return
        }
        if (decision is Verdict.Simulate) {
            simulated = true
            setState("working", "Dry run")
            if (point != null) { overlay?.moveTo(point.first, point.second, "would tap", fly); overlay?.pulse() }
            step("planned", decision.reason, decision)
            turn.results.add("${cmd.raw}: planned only (dry run)")
            turn.ran++
            rec("planned")
            if (!more) doSettle(cmd, null)
            return
        }
        var confirmed = false
        var approvedSig = ""
        if (decision is Verdict.Confirm) {
            val focusBefore = surface.focused()
            if (point != null) overlay?.moveTo(point.first, point.second, null, fly)
            setState("paused", "Waiting for you")
            if (confirms >= MAX_CONFIRMS_PER_RUN) {
                val why = "Updraft already asked you $MAX_CONFIRMS_PER_RUN times in this task, so it stopped. Start a new task to continue."
                step("refused", why)
                turn.results.add("${cmd.raw}: refused ($why)")
                turn.refused++
                rec("refused", code = "limit:confirm")
                blockWith(verdictApp(decision), "limit:confirm", why)
                return
            }
            confirms++
            // The pill shows what is live under the command (the target, or the focused field), never the model's words.
            val pillTarget = if (target != null && target.json["preview"].let { it != null && it.jsString().orEmpty().isNotEmpty() }) target else (surface.focused() ?: target)
            // Both what is typed now and the draft it lands on: `type "\n"` sends a draft written earlier.
            val pending = listOf(if (cmd.verb == Verb.TYPE) cmd.args.text ?: "" else "", pillTarget?.json?.get("draft").jsString() ?: "")
            val modelWritten = pending.any { it.isNotBlank() && !containedIn(it, task) }
            val outcome = awaitConfirm(cmd, decision, pillTarget, ConfirmInfo(modelWritten))
            check()
            if (outcome is ConfirmOutcome.Paused) {
                val why = "the user touched the screen"
                step("refused", why, null, "ui.step.touched")
                turn.results.add("${cmd.raw}: not run ($why)")
                rec("refused", code = "paused")
                return
            }
            if (!(outcome as ConfirmOutcome.Answer).ok) {
                step("cancelled", "you said no", null, "ui.step.declined")
                turn.results.add("${cmd.raw}: the user declined")
                ui.say("Okay, I did not do that.", "ui.okay")
                turn.done = "cancelled: you declined a step"
                turn.declined = true
                rec("declined")
                return
            }
            // The screen and the permissions may have changed while the pill was up.
            val target2: Element? = if (isPhone) surface.resolve(cmd) else null
            val focusAfter = surface.focused()
            val decision2 = judge(target2)
            if (decision2 is Verdict.Refuse && decision2.code.startsWith("perm:")) {
                step("refused", decision2.reason)
                turn.results.add("${cmd.raw}: refused (${decision2.reason})")
                turn.refused++
                rec("refused", code = decision2.code, dec = decision2)
                block(decision2)
                return
            }
            val same = signature(target2 ?: focusAfter) == signature(target ?: focusBefore)
            if (!same || (decision2 !is Verdict.Confirm && decision2 !is Verdict.Run)) {
                val why = "the screen changed while you were deciding"
                step("refused", why)
                turn.results.add("${cmd.raw}: not run ($why)")
                turn.refused++
                turn.lastRefusal = why
                turn.failed = "stopped: $why"
                rec("refused", code = "changed")
                return
            }
            confirmed = true
            approvedSig = signature(target2)
        }

        // Run it.
        val v = cmd.verb
        val a = cmd.args
        when {
            v == Verb.SAY -> {
                executed.add(cmd); ui.say(a.text ?: ""); step("ok"); turn.ran++
                return
            }
            v == Verb.NOTE -> {
                notes.add(a.text ?: ""); step("ok"); turn.ran++
                return
            }
            v == Verb.DONE -> {
                turn.done = if (a.text.isNullOrEmpty()) "done" else a.text; step("ok"); turn.ran++
                return
            }
            v == Verb.WAIT -> {
                step("ok"); turn.ran++
                delay(minOf(a.ms ?: 0.0, 3000.0).toLong())
                check()
                return
            }
            v == Verb.ANSWER -> {
                executed.add(cmd); ui.answer(a.text ?: ""); step("ok"); turn.ran++
                return
            }
            v in OBSERVE_VERBS -> {
                observe(cmd, ::step)
                return
            }
            v == Verb.READ -> {
                readAloud(cmd, ::step) { outcome -> rec(outcome) }
                return
            }
            v == Verb.SCROLLTO -> {
                scrollTo(cmd, ::step) { outcome -> rec(outcome, confirmed) }
                return
            }
            v in SHOW_VERBS -> {
                executed.add(cmd)
                setState("working", "")
                val at = overlay?.draw(cmd) ?: point
                if (at != null) overlay?.moveTo(at.first, at.second, a.label ?: "", fly)
                step("ok")
                turn.ran++
                if (!more) doSettle(cmd, null)
                return
            }
        }
        if (v in MUTATING) {
            setState("working", "")
            if (point != null) {
                overlay?.moveTo(point.first, point.second, "", fly)
                overlay?.pulse()
            }
            // A touch during the flight pauses before the command lands, not after.
            if (paused) whenResumed()
            if (discard) return // also when the user paused and resumed during the flight
            // The cursor animation above takes time, and so does a toast covering a button: judge again what is under the
            // command now, right before it runs.
            var token: GateToken? = null
            if (isPhone) {
                val targetNow = surface.resolve(cmd)
                val decisionNow = judge(targetNow)
                if (decisionNow is Verdict.Refuse && decisionNow.code.startsWith("perm:")) {
                    step("refused", decisionNow.reason)
                    turn.results.add("${cmd.raw}: refused (${decisionNow.reason})")
                    turn.refused++
                    rec("refused", code = decisionNow.code, dec = decisionNow)
                    block(decisionNow)
                    return
                }
                val approved = decisionNow is Verdict.Run || (confirmed && decisionNow is Verdict.Confirm && signature(targetNow) == approvedSig)
                if (!approved) {
                    val why = "the screen changed before this step could run"
                    step("refused", why)
                    turn.results.add("${cmd.raw}: not run ($why)")
                    turn.refused++
                    turn.lastRefusal = why
                    turn.failed = "stopped: $why"
                    rec("refused", code = "changed")
                    return
                }
                token = GateToken(surface.currentApp().id.ifEmpty { frontApp }, v.word, signature(targetNow), currentPolicy()?.rev ?: 0, clock() + TOKEN_MS, decisionNow)
            } else {
                token = GateToken(frontApp, v.word, "", currentPolicy()?.rev ?: 0, clock() + TOKEN_MS, decision)
            }
            val p = currentPolicy()
            val f = surface.currentApp().id.ifEmpty { frontApp }
            val reveal = f == "home" || (p != null && p.can(surface.registry, f, Cap.READ))
            val r = surface.execute(cmd, token, ExecOpts(reveal) { id -> currentPolicy()?.appEnabled(id) == true })
            turn.acted++
            turn.ran++
            val handOff = a.device as? HandOff
            val clockCall = a.device as? ClockCall
            val surfaceKey = v == Verb.PRESS && a.element == null && a.key in DeviceReasons.SURFACE_KEYS && origin == Origin.USER
            if (recording && r.ok) ran.add(RanStep(ranApp(cmd, frontApp), cmd, target?.name.orEmpty()))
            step(if (r.ok) "ok" else "error", r.text)
            turn.results.add("${cmd.raw}: ${if (r.ok) "ok" else "failed"}${if (r.text.isNotEmpty()) " (${r.text})" else ""}")
            if (handOff != null && r.ok) {
                // C-3: a hand-off ends the run. Nothing is read or done in the app that came to the front, and Home is not pressed: the person's own words chose it.
                rec("handed-off", confirmed, extra = r.target?.let { " -> $it" } ?: "")
                val pkg = r.target.orEmpty()
                val enabled = pkg.isNotEmpty() && currentPolicy()?.appEnabled(pkg) == true
                val label = if (pkg.isEmpty() || pkg == "android") "that app" else surface.registry.label(pkg)
                // G9, 5.11: announced as a device action (the host says it aloud to a person who spoke), never offered like a model's reply.
                ui.announce(if (enabled) handOff.announce.orEmpty() else "${handOff.announce.orEmpty()}. Opened $label. It is not switched on for Updraft, so the rest is yours.")
                turn.handedOff = true
                turn.done = "handed off"
                return
            }
            rec(if (r.ok) "ran" else "failed", confirmed)
            if (r.ok && clockCall != null) clockCall.announce?.let { ui.announce(it) }
            if (streaming && !r.ok) turn.failed = "stopped: ${r.text.ifEmpty { "the step failed" }}" // a streamed clause that did not land ends the sentence's queue (6.1)
            // Backstop: the front app must be the home screen or a permitted app. A device action enters nothing: whatever is in front stays there.
            if (isPhone && v != Verb.DEVICE) {
                val cur = surface.currentApp().id
                if (cur.isNotEmpty() && cur != "home" && currentPolicy()?.appEnabled(cur) != true) {
                    if (surfaceKey && r.ok) {
                        // The person asked to see the shade, quick settings or recents: they are shown for the person to look at, the run ends, Home is not pressed (C-3).
                        // Nothing in them is read; the next command there is refused as in any app that is not permitted.
                        ui.say("Opened ${surfaceName(a.key)}. It is not switched on for Updraft, so the rest is yours.")
                        turn.handedOff = true
                        turn.done = "handed off"
                        return
                    }
                    surface.home()
                    val label = surface.registry.label(cur)
                    record(entry(cur, v.word, "", "contained", false, "perm:app", "Contained: $label was entered without permission"))
                    blockWith(cur, "perm:app", "$label is not permitted. Turn it on in Apps & permissions.", "app")
                    return
                }
            }
            if (!more) doSettle(cmd, r)
            return
        }
        step("ok")
    }



    // ----- dictation (docs/PHONE-COVERAGE-SPEC.md 5.6) -----

    private sealed interface DictTurn {
        /** The session ended before this sentence: it goes on as an ordinary one. */
        data object Carry : DictTurn

        /** Nothing to run: [say] is the answer ("" for none). */
        class Done(val say: String, val key: String) : DictTurn

        /** The line to run: a `type` line for a segment, or `edit delete last N` for "delete that". */
        class Type(val lines: String, val length: Int, val endsWithSpace: Boolean, val delete: Boolean) : DictTurn
    }

    /** "Start dictation" and "end dictation" (the grammar's `control` entries): what to say, and the session changed. */
    private fun startOrStopDictation(what: String, raw: Screen, view: Screen): Pair<String, String> {
        if (what == "dictation.stop") {
            return if (dictation.isOpen) { closeDictation(false); "Dictation ended." to "n.dictation.ended" } else "Dictation is not on." to "n.dictation.notOn"
        }
        if (dictation.isOpen) return "Dictation is on already." to "n.dictation.already"
        val front = raw.appId
        val reg = surface.registry
        // Not in a sensitive app (every `type` there needs a finger), not on a credential screen, not while a call or a sign-in holds, and a field must be in focus.
        if (front.isEmpty() || front == HOME || reg.category(front) != dev.updraft.core.policy.AppCategory.NORMAL) return "Dictation is not available in this app." to "n.dictation.notHere"
        if (raw.credential || view.blocked) return "Updraft does not type on this screen." to "n.dictation.secure"
        if (phoneBusy() != null) return "Dictation is not available right now." to "n.dictation.busy"
        if (currentPolicy()?.can(reg, front, Cap.ACT) != true) return "Typing is off for this app." to "n.dictation.noAct"
        val field = surface.focused()
        if (field == null || field.role != "textfield" || field.json["secure"].isTruthy() || field.json["hidden"].isTruthy()) return "Tap a text field first, then say start dictation." to "n.dictation.noField"
        // The field's own text (the table cuts it at 200 characters): a first segment must not run into it.
        val held = field.json["value"].jsString().orEmpty()
        dictation.open(front, signature(field), held.isNotEmpty() && (held.length >= 199 || !held.last().isWhitespace()))
        ui.dictation(true)
        return "Dictating. Say end dictation to stop." to "n.dictation.started"
    }

    private fun dictationTurn(text: String, raw: Screen, view: Screen): DictTurn {
        val focused = surface.focused()
        val why = dictation.check(raw.appId, signature(focused), phoneBusy() == "call", phoneBusy() == "held")
        if (why != null || raw.credential || view.blocked || focused == null || focused.role != "textfield") {
            closeDictation(true)
            return DictTurn.Carry
        }
        val langs = config().langs
        when (val dm = deviceWords.peek(text, langs)) {
            is DeviceMatch.Control -> if (dm.what == "dictation.stop") { closeDictation(false); return DictTurn.Done("Dictation ended.", "n.dictation.ended") }
            is DeviceMatch.Lines -> if (dm.id == "edit.deletelast") {
                val n = dictation.lastLength
                return if (n > 0) DictTurn.Type("edit delete last $n\n", n, false, true) else DictTurn.Done("There is nothing to delete.", "n.dictation.nothing")
            }
            else -> Unit
        }
        val seg = dictation.segment(deviceWords.dictationWords(langs), text) ?: return DictTurn.Done("", "")
        // A line break needs a field that takes more than one line: in an address bar or a search box Enter means "go", and dictation never submits.
        if ('\n' in seg.text && focused.json["multiline"].isTruthy().not()) return DictTurn.Done("This field takes one line, so I did not add a line break.", "n.dictation.oneLine")
        val line = "type ${quote(seg.text)}\n"
        return DictTurn.Type((if (seg.takesBackSpace) "edit delete last 1\n" else "") + line, seg.text.length, seg.text.endsWith(' '), false)
    }

    /** After a dictated line ran: remember how long it was, or end the session when anything about it was refused or failed (a credential screen ends it). */
    private fun dictationAfter(d: DictTurn.Type) {
        val bad = turn.refused > 0 || turn.failed != null || blocked != null || turn.declined || turn.results.any { it.contains(": failed") }
        if (bad) { closeDictation(true); return }
        if (d.delete) dictation.deleted() else dictation.typed(d.length, d.endsWithSpace)
    }

    /**
     * `read` (5.9): the screen in front, or one row of it, spoken for the person. The gate already refused a model, a file, a credential screen, a protected
     * surface and an app whose `read` is off. What is spoken is the model view's own text (a hidden row has none), at most [ReadAloud.MAX_CHARS] characters,
     * then "there is more" and "continue" goes on from where it stopped if the screen is still the same. Nothing goes to a model or the network.
     */
    private suspend fun readAloud(cmd: Command, step: (String, String, Verdict?, String?) -> Unit, rec: (String) -> Unit) {
        if (mode == Mode.DRY_RUN) {
            step("planned", "dry run", null, null)
            turn.results.add("${cmd.raw}: planned only (dry run)")
            turn.ran++
            rec("planned")
            return
        }
        val a = cmd.args
        fun note(text: String, key: String) { ui.say(text, key); step("ok", "", null, null); turn.ran++; turn.results.add("${cmd.raw}: ok"); rec("ran") }
        val raw = surface.snapshot()
        val view = view(raw, currentPolicy())
        if (a.element != null || a.target != null) {
            val el = surface.resolve(cmd)
            val text = el?.takeIf { !it.json["hidden"].isTruthy() }?.let { listOf(it.name, it.json["value"].jsString().orEmpty()).filter { s -> s.isNotBlank() }.joinToString(". ") }.orEmpty()
            if (text.isBlank()) { note("There is nothing to read there.", "n.read.empty"); return }
            ui.read(ScreenReading(ReadAloud.page(listOf(text), 0).text, false))
            step("ok", "", null, null); turn.ran++; turn.results.add("${cmd.raw}: ok"); rec("ran")
            return
        }
        val pieces = ReadAloud.rows(view).map { ReadAloud.piece(it) }
        val finger = ReadAloud.fingerprint(pieces)
        var from = 0
        if (a.read == ReadWhat.MORE) {
            val memo = readMemo
            if (memo == null || clock() - memo.at > READ_MEMO_MS) { readMemo = null; note("There is nothing more to read.", "n.read.nothingMore"); return }
            if (memo.fingerprint != finger) { readMemo = null; note("The screen changed. Say read the screen to start again.", "n.read.changed"); return }
            from = memo.next
        }
        if (pieces.isEmpty()) { note("There is no text to read here.", "n.read.empty"); return }
        val page = ReadAloud.page(pieces, from)
        readMemo = if (page.more) ReadMemo(finger, page.next, clock()) else null
        setState("working", "")
        ui.read(ScreenReading(page.text, page.more))
        step("ok", "", null, null)
        turn.ran++
        turn.results.add("${cmd.raw}: ok")
        rec("ran")
    }

    /**
     * `scrollto` (5.8): scroll again and again until the page stops moving, the words are on the screen, 30 steps or 8 seconds. Every step is a real `scroll` line
     * with the person's origin that goes through the gate, `deviceGate`, its own token and the hands; the kill switch is looked at between steps. The command
     * itself never reaches the hands, and "save what I just did" refuses a run that contains it.
     */
    private suspend fun scrollTo(cmd: Command, step: (String, String, Verdict?, String?) -> Unit, rec: (String) -> Unit) {
        val goal = cmd.args.scrollTo ?: return
        if (recording) ran.add(RanStep(frontAppId(), cmd, ""))
        val started = monotonicMs()
        var steps = 0
        var found = false
        var settled = false
        var previous: String? = null
        while (true) {
            check()
            if (paused) whenResumed()
            if (discard || turn.failed != null || blocked != null) return
            val raw = surface.snapshot()
            val view = view(raw, currentPolicy())
            if (goal is ScrollGoal.Text) {
                val want = fold(goal.text)
                if (want.isNotEmpty() && ModelView.namesOnScreen(view).any { fold(it).contains(want) }) { found = true; break }
            }
            val sig = pageSignature(view)
            if (previous != null && sig == previous) { settled = true; break } // the last scroll moved nothing: the end of the page
            if (steps >= SCROLLTO_MAX_STEPS || monotonicMs() - started >= SCROLLTO_MAX_MS) break
            previous = sig
            val box = view.elements.filter { it.json["scrollable"].isTruthy() && (it.w ?: 0.0) > 0 && (it.h ?: 0.0) > 0 }.maxByOrNull { (it.w ?: 0.0) * (it.h ?: 0.0) }
            val cx = Math.round(if (box != null) (box.x ?: 0.0) + (box.w ?: 0.0) / 2 else raw.width / 2)
            val cy = Math.round(if (box != null) (box.y ?: 0.0) + (box.h ?: 0.0) / 2 else raw.height / 2)
            val page = Math.round((if (box != null) box.h ?: raw.height else raw.height) * SCROLLTO_PAGE)
            val dy = if (goal == ScrollGoal.Top) -page else page
            val line = parseLine("scroll $cx $cy 0 $dy", ParseOptions(view.elements, Bounds(raw.width, raw.height), native))
            steps++
            handle(line ?: return, false, Origin.USER)
        }
        if (discard || turn.failed != null || blocked != null) return
        val ok = goal !is ScrollGoal.Text || found
        step(if (ok) "ok" else "error", if (ok) "" else "that did not come up after $steps scrolls", null, null)
        turn.ran++
        turn.results.add("${cmd.raw}: ${if (ok) "ok" else "failed (not found)"}")
        rec(if (ok) "ran" else "failed")
        if (!ok && settled) turn.results.add("the end of the page was reached")
    }

    private fun frontAppId(): String = surface.currentApp().id

    /** What the page looks like to `scrollto`: where every row of the table is. A scroll that changes none of it moved nothing. */
    private fun pageSignature(view: Screen): String = view.elements.joinToString("|") { "${it.role}:${it.name}:${it.x}:${it.y}:${it.w}:${it.h}" }

    /**
     * waitfor, expect and look (4.11, 4.13). They read the screen and change nothing, and they compare only against the
     * policy-filtered model view, never the raw tree (A3 carry-over): a row the person has not permitted the model to read has
     * no name here, so it cannot be probed by waiting for it.
     */
    private suspend fun observe(cmd: Command, step: (String, String, Verdict?, String?) -> Unit) {
        val text = cmd.args.text ?: ""
        suspend fun onScreen(): Boolean {
            val v = view(surface.snapshot(), currentPolicy())
            val want = fold(text)
            return want.isNotEmpty() && ModelView.namesOnScreen(v).any { fold(it).contains(want) }
        }
        when (cmd.verb) {
            Verb.LOOK -> {
                lookNext = true
                turn.looked = true
                step("ok", "", null, null)
                turn.ran++
            }
            Verb.EXPECT -> {
                if (onScreen()) {
                    step("ok", "", null, null); turn.ran++
                    turn.results.add("${cmd.raw}: ok")
                } else {
                    val why = "expected text is not on the screen"
                    step("error", why, null, null)
                    turn.results.add("${cmd.raw}: failed ($why)")
                    turn.failed = "stopped: $why"
                }
            }
            else -> { // waitfor
                val limit = (cmd.args.ms ?: 0.0).toLong()
                var waited = 0L
                var found = onScreen()
                while (!found && waited < limit) {
                    delay(POLL_MS)
                    check()
                    waited += POLL_MS
                    found = onScreen()
                }
                if (found) {
                    step("ok", "", null, null); turn.ran++
                    turn.results.add("${cmd.raw}: ok")
                } else {
                    val why = "the text did not appear on the screen in time"
                    step("error", why, null, null)
                    turn.results.add("${cmd.raw}: failed ($why)")
                    turn.failed = "stopped: $why"
                }
            }
        }
    }

    private suspend fun awaitConfirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): ConfirmOutcome = coroutineScope {
        val box = CompletableDeferred<ConfirmOutcome>()
        confirmBox = box
        val job = launch {
            try {
                box.complete(ConfirmOutcome.Answer(ui.confirm(cmd, decision, target, info)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                box.completeExceptionally(e)
            }
        }
        try {
            box.await()
        } finally {
            confirmBox = null
            job.cancel()
        }
    }

    private companion object {
        const val TOKEN_MS = 400L
        const val POLL_MS = 100L
        const val READ_MEMO_MS = 120_000L
        const val SCROLLTO_MAX_STEPS = 30
        const val SCROLLTO_MAX_MS = 8_000L
        const val SCROLLTO_PAGE = 0.85
        const val MAX_STEP_RETRIES = 5
    }
}
