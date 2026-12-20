package dev.updraft.android.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.updraft.core.workflow.LastRun
import dev.updraft.core.workflow.RecordedInput
import dev.updraft.core.workflow.StepLine
import dev.updraft.core.workflow.Workflow
import dev.updraft.core.workflow.WorkflowCodec
import dev.updraft.core.workflow.WorkflowError
import dev.updraft.core.workflow.WorkflowInput
import dev.updraft.core.workflow.WorkflowLibrary
import dev.updraft.core.workflow.WorkflowLimits
import dev.updraft.core.workflow.WorkflowPlatform
import dev.updraft.core.workflow.WorkflowRecorder
import dev.updraft.core.workflow.WorkflowResult
import dev.updraft.core.workflow.WorkflowStart
import dev.updraft.core.workflow.WorkflowStep

/**
 * What the shell needs for workflows (docs/NATIVE-APPS-SPEC.md 4.11, phase A13). Everything here is the person's own tap: a workflow starts only from the
 * Run buttons of the editor screen (the screen makes the [WorkflowStart]) or from the person's voice inside the service; export and import open the
 * system's document pickers and nothing is read or written until the person has chosen a file.
 */
interface WorkflowFilePort {
    /** Opens the system "save as" picker for [text]. The person chooses where; nothing is written before. */
    fun export(suggestedName: String, text: String)

    /** Opens the system document picker. [onText] gets the file's text, or why there is none (cancelled, too big, not text). */
    fun import(onText: (WorkflowResult<String>?) -> Unit)
}

data class DraftInput(val key: String, val label: String)
data class DraftStep(val app: String, val line: String)

/** The editor's state: what the person is typing, not yet a [Workflow] (it becomes one only through the codec). */
data class WorkflowDraft(
    val id: String?,
    val name: String,
    val imported: Boolean,
    val platform: WorkflowPlatform,
    val inputs: List<DraftInput>,
    val steps: List<DraftStep>,
)

class WorkflowsModel(
    private val library: WorkflowLibrary?,
    private val lastRun: () -> LastRun?,
    private val files: WorkflowFilePort?,
    private val startWorkflow: (WorkflowStart, Boolean) -> Boolean,
    private val navigate: (Dest) -> Unit,
    private val back: () -> Unit,
    private val t: (String, Map<String, Any?>) -> String,
) {
    /** Workflows are on in a build that has a library. */
    val available: Boolean get() = library != null

    var list: List<Workflow> by mutableStateOf(emptyList())
        private set

    /** The live line of the screens: the last error or confirmation, as text. Core errors are English, as on iOS. */
    var note: String by mutableStateOf("")
        private set

    var draft: WorkflowDraft? by mutableStateOf(null)
        private set

    /** What the person typed for the inputs of the workflow on screen. */
    var values: Map<String, String> by mutableStateOf(emptyMap())
        private set

    /** The last task did something that can be saved. */
    var canSaveLast: Boolean by mutableStateOf(false)
        private set

    val filesAvailable: Boolean get() = files != null

    fun refresh() {
        list = library?.list().orEmpty()
        canSaveLast = lastRun() != null
    }

    fun open() {
        refresh()
        note = ""
        navigate(Dest.Workflows)
    }

    fun clearNote() { note = "" }

    /** A task ended: "save what I just did" may now have something to save. */
    fun runEnded() { canSaveLast = lastRun() != null }

    // ----- the editor -----

    fun newWorkflow() {
        draft = WorkflowDraft(null, "", imported = false, platform = WorkflowPlatform.ANDROID, inputs = emptyList(), steps = listOf(DraftStep("home", "")))
        values = emptyMap()
        note = ""
        navigate(Dest.WorkflowEditor)
    }

    fun edit(id: String) {
        val w = library?.workflow(id) ?: run { note = WorkflowError.NotFound.message; refresh(); return }
        draft = WorkflowDraft(w.id, w.name, w.imported, w.platform, w.inputs.map { DraftInput(it.key, it.label) }, w.steps.map { DraftStep(it.app, it.line) })
        values = emptyMap()
        note = ""
        navigate(Dest.WorkflowEditor)
    }

    private fun change(f: (WorkflowDraft) -> WorkflowDraft) { draft = draft?.let(f) }

    fun setName(v: String) = change { it.copy(name = v.take(WorkflowLimits.MAX_NAME + 10)) }

    fun setInput(i: Int, key: String, label: String) = change { d ->
        d.copy(inputs = d.inputs.mapIndexed { n, x -> if (n == i) DraftInput(key.take(24), label.take(WorkflowLimits.MAX_LABEL + 10)) else x })
    }

    fun addInput() = change { d -> if (d.inputs.size >= WorkflowLimits.MAX_INPUTS) d else d.copy(inputs = d.inputs + DraftInput("", "")) }

    fun removeInput(i: Int) = change { d -> d.copy(inputs = d.inputs.filterIndexed { n, _ -> n != i }) }

    fun setStep(i: Int, app: String, line: String) = change { d ->
        d.copy(steps = d.steps.mapIndexed { n, x -> if (n == i) DraftStep(app.take(WorkflowLimits.MAX_APP + 10), line.take(WorkflowLimits.MAX_LINE + 20)) else x })
    }

    fun addStep() = change { d ->
        if (d.steps.size >= WorkflowLimits.MAX_STEPS) d else d.copy(steps = d.steps + DraftStep(d.steps.lastOrNull()?.app ?: "home", ""))
    }

    fun removeStep(i: Int) = change { d -> d.copy(steps = d.steps.filterIndexed { n, _ -> n != i }) }

    fun moveStep(i: Int, delta: Int) = change { d ->
        val j = i + delta
        if (i !in d.steps.indices || j !in d.steps.indices) d
        else d.copy(steps = d.steps.toMutableList().also { val s = it[i]; it[i] = it[j]; it[j] = s })
    }

    /** What is wrong with one typed line, or null. Shown under the field as the person types. */
    fun stepProblem(line: String): String? = if (line.isBlank()) null else (StepLine.parse(line) as? WorkflowResult.Failed)?.error?.message

    /** Saves the draft. True when it was stored (the editor then closes). A new workflow is the person's own; an edited imported one stays imported. */
    fun save(): Boolean {
        val lib = library ?: return false
        val d = draft ?: return false
        val inputs = d.inputs.map { WorkflowInput(it.key, it.label) }
        val steps = d.steps.map { WorkflowStep(it.app.trim(), it.line) }
        val r = if (d.id == null) lib.add(d.name, inputs, steps, WorkflowPlatform.ANDROID)
        else lib.update(Workflow(d.id, d.name, 0, d.imported, d.platform, inputs, steps))
        return when (r) {
            is WorkflowResult.Failed -> { note = r.error.message; false }
            is WorkflowResult.Ok -> { note = t("n.wf.savedNote", mapOf("name" to r.value.name)); refresh(); draft = null; back(); true }
        }
    }

    fun delete(id: String) {
        library?.delete(id)
        note = t("n.wf.deleted", emptyMap())
        refresh()
        draft = null
        // The editor of the workflow closes; the list stays.
        back()
    }

    // ----- running -----

    fun setValue(key: String, v: String) { values = values + (key to v.take(WorkflowLimits.MAX_INPUT_VALUE + 20)) }

    /**
     * Starts a workflow the person tapped Run for. [start] was made by the screen (`WorkflowStart.touched`): this class cannot make one. The inputs
     * are checked here for the message and again by the run.
     */
    fun start(start: WorkflowStart, dryRun: Boolean): Boolean {
        val w = start.workflow
        val checked = WorkflowCodec.checkValues(w, start.values)
        if (checked is WorkflowResult.Failed) { note = checked.error.message; return false }
        if (!startWorkflow(start, dryRun)) { note = t("n.wf.notStarted", emptyMap()); return false }
        note = ""
        return true
    }

    // ----- save what I just did -----

    /** Saves the steps the Actor reported as run in the last task, with up to five inputs made from the person's own words of that task. */
    fun saveLast(name: String, inputs: List<RecordedInput>): Boolean {
        val lib = library ?: return false
        val last = lastRun() ?: run { note = t("n.wf.nothingToSave", emptyMap()); canSaveLast = false; return false }
        return when (val r = WorkflowRecorder.save(name, last, inputs.filter { it.key.isNotEmpty() || it.value.isNotEmpty() }, lib)) {
            is WorkflowResult.Failed -> { note = r.error.message; false }
            is WorkflowResult.Ok -> { note = t("n.wf.saved", mapOf("name" to r.value.name)); refresh(); true }
        }
    }

    /** What the person asked in the last task, so that the inputs can be picked from it (shown as plain text). */
    fun lastTask(): String = lastRun()?.task.orEmpty()

    // ----- export and import: the system's pickers, on a tap -----

    fun export(id: String) {
        val f = files ?: return
        val lib = library ?: return
        val text = lib.export(id) ?: run { note = WorkflowError.NotFound.message; return }
        val name = lib.workflow(id)?.name.orEmpty().filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.trim().replace(' ', '-').ifEmpty { "workflow" }
        f.export("$name.workflow.json", text)
        note = t("n.wf.exportOpened", emptyMap())
    }

    fun import() {
        val f = files ?: return
        val lib = library ?: return
        f.import { got ->
            when (got) {
                null -> note = ""
                is WorkflowResult.Failed -> note = got.error.message
                is WorkflowResult.Ok -> when (val r = lib.importFile(got.value)) {
                    is WorkflowResult.Failed -> note = r.error.message
                    is WorkflowResult.Ok -> { note = t("n.wf.imported", mapOf("name" to r.value.name)); refresh() }
                }
            }
        }
    }
}
