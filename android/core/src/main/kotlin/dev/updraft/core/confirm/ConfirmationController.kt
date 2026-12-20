package dev.updraft.core.confirm

import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.audit.AuditEntry
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.Verb
import dev.updraft.core.gate.Verdict
import dev.updraft.core.gate.describe
import dev.updraft.core.overlay.NumberCommand
import dev.updraft.core.overlay.NumberCommands
import dev.updraft.core.text.displayText
import dev.updraft.core.text.jsString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Why a confirmation ended without an Allow. Every one of these answers "no"; there is no path from a cause to "yes". */
enum class CancelCause { USER, TIMEOUT, STOP, PAUSE, REVOKE, WRONG_NUMBERS, NOT_AWAITING, REPLACED, SESSION_END }

/** What the pill shows. Every string is plain text: the screen it names is another app's, and [typedText] is the model's. */
data class ConfirmView(
    val id: Long,
    /** `describe(cmd, target)`: what will happen. */
    val what: String,
    /** The exact text a `type` command writes, when it is one. */
    val typedText: String?,
    /** The live preview the tree gives (recipient and message of a send), as far as it shows them. */
    val preview: String?,
    val draft: String?,
    /** Why it asks. */
    val reason: String,
    /** The text is not contained in the user's own words (6.4). */
    val modelWritten: Boolean,
    /** The two-digit number the person says to confirm by voice. Shown, never spoken. Null when only a touch may answer. */
    val voiceNumber: Int?,
    val touchOnly: Boolean,
    val timeoutMs: Long,
    val armDelayMs: Long,
    /** The button that has focus when the pill appears: always Cancel (6.4 rule 4). */
    val focus: PillButton = PillButton.CANCEL,
)

enum class PillButton { CANCEL, ALLOW }

/** The window of the pill. The Android implementation is `OverlayHost`. Calls come from the actor thread; the host posts to the main thread. */
interface ConfirmSink {
    fun show(view: ConfirmView)

    /** The arm delay is over: Allow may be enabled. */
    fun armed(id: Long)
    fun hide(id: Long)
}

/** What a hands-free session says aloud when it answers a confirmation itself (6.3: "announced aloud and logged"). */
fun interface Announcer {
    fun say(text: String)

    companion object {
        /**
         * What of [what] (`describe(cmd, target)`: a verb, then names and text from the screen) may be spoken. With `read` off for the app in front
         * nothing that comes from the screen is spoken (4.8), so only the verb is.
         */
        fun spoken(what: String, readAllowed: Boolean): String = if (readAllowed) what else what.trim().substringBefore(' ')
    }
}

/**
 * The confirmation (docs/NATIVE-APPS-SPEC.md 6.4). It is the `confirm` of the agent's window to the person: one question at a time, answered
 * by exactly three things, each of which the agent cannot produce:
 *
 *  1. a real touch on Allow ([allowTouch]): see [ButtonGuard];
 *  2. the number the pill shows, said aloud ([voice]), for the confirmations that are not touch only, never while Updraft itself is
 *     speaking, three wrong numbers cancel;
 *  3. a hands-free session the person started with the device credential, only for the short list in [ConfirmPolicy].
 *
 * Allow is impossible unless [awaiting] says the Actor is in `AwaitingUser` (A5), and is disabled for [armDelayMs] after the pill appears.
 * The timeout, Stop, pause, revoke, a wrong-number streak and every kind of cancel complete with `false`. The only line in this file that
 * completes with `true` is [allow], and every path to it checks the state, the arm delay and the pending id.
 */
class ConfirmationController(
    private val sink: ConfirmSink,
    /** True while the Actor is in `AwaitingUser`: [Actor.awaitingUser][dev.updraft.core.act.Actor.awaitingUser]. */
    private val awaiting: () -> Boolean,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Two-digit numbers come from here (a `SecureRandom` on the phone). It returns a value in the given range, end exclusive. */
    private val random: (Int, Int) -> Int = { lo, hi -> lo + SECURE.nextInt(hi - lo) },
    /** Updraft is speaking now: the recogniser hears itself, so what it returns is not the person's. */
    private val speaking: () -> Boolean = { false },
    private val handsFree: HandsFreeSession? = null,
    private val announcer: Announcer? = null,
    private val audit: AuditLog? = null,
    private val wallClock: () -> Long = System::currentTimeMillis,
    val timeoutMs: Long = TIMEOUT_MS,
    val armDelayMs: Long = ARM_DELAY_MS,
) {
    private class Pending(val view: ConfirmView, val armAt: Long, val allowGuard: ButtonGuard, val cancelGuard: ButtonGuard) {
        val box = CompletableDeferred<Boolean>()
        var wrong = 0
    }

    private val lock = Any()
    private var next = 1L

    @Volatile private var pending: Pending? = null

    /** The pill that is up, or null. */
    val view: ConfirmView? get() = pending?.view

    @Volatile var lastCause: CancelCause? = null
        private set

    /** Answers given since the start: how a confirmation was answered, for the tests and the log. */
    @Volatile var lastAnswer: String = ""
        private set

    /** Events dropped by the guards of the pill that is up (obscured, not a real touch, held too short). */
    val droppedTouches: Int get() = pending?.allowGuard?.dropped ?: 0

    /**
     * Shows the question and waits. `true` only after [allow]. A confirmation the hands-free session may answer is answered at once, aloud
     * and logged, and never shown.
     */
    suspend fun ask(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean {
        if (decision is Verdict.Confirm && handsFree?.active == true && ConfirmPolicy.handsFreeMayAnswer(decision)) {
            val what = describe(cmd, target)
            announcer?.say(what)
            try {
                audit?.record(AuditEntry(t = wallClock(), kind = "hands-free", app = decision.meta.app, verb = cmd.verb.word, risk = decision.meta.risk, outcome = "answered", confirmed = true, desc = what.take(120)))
            } catch (_: Exception) {
                // the log is best effort
            }
            lastAnswer = "hands-free"
            return true
        }
        val voiceOk = ConfirmPolicy.voiceAllowed(decision)
        val p: Pending
        synchronized(lock) {
            pending?.let { settle(it, false, CancelCause.REPLACED) }
            val id = next++
            val a = cmd.args
            val typed = if (cmd.verb == Verb.TYPE) a.text?.let { cut(it) } else null
            val view = ConfirmView(
                id = id,
                what = cut(describe(cmd, target), 200),
                typedText = typed,
                preview = target?.json?.get("preview").jsString()?.takeIf { it.isNotEmpty() }?.let { cut(it) },
                draft = target?.json?.get("draft").jsString()?.takeIf { it.isNotEmpty() }?.let { cut(it) },
                reason = cut(decision.reason, 300),
                modelWritten = info.modelWritten,
                voiceNumber = if (voiceOk) random(10, 100) else null,
                touchOnly = !voiceOk,
                timeoutMs = timeoutMs,
                armDelayMs = armDelayMs,
            )
            p = Pending(view, clock() + armDelayMs, ButtonGuard(), ButtonGuard(dropObscured = false))
            pending = p
        }
        return try {
            coroutineScope {
                sink.show(p.view)
                val armer = launch { delay(armDelayMs); sink.armed(p.view.id) }
                val answer = withTimeoutOrNull(timeoutMs) { p.box.await() }
                armer.cancel()
                if (answer == null) { settle(p, false, CancelCause.TIMEOUT); false } else answer
            }
        } finally {
            // Also when the coroutine is cancelled (Stop, pause): the box never completes with true on this path.
            synchronized(lock) { if (pending === p) pending = null }
            if (!p.box.isCompleted) { lastCause = lastCause ?: CancelCause.STOP; p.box.complete(false) }
            sink.hide(p.view.id)
        }
    }

    private fun cut(s: String, max: Int = 2_000): String = displayText(s).let { if (it.length > max) it.take(max - 1) + "\u2026" else it }

    private fun settle(p: Pending, yes: Boolean, cause: CancelCause?) {
        if (yes) { p.box.complete(true) } else { if (cause != null) lastCause = cause; p.box.complete(false) }
    }

    /** The one place a confirmation is answered "yes". Checked: a pill is up, the Actor is waiting for the person, and the arm delay is over. */
    private fun allow(p: Pending, how: String): Boolean {
        synchronized(lock) {
            if (pending !== p || p.box.isCompleted) return false
            if (!awaiting()) { settle(p, false, CancelCause.NOT_AWAITING); return false }
            if (clock() < p.armAt) return false
            lastAnswer = how
            lastCause = null
            settle(p, true, null)
            return true
        }
    }

    /** An event on the Allow button. True when it completed the confirmation with Allow. */
    fun allowTouch(e: TouchSample): Boolean {
        val p = pending ?: return false
        // The whole press belongs after the arm delay (6.4 rule 4): a finger that was already coming down when the pill appeared under it is not an
        // answer, however long it then stays.
        if (e.action == TouchAction.DOWN && clock() < p.armAt) { p.allowGuard.reset(); return false }
        return when (p.allowGuard.on(e)) {
            Press.PRESSED -> allow(p, "touch")
            else -> false
        }
    }

    /** An event on the Cancel button. True when it cancelled. */
    fun cancelTouch(e: TouchSample): Boolean {
        val p = pending ?: return false
        return if (p.cancelGuard.on(e) == Press.PRESSED) cancel(CancelCause.USER) else false
    }

    /** What a recogniser result did to the pill. */
    enum class VoiceResult { NONE, DISCARDED, WRONG, CANCELLED, ALLOWED }

    /**
     * A final result of the recogniser while a pill is up: "confirm 47" in any of the 14 languages. Discarded while Updraft is speaking and
     * whenever the pill is touch only; a wrong number counts, and the third one cancels.
     */
    fun voice(text: String, langs: List<String>? = null): VoiceResult {
        val p = pending ?: return VoiceResult.NONE
        if (p.view.voiceNumber == null) return VoiceResult.NONE
        if (speaking()) return VoiceResult.DISCARDED
        val c = NumberCommands.parse(text, langs) as? NumberCommand.Confirm ?: return VoiceResult.NONE
        if (c.n == p.view.voiceNumber) return if (allow(p, "voice")) VoiceResult.ALLOWED else VoiceResult.NONE
        p.wrong++
        if (p.wrong >= MAX_WRONG) { cancel(CancelCause.WRONG_NUMBERS); return VoiceResult.CANCELLED }
        return VoiceResult.WRONG
    }

    /** Cancels the pill that is up. Always "no". True when there was one. */
    fun cancel(cause: CancelCause): Boolean {
        val p = pending ?: return false
        synchronized(lock) {
            if (p.box.isCompleted) return false
            settle(p, false, cause)
        }
        return true
    }

    companion object {
        /** Spec 6.3: a confirmation times out to "cancel" after 24 s (the PWA's 30 s becomes 24 s on native only). */
        const val TIMEOUT_MS = 24_000L
        const val ARM_DELAY_MS = 700L
        const val MAX_WRONG = 3

        /** The number on the pill must not be guessable from anything another app or a model can observe. */
        private val SECURE = java.security.SecureRandom()
    }
}
