package dev.updraft.core.overlay

import dev.updraft.core.driver.Screen

/** What the number commands made of an utterance (before the instant matcher sees it). */
sealed interface NumberOutcome {
    /** A command line for the planner loop, run as the person's own words through the gate (`tap #7`). */
    data class Line(val text: String) : NumberOutcome

    /** Handled without acting ("show numbers", "hide numbers", or a refusal to guess): say [say] (a native string key and its English text) and end. */
    data class Handled(val key: String, val say: String) : NumberOutcome
}

/** The seam [dev.updraft.core.agent.Agent] uses for spoken numbers. [screen] is the model view of the table of now. Null: not a number command. */
fun interface NumberResolver {
    fun resolve(text: String, screen: Screen, langs: List<String>?): NumberOutcome?

    /**
     * Several controls have the name the person said (docs/PHONE-COVERAGE-SPEC.md 5.5): number only [rows] and show the badges. False when this
     * resolver has no overlay to show them on; then nothing is numbered and nothing is tapped.
     */
    fun which(screen: Screen, rows: List<dev.updraft.core.commands.Element>): Boolean = false
}

/** Where badges are drawn. The Android implementation is `OverlayHost`; tests use a list. */
interface BadgeSink {
    fun showBadges(session: LabelSession)
    fun hideBadges()
}

/**
 * "Show numbers", "hide numbers" and "click N" over one open [LabelSession]. "Confirm N" is not here: it answers the pill, and the
 * recogniser's text goes to the confirmation first while one is pending.
 */
class LabelCommands(private val sink: BadgeSink, private val rtl: () -> Boolean = { false }) : NumberResolver {
    @Volatile var session: LabelSession? = null
        private set

    val open: Boolean get() = session != null

    override fun resolve(text: String, screen: Screen, langs: List<String>?): NumberOutcome? = when (val c = NumberCommands.parse(text, langs)) {
        NumberCommand.ShowNumbers -> show(screen)
        NumberCommand.HideNumbers -> { close(); NumberOutcome.Handled("n.label.hidden", "The numbers are hidden.") }
        is NumberCommand.Click -> click(c.n, screen, "tap")
        is NumberCommand.Confirm -> null
        // "long press 4", "double tap 4": the same badge, another gesture (spec 5.5). Never early, never without an open session.
        null -> gestures.gesture(text, langs)?.let { g -> click(g.n, screen, g.verb, g.value) }
    }

    private val gestures = dev.updraft.core.instant.DeviceMatcher()

    override fun which(screen: Screen, rows: List<dev.updraft.core.commands.Element>): Boolean {
        val s = LabelSession.of(screen, rtl(), only = rows.map { it.id }.toSet()) ?: return false
        session = s
        sink.showBadges(s)
        return true
    }

    private fun show(screen: Screen): NumberOutcome {
        val s = LabelSession.of(screen, rtl())
        if (s == null) {
            close()
            return NumberOutcome.Handled(
                if (screen.blocked || screen.appId.isEmpty() || screen.elements.isEmpty()) "n.label.cannot" else "n.label.nothing",
                if (screen.blocked || screen.appId.isEmpty() || screen.elements.isEmpty()) "Updraft is not allowed to read this screen, so it shows no numbers." else "There is nothing to number on this screen.",
            )
        }
        session = s
        sink.showBadges(s)
        return NumberOutcome.Handled("n.label.shown", "Numbers are on. Say click and a number.")
    }

    private fun click(n: Int, screen: Screen, verb: String, value: Int? = null): NumberOutcome {
        val s = session ?: return NumberOutcome.Handled("n.label.none", "Say show numbers first.")
        return when (val r = s.resolve(n, screen)) {
            // The session's answer is `tap #id`; a long press or a double tap is the same row with the same checks, so only the verb changes.
            is LabelResolution.Row -> NumberOutcome.Line(if (verb == "tap") r.line else "$verb #${r.rowId}${if (value != null) " $value" else ""}")
            is LabelResolution.Unknown -> NumberOutcome.Handled("n.label.unknown", "There is no number $n on the screen.")
            is LabelResolution.Stale -> {
                val next = r.renumbered
                session = next
                if (next != null) sink.showBadges(next) else sink.hideBadges()
                NumberOutcome.Handled("n.label.stale", "The screen changed. Say the number again.")
            }
        }
    }

    /** Ends the session and takes the badges away. */
    fun close() {
        session = null
        sink.hideBadges()
    }
}
