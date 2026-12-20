package dev.updraft.core.workflow

import dev.updraft.core.agent.containedIn
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Verb
import dev.updraft.core.policy.HOME
import dev.updraft.core.text.fold

// "Save what I just did as ..." (docs/NATIVE-APPS-SPEC.md 4.11): a workflow is made from the commands that **actually ran** in the last task, never from
// what the model wrote and nothing ran. The agent keeps that list (`Agent.ranSteps`): a command is put on it only when the Actor reported that the hands
// did it. Words the person said in that task can become `{{input}}`s; nothing else can.

/** One command that ran, with what was under it. */
class RanStep(
    /** The package the person was in when it ran (`home` for the launcher; the opened app for `open`). Empty when Updraft did not know. */
    val app: String,
    val command: Command,
    /** The visible name of the target, from the row the gate judged. Empty when there was none. */
    val targetName: String,
)

/** A word or phrase the person said in the task that should become an input of the workflow. */
data class RecordedInput(val key: String, val label: String, val value: String)

/** What the last task did: the words that started it and what ran. Kept in memory by the agent; never on disk. */
class LastRun(val task: String, val steps: List<RanStep>)

object WorkflowRecorder {
    /**
     * The steps for what ran. Fails (and saves nothing) when a step cannot be written so that it is safe to repeat: no visible name, a sideways
     * scroll, a drag, a text that already contains `{{`, or an input that is not in the person's own words or was never typed.
     */
    fun steps(ran: List<RanStep>, task: String, inputs: List<RecordedInput>): WorkflowResult<List<WorkflowStep>> {
        for (i in inputs) {
            if (!WorkflowLimits.isValidKey(i.key)) return fail(WorkflowError.BadInput("the key \"${i.key.take(24)}\" is not valid"))
            if (i.value.isEmpty() || !containedIn(i.value, task) || fold(i.value).isEmpty()) {
                return fail(WorkflowError.NotRecorded("\"${i.label.take(30)}\" can only be a part of what you said for this task."))
            }
        }
        val out = ArrayList<WorkflowStep>()
        val used = HashSet<String>()
        if (ran.isEmpty()) return fail(WorkflowError.NotRecorded("Nothing ran in the last task, so there is nothing to save."))
        for ((n, r) in ran.withIndex()) {
            val c = r.command
            val name = WorkflowText.trimAll(r.targetName)
            when (c.verb) {
                Verb.TAP, Verb.DOUBLE, Verb.LONG, Verb.FOCUS, Verb.PRESS -> {
                    if (c.verb == Verb.PRESS && c.args.element == null) {
                        out.add(WorkflowStep(r.app.ifEmpty { HOME }, StepLine.Cmd(c).canonical))
                        continue
                    }
                    if (name.isEmpty()) return fail(WorkflowError.UnnamedStep(n, c.verb.word))
                    if (r.app.isEmpty()) return fail(WorkflowError.NotRecorded("Step ${n + 1} ran while Updraft did not know which app was in front."))
                    val verb = if (c.verb == Verb.PRESS) Verb.TAP else c.verb
                    out.add(WorkflowStep(r.app, StepLine.ByName(verb, name.take(WorkflowLimits.MAX_TEXT)).canonical))
                }
                Verb.TYPE -> {
                    var text = c.args.text ?: ""
                    if (text.contains("{{")) return fail(WorkflowError.NotRecorded("Step ${n + 1} types text with {{ in it, which a workflow uses for inputs."))
                    if (r.app.isEmpty()) return fail(WorkflowError.NotRecorded("Step ${n + 1} ran while Updraft did not know which app was in front."))
                    if (c.args.element != null) {
                        if (name.isEmpty()) return fail(WorkflowError.UnnamedStep(n, "tap the field"))
                        out.add(WorkflowStep(r.app, StepLine.ByName(Verb.TAP, name.take(WorkflowLimits.MAX_TEXT)).canonical))
                    }
                    for (i in inputs) if (text.contains(i.value)) { text = text.replace(i.value, "{{${i.key}}}"); used.add(i.key) }
                    out.add(WorkflowStep(r.app, "type ${dev.updraft.core.commands.quote(text)}"))
                }
                Verb.OPEN -> {
                    if (c.args.name.isNullOrEmpty() || r.app.isEmpty()) return fail(WorkflowError.NotRecorded("Step ${n + 1} opened an app that is not in your list."))
                    out.add(WorkflowStep(r.app, StepLine.Cmd(c).canonical))
                }
                Verb.SCROLL -> {
                    val dy = c.args.dy
                    if ((c.args.dx ?: 0.0) != 0.0 || dy == null || dy == 0.0) return fail(WorkflowError.NotRecorded("Step ${n + 1} scrolled sideways, which a workflow cannot repeat."))
                    if (r.app.isEmpty()) return fail(WorkflowError.NotRecorded("Step ${n + 1} ran while Updraft did not know which app was in front."))
                    out.add(WorkflowStep(r.app, StepLine.Cmd(c).canonical))
                }
                else -> return fail(WorkflowError.NotRecorded("Step ${n + 1} (${c.verb.word}) cannot be saved in a workflow."))
            }
        }
        for (i in inputs) if (i.key !in used) return fail(WorkflowError.NotRecorded("\"${i.label.take(30)}\" was not typed in this task, so it cannot be an input."))
        return ok(out)
    }

    /** Records and stores it. The library validates the result again. */
    fun save(name: String, last: LastRun, inputs: List<RecordedInput>, into: WorkflowLibrary): WorkflowResult<Workflow> =
        when (val s = steps(last.steps, last.task, inputs)) {
            is WorkflowResult.Failed -> s
            is WorkflowResult.Ok -> into.add(name, inputs.map { WorkflowInput(it.key, it.label) }, s.value)
        }
}
