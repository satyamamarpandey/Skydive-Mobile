package dev.updraft.android.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import dev.updraft.android.FakeWorkflowFiles
import dev.updraft.android.MemoryTextStore
import dev.updraft.android.Rig
import dev.updraft.android.model.Dest
import dev.updraft.android.ui.ComposeHarness.Companion.isInteractive
import dev.updraft.android.ui.ComposeHarness.Companion.label
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.parseLine
import dev.updraft.core.workflow.LastRun
import dev.updraft.core.workflow.MemoryWorkflowFiles
import dev.updraft.core.workflow.RanStep
import dev.updraft.core.workflow.WorkflowLibrary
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The workflow screens under TalkBack's tree: every control is labelled, an imported workflow shows its steps before its Run, and Run is only in the editor. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = ComposeHarness.PHONE)
class WorkflowScreensTest {
    private var n = 0
    private val lib = WorkflowLibrary(MemoryWorkflowFiles(), { "id-${++n}" }, { 1_700_000_000_000L })
    private val files = FakeWorkflowFiles()

    private fun rig(last: LastRun? = null): Rig =
        Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true}"""), workflows = lib, workflowFiles = files, lastRun = last)

    private fun open(r: Rig, dest: Dest): ComposeHarness {
        r.controller.navigate(dest)
        return ComposeHarness { UpdraftApp(r.controller) }
    }

    private fun assertLabelled(h: ComposeHarness, screen: String) {
        val interactive = h.nodes().filter { it.isInteractive }
        assertTrue("$screen: no controls", interactive.isNotEmpty())
        for (x in interactive) {
            assertNotNull("$screen: a control has no label", x.label())
            assertTrue("$screen: ${x.label()} has no role", x.config.contains(SemanticsProperties.Role) || x.config.contains(SemanticsActions.SetText))
        }
        assertTrue("$screen: no heading", h.nodes().any { it.config.contains(SemanticsProperties.Heading) })
    }

    private fun addOwn(name: String = "Morning") { lib.add(name, emptyList(), listOf(dev.updraft.core.workflow.WorkflowStep("home", "press home"))) }
    private fun addImported(name: String = "Theirs") {
        lib.importFile("{\"v\":1,\"name\":\"$name\",\"createdAt\":1,\"platform\":\"ios\",\"inputs\":[],\"steps\":[{\"app\":\"home\",\"line\":\"launch Notes\"}]}")
    }

    @Test fun homeOffersTheWorkflowsScreen() {
        val r = rig()
        val h = ComposeHarness { UpdraftApp(r.controller) }
        h.click("Workflows")
        assertEquals(Dest.Workflows, r.controller.dest)
    }

    @Test fun theListScreenIsLabelledAndHasNoRunButton() {
        val r = rig()
        addOwn(); addImported()
        r.controller.workflows.refresh()
        val h = open(r, Dest.Workflows)
        assertLabelled(h, "workflows")
        assertTrue(h.nodes().none { it.label() == "Run now" || it.label() == "Dry run (plan, change nothing)" })
        assertNotNull(h.find("New workflow"))
        assertNotNull(h.find("Import from a file"))
        assertTrue(h.texts().any { it.contains("Morning") })
        assertTrue("an imported workflow is marked in the list", h.texts().any { it.startsWith("Imported: someone else wrote these steps") })
    }

    @Test fun theListScreenShowsAnEmptyWordWhenThereIsNothing() {
        val h = open(rig(), Dest.Workflows)
        assertTrue(h.texts().any { it.startsWith("You have no workflows yet") })
    }

    @Test fun saveWhatIJustDidShowsOnlyWhenSomethingRanAndAsksForAName() {
        val none = open(rig(), Dest.Workflows)
        assertTrue(none.texts().any { it.startsWith("Nothing ran in your last task") })
        assertNull(none.find("Save it"))
        val cmd = parseLine("press home", ParseOptions(native = true)) as Command
        val r = rig(LastRun("go home", listOf(RanStep("home", cmd, ""))))
        r.controller.workflows.refresh()
        val h = open(r, Dest.Workflows)
        assertNotNull(h.find("Name for the workflow"))
        val save = h.find("Save it")!!
        assertFalse("the button waits for a name", save.config.contains(SemanticsProperties.Disabled).not())
        assertLabelled(h, "workflows with something to save")
    }

    @Test fun theEditorOfANewWorkflowIsLabelledAndHasNothingToRunYet() {
        val r = rig()
        r.controller.workflows.newWorkflow()
        val h = ComposeHarness { UpdraftApp(r.controller) }
        assertLabelled(h, "new workflow")
        assertTrue(h.texts().any { it == "Save the workflow to run it." })
        assertNull(h.find("Run now"))
        assertNotNull(h.find("Save workflow"))
        assertNotNull(h.find("Command of step 1"))
    }

    @Test fun aSavedWorkflowRunsFromTheEditorWithATouchStartAndAskedAsDryRunToo() {
        val r = rig()
        addOwn()
        val id = lib.list().single().id
        r.controller.workflows.refresh()
        r.controller.workflows.edit(id)
        val h = ComposeHarness { UpdraftApp(r.controller) }
        assertLabelled(h, "editor")
        h.click("Run now")
        h.click("Dry run (plan, change nothing)")
        assertEquals(listOf(false, true), r.workflowStarts.map { it.second })
        assertTrue(r.workflowStarts.all { it.first.source == WorkflowStartSource.TOUCH && it.first.workflow.id == id })
        assertNotNull(h.find("Export to a file"))
        h.click("Export to a file")
        assertEquals(1, files.exports.size)
    }

    @Test fun anImportedWorkflowShowsItsNoteAndItsStepsAboveTheRunButtons() {
        val r = rig()
        addImported("Theirs")
        val id = lib.list().single().id
        r.controller.workflows.refresh()
        r.controller.workflows.edit(id)
        val h = ComposeHarness { UpdraftApp(r.controller) }
        val texts = h.texts()
        val note = texts.indexOfFirst { it.startsWith("Imported: someone else wrote these steps") }
        val steps = texts.indexOfFirst { it.contains("1. open \"Notes\"") }
        assertTrue(note >= 0 && steps >= 0)
        assertTrue("the note comes first", note < steps)
        assertTrue("an iPhone file says so", texts.any { it.startsWith("Recorded on an iPhone") })
        val order = h.nodes().mapNotNull { it.label() }
        assertTrue("the steps are shown before the Run button", order.indexOfFirst { it.contains("1. open \"Notes\"") } < order.indexOf("Run now"))
    }

    @Test fun anInputOfAWorkflowHasAFieldAndItsValueIsPassedToTheRun() {
        val r = rig()
        lib.add("Greet", listOf(dev.updraft.core.workflow.WorkflowInput("who", "Who to greet")), listOf(dev.updraft.core.workflow.WorkflowStep("home", "type \"hi {{who}}\"")))
        val id = lib.list().single().id
        r.controller.workflows.refresh()
        r.controller.workflows.edit(id)
        val h = ComposeHarness { UpdraftApp(r.controller) }
        assertNotNull(h.find("Who to greet"))
        r.controller.workflows.setValue("who", "Ava")
        h.idle()
        h.click("Run now")
        assertEquals(mapOf("who" to "Ava"), r.workflowStarts.single().first.values)
    }

    @Test fun aTextFromAFileCannotChangeHowItIsDrawnItIsPlainTextInsideIsolates() {
        val r = rig()
        addImported("Evil <b>bold</b> [link](http://x)")
        r.controller.workflows.refresh()
        val h = open(r, Dest.Workflows)
        assertTrue(h.texts().any { it.contains("<b>bold</b>") && it.startsWith("\u2068") })
    }
}
