package dev.updraft.core.workflow

import dev.updraft.core.agent.Utterance
import dev.updraft.core.agent.UtteranceSource
import dev.updraft.core.text.fold
import java.util.Locale

/** How a workflow was started. There are two ways, and both are the person's own (4.11, invariant A14). */
enum class WorkflowStartSource { VOICE, TOUCH }

/**
 * The only thing [dev.updraft.core.agent.Agent.runWorkflow] takes. Like [Utterance] it cannot be made from outside: the constructor is private,
 * [touched] is for the screens of the app (a tap on Run in Updraft's own UI) and [fromSpoken] is internal to the core and takes an [Utterance] whose
 * source is the person's voice. An intent, a tile, a notification action, a file that was opened, a schedule, a widget or a model reply has no way to
 * make one; source scans in `:core` and `:app` keep the two factories to those two places.
 *
 * [values] have already been checked against the workflow's inputs ([WorkflowCodec.checkValues]); the run checks them again.
 */
class WorkflowStart private constructor(val workflow: Workflow, val values: Map<String, String>, val source: WorkflowStartSource) {
    override fun toString(): String = "WorkflowStart($source)"

    companion object {
        /** A tap in Updraft's own screen. */
        fun touched(workflow: Workflow, values: Map<String, String> = emptyMap()): WorkflowStart = WorkflowStart(workflow, values, WorkflowStartSource.TOUCH)

        /** The person's voice: null for anything that is not an utterance the recogniser produced. */
        internal fun fromSpoken(u: Utterance, workflow: Workflow): WorkflowStart? =
            if (u.source == UtteranceSource.VOICE) WorkflowStart(workflow, emptyMap(), WorkflowStartSource.VOICE) else null
    }
}

/** What a spoken sentence means to the workflow library. */
sealed interface SpokenWorkflow {
    /** "run <name>": the workflow whose whole name was said, with no inputs. */
    data class Start(val start: WorkflowStart) : SpokenWorkflow

    /** The name matched, but the workflow has inputs: they are typed in Updraft, so voice does not start it. */
    data class NeedsInputs(val workflow: Workflow) : SpokenWorkflow

    /** The name matched an imported workflow: its steps are shown and it is started by a tap. */
    data class ImportedByTouch(val workflow: Workflow) : SpokenWorkflow

    /** "save what I just did as <name>". */
    data class Save(val name: String) : SpokenWorkflow
}

/**
 * "Run <name>" and "save what I just did as <name>", said by the person. English verbs for now, as on iOS (other languages after native review). A
 * spoken request can start a workflow only when the whole name was said after the verb and exactly one workflow has that name.
 */
object WorkflowVoice {
    private val VERBS = setOf("run", "start", "play", "do", "begin", "launch")

    private val SAVE_VERBS = setOf("save", "remember", "store")
    private val SAVE_OBJECTS = listOf(
        listOf("what", "i", "just", "did"), listOf("that"), listOf("this"),
        listOf("the", "last", "task"), listOf("the", "last", "run"), listOf("my", "last", "task"), listOf("my", "last", "run"),
    )

    /**
     * "save what I just did as <name>" and its short forms: the name is what follows `as` (after an optional "a", "workflow", "called" or "named"),
     * in the words as they were said. Null when the sentence has another shape or no name.
     */
    private fun saveName(text: String): String? {
        val words = text.trim().split(' ', '\t', '\n').filter { it.isNotEmpty() }
        val low = words.map { it.lowercase(Locale.ROOT) }
        var i = 0
        if (low.getOrNull(i) == "please") i++
        if (low.getOrNull(i) !in SAVE_VERBS) return null
        i++
        val obj = SAVE_OBJECTS.firstOrNull { o -> o.indices.all { low.getOrNull(i + it) == o[it] } } ?: return null
        i += obj.size
        if (low.getOrNull(i) != "as") return null
        i++
        if (low.getOrNull(i) == "a" && i + 1 < words.size) i++
        if (low.getOrNull(i) == "workflow" && i + 1 < words.size) i++
        if ((low.getOrNull(i) == "called" || low.getOrNull(i) == "named") && i + 1 < words.size) i++
        val name = words.drop(i).joinToString(" ").trimEnd('.', '!', '?', ' ')
        return name.ifEmpty { null }
    }

    fun match(u: Utterance, workflows: List<Workflow>): SpokenWorkflow? = match(u) { workflows }

    /**
     * Null when the sentence is neither; the caller then goes on as for any other request. [workflows] is asked for only when the sentence starts like
     * "run ...", so an ordinary request pays nothing for the library (it is read from files).
     */
    fun match(u: Utterance, workflows: () -> List<Workflow>): SpokenWorkflow? {
        if (u.source != UtteranceSource.VOICE) return null
        saveName(u.text)?.let { return SpokenWorkflow.Save(it) }
        val words = fold(u.text).split(' ').filter { it.isNotEmpty() }.toMutableList()
        if (words.isEmpty() || words[0] !in VERBS) return null
        words.removeAt(0)
        if (words.firstOrNull() == "workflow" || words.firstOrNull() == "routine") words.removeAt(0)
        if (words.firstOrNull() == "the") words.removeAt(0)
        val said = words.joinToString(" ")
        if (said.isEmpty()) return null
        val hits = workflows().filter { fold(it.name) == said }
        if (hits.size != 1) return null
        val w = hits[0]
        if (w.inputs.isNotEmpty()) return SpokenWorkflow.NeedsInputs(w)
        if (w.imported) return SpokenWorkflow.ImportedByTouch(w)
        return WorkflowStart.fromSpoken(u, w)?.let { SpokenWorkflow.Start(it) }
    }
}
