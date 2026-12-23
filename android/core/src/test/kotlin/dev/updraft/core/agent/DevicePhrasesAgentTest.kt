package dev.updraft.core.agent

import dev.updraft.core.act.Acted
import dev.updraft.core.act.ActRig
import dev.updraft.core.act.NodeAction
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.gate.Mode
import dev.updraft.core.overlay.BadgeSink
import dev.updraft.core.overlay.LabelCommands
import dev.updraft.core.overlay.LabelSession
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.screen.RecordedScreens
import dev.updraft.core.screen.ScreenFx
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phrases for commands that exist (docs/PHONE-COVERAGE-SPEC.md 5.5, phase C1) through the real agent: the lines they make, and what falls through. */
class DevicePhrasesAgentTest {
    private class Spoken(val rig: ActRig, val agent: Agent, val numbers: LabelCommands, val said: ArrayList<String>, val sessions: ArrayList<LabelSession>, val model: Scripted)

    private fun phone(start: String, world: DeviceWorld = ScreenFx.world, native: Boolean = true): Spoken {
        val rig = ActRig(start, world = world, modelMayAct = false)
        val said = ArrayList<String>()
        val sessions = ArrayList<LabelSession>()
        val numbers = LabelCommands(object : BadgeSink {
            override fun showBadges(session: LabelSession) { sessions.add(session) }
            override fun hideBadges() {}
        })
        val ui = object : AgentUi { override fun say(text: String, key: String?) { said.add(text) } }
        val model = Scripted("done \"x\"\n")
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = model, policy = { rig.world.permissions }, access = { "" },
            audit = AuditLog(MemoryAuditStore(), 10_000), settle = Settle.none, fly = 0, native = native, clock = { rig.clock.now }, numbered = numbers,
        )
        return Spoken(rig, agent, numbers, said, sessions, model)
    }

    private fun say(p: Spoken, text: String, streamed: Boolean = false): RunResult = runBlocking { p.agent.run(Utterance.spoken(text), Mode.DRIVE, streamed = streamed) }

    @Test fun tapByNameTapsTheOneRowThatHasThatName() {
        val p = phone("shop-product")
        val r = say(p, "tap add to cart")
        assertTrue(r.summary, r.instant)
        assertEquals("tap \"Add to cart\"\n", p.agent.lastLocalLines)
        assertEquals(listOf("CLICK"), p.rig.nodeActions().map { it.action.name })
    }

    @Test fun clickAndPressWithANameDoTheSameAndPressWithAKeyIsStillTheKey() {
        for (say in listOf("click send", "press send", "please tap on the send button")) {
            val p = phone("messenger-chat")
            say(p, say)
            assertEquals(say, "tap \"Send\"\n", p.agent.lastLocalLines)
        }
        val key = phone("messenger-chat-typing")
        say(key, "press enter")
        assertEquals("press enter\n", key.agent.lastLocalLines)
    }

    @Test fun aNameNoRowHasIsNotACommandAndNothingActsWithoutAModel() {
        val p = phone("messenger-chat")
        val r = say(p, "tap the flux capacitor")
        assertNull(p.agent.lastLocalLines)
        assertTrue(p.rig.nothingActed())
        assertFalse(r.instant)
    }

    @Test fun aNameIsMatchedAsWholeWordsNotAsLetters() {
        // "all" is inside "Calls" and "Allow" on some screens, never a word of a control's name there
        val p = phone("messenger-chat")
        say(p, "tap all")
        assertNull(p.agent.lastLocalLines)
        assertTrue(p.rig.nothingActed())
    }

    @Test fun severalRowsWithTheNameAreNumberedAloneAndNothingIsTapped() {
        val p = phone("social-feed")
        val r = say(p, "tap like")
        assertTrue(r.summary, r.instant)
        assertTrue("nothing was tapped", p.rig.nothingActed())
        assertEquals(listOf("Which one?"), p.said)
        val s = p.sessions.single()
        assertEquals("only the three Like buttons are numbered", 3, s.size)
        assertEquals(listOf(1, 2, 3), s.badges.map { it.n })
        // the person picks one: the usual number command, with the usual checks
        say(p, "click 2")
        assertEquals(listOf(NodeAction.CLICK), p.rig.nodeActions().map { it.action })
        assertEquals("Like", p.rig.node("Like")?.let { "Like" })
    }

    @Test fun longPressAndDoubleTapByNumberUseTheOpenSessionAndNeedOne() {
        val p = phone("files-list")
        say(p, "long press 1")
        assertTrue("no session open: nothing acts", p.rig.nothingActed())
        assertEquals(listOf("Say show numbers first."), p.said.takeLast(1))
        say(p, "show numbers")
        assertEquals(1, p.sessions.size)
        say(p, "long press 1")
        assertTrue(p.agent.lastLocalLines!!.startsWith("long #"))
        assertEquals(listOf(NodeAction.LONG_CLICK), p.rig.nodeActions().map { it.action })
        say(p, "double tap 2")
        assertTrue(p.agent.lastLocalLines!!.startsWith("double #"))
    }

    @Test fun aSwipeIsASidewaysScrollAndAgainRepeatsIt() {
        val p = phone("gallery-photo")
        say(p, "swipe left")
        assertEquals("scroll 540 1200 918 0\n", p.agent.lastLocalLines)
        say(p, "again")
        assertEquals("scroll 540 1200 918 0\n", p.agent.lastLocalLines)
        say(p, "scroll down")
        say(p, "again")
        assertEquals("a scroll after the swipe is what again repeats", "scroll 540 1200 0 360\n", p.agent.lastLocalLines)
    }

    @Test fun recentsNotificationsAndQuickSettingsArePressLines() {
        for ((said, line) in listOf("recent apps" to "press recents", "show notifications" to "press notifications", "quick settings" to "press quicksettings")) {
            val p = phone("launcher-home")
            say(p, said)
            assertEquals(said, "$line\n", p.agent.lastLocalLines)
        }
    }

    @Test fun existingInstantPhrasesAreUntouched() {
        val p = phone("messenger-chat")
        for ((said, line) in listOf("go back" to "press back\n", "scroll down" to "scroll 540 1200 0 360\n", "open Notes" to "open \"Notes\"\n", "type hello" to "type \"hello\"\n")) {
            say(p, said)
            assertEquals(said, line, p.agent.lastLocalLines)
        }
    }

    @Test fun openCameraStaysTheInstantGrammarsOpenWhetherOrNotAnAppHasThatName() {
        val p = phone("launcher-home")
        say(p, "open camera")
        assertEquals("open \"camera\"\n", p.agent.lastLocalLines)
        val q = phone("launcher-home")
        say(q, "open Camera")
        assertEquals("open \"Camera\"\n", q.agent.lastLocalLines)
    }

    @Test fun aSentenceWithTaskWordsFallsThroughToTheModel() {
        val p = phone("messenger-chat")
        say(p, "tap send and then go back")
        assertNull(p.agent.lastLocalLines)
        assertEquals(1, p.model.calls.size)
    }

    @Test fun aClauseOfAStreamedSentenceNeverTakesADevicePhrase() {
        val p = phone("messenger-chat")
        val r = say(p, "tap send", streamed = true)
        assertTrue("deferred to the final result", r.deferred)
        assertTrue(p.rig.nothingActed())
        val v = say(p, "volume up", streamed = true)
        assertTrue(v.deferred)
        assertTrue(p.rig.nothingActed())
    }

    @Test fun withoutTheNativeGrammarThereAreNoDevicePhrases() {
        val p = phone("messenger-chat", native = false)
        say(p, "tap send")
        assertNull(p.agent.lastLocalLines)
    }

    @Test fun withReadOffNoNameOfThatAppIsMatchedSoUseNumbers() {
        val ctx = Json.parseToJsonElement(File(ScreenFx.dir, "context.json").readText()).jsonObject
        val w = RecordedScreens.world(JsonObject(ctx + ("readOff" to JsonArray(listOf(JsonPrimitive("com.example.chat"))))).toString())
        val open = phone("messenger-chat-list")
        say(open, "tap mum")
        assertNotNull("with read on the name is matched", open.agent.lastLocalLines)
        val p = phone("messenger-chat-list", world = w)
        say(p, "tap mum")
        assertNull("a name the model may not read is not matched", p.agent.lastLocalLines)
        assertTrue(p.rig.nothingActed())
    }

    @Test fun theLineKeepsThePersonsWordsWithACapitalAndTheActorFindsTheRowByTheSameRule() {
        val p = phone("shop-product")
        say(p, "tap ADD TO CART")
        assertEquals("tap \"ADD TO CART\"\n", p.agent.lastLocalLines)
        assertEquals(1, p.rig.nodeActions().size)
        assertTrue(p.rig.log.all.none { it is Acted.Tap })
    }
}
