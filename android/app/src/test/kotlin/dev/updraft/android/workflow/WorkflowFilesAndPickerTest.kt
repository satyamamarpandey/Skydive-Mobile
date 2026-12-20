package dev.updraft.android.workflow

import dev.updraft.android.data.FileWorkflowFiles
import dev.updraft.android.tempDir
import dev.updraft.core.workflow.WorkflowLibrary
import dev.updraft.core.workflow.WorkflowLimits
import dev.updraft.core.workflow.WorkflowResult
import dev.updraft.core.workflow.WorkflowStep
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One JSON file per workflow in app-private storage (4.11): a name that is not an id never touches the disk, and a bad file is never a workflow. */
class WorkflowFilesAndPickerTest {
    private val dir = File(tempDir(), "workflows")
    private val files = FileWorkflowFiles(dir)

    @Test fun aWorkflowIsOneJsonFileNamedByItsId() {
        files.write("abc-123", "{}")
        assertEquals(listOf("abc-123"), files.names())
        assertEquals("{}", File(dir, "abc-123.json").readText())
        assertEquals("{}", files.read("abc-123"))
        files.remove("abc-123")
        assertNull(files.read("abc-123"))
        assertEquals(emptyList<String>(), files.names())
    }

    @Test fun aNameThatIsNotAnIdNeverTouchesTheDisk() {
        for (bad in listOf("../x", "a/b", "A", "a b", "", "a".repeat(41), "x.json", "é")) {
            assertTrue(bad, runCatching { files.write(bad, "{}") }.isFailure)
            assertNull(bad, files.read(bad))
        }
        assertEquals(emptyList<String>(), dir.list()?.toList() ?: emptyList<String>())
    }

    @Test fun onlyJsonFilesWithIdNamesAreListed() {
        dir.mkdirs()
        File(dir, "good-1.json").writeText("{}")
        File(dir, "Bad Name.json").writeText("{}")
        File(dir, "note.txt").writeText("x")
        File(dir, "tmp-1.tmp").writeText("x")
        File(dir, "sub").mkdirs()
        assertEquals(listOf("good-1"), files.names())
    }

    @Test fun aFileThatIsTooBigIsNotRead() {
        dir.mkdirs()
        File(dir, "big-1.json").writeText(" ".repeat(250_000))
        assertNull(files.read("big-1"))
    }

    @Test fun aWriteLeavesNoTemporaryFileAndReplacesTheOldOne() {
        files.write("w-1", "one")
        files.write("w-1", "two")
        assertEquals("two", files.read("w-1"))
        assertEquals(listOf("w-1.json"), dir.list()!!.toList())
    }

    @Test fun theLibraryOverTheRealFilesKeepsThirtyAndIgnoresADamagedOne() {
        val lib = WorkflowLibrary(files)
        val step = WorkflowStep("home", "press home")
        for (i in 0 until 30) assertTrue(lib.add("W$i", emptyList(), listOf(step)) is WorkflowResult.Ok)
        assertEquals(WorkflowLimits.MAX_STORED, lib.list().size)
        assertFalse(lib.add("more", emptyList(), listOf(step)) is WorkflowResult.Ok)
        File(dir, files.names().first() + ".json").writeText("{ not json")
        assertEquals(29, lib.list().size)
    }

    @Test fun aWrittenFileIsExactlyTheCanonicalExport() {
        val lib = WorkflowLibrary(files)
        val w = (lib.add("A", emptyList(), listOf(WorkflowStep("home", "press HOME"))) as WorkflowResult.Ok).value
        assertEquals(lib.export(w.id), File(dir, "${w.id}.json").readText())
        assertTrue(File(dir, "${w.id}.json").readText().contains("\"line\":\"press home\""))
    }
}
