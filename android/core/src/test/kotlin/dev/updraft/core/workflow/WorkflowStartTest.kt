package dev.updraft.core.workflow

import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.Utterance
import java.io.File
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Invariant A14: nothing but the person's voice or a tap in Updraft's own screen can start a workflow. */
class WorkflowStartTest {
    private val mine = wf("notes" to "tap \"A\"", name = "Morning routine", id = "w-1")
    private val other = wf("notes" to "tap \"B\"", name = "Send hello", id = "w-2", inputs = listOf(WorkflowInput("who", "Who")))
    private val imported = wf("notes" to "tap \"C\"", name = "From a friend", id = "w-3", imported = true)
    private val all = listOf(mine, other, imported)

    @Test fun thereIsNoPublicConstructorAndOnlyOneFactoryIsPublic() {
        val ctors = WorkflowStart::class.java.declaredConstructors.filter { !it.isSynthetic }
        assertTrue(ctors.isNotEmpty() && ctors.all { !Modifier.isPublic(it.modifiers) })
        val publicFactories = WorkflowStart.Companion::class.java.declaredMethods.filter { Modifier.isPublic(it.modifiers) }.map { it.name }.filter { !it.contains("$") }.toSet()
        assertEquals(setOf("touched"), publicFactories)
    }

    @Test fun theSpokenFactoryIsInternalToTheCoreSoNoOtherModuleCanCallIt() {
        val m = WorkflowStart.Companion::class.java.declaredMethods.filter { it.name.startsWith("fromSpoken") }
        assertTrue(m.isNotEmpty() && m.all { it.name.contains("$") })
    }

    @Test fun theAgentsWorkflowEntryTakesAWorkflowStartAndNothingElse() {
        val runs = Agent::class.java.declaredMethods.filter { it.name == "runWorkflow" }
        assertTrue(runs.isNotEmpty())
        for (m in runs) assertEquals(WorkflowStart::class.java, m.parameterTypes.first())
    }

    @Test fun theSourcesAreVoiceAndTouchOnly() {
        assertEquals(setOf("VOICE", "TOUCH"), WorkflowStartSource.entries.map { it.name }.toSet())
        assertEquals(WorkflowStartSource.TOUCH, WorkflowStart.touched(mine).source)
    }

    @Test fun theTextOfAStartIsNeverPrinted() {
        assertEquals("WorkflowStart(TOUCH)", WorkflowStart.touched(mine, mapOf("who" to "secret")).toString())
    }

    @Test fun runSaysAWorkflowByItsWholeNameAfterAVerb() {
        val r = WorkflowVoice.match(Utterance.spoken("run morning routine"), all)
        val start = (r as SpokenWorkflow.Start).start
        assertEquals(WorkflowStartSource.VOICE, start.source)
        assertEquals("w-1", start.workflow.id)
        for (said in listOf("Run the morning routine", "start workflow morning routine", "play routine the morning routine", "do Morning Routine", "begin morning routine")) {
            assertTrue(said, WorkflowVoice.match(Utterance.spoken(said), all) is SpokenWorkflow.Start)
        }
    }

    @Test fun halfANameOrAnotherSentenceDoesNotStartAnything() {
        for (said in listOf("run morning", "morning routine", "open morning routine", "run morning routine and then pay", "run", "run the", "please run morning routine now")) {
            assertNull(said, WorkflowVoice.match(Utterance.spoken(said), all))
        }
    }

    @Test fun typedWordsNeverStartAWorkflowThroughTheVoiceMatcher() {
        assertNull(WorkflowVoice.match(Utterance.typed("run morning routine"), all))
        assertNull(WorkflowVoice.match(Utterance.typed("save what I just did as x"), all))
    }

    @Test fun twoWorkflowsWithTheSameNameAreNeverStarted() {
        val twin = mine.copy(id = "w-9")
        assertNull(WorkflowVoice.match(Utterance.spoken("run morning routine"), listOf(mine, twin)))
    }

    @Test fun aWorkflowWithInputsIsNotStartedByVoiceBecauseItsInputsAreTyped() {
        val r = WorkflowVoice.match(Utterance.spoken("run send hello"), all)
        assertEquals("w-2", (r as SpokenWorkflow.NeedsInputs).workflow.id)
    }

    @Test fun anImportedWorkflowIsStartedByATapAfterItsStepsWereShownNotByVoice() {
        val r = WorkflowVoice.match(Utterance.spoken("run from a friend"), all)
        assertEquals("w-3", (r as SpokenWorkflow.ImportedByTouch).workflow.id)
    }

    @Test fun saveWhatIJustDidAsANameIsHeardInItsShortForms() {
        assertEquals("Morning Coffee", (WorkflowVoice.match(Utterance.spoken("Save what I just did as Morning Coffee"), emptyList()) as SpokenWorkflow.Save).name)
        assertEquals("tea time", (WorkflowVoice.match(Utterance.spoken("save that as a workflow called tea time."), emptyList()) as SpokenWorkflow.Save).name)
        assertEquals("x", (WorkflowVoice.match(Utterance.spoken("please remember this as named x"), emptyList()) as SpokenWorkflow.Save).name)
        assertEquals("a", (WorkflowVoice.match(Utterance.spoken("save the last task as a"), emptyList()) as SpokenWorkflow.Save).name)
        assertNull(WorkflowVoice.match(Utterance.spoken("save what I just did as"), emptyList()))
        assertNull(WorkflowVoice.match(Utterance.spoken("save my notes as pdf"), emptyList()))
    }

    @Test fun theLibraryIsReadOnlyForASentenceThatStartsLikeARunRequest() {
        var reads = 0
        val lib = { reads++; all }
        for (said in listOf("open the settings", "scroll down", "what is on my screen", "go back")) assertNull(WorkflowVoice.match(Utterance.spoken(said), lib))
        assertEquals("an ordinary request pays nothing for the library", 0, reads)
        WorkflowVoice.match(Utterance.spoken("run morning routine"), lib)
        assertEquals(1, reads)
    }

    // ---------- scans: nothing else makes one ----------

    private val root = File(System.getProperty("updraft.repoRoot") ?: "..", "android")

    private fun code(f: File): String = f.readText().let { t -> Regex("/\\*[\\s\\S]*?\\*/").replace(t, "") }.lines().joinToString("\n") { it.substringBefore("//") }

    @Test fun noSourceOfTheCoreOutsideTheVoiceMatcherMakesAWorkflowStartFromSpeech() {
        val makers = File(root, "core/src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { Regex("""WorkflowStart\.fromSpoken\(""").containsMatchIn(code(it)) || it.name != "WorkflowStart.kt" && Regex("""WorkflowStart\s*\(""").containsMatchIn(code(it)) }
            .map { it.name }.toList()
        assertEquals(listOf("WorkflowStart.kt"), makers)
    }

    @Test fun onlyTheScreensOfTheAppMakeATouchedStartAndNothingElseInTheAppDoes() {
        val callers = File(root, "app/src").walkTopDown().filter { it.isFile && it.extension == "kt" && !it.invariantSeparatorsPath.contains("/src/test") }
            .filter { Regex("""WorkflowStart\.touched\(""").containsMatchIn(code(it)) }
            .map { it.invariantSeparatorsPath.substringAfter("/kotlin/") }.toList()
        assertTrue(callers.isNotEmpty())
        for (c in callers) assertTrue(c, c.startsWith("dev/updraft/android/ui/"))
        val core = File(root, "core/src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.filter { Regex("""WorkflowStart\.touched\(""").containsMatchIn(code(it)) }.toList()
        assertEquals(emptyList<File>(), core)
    }

    @Test fun noIntentTileNotificationOrKillSurfaceFileMentionsAWorkflowOrItsStart() {
        for (f in listOf("UpdraftTileService.kt", "service/KillNotifications.kt", "service/ServiceControls.kt", "VoiceService.kt", "RecordingService.kt", "UpdraftAccessibilityService.kt")) {
            val src = code(File(root, "app/src/main/kotlin/dev/updraft/android/$f"))
            assertFalse(f, src.contains("WorkflowStart") || src.contains("runWorkflow") || src.contains("startWorkflow") || src.contains("WorkflowLibrary"))
        }
        assertNotNull(File(root, "app/src/main/kotlin/dev/updraft/android/service/ServiceHost.kt").takeIf { it.exists() })
    }

    @Test fun theWorkflowPackageHasNoNetworkFileOrAndroidTypeBeyondTheStreamItIsGiven() {
        val files = File(root, "core/src/main/kotlin/dev/updraft/core/workflow").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(files.size >= 8)
        for (f in files) {
            val c = code(f)
            for (w in listOf("java.io.File", "FileInputStream", "FileOutputStream", "java.net", "okhttp", "android.", "Socket", "Runtime.getRuntime", "ProcessBuilder")) assertFalse("${f.name}: $w", c.contains(w))
        }
    }
}
