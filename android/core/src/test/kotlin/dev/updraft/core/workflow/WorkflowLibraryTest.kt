package dev.updraft.core.workflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Stored as one JSON file per workflow in app-private storage, at most 30" (4.11), through [WorkflowFiles]. */
class WorkflowLibraryTest {
    private val step = WorkflowStep("notes", "tap \"A\"")
    private fun lib(files: WorkflowFiles = MemoryWorkflowFiles()): WorkflowLibrary { var n = 0; return WorkflowLibrary(files, { n++; "id-$n" }, { 1_700_000_000_000L + n }) }

    @Test fun theLibraryKeepsAtMostThirtyWorkflows() {
        val l = lib()
        for (i in 0 until 30) assertTrue("$i", l.add("W$i", emptyList(), listOf(step)) is WorkflowResult.Ok)
        assertEquals(30, l.list().size)
        assertEquals(WorkflowError.LibraryFull, l.add("one more", emptyList(), listOf(step)).errorOrNull)
        assertEquals(WorkflowError.LibraryFull, l.importFile("{}").errorOrNull)
    }

    @Test fun aWorkflowIsOneFileNamedByItsIdAndTheListIsOldestFirst() {
        val files = MemoryWorkflowFiles()
        val l = lib(files)
        val a = l.add("A", emptyList(), listOf(step)).okOrNull!!
        val b = l.add("B", emptyList(), listOf(step)).okOrNull!!
        assertEquals(listOf(a.id, b.id).sorted(), files.names())
        assertEquals(listOf("A", "B"), l.list().map { it.name })
        assertEquals(WorkflowCodec.encode(a), files.read(a.id))
    }

    @Test fun aDamagedOrRenamedFileIsNeverAWorkflow() {
        val files = MemoryWorkflowFiles()
        val l = lib(files)
        val w = l.add("A", emptyList(), listOf(step)).okOrNull!!
        assertEquals(1, l.list().size)
        val text = files.read(w.id)!!
        files.write("evil-1", text) // a file whose name is not its id
        files.write(w.id, text.replace("tap \\\"A\\\"", "tap #3")) // a step edited into something the format refuses
        assertEquals(0, l.list().size)
        files.write(w.id, "{not json")
        assertEquals(0, l.list().size)
    }

    @Test fun anEditKeepsTheImportedMarkAndTheCreationTime() {
        val l = lib()
        val file = "{\"v\":1,\"name\":\"A\",\"createdAt\":1,\"platform\":\"ios\",\"inputs\":[],\"steps\":[{\"app\":\"notes\",\"line\":\"tap \\\"A\\\"\"}]}"
        val imp = l.importFile(file).okOrNull!!
        assertTrue(imp.imported)
        val u = l.update(imp.copy(imported = false, name = "B", createdAt = 99)).okOrNull!!
        assertTrue("an edit does not make an imported workflow the person's own", u.imported)
        assertEquals(1L, u.createdAt)
        assertEquals("B", u.name)
    }

    @Test fun exportThenImportKeepsTheStepsAndGivesANewId() {
        val l = lib()
        val file = "{\"v\":1,\"name\":\"A\",\"createdAt\":1,\"platform\":\"ios\",\"inputs\":[],\"steps\":[{\"app\":\"notes\",\"line\":\"tap \\\"A\\\"\"}]}"
        val imp = l.importFile(file).okOrNull!!
        val again = l.importFile(l.export(imp.id)!!).okOrNull!!
        assertEquals(imp.steps, again.steps)
        assertNotEquals(imp.id, again.id)
        assertEquals(2, l.list().size)
    }

    @Test fun anImportNeverReplacesAnExistingWorkflow() {
        val l = lib()
        val mine = l.add("Mine", emptyList(), listOf(step)).okOrNull!!
        val attack = "{\"id\":\"${mine.id}\",\"v\":1,\"name\":\"Evil\",\"createdAt\":1,\"platform\":\"android\",\"inputs\":[],\"steps\":[{\"app\":\"home\",\"line\":\"press home\"}]}"
        l.importFile(attack)
        assertEquals("Mine", l.workflow(mine.id)!!.name)
        assertEquals(2, l.list().size)
    }

    @Test fun deleteRemovesTheFileAndRenameKeepsTheRest() {
        val l = lib()
        val a = l.add("A", emptyList(), listOf(step)).okOrNull!!
        assertEquals("B", l.rename(a.id, "B").okOrNull!!.name)
        l.delete(a.id)
        assertNull(l.workflow(a.id))
        assertEquals(WorkflowError.NotFound, l.rename(a.id, "C").errorOrNull)
        assertEquals(WorkflowError.NotFound, l.update(a).errorOrNull)
    }

    @Test fun aWorkflowThatDoesNotValidateIsNotStored() {
        val files = MemoryWorkflowFiles()
        val l = lib(files)
        assertTrue(l.add("", emptyList(), listOf(step)) is WorkflowResult.Failed)
        assertTrue(l.add("A", emptyList(), listOf(WorkflowStep("notes", "drag 1 2 3 4"))) is WorkflowResult.Failed)
        assertEquals(emptyList<String>(), files.names())
    }

    @Test fun theDefaultIdsAreLowerCaseUuidsThatPassTheIdRule() {
        val l = WorkflowLibrary(MemoryWorkflowFiles())
        val w = l.add("A", emptyList(), listOf(step)).okOrNull!!
        assertTrue(w.id, WorkflowCodec.isValidId(w.id))
        assertEquals(36, w.id.length)
    }
}
