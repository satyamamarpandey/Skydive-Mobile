package dev.updraft.core.agent

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who can make screen text speakable and who can make a dictation line: source scans (docs/PHONE-COVERAGE-SPEC.md 5.6, 5.9, invariant C-11). */
class ReadScansTest {
    private val root = File(System.getProperty("updraft.repoRoot"), "android")

    private fun mains(): List<File> = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
        .filter { f -> val p = f.invariantSeparatorsPath; "/build/" !in p && "/src/test" !in p && "/src/androidTest" !in p && "/src/testFull" !in p && "/src/testPlay" !in p }.toList()

    private fun code(f: File): String = f.readText().lines().map { it.trim() }.filter { !it.startsWith("*") && !it.startsWith("/*") && !it.startsWith("//") }.joinToString("\n")

    private fun filesWith(needle: String): Set<String> = mains().filter { code(it).contains(needle) }.map { it.name }.toSet()

    @Test fun screenTextIsMadeSpeakableInOnePlaceAndOnlyTheReadPathReachesIt() {
        assertTrue(mains().size > 200)
        // the maker, its one caller in the voice runtime, and the host's read callback that calls that (through the one RunUi that carries it)
        assertEquals(setOf("VoiceRuntime.kt"), filesWith("SpokenText.screen("))
        assertEquals(setOf("VoiceRuntime.kt", "ServiceHost.kt", "RunPort.kt"), filesWith("speakScreen("))
        // a ScreenReading is made by the agent's read path only, and handed on by it alone
        assertEquals(setOf("Agent.kt"), filesWith("ScreenReading("))
        assertEquals(setOf("Agent.kt"), filesWith("ui.read("))
        val agent = code(File(root, "core/src/main/kotlin/dev/updraft/core/agent/Agent.kt"))
        val fn = agent.substringAfter("private suspend fun readAloud(").substringBefore("private suspend fun scrollTo(")
        assertEquals("both constructions are in the read function; the third is the toString", Regex("""ScreenReading\(""").findAll(agent).count() - 1, Regex("""ScreenReading\(""").findAll(fn).count())
    }

    @Test fun readAloudAsksNoModelAndHasNoNetwork() {
        val read = File(root, "core/src/main/kotlin/dev/updraft/core/agent/ReadAloud.kt").readText()
        val fn = code(File(root, "core/src/main/kotlin/dev/updraft/core/agent/Agent.kt")).substringAfter("private suspend fun readAloud(").substringBefore("private suspend fun scrollTo(")
        for (w in listOf("model.stream", "ModelRequest", "http", "Socket", "Request(")) {
            assertFalse("readAloud: $w", fn.contains(w))
            assertFalse("ReadAloud: $w", read.contains(w))
        }
        assertTrue(fn.contains("ui.read("))
    }

    @Test fun dictationMakesNoUtteranceAndNoModelRequest() {
        val src = code(File(root, "core/src/main/kotlin/dev/updraft/core/voice/DictationSession.kt"))
        assertFalse(src.contains("Utterance"))
        val agent = code(File(root, "core/src/main/kotlin/dev/updraft/core/agent/Agent.kt"))
        val dict = agent.substringAfter("private sealed interface DictTurn").substringBefore("private suspend fun readAloud(")
        assertFalse(dict.contains("Utterance.spoken") || dict.contains("Utterance.typed"))
        assertFalse(dict.contains("model.stream"))
    }
}
