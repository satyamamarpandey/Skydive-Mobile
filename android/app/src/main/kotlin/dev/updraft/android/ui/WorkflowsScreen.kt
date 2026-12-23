package dev.updraft.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.updraft.android.model.AppController
import dev.updraft.android.model.isolate
import dev.updraft.core.workflow.RecordedInput
import dev.updraft.core.workflow.WorkflowLimits
import dev.updraft.core.workflow.WorkflowPlatform
import dev.updraft.core.workflow.WorkflowStart

/**
 * The list of workflows, "save what I just did", and import (docs/NATIVE-APPS-SPEC.md 4.11, A13). Names, steps and labels may come from a file someone
 * else wrote, so they are drawn only by [ModelText]. Nothing on this screen starts a workflow: Run is in the editor, below the steps.
 */
@Composable
fun WorkflowsScreen(c: AppController) {
    val w = c.workflows
    ScreenFrame(c, c.t("n.wf.title"), leading = { BackButton(c) }) {
        UBody(c.t("n.wf.hint"))
        ULiveLine(w.note)
        SaveLastCard(c)
        if (w.list.isEmpty()) UBody(c.t("n.wf.empty"))
        for (wf in w.list) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ModelText(wf.name)
                    UBody(c.t("n.wf.steps", "count" to wf.steps.size))
                    if (wf.imported) UBody(c.t("n.wf.importedTag"))
                    UButton(c.t("n.wf.openOne", "name" to isolate(wf.name)), onClick = { w.edit(wf.id) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
                }
            }
        }
        UButton(c.t("n.wf.new"), onClick = { w.newWorkflow() }, modifier = Modifier.fillMaxWidth())
        if (w.filesAvailable) {
            UBody(c.t("n.wf.importHint"))
            UButton(c.t("n.wf.import"), onClick = { w.import() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        }
    }
}

@Composable
private fun SaveLastCard(c: AppController) {
    val w = c.workflows
    var name by remember { mutableStateOf("") }
    var keys by remember { mutableStateOf(emptyList<RecordedInput>()) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            USubheading(c.t("n.wf.saveLastHead"))
            if (!w.canSaveLast) {
                UBody(c.t("n.wf.saveLastNone"))
            } else {
                UBody(c.t("n.wf.saveLastBody"))
                ModelText(c.t("n.wf.lastTask", "name" to w.lastTask().take(200)))
                UTextField(c.t("n.wf.saveName"), name, { name = it.take(WorkflowLimits.MAX_NAME + 10) })
                UBody(c.t("n.wf.inputHint"))
                keys.forEachIndexed { i, r ->
                    UTextField(c.t("n.wf.inputFromTask"), r.value, { v -> keys = keys.mapIndexed { n, x -> if (n == i) x.copy(value = v.take(WorkflowLimits.MAX_INPUT_VALUE)) else x } })
                    UTextField(c.t("n.wf.inputKey", "number" to i + 1), r.key, { v -> keys = keys.mapIndexed { n, x -> if (n == i) x.copy(key = v.take(24)) else x } })
                    UTextField(c.t("n.wf.inputLabel", "number" to i + 1), r.label, { v -> keys = keys.mapIndexed { n, x -> if (n == i) x.copy(label = v.take(WorkflowLimits.MAX_LABEL + 10)) else x } })
                    UButton(c.t("n.wf.removeInput", "number" to i + 1), onClick = { keys = keys.filterIndexed { n, _ -> n != i } }, kind = ButtonKind.TEXT)
                }
                if (keys.size < WorkflowLimits.MAX_INPUTS) UButton(c.t("n.wf.addInput"), onClick = { keys = keys + RecordedInput("", "", "") }, kind = ButtonKind.TEXT)
                UButton(c.t("n.wf.saveBtn"), onClick = { if (w.saveLast(name, keys)) { name = ""; keys = emptyList() } }, modifier = Modifier.fillMaxWidth(), enabled = name.isNotBlank())
            }
        }
    }
}

/**
 * One workflow: its name, inputs and steps as text fields, Save, Export, Delete, and Run. An imported workflow shows its steps (and the note that someone else
 * wrote them) before the first run. The Run buttons make the [WorkflowStart] here: a tap in Updraft's own screen is one of the two ways to start a workflow (A14).
 */
@Composable
fun WorkflowEditorScreen(c: AppController) {
    val w = c.workflows
    val d = w.draft
    ScreenFrame(c, c.t("n.wf.title"), leading = { BackButton(c) }) {
        if (d == null) {
            UBody(c.t("n.wf.empty"))
            return@ScreenFrame
        }
        ULiveLine(w.note)
        if (d.imported) UBody(c.t("n.wf.importedTag"))
        if (d.platform == WorkflowPlatform.IOS) UBody(c.t("n.wf.otherPlatform"))
        UTextField(c.t("n.wf.nameLabel"), d.name, { w.setName(it) })

        USubheading(c.t("n.wf.inputsHead"))
        UBody(c.t("n.wf.inputsHint"))
        d.inputs.forEachIndexed { i, x ->
            UTextField(c.t("n.wf.inputKey", "number" to i + 1), x.key, { w.setInput(i, it, x.label) })
            UTextField(c.t("n.wf.inputLabel", "number" to i + 1), x.label, { w.setInput(i, x.key, it) })
            UButton(c.t("n.wf.removeInput", "number" to i + 1), onClick = { w.removeInput(i) }, kind = ButtonKind.TEXT)
        }
        if (d.inputs.size < WorkflowLimits.MAX_INPUTS) UButton(c.t("n.wf.addInput"), onClick = { w.addInput() }, kind = ButtonKind.TEXT)

        USubheading(c.t("n.wf.stepsHead"))
        UBody(c.t("n.wf.stepsHint"))
        d.steps.forEachIndexed { i, s ->
            UTextField(c.t("n.wf.stepApp", "number" to i + 1), s.app, { w.setStep(i, it, s.line) })
            UTextField(c.t("n.wf.stepLine", "number" to i + 1), s.line, { w.setStep(i, s.app, it) }, error = w.stepProblem(s.line))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                UButton(c.t("n.wf.stepUp", "number" to i + 1), onClick = { w.moveStep(i, -1) }, kind = ButtonKind.TEXT, enabled = i > 0)
                UButton(c.t("n.wf.stepDown", "number" to i + 1), onClick = { w.moveStep(i, 1) }, kind = ButtonKind.TEXT, enabled = i < d.steps.size - 1)
                UButton(c.t("n.wf.removeStep", "number" to i + 1), onClick = { w.removeStep(i) }, kind = ButtonKind.TEXT)
            }
        }
        if (d.steps.size < WorkflowLimits.MAX_STEPS) UButton(c.t("n.wf.addStep"), onClick = { w.addStep() }, kind = ButtonKind.TEXT)
        UButton(c.t("n.wf.saveWorkflow"), onClick = { w.save() }, modifier = Modifier.fillMaxWidth())

        val id = d.id
        val saved = w.list.firstOrNull { it.id == id }
        USubheading(c.t("n.wf.runHead"))
        if (saved == null) {
            UBody(c.t("n.wf.saveFirst"))
        } else {
            // The steps as they are stored, in full, before the first run (4.11: an imported workflow shows its steps).
            saved.steps.forEachIndexed { i, s -> ModelText("${i + 1}. ${s.line}") }
            for (input in saved.inputs) {
                UTextField(input.label, w.values[input.key].orEmpty(), { w.setValue(input.key, it) })
            }
            // 7.1: a workflow's Run is behind the wall; view, export and delete are not.
            if (c.walled) {
                UBody(c.t("n.account.wall.settingsNote"))
                UButton(c.t("account.signIn"), onClick = { c.navigate(dev.updraft.android.model.Dest.Account) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
            } else {
                UButton(c.t("n.wf.run"), onClick = { w.start(WorkflowStart.touched(saved, w.values), dryRun = false) }, modifier = Modifier.fillMaxWidth())
                UButton(c.t("n.wf.dryRun"), onClick = { w.start(WorkflowStart.touched(saved, w.values), dryRun = true) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
            }
            if (w.filesAvailable) UButton(c.t("n.wf.export"), onClick = { w.export(saved.id) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
            UButton(c.t("n.wf.delete"), onClick = { w.delete(saved.id) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TEXT)
        }
    }
}
