package dev.updraft.core.workflow

import dev.updraft.core.workflow.WorkflowFixtures.str
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cases of `shared/fixtures/workflows/`. The iPhone controller reads the same files (ios/.../ControllerKit Workflow format), so a workflow that is
 * written here is byte for byte the file written there, and a file one of them refuses the other refuses too.
 */
class WorkflowFixturesTest {
    @Test fun everyStepLineIsWrittenInItsCanonicalFormOrRefused() {
        val cases = WorkflowFixtures.cases("lines.json")
        assertTrue(cases.size > 150)
        val problems = ArrayList<String>()
        for (c in cases) {
            val line = str(c, "line")!!
            val r = WorkflowCodec.validate(WorkflowFixtures.withLine(line))
            val canonical = str(c, "canonical")
            if (canonical == null) {
                if (r is WorkflowResult.Ok) problems.add("accepted, must be refused: <$line> as <${r.value.steps[0].line}>")
            } else when (r) {
                is WorkflowResult.Failed -> problems.add("refused: <$line> (${r.error.message}), wanted <$canonical>")
                is WorkflowResult.Ok -> {
                    if (r.value.steps[0].line != canonical) problems.add("<$line> became <${r.value.steps[0].line}>, wanted <$canonical>")
                    // The canonical form is a fixed point.
                    val again = WorkflowCodec.validate(r.value).okOrNull?.steps?.get(0)?.line
                    if (again != canonical) problems.add("<$canonical> is not a fixed point: <$again>")
                }
            }
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test fun everyWorkflowIsWrittenAsTheExactSameBytes() {
        val cases = WorkflowFixtures.cases("workflows.json")
        assertTrue(cases.size > 50)
        val problems = ArrayList<String>()
        for (c in cases) {
            val w = WorkflowFixtures.workflow(c["workflow"] as kotlinx.serialization.json.JsonObject)
            val r = WorkflowCodec.validate(w)
            val canonical = str(c, "canonical")
            val title = str(c, "name")
            if (canonical == null) {
                if (r is WorkflowResult.Ok) problems.add("accepted, must be refused: $title")
            } else when (r) {
                is WorkflowResult.Failed -> problems.add("refused: $title (${r.error.message})")
                is WorkflowResult.Ok -> {
                    val text = WorkflowCodec.encode(r.value)
                    if (text != canonical) problems.add("$title:\n  got    $text\n  wanted $canonical")
                    // What was written reads back as the same workflow and is written again as the same bytes.
                    val back = WorkflowCodec.decodeStored(text).okOrNull
                    if (back != r.value || back.let(WorkflowCodec::encode) != canonical) problems.add("$title does not round-trip")
                }
            }
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test fun everyImportedFileIsReadAndWrittenAsTheExactSameBytes() {
        val cases = WorkflowFixtures.cases("imports.json")
        assertTrue(cases.size > 60)
        val problems = ArrayList<String>()
        for (c in cases) {
            var input = str(c, "input")!!
            c["padTo"]?.let { n -> val want = (n as kotlinx.serialization.json.JsonPrimitive).content.toInt(); input += " ".repeat(want - input.toByteArray(Charsets.UTF_8).size) }
            val r = WorkflowCodec.decodeImport(input, str(c, "newId")!!, (c["nowMs"] as kotlinx.serialization.json.JsonPrimitive).content.toLong())
            val canonical = str(c, "canonical")
            val title = str(c, "name")
            if (canonical == null) {
                if (r is WorkflowResult.Ok) problems.add("accepted, must be refused: $title")
            } else when (r) {
                is WorkflowResult.Failed -> problems.add("refused: $title (${r.error.message})")
                is WorkflowResult.Ok -> {
                    val text = WorkflowCodec.encode(r.value)
                    if (text != canonical) problems.add("$title:\n  got    $text\n  wanted $canonical")
                    if (!r.value.imported) problems.add("$title is not marked imported")
                }
            }
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test fun everyValueSetIsAcceptedOrRefusedTheSameWay() {
        val cases = WorkflowFixtures.cases("values.json")
        assertTrue(cases.size >= 15)
        val w = WorkflowFixtures.withLine("type \"{{name}}\"")
        val problems = ArrayList<String>()
        for (c in cases) {
            val values = WorkflowFixtures.valuesOf(c["values"]!!)
            val r = WorkflowCodec.checkValues(w, values)
            if (c["refused"] != null) {
                if (r is WorkflowResult.Ok) problems.add("accepted, must be refused: $values")
            } else {
                val want = WorkflowFixtures.valuesOf(c["result"]!!)
                if (r.okOrNull != want) problems.add("$values gave ${r.okOrNull ?: r.errorOrNull?.message}, wanted $want")
            }
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test fun everySubstitutionIsOnePassOverTheArgument() {
        val cases = WorkflowFixtures.cases("substitute.json")
        assertTrue(cases.size >= 8)
        for (c in cases) {
            val got = Placeholders.substitute(str(c, "template")!!, WorkflowFixtures.valuesOf(c["values"]!!))
            assertEquals(str(c, "template"), str(c, "expected"), got)
        }
    }

    @Test fun theFixtureFilesAreNotEmptyAndAreValidJson() {
        for (f in listOf("lines.json", "workflows.json", "imports.json", "values.json", "substitute.json")) {
            assertTrue(f, java.io.File(WorkflowFixtures.dir, f).length() > 500)
            assertTrue(f, WorkflowFixtures.cases(f).isNotEmpty())
        }
    }
}
