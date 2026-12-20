package dev.updraft.core.agent

import dev.updraft.core.act.ActRig
import dev.updraft.core.act.Acted
import dev.updraft.core.act.GlobalAction
import dev.updraft.core.gate.Mode
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review note 2 of A9 and invariant A14: a run starts only from a typed `Utterance`, which only the person's voice or touch in Updraft's UI can make. */
class UtteranceTest {
    @Test fun theTextIsNeverPrintedBecauseSpeechMustNotReachALog() {
        assertEquals("Utterance(VOICE)", Utterance.spoken("call my bank").toString())
        assertEquals("Utterance(TYPED)", Utterance.typed("secret").toString())
        assertFalse(Utterance.typed("secret").toString().contains("secret"))
    }

    @Test fun theSourcesAreVoiceAndTouchOnly() {
        assertEquals(UtteranceSource.VOICE, Utterance.spoken("a").source)
        assertEquals(UtteranceSource.TYPED, Utterance.typed("a").source)
        assertEquals(setOf("VOICE", "TYPED"), UtteranceSource.entries.map { it.name }.toSet())
    }

    @Test fun thereIsNoPublicConstructor() {
        // The compiler adds a synthetic accessor for the companion's factories; it takes a marker no caller outside the file can name.
        val ctors = Utterance::class.java.declaredConstructors.filter { !it.isSynthetic }
        assertTrue(ctors.isNotEmpty() && ctors.all { !java.lang.reflect.Modifier.isPublic(it.modifiers) })
    }

    @Test fun theTwoFactoriesAreTheOnlyPublicWaysToMakeOne() {
        val companion = Utterance.Companion::class.java.declaredMethods.filter { java.lang.reflect.Modifier.isPublic(it.modifiers) }.map { it.name }.toSet()
        assertEquals(setOf("spoken", "typed"), companion)
    }

    @Test fun theAgentsPublicRunTakesAnUtteranceAndTheStringOverloadIsInternal() {
        // `internal` is public in the bytecode under a mangled name (`run$module`): Kotlin callers of another module cannot name it.
        val runs = Agent::class.java.declaredMethods.filter { it.name == "run" }
        assertTrue(runs.isNotEmpty())
        for (m in runs) assertTrue(m.toString(), m.parameterTypes.first() == Utterance::class.java)
        assertTrue(Agent::class.java.declaredMethods.any { it.name.startsWith("run\$") && it.parameterTypes.first() == String::class.java })
    }

    @Test fun anUtteranceRunsAnInstantCommandAsThePersonsOwnWords() = runBlocking {
        val rig = ActRig("messenger-chat")
        val agent = Agent(rig.surface, rig.surface.ui(object : AgentUi {}), { RunConfig() }, { _ -> emptyFlow() }, { rig.world.permissions }, settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now })
        val r = agent.run(Utterance.spoken("go back"), Mode.DRIVE)
        assertTrue(r.instant)
        assertEquals(listOf<Acted>(Acted.Global(GlobalAction.BACK)), rig.log.all)
    }

    @Test fun noMainSourceOfTheCoreOutsideTheVoiceControllerMakesAnUtterance() {
        val root = File(System.getProperty("updraft.repoRoot") ?: "..", "android/core/src/main/kotlin")
        val makers = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { f -> f.invariantSeparatorsPath.endsWith("/core/voice/VoiceController.kt").not() } // the voice code of A10 is the one place that makes a spoken one
            .filter { f -> Regex("""Utterance\.(spoken|typed)\(""").containsMatchIn(f.readText().lines().joinToString("\n") { it.substringBefore("//") }.let { t -> Regex("/\\*[\\s\\S]*?\\*/").replace(t, "") }) }
            .map { it.name }.toList()
        assertEquals(emptyList<String>(), makers)
    }
}
