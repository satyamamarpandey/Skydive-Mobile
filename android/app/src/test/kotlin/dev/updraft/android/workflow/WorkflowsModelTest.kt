package dev.updraft.android.workflow

import dev.updraft.android.FakeWorkflowFiles
import dev.updraft.android.MemoryTextStore
import dev.updraft.android.Rig
import dev.updraft.android.model.Dest
import dev.updraft.core.workflow.LastRun
import dev.updraft.core.workflow.MemoryWorkflowFiles
import dev.updraft.core.workflow.RanStep
import dev.updraft.core.workflow.RecordedInput
import dev.updraft.core.workflow.Workflow
import dev.updraft.core.workflow.WorkflowError
import dev.updraft.core.workflow.WorkflowLibrary
import dev.updraft.core.workflow.WorkflowResult
import dev.updraft.core.workflow.WorkflowStart
import dev.updraft.core.workflow.WorkflowStartSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The workflow screens' model: the editor, save-from-last-run, run, import and export. Everything is the person's tap; the pickers answer only when a test says so. */
@OptIn(ExperimentalCoroutinesApi::class)
class WorkflowsModelTest {
    private var n = 0
    private val lib = WorkflowLibrary(MemoryWorkflowFiles(), { "id-${++n}" }, { 1_700_000_000_000L })
    private val files = FakeWorkflowFiles()
    private fun rig(last: LastRun? = null, startOk: Boolean = true): Rig =
        Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true}"""), workflows = lib, workflowFiles = files, lastRun = last, workflowStarts_ok = startOk)

    private fun saved(r: Rig, name: String = "Greet"): Workflow {
        val m = r.controller.workflows
        m.newWorkflow()
        m.setName(name)
        m.setStep(0, "home", "press home")
        assertTrue(m.save())
        return lib.list().last()
    }

    @Test fun openingTheScreenListsTheStoredWorkflows() {
        val r = rig()
        saved(r)
        r.controller.workflows.open()
        assertEquals(Dest.Workflows, r.controller.dest)
        assertEquals(listOf("Greet"), r.controller.workflows.list.map { it.name })
    }

    @Test fun aNewWorkflowIsBuiltInTheEditorAndSavedAsThePersonsOwn() {
        val r = rig()
        val m = r.controller.workflows
        m.newWorkflow()
        assertEquals(Dest.WorkflowEditor, r.controller.dest)
        m.setName("Morning")
        m.addInput(); m.setInput(0, "who", "Who")
        m.setStep(0, "home", "open \"Notes\"")
        m.addStep(); m.setStep(1, "com.example.notes", "type \"hi {{who}}\"")
        assertTrue(m.save())
        val w = lib.list().single()
        assertEquals("Morning", w.name)
        assertFalse(w.imported)
        assertEquals(listOf("open \"Notes\"", "type \"hi {{who}}\""), w.steps.map { it.line })
        assertEquals(Dest.Home, r.controller.dest)
    }

    @Test fun aMistakeIsShownAsTextAndNothingIsStored() {
        val r = rig()
        val m = r.controller.workflows
        m.newWorkflow()
        m.setName("Bad")
        m.setStep(0, "home", "tap #3")
        assertFalse(m.save())
        assertTrue(m.note, m.note.contains("Step 1 is not valid"))
        assertEquals(0, lib.list().size)
        assertEquals(Dest.WorkflowEditor, r.controller.dest)
        assertNotNull(m.stepProblem("tap #3"))
        assertNull(m.stepProblem("tap \"A\""))
        assertNull(m.stepProblem("  "))
    }

    @Test fun stepsMoveAndAreRemovedAndTheEditorHonoursTheLimits() {
        val r = rig()
        val m = r.controller.workflows
        m.newWorkflow()
        m.setStep(0, "home", "press home")
        m.addStep(); m.setStep(1, "home", "press back")
        m.moveStep(1, -1)
        assertEquals(listOf("press back", "press home"), m.draft!!.steps.map { it.line })
        m.moveStep(0, -1)
        assertEquals("a move off the list changes nothing", listOf("press back", "press home"), m.draft!!.steps.map { it.line })
        m.removeStep(0)
        assertEquals(listOf("press home"), m.draft!!.steps.map { it.line })
        repeat(50) { m.addStep() }
        assertEquals(40, m.draft!!.steps.size)
        repeat(10) { m.addInput() }
        assertEquals(5, m.draft!!.inputs.size)
        m.removeInput(0)
        assertEquals(4, m.draft!!.inputs.size)
    }

    @Test fun editingAnImportedWorkflowKeepsItImported() {
        val r = rig()
        lib.importFile("{\"v\":1,\"name\":\"Theirs\",\"createdAt\":1,\"platform\":\"ios\",\"inputs\":[],\"steps\":[{\"app\":\"home\",\"line\":\"press home\"}]}")
        val w = lib.list().single()
        val m = r.controller.workflows
        m.edit(w.id)
        assertTrue(m.draft!!.imported)
        m.setName("Mine now")
        assertTrue(m.save())
        assertTrue(lib.list().single().imported)
        assertEquals("Mine now", lib.list().single().name)
    }

    @Test fun deletingClosesTheEditorAndRemovesTheFile() {
        val r = rig()
        val w = saved(r)
        r.controller.workflows.edit(w.id)
        r.controller.workflows.delete(w.id)
        assertEquals(0, lib.list().size)
        assertNull(r.controller.workflows.draft)
    }

    @Test fun runCallsTheServiceWithAStartTheScreenMadeAndNothingElse() {
        val r = rig()
        val w = saved(r)
        val start = WorkflowStart.touched(w)
        assertTrue(r.controller.workflows.start(start, dryRun = false))
        assertTrue(r.controller.workflows.start(start, dryRun = true))
        assertEquals(listOf(false, true), r.workflowStarts.map { it.second })
        assertTrue(r.workflowStarts.all { it.first.source == WorkflowStartSource.TOUCH && it.first.workflow.id == w.id })
    }

    @Test fun runCheckedTheInputsAndSaysSoWhenTheServiceCannotStart() {
        val r = rig(startOk = false)
        val m = r.controller.workflows
        m.newWorkflow(); m.setName("W"); m.addInput(); m.setInput(0, "a", "A"); m.setStep(0, "home", "type \"{{a}}\"")
        assertTrue(m.save())
        val w = lib.list().single()
        assertFalse(m.start(WorkflowStart.touched(w, emptyMap()), false))
        assertTrue(m.note, m.note.contains("Fill in \"A\""))
        assertTrue(r.workflowStarts.isEmpty())
        assertFalse(m.start(WorkflowStart.touched(w, mapOf("a" to "x")), false))
        assertTrue(m.note, m.note.contains("could not start"))
    }

    @Test fun inputValuesAreKeptAndCut() {
        val r = rig()
        val m = r.controller.workflows
        m.setValue("a", "x".repeat(1000))
        assertTrue(m.values.getValue("a").length < 400)
    }

    @Test fun saveWhatIJustDidKeepsOnlyWhatRanAndOnlyTheWordsTheTaskHad() {
        val cmd = dev.updraft.core.commands.parseLine("type \"hello bob\"", dev.updraft.core.commands.ParseOptions(native = true)) as dev.updraft.core.commands.Command
        val last = LastRun("write hello bob", listOf(RanStep("com.example.notes", cmd, "")))
        val r = rig(last)
        val m = r.controller.workflows
        m.refresh()
        assertTrue(m.canSaveLast)
        assertEquals("write hello bob", m.lastTask())
        assertFalse(m.saveLast("Greet", listOf(RecordedInput("who", "Who", "alice"))))
        assertEquals(0, lib.list().size)
        assertTrue(m.saveLast("Greet", listOf(RecordedInput("who", "Who", "bob"))))
        assertEquals("type \"hello {{who}}\"", lib.list().single().steps.single().line)
    }

    @Test fun withNothingThatRanThereIsNothingToSave() {
        val r = rig(null)
        val m = r.controller.workflows
        m.refresh()
        assertFalse(m.canSaveLast)
        assertFalse(m.saveLast("x", emptyList()))
        assertTrue(m.note, m.note.contains("nothing to save"))
    }

    @Test fun aTaskThatEndsUpdatesWhetherThereIsSomethingToSave() {
        val r = rig(null)
        val m = r.controller.workflows
        m.refresh()
        assertFalse(m.canSaveLast)
        val cmd = dev.updraft.core.commands.parseLine("press home", dev.updraft.core.commands.ParseOptions(native = true)) as dev.updraft.core.commands.Command
        r.lastRun = LastRun("go home", listOf(RanStep("home", cmd, "")))
        r.controller.markRunning(false)
        assertTrue(m.canSaveLast)
    }

    @Test fun exportOpensThePickerWithTheCanonicalFileAndWritesNothingItself() {
        val r = rig()
        val w = saved(r, "My routine")
        r.controller.workflows.export(w.id)
        val (name, text) = files.exports.single()
        assertEquals("My-routine.workflow.json", name)
        assertEquals(lib.export(w.id), text)
    }

    @Test fun importReadsOnlyWhatThePickerGaveAndShowsTheStepsBeforeARun() {
        val r = rig()
        val m = r.controller.workflows
        m.import()
        assertEquals("the picker was opened and nothing was read", 1, files.imports)
        assertEquals(0, lib.list().size)
        files.answer(WorkflowResult.Ok("{\"v\":1,\"name\":\"From a friend\",\"createdAt\":1,\"platform\":\"ios\",\"inputs\":[],\"steps\":[{\"app\":\"home\",\"line\":\"launch Notes\"}]}"))
        val w = lib.list().single()
        assertTrue(w.imported)
        assertEquals("open \"Notes\"", w.steps[0].line)
        assertTrue(m.note, m.note.contains("From a friend"))
        assertTrue(r.workflowStarts.isEmpty())
    }

    @Test fun anImportThatFailsIsShownAndStoresNothingAndACancelIsSilent() {
        val r = rig()
        val m = r.controller.workflows
        m.import(); files.answer(WorkflowResult.Ok("{\"v\":1,\"run\":true}"))
        assertTrue(m.note, m.note.contains("not valid"))
        m.import(); files.answer(WorkflowResult.Failed(WorkflowError.TooBig))
        assertEquals(WorkflowError.TooBig.message, m.note)
        m.import(); files.answer(null)
        assertEquals("", m.note)
        assertEquals(0, lib.list().size)
    }

    @Test fun aProviderChangeForgetsTheFollowUpMemory() {
        val r = rig()
        r.controller.selectProvider(dev.updraft.core.provider.ProviderId.OPENAI)
        assertEquals(1, r.forgets.size)
        r.controller.selectProvider(dev.updraft.core.provider.ProviderId.OPENAI)
        assertEquals("the same provider again is not a change", 1, r.forgets.size)
        r.controller.setModel(dev.updraft.core.provider.ProviderId.OPENAI, "gpt-x")
        assertTrue(r.forgets.size >= 2)
    }
}
