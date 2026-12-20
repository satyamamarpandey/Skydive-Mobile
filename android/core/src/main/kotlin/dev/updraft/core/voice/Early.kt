package dev.updraft.core.voice

import dev.updraft.core.instant.InstantMatcher
import dev.updraft.core.instant.ScreenSize
import dev.updraft.core.overlay.NumberCommand
import dev.updraft.core.overlay.NumberCommands

/** What a partial result is, as far as the early rule is concerned. */
enum class EarlyClass {
    /** Runs at once: nothing else the person could still say changes what it does ("scroll down", "again", "clear"), or it only ends something. */
    NOW,

    /** Runs when the partial has stayed the same for [EarlyMatcher.holdMs]: a longer sentence may start with the same words ("back" ... "back to the mail app"). */
    HOLD,
}

/** One decision: [text] is the partial itself, run as the person's own words through the normal gate. */
data class EarlyDecision(val kind: String, val klass: EarlyClass, val text: String)

/**
 * Instant commands on partial results (spec 4.7: the `matchEarly` set, plus on Android stop, back, home and numbers). Stop and cancel are
 * handled by [SpokenControl] before this. The matcher never runs anything: it names the command, and the controller decides when to run it.
 * "confirm N" is never early (a longer number may follow), and anything that opens an app, types or presses is left for the final result.
 */
class EarlyMatcher(
    /** The matcher of the agent that will run the words, so that "again" knows the last scroll. A function, because the session may be built later. */
    private val instant: () -> InstantMatcher,
    private val screen: () -> ScreenSize = { ScreenSize() },
    val holdMs: Long = HOLD_MS,
) {
    constructor(instant: InstantMatcher, screen: () -> ScreenSize = { ScreenSize() }, holdMs: Long = HOLD_MS) : this({ instant }, screen, holdMs)

    fun decide(partial: String, langs: List<String>?): EarlyDecision? {
        val t = partial.trim()
        if (t.isEmpty()) return null
        when (val n = NumberCommands.parse(t, langs)) {
            is NumberCommand.ShowNumbers, is NumberCommand.HideNumbers -> return EarlyDecision("numbers", EarlyClass.HOLD, t)
            is NumberCommand.Click -> return EarlyDecision("click", EarlyClass.HOLD, t)
            is NumberCommand.Confirm -> return null
            null -> Unit
        }
        val kind = instant().peekKind(t, screen(), langs) ?: return null
        return when (kind) {
            in NOW_KINDS -> EarlyDecision(kind, EarlyClass.NOW, t)
            in HOLD_KINDS -> EarlyDecision(kind, EarlyClass.HOLD, t)
            else -> null
        }
    }

    companion object {
        /** The ported set of the PWA (scroll, page, again, clear). */
        val NOW_KINDS = setOf("scroll", "page", "again", "clear")

        /** Android adds back and home. */
        val HOLD_KINDS = setOf("back", "home")
        const val HOLD_MS = 150L
    }
}
