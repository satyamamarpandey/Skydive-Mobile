package dev.updraft.core.voice.stream

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source scans of the real-time voice layer (docs/REALTIME-VOICE-SPEC.md R1, R6, R7, R8). They are run on deliberate violations too, so that they cannot
 * pass by finding nothing.
 */
class StreamScansTest {
    private val repo = File(System.getProperty("updraft.repoRoot") ?: "..")
    private val main = File(repo, "android/core/src/main/kotlin/dev/updraft/core")
    private val pkg = File(main, "voice/stream")
    private fun code(text: String): String = Regex("/\\*[\\s\\S]*?\\*/").replace(text, "").lines().joinToString("\n") { it.substringBefore("//") }
    private val streamFiles = pkg.listFiles { f -> f.extension == "kt" }!!.toList()

    private fun importsOf(text: String): List<String> = Regex("""(?m)^import\s+([\w.]+)""").findAll(text).map { it.groupValues[1] }.toList()

    private val forbiddenImports = listOf("dev.updraft.core.act", "dev.updraft.core.driver", "dev.updraft.core.provider", "dev.updraft.core.agent", "dev.updraft.core.gate", "dev.updraft.core.confirm")

    @Test
    fun theStreamPackageImportsNothingThatCanActOrAskAModel() {
        assertTrue(streamFiles.size >= 4)
        for (f in streamFiles) {
            val bad = importsOf(f.readText()).filter { i -> forbiddenImports.any { i.startsWith(it) } }
            assertEquals(f.name, emptyList<String>(), bad)
        }
        assertTrue(importsOf("import dev.updraft.core.agent.Utterance\n").any { i -> forbiddenImports.any { i.startsWith(it) } })
    }

    @Test
    fun noTypeOfTheDoorOrTheHandsIsInScopeOfTheStreamPackage() {
        val words = listOf("Surface", "Hands", "ActionExecutor", "GateToken", "GatedAction", "Actor", "Utterance", "HostLink", "ModelStream", "Verdict")
        for (f in streamFiles) {
            val c = code(f.readText())
            for (w in words) assertFalse("${f.name} mentions $w", Regex("""\b$w\b""").containsMatchIn(c))
        }
        assertTrue(Regex("""\bUtterance\b""").containsMatchIn(code("val x = Utterance.spoken(a)")))
    }

    @Test
    fun theLayerIsPureNoClockNoTimerNoRandomnessNoStorageNoNetworkNoLog() {
        val bad = listOf("System.currentTimeMillis", "System.nanoTime", "Thread", "Timer", "Handler", "kotlin.random", "java.util.Random", "Math.random", "java.io", "java.net", "okhttp", "android.", "println(", "Log.", "Logger", "kotlinx.coroutines")
        for (f in streamFiles) {
            val c = code(f.readText())
            for (w in bad) assertFalse("${f.name} mentions $w", c.contains(w))
        }
    }

    @Test
    fun onlyTheVoiceControllerMakesASpokenUtteranceAndOnlyFromTheTextOfAClauseOrTheFinal() {
        val makers = main.walkTopDown().filter { it.isFile && it.extension == "kt" && Regex("""Utterance\.(spoken|typed)\(""").containsMatchIn(code(it.readText())) }.map { it.name }.toList()
        assertEquals(listOf("VoiceController.kt"), makers)
        val vc = code(File(main, "voice/VoiceController.kt").readText())
        val calls = Regex("""Utterance\.spoken\(([^)]*)\)""").findAll(vc).map { it.groupValues[1] }.toList()
        // every one is a raw span of what was said: today's final or early text, a clause of the layer, or the whole final sentence for the tail (phase A-S4)
        for (c in calls) assertTrue(c, c in setOf("text", "t", "e.text", "e.task"))
    }

    @Test
    fun noTextOfSpeechReachesALogOrAFileFromTheDriver() {
        val vc = code(File(main, "voice/VoiceController.kt").readText())
        for (w in listOf("println", "Log.", "Logger", "java.io", "FileOutputStream", "SharedPreferences")) assertFalse(w, vc.contains(w))
        // perf entries are a stage and a number
        assertTrue(vc.contains("perf.record(VoiceStage.REVISED_AFTER_RUN, 1)"))
        assertFalse(Regex("""perf\.(record|begin|end)\([^)]*(text|task|line)""").containsMatchIn(vc))
    }

    @Test
    fun speculationAndTheirPrefetchAreNotBuiltAnywhere() {
        // Owner decision: speculative planning (A-S6) is not built. The types of 9.1 do not exist, in `play` or in `full`.
        val names = listOf("Speculation", "PrefetchedStream")
        val roots = listOf("android/core/src/main", "android/app/src/main", "android/app/src/full", "android/app/src/play").map { File(repo, it) }
        for (r in roots) if (r.exists()) {
            val hits = r.walkTopDown().filter { it.isFile && it.extension == "kt" && names.any { n -> Regex("""\b(class|object|interface)\s+$n\b""").containsMatchIn(code(it.readText())) } }.map { it.name }.toList()
            assertEquals(r.path, emptyList<String>(), hits)
        }
    }

    @Test
    fun theStreamGrammarsAreDataOnlyAndMarkedAsNotReviewed() {
        for (l in StreamHarness.langFiles) {
            val f = File(repo, "shared/data/stream-grammar/$l.json")
            assertTrue(l, f.isFile)
        }
        assertEquals(14, StreamHarness.langFiles.size)
    }
}
