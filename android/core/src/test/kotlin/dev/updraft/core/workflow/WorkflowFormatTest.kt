package dev.updraft.core.workflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The workflow format of docs/NATIVE-APPS-SPEC.md 4.11: limits, canonical form, `{{inputs}}`, import and export. The same cases as `WorkflowFormatTests.swift`. */
class WorkflowFormatTest {
    private fun ok(w: Workflow): Workflow = (WorkflowCodec.validate(w) as? WorkflowResult.Ok)?.value ?: throw AssertionError("refused: ${(WorkflowCodec.validate(w) as WorkflowResult.Failed).error.message}")
    private fun bad(w: Workflow) { assertTrue("should be refused: ${w.steps.map { it.line }}", WorkflowCodec.validate(w) is WorkflowResult.Failed) }
    private fun line(l: String) = wf("notes" to l, inputs = listOf(WorkflowInput("name", "Name")))

    @Test fun aCanonicalWorkflowRoundTripsAndWritesMembersInTheSpecOrder() {
        val w = ok(wf("notes" to "tap \"Search\"", "notes" to "type \"hi {{name}}\"", inputs = listOf(WorkflowInput("name", "Name")), platform = WorkflowPlatform.IOS))
        val text = WorkflowCodec.encode(w)
        assertTrue(text, text.startsWith("{\"id\":\"wf-1\",\"v\":1,\"name\":\"Test\",\"createdAt\":1700000000000,\"imported\":false,\"platform\":\"ios\",\"inputs\":[{\"key\":\"name\",\"label\":\"Name\"}],\"steps\":[{\"app\":\"notes\",\"line\":"))
        val back = WorkflowCodec.decodeStored(text).okOrNull
        assertEquals(w, back)
        assertEquals(text, WorkflowCodec.encode(back!!))
    }

    @Test fun atMostFortyStepsAndAtLeastOne() {
        assertNotNull(ok(wf(*Array(40) { "notes" to "tap \"A\"" })))
        bad(wf(*Array(41) { "notes" to "tap \"A\"" }))
        bad(wf())
        assertEquals(WorkflowError.NoSteps, (WorkflowCodec.validate(wf()) as WorkflowResult.Failed).error)
        assertEquals(WorkflowError.TooManySteps, (WorkflowCodec.validate(wf(*Array(41) { "notes" to "tap \"A\"" })) as WorkflowResult.Failed).error)
    }

    @Test fun atMostFiveInputsWithValidUniqueKeys() {
        val one = arrayOf("notes" to "tap \"A\"")
        ok(wf(*one, inputs = (1..5).map { WorkflowInput("k$it", "L$it") }))
        bad(wf(*one, inputs = (1..6).map { WorkflowInput("k$it", "L$it") }))
        for (k in listOf("Name", "1a", "a-b", "", "a".repeat(21), "é")) bad(wf(*one, inputs = listOf(WorkflowInput(k, "L"))))
        ok(wf(*one, inputs = listOf(WorkflowInput("a_1", "L"), WorkflowInput("b".repeat(20), "M"))))
        bad(wf(*one, inputs = listOf(WorkflowInput("a", "L"), WorkflowInput("a", "M"))))
        bad(wf(*one, inputs = listOf(WorkflowInput("a", "x".repeat(41)))))
    }

    @Test fun linesAreAtMost300CharactersAndNamesAtMost40() {
        bad(wf("notes" to "type \"" + "a".repeat(300) + "\""))
        ok(wf("notes" to "type \"" + "a".repeat(290) + "\""))
        bad(wf("notes" to "tap \"A\"", name = "n".repeat(41)))
        bad(wf("notes" to "tap \"A\"", name = ""))
        bad(wf("notes" to "tap \"A\"", name = "bad\u0007name"))
        bad(wf("notes" to "tap \"A\"", name = "a\u202Eb"))
    }

    @Test fun anInputMayAppearOnlyInsideTheQuotedTextOfType() {
        ok(line("type \"hi {{name}}!\""))
        for (l in listOf("tap \"{{name}}\"", "open \"{{name}}\"", "waitfor \"{{name}}\" 100", "expect \"{{name}}\"", "press {{name}}", "type {{name}}", "type \"x\" {{name}}", "scroll down {{name}}")) bad(line(l))
    }

    @Test fun anUndeclaredOrMalformedPlaceholderIsRefused() {
        bad(line("type \"hi {{other}}\""))
        bad(line("type \"hi {{Name}}\""))
        bad(line("type \"hi {{ name }}\""))
        bad(line("type \"hi {{name\""))
        bad(line("type \"hi {{}}\""))
        val e = (WorkflowCodec.validate(line("type \"hi {{other}}\"")) as WorkflowResult.Failed).error
        assertTrue(e.message, e.message.contains("{{other}} is not an input"))
    }

    @Test fun substitutionIsOnePassAndTheValueIsNeverReadAgain() {
        val tricky = "\" \ntap 1 2\nopen \"Bank\" {{other}}"
        assertEquals("a $tricky b X", Placeholders.substitute("a {{name}} b {{other}}", mapOf("name" to tricky, "other" to "X")))
        val parsed = (StepLine.parse("type \"hello {{name}}\"") as WorkflowResult.Ok).value as StepLine.Cmd
        assertEquals(dev.updraft.core.commands.Verb.TYPE, parsed.command.verb)
        assertNull(parsed.command.args.element)
        assertEquals("hello {{name}}", parsed.command.args.text)
    }

    @Test fun inputValuesMustBeOneCleanLineOfAtMost300() {
        val w = wf("notes" to "type \"{{name}}\"", inputs = listOf(WorkflowInput("name", "Name")))
        fun check(v: String?) = WorkflowCodec.checkValues(w, if (v == null) emptyMap() else mapOf("name" to v))
        assertTrue(check("bob") is WorkflowResult.Ok)
        for (v in listOf<String?>(null, "", "   ", "a\nb", "a\u0000b", "a\u200Bb", "x".repeat(301))) assertTrue("accepted $v", check(v) is WorkflowResult.Failed)
        assertTrue(WorkflowCodec.checkValues(w, mapOf("name" to "x", "extra" to "y")) is WorkflowResult.Failed)
    }

    @Test fun onlyTheStepVerbsOfASafeWorkflowAreAccepted() {
        for (l in listOf("tap #3", "tap 10 20", "drag 1 2 3 4", "say \"hi\"", "done", "scroll 1 2 3 4", "press nothing", "look", "point #1", "note \"x\"", "hover", "move 1 2", "tap", "wait", "waitfor", "expect that it loads", "  ", "1234")) bad(line(l))
        for (l in listOf("tap \"A\"", "double \"A\"", "long \"A\"", "focus \"A\"", "click \"A\"", "open \"Notes\"", "launch Notes", "press home", "press recents", "press enter", "scroll down", "scroll up 200", "wait 500", "waitfor \"Done\" 1000", "expect \"Done\"", "type \"x\"")) ok(line(l))
    }

    @Test fun waitsAreClampedAndWaitforDefaultsToThreeSeconds() {
        assertEquals(StepLine.WaitFor("x", 30_000), (StepLine.parse("waitfor \"x\" 99999") as WorkflowResult.Ok).value)
        assertEquals(StepLine.WaitFor("x", 3_000), (StepLine.parse("waitfor \"x\"") as WorkflowResult.Ok).value)
        assertEquals(StepLine.WaitFor("x", 250), (StepLine.parse("waitfor \"x\" 250") as WorkflowResult.Ok).value)
        assertEquals(StepLine.Wait(10_000), (StepLine.parse("wait 99999") as WorkflowResult.Ok).value)
        assertTrue(StepLine.parse("waitfor \"x\" soon") is WorkflowResult.Failed)
    }

    @Test fun everyLineIsWrittenInOneCanonicalForm() {
        val w = ok(wf("notes" to "Click \"Search\"", "notes" to "launch Notes", "home" to "press   HOME", "notes" to "waitfor \"x\" 99999", "notes" to "scroll down"))
        assertEquals(listOf("tap \"Search\"", "open \"Notes\"", "press home", "waitfor \"x\" 30000", "scroll down 300"), w.steps.map { it.line })
        for (s in w.steps) assertEquals(s.line, (StepLine.parse(s.line) as WorkflowResult.Ok).value.canonical)
    }

    @Test fun importMarksImportedMakesANewIdAndRewritesTheLines() {
        val file = "{ \"id\": \"wf-victim\", \"v\": 1, \"name\": \" Hello \", \"createdAt\": 5, \"imported\": false, \"platform\": \"ios\",\n \"inputs\": [], \"steps\": [ { \"app\": \"notes\", \"line\": \"launch Notes\" } ] }"
        val w = (WorkflowCodec.decodeImport(file, "fresh-1", 9) as WorkflowResult.Ok).value
        assertEquals("fresh-1", w.id)
        assertTrue(w.imported)
        assertEquals("Hello", w.name)
        assertEquals("open \"Notes\"", w.steps[0].line)
        assertEquals(5L, w.createdAt)
    }

    @Test fun importRefusesUnknownMembersBigFilesAndWrongShapes() {
        val base = "{\"v\":1,\"name\":\"A\",\"platform\":\"ios\",\"inputs\":[],\"steps\":[{\"app\":\"notes\",\"line\":\"tap \\\"A\\\"\"}]"
        fun imp(t: String) = WorkflowCodec.decodeImport(t, "x1", 0)
        assertTrue("the base file must be fine", imp("$base}") is WorkflowResult.Ok)
        val swapped = listOf(
            "$base,\"run\":true}", "[]", "nope", "{\"v\":2" + base.drop(6) + "}", base.replace("\"ios\"", "\"web\"") + "}",
            base.replace("\"app\":\"notes\"", "\"app\":\"notes\",\"allow\":true") + "}", base.replace("\"inputs\":[]", "\"inputs\":[{\"key\":\"a\"}]") + "}",
        )
        for (t in swapped) assertTrue("accepted: $t", imp(t) is WorkflowResult.Failed)
        assertEquals(WorkflowError.TooBig, (imp(" ".repeat(100_001)) as WorkflowResult.Failed).error)
    }

    @Test fun anImportedAndroidWorkflowStaysAndroidAndNamesItsPackages() {
        val file = "{\"v\":1,\"name\":\"A\",\"createdAt\":1,\"platform\":\"android\",\"inputs\":[],\"steps\":[{\"app\":\"com.example.notes\",\"line\":\"tap \\\"A\\\"\"}]}"
        val w = (WorkflowCodec.decodeImport(file, "x1", 0) as WorkflowResult.Ok).value
        assertEquals(WorkflowPlatform.ANDROID, w.platform)
        assertEquals("com.example.notes", w.steps[0].app)
    }

    @Test fun theFileOfAnotherPlatformCannotChooseTheIdOfAWorkflowItReplaces() {
        val file = "{\"id\":\"mine-1\",\"v\":1,\"name\":\"A\",\"createdAt\":1,\"imported\":false,\"platform\":\"ios\",\"inputs\":[],\"steps\":[{\"app\":\"notes\",\"line\":\"tap \\\"A\\\"\"}]}"
        val a = (WorkflowCodec.decodeImport(file, "fresh-1", 0) as WorkflowResult.Ok).value
        val b = (WorkflowCodec.decodeImport(file, "fresh-2", 0) as WorkflowResult.Ok).value
        assertEquals("fresh-1", a.id)
        assertNotEquals(a.id, b.id)
        assertTrue(a.imported && b.imported)
    }

    @Test fun theStoredFormReadsTheIdAndTheImportedMarkOfTheFile() {
        val w = ok(wf("notes" to "tap \"A\"", imported = true, id = "keep-me"))
        val back = (WorkflowCodec.decodeStored(WorkflowCodec.encode(w)) as WorkflowResult.Ok).value
        assertEquals("keep-me", back.id)
        assertTrue(back.imported)
        // A stored file with no imported member is treated as imported (it cannot prove it is the person's own).
        val none = WorkflowCodec.encode(w).replace("\"imported\":true,", "")
        assertTrue((WorkflowCodec.decodeStored(none) as WorkflowResult.Ok).value.imported)
    }

    @Test fun whatWasSavedIsNeverReadWithAnythingTheFormatDoesNotName() {
        val w = ok(wf("notes" to "tap \"A\""))
        val extra = WorkflowCodec.encode(w).dropLast(1) + ",\"allow\":\"everything\"}"
        assertTrue(WorkflowCodec.decodeStored(extra) is WorkflowResult.Failed)
    }

    @Test fun fileTextIsReadWithinTheLimitAndAsWellFormedUtf8Only() {
        val ok = WorkflowFileText.read("{\"a\":1}".byteInputStream())
        assertEquals("{\"a\":1}", ok.okOrNull)
        assertEquals(WorkflowError.TooBig, WorkflowFileText.read(ByteArray(100_001) { ' '.code.toByte() }.inputStream()).errorOrNull)
        assertTrue(WorkflowFileText.read(ByteArray(100_000) { ' '.code.toByte() }.inputStream()) is WorkflowResult.Ok)
        assertEquals(WorkflowError.NotJson, WorkflowFileText.read(byteArrayOf(0x7B, 0xC3.toByte(), 0x28, 0x7D).inputStream()).errorOrNull)
        assertFalse(WorkflowFileText.read(byteArrayOf().inputStream()) is WorkflowResult.Failed)
    }
}
