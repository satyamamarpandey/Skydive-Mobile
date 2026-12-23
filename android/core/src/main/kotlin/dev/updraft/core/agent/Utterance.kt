package dev.updraft.core.agent

/** Where a person's request came from. Both are the person's own act in Updraft's own UI (spec A14). */
enum class UtteranceSource { VOICE, TYPED }

/**
 * What the person said or typed, and nothing else. [Agent.run] takes this type, not a string, because a request that reaches the loop
 * is treated as the person's own words: instant commands and numbers it carries run with `Origin.USER`, which loosens one thing in
 * the platform gate (a nameless control chosen by number) and is the base of "the text is contained in the task" (6.5).
 *
 * The constructor is private and the two factories are the only way to make one. A source scan (`UtteranceScanTest` in `:app`) allows them
 * only in the screens of the app and in the voice code of phase A10: the tile, the notification actions, the volume keys, the Stop pill,
 * the intent of the activity, a workflow or a model reply cannot call them (A14). Their types hold no way to carry text at all.
 *
 * [toString] never prints the text (A15: nothing derived from speech reaches a log).
 */
class Utterance private constructor(val text: String, val source: UtteranceSource) {
    override fun toString(): String = "Utterance($source)"

    companion object {
        /** The recogniser's final text, from the microphone the person opened (phase A10). */
        fun spoken(text: String): Utterance = Utterance(text, UtteranceSource.VOICE)

        /** Text the person typed into Updraft's own field. */
        fun typed(text: String): Utterance = Utterance(text, UtteranceSource.TYPED)
    }
}

/**
 * What was already done for a request whose first parts ran before the person finished speaking (docs/REALTIME-VOICE-SPEC.md 6.3, phase A-S4): the command lines
 * of the clauses that ran, so that the planner goes on from there and does not start over. It is **data and carries no authority**: the lines in it are never
 * parsed, never run again and loosen nothing in the gate (the task the gate compares typed text with is still the person's whole sentence). At most
 * [MAX_LINES] lines of at most [MAX_CHARS] characters.
 *
 * The constructor is internal to `:core` and is called in one place, the voice code (`VoiceController`), for the tail of a sentence in the `full` flavor; a source
 * scan checks that. The `play` flavor has no model run to give one to: its host drops it ([dev.updraft.android.service.HostLink] in `:app` passes it on only where
 * the flavor's `RunSessions` says a tail may be planned). [toString] never prints the lines (A15).
 */
class RunPrelude internal constructor(lines: List<String>) {
    val done: List<String> = lines.map { it.trim().take(MAX_CHARS) }.filter { it.isNotEmpty() }.takeLast(MAX_LINES)

    val isEmpty: Boolean get() = done.isEmpty()

    override fun toString(): String = "RunPrelude(${done.size})"

    companion object {
        const val MAX_LINES = 6
        const val MAX_CHARS = 120
    }
}
