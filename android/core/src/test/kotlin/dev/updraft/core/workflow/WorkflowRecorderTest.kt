package dev.updraft.core.workflow

import dev.updraft.core.commands.Bounds
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.parseLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Save what I just did": only commands the Actor reported as run, only words the person said can become inputs (4.11). */
class WorkflowRecorderTest {
    private fun cmd(line: String, name: String = ""): Command {
        val rows = listOf(Element.of(1, name, "button", 0, 0, 10, 10))
        return parseLine(line, ParseOptions(rows, Bounds(1080.0, 2400.0), true)) as Command
    }

    private fun ran(line: String, app: String = "com.example.notes", name: String = "") = RanStep(app, cmd(line, name), name)

    @Test fun aNamedTapIsSavedAsATapByItsVisibleName() {
        val s = WorkflowRecorder.steps(listOf(ran("tap #1", name = "Save")), "save", emptyList()).okOrNull!!
        assertEquals(listOf(WorkflowStep("com.example.notes", "tap \"Save\"")), s)
    }

    @Test fun aTapOnAControlWithNoVisibleNameCannotBeSaved() {
        val e = WorkflowRecorder.steps(listOf(ran("tap #1", name = "")), "", emptyList()).errorOrNull
        assertEquals(WorkflowError.UnnamedStep(0, "tap"), e)
        assertTrue(e!!.message, e.message.contains("no visible name"))
    }

    @Test fun aDragAndAPointTapAndASpokenLineAreNotSaved() {
        for (l in listOf("drag 1 2 3 4", "tap 5 5", "say \"hi\"", "done", "point #1", "wait 100")) {
            val r = WorkflowRecorder.steps(listOf(ran(l)), "", emptyList())
            assertTrue("saved $l", r is WorkflowResult.Failed)
        }
    }

    @Test fun aTypeIntoAFieldSavesTheTapOnTheFieldThenTheText() {
        val s = WorkflowRecorder.steps(listOf(ran("type #1 \"hello\"", name = "Message")), "write hello", emptyList()).okOrNull!!
        assertEquals(listOf("tap \"Message\"", "type \"hello\""), s.map { it.line })
    }

    @Test fun aTextWithABraceBraceIsNotSavedBecauseItWouldBeReadAsAnInput() {
        val r = WorkflowRecorder.steps(listOf(ran("type \"a {{b}}\"")), "", emptyList())
        assertTrue(r.errorOrNull!!.message, r.errorOrNull!!.message.contains("{{"))
    }

    @Test fun onlyTheWordsThePersonSaidCanBecomeAnInput() {
        val typed = ran("type \"hello bob\"")
        val s = WorkflowRecorder.steps(listOf(typed), "write hello bob in notes", listOf(RecordedInput("who", "Who", "bob"))).okOrNull!!
        assertEquals("type \"hello {{who}}\"", s[0].line)
        assertTrue("not in the person's words", WorkflowRecorder.steps(listOf(typed), "write hello in notes", listOf(RecordedInput("who", "Who", "bob"))) is WorkflowResult.Failed)
        assertTrue("never typed", WorkflowRecorder.steps(listOf(typed), "bob", listOf(RecordedInput("who", "Who", "alice"))) is WorkflowResult.Failed)
        assertTrue("an input that was said but never typed", WorkflowRecorder.steps(listOf(typed), "hello bob and ava", listOf(RecordedInput("who", "Who", "ava"))) is WorkflowResult.Failed)
        assertTrue("a bad key", WorkflowRecorder.steps(listOf(typed), "hello bob", listOf(RecordedInput("Who", "Who", "bob"))) is WorkflowResult.Failed)
    }

    @Test fun openRecordsTheAppThatWasOpenedAndPressRecordsWhereItWas() {
        val s = WorkflowRecorder.steps(listOf(RanStep("com.example.notes", cmd("open \"Notes\""), ""), ran("press back", app = "com.example.notes"), RanStep("", cmd("press home"), "")), "", emptyList()).okOrNull!!
        assertEquals(listOf("open \"Notes\"", "press back", "press home"), s.map { it.line })
        assertEquals(listOf("com.example.notes", "com.example.notes", "home"), s.map { it.app })
        assertTrue(WorkflowRecorder.steps(listOf(RanStep("", cmd("open \"Nowhere\""), "")), "", emptyList()) is WorkflowResult.Failed)
    }

    @Test fun aSidewaysScrollIsNotSavedAndAVerticalOneIs() {
        assertTrue(WorkflowRecorder.steps(listOf(ran("scroll 100 100 200 0")), "", emptyList()) is WorkflowResult.Failed)
        val s = WorkflowRecorder.steps(listOf(ran("scroll down 250")), "", emptyList()).okOrNull!!
        assertEquals("scroll down 250", s[0].line)
    }

    @Test fun nothingThatRanMeansNothingToSave() {
        assertTrue(WorkflowRecorder.steps(emptyList(), "x", emptyList()).errorOrNull!!.message.contains("nothing to save"))
    }

    @Test fun savingStoresThroughTheLibraryAndTheLibraryChecksItAgain() {
        val lib = WorkflowLibrary(MemoryWorkflowFiles())
        val last = LastRun("write hello bob", listOf(ran("tap #1", name = "Message"), ran("type \"hello bob\"")))
        val w = WorkflowRecorder.save("Greet", last, listOf(RecordedInput("who", "Who", "bob")), lib).okOrNull!!
        assertEquals("Greet", w.name)
        assertEquals(listOf(WorkflowInput("who", "Who")), w.inputs)
        assertEquals(listOf("tap \"Message\"", "type \"hello {{who}}\""), w.steps.map { it.line })
        assertTrue("the person's own", !w.imported)
        assertEquals(WorkflowPlatform.ANDROID, w.platform)
        assertTrue(WorkflowRecorder.save("", last, emptyList(), lib) is WorkflowResult.Failed)
    }
}
