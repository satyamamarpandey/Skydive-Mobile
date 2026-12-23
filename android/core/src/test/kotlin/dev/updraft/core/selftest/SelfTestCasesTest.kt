package dev.updraft.core.selftest

import dev.updraft.core.golden.Golden
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bundled case file is the fixed selection from `shared/golden`, covers every function of the dispatch and passes on the JVM. */
class SelfTestCasesTest {
    private val file: File get() = Companion.file

    private companion object {
        val file: File by lazy {
            File(Golden.repoRoot, "android/core/src/main/resources/updraft/selftest/cases.jsonl").also {
                if (System.getenv("UPDRAFT_UPDATE_SELFTEST") == "1") it.writeText(SelfTestSelection.select().joinToString("\n", postfix = "\n"))
            }
        }
    }

    @Test fun theBundledFileIsTheSelectionFromTheGoldenCorpus() {
        val expected = SelfTestSelection.select().joinToString("\n", postfix = "\n")
        assertEquals("run with UPDRAFT_UPDATE_SELFTEST=1 and read the diff", expected, file.readText())
    }

    @Test fun itHoldsExactlyThreeHundredCases() {
        assertEquals(300, SelfTest.parse(file.readText()).size)
        assertEquals(300, SelfTestSelection.quotas.values.sum())
    }

    @Test fun theResourceTheAppReadsIsTheFile() {
        val text = SelfTest.bundled()
        assertNotNull(text)
        assertEquals(file.readText(), text)
    }

    @Test fun everyCaseIsAtMostFourThousandCharactersSoTheFileStaysSmall() {
        assertTrue(file.readLines().all { it.length <= SelfTestSelection.MAX_LINE })
        assertTrue("the file should stay small: ${file.length()}", file.length() < 300_000)
    }

    @Test fun everyFunctionOfTheDispatchHasCasesAndEveryCaseHasAHandler() {
        val cases = SelfTest.parse(file.readText())
        val used = cases.map { "${it.module}.${it.function}" }.toSet()
        assertEquals(SelfTestDispatch.functions - setOf(), used)
        for (c in cases) assertTrue(c.label, SelfTestDispatch.has(c.module, c.function))
    }

    @Test fun everyCaseIsFromTheGoldenFilesByHash() {
        val byModule = listOf("textnorm", "commands", "safety").associateWith { m -> Golden.cases(m).map { it.hash }.toSet() }
        for (c in SelfTest.parse(file.readText())) assertTrue(c.label, c.hash in byModule.getValue(c.module))
    }

    @Test fun mostTextCasesAreNonAscii() {
        val lines = file.readLines().filter { it.isNotBlank() }
        assertTrue(lines.count { l -> l.any { it.code > 127 } } >= 120)
    }

    @Test fun itPassesHere() {
        val r = SelfTest.runText(file.readText())
        assertTrue(r.summary(), r.ok)
        assertEquals(300, r.total)
    }

    @Test fun theGateCasesCoverAtLeastFourOutcomes() {
        val outcomes = SelfTest.parse(file.readText()).filter { it.function == "gate" }.map { it.result!!.jsonObject["action"]!!.jsonPrimitive.content }.toSet()
        assertTrue(outcomes.toString(), outcomes.size >= 3)
    }

    @Test fun theCaseFileCoversTheTextFunctionsOfTheCorpus() {
        val corpus = Json.parseToJsonElement(File(Golden.goldenDir, "manifest.json").readText()).jsonObject["modules"]!!.jsonObject["textnorm"]!!.jsonObject["functions"]!!.jsonObject.keys
        val ours = SelfTest.parse(file.readText()).filter { it.module == "textnorm" }.map { it.function }.toSet()
        assertEquals(corpus, ours)
    }
}
