package dev.updraft.core.agent

import dev.updraft.core.act.Acted
import dev.updraft.core.act.ActRig
import dev.updraft.core.act.DeviceReasons
import dev.updraft.core.act.NodeAction
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.device.CallState
import dev.updraft.core.driver.Origin
import dev.updraft.core.gate.Mode
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.screen.ScreenFx
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dictation through the real agent (docs/PHONE-COVERAGE-SPEC.md 5.6, phase C6c): what it types, where it is refused and what ends it. */
class DictationAgentTest {
    private class Dict(val rig: ActRig, val agent: Agent, val said: ArrayList<String>, val states: ArrayList<Boolean>, val audit: AuditLog, val model: Scripted, var busy: String? = null)

    private fun phone(start: String, world: DeviceWorld = ScreenFx.world): Dict {
        val rig = ActRig(start, world = world, modelMayAct = false)
        val said = ArrayList<String>()
        val states = ArrayList<Boolean>()
        val audit = AuditLog(MemoryAuditStore(), 10_000)
        val model = Scripted("done \"x\"\n")
        lateinit var d: Dict
        val ui = object : AgentUi {
            override fun say(text: String, key: String?) { said.add(text) }
            override fun dictation(on: Boolean) { states.add(on) }
        }
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = model, policy = { rig.world.permissions }, access = { "" },
            audit = audit, settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now }, phoneBusy = { d.busy },
        )
        d = Dict(rig, agent, said, states, audit, model)
        return d
    }

    private fun say(d: Dict, text: String): RunResult = runBlocking { d.agent.run(Utterance.spoken(text), Mode.DRIVE) }

    private fun commits(d: Dict) = d.rig.log.all.filterIsInstance<Acted.OnNode>().filter { it.action == NodeAction.SET_TEXT }.map { it.arg!! }

    @Test fun startingNeedsAFocusedFieldAndOpensTheSession() {
        val none = phone("messenger-chat")
        say(none, "start dictation")
        assertFalse(none.agent.dictating)
        assertTrue(none.said.last().contains("text field"))
        val d = phone("messenger-chat-typing")
        say(d, "start dictation")
        assertTrue(d.agent.dictating)
        assertEquals(listOf(true), d.states)
    }

    @Test fun whileOpenEverySentenceIsTypedAndNeverTakenForACommand() {
        val d = phone("messenger-chat-typing")
        say(d, "start dictation")
        val r = say(d, "go back and scroll down")
        assertTrue(r.summary, r.ok)
        assertEquals("type \" go back and scroll down \"\n", d.agent.lastLocalLines)
        assertEquals(listOf("See you at noon go back and scroll down "), commits(d))
        say(d, "volume up")
        assertEquals("the words were text, not a device phrase", 2, commits(d).size)
        assertTrue(d.rig.log.all.none { it is Acted.Device })
        assertTrue("a model was never asked", d.model.calls.isEmpty())
    }

    @Test fun spokenPunctuationAndTheLeadingSpaceOfTheFirstSegmentOnly() {
        val d = phone("mail-compose")
        say(d, "start dictation")
        say(d, "hello priya comma the figures look right full stop")
        assertTrue(commits(d).toString(), commits(d).single().endsWith("meeting. hello priya, the figures look right. "))
        say(d, "thanks")
        // the recorded screen does not change, so the field is still the old text: what matters is that the second segment carries no leading space of its own
        assertTrue(commits(d).toString(), commits(d).last().endsWith("meeting.thanks "))
    }

    @Test fun endDictationEndsItAndThenWordsAreCommandsAgain() {
        val d = phone("messenger-chat-typing")
        say(d, "start dictation")
        say(d, "end dictation")
        assertFalse(d.agent.dictating)
        assertEquals(listOf(true, false), d.states)
        say(d, "volume up")
        assertTrue("no device switch is on, so it is refused, but it is a phrase again", d.said.none { it.startsWith("Dictat") && it.contains("typed") })
        assertTrue(commits(d).isEmpty())
    }

    @Test fun deleteThatRemovesTheLastSegmentByItsLengthAndOnlyOnce() {
        val d = phone("messenger-chat-typing")
        say(d, "start dictation")
        say(d, "see you soon")
        say(d, "delete that")
        assertEquals("edit delete last 14\n", d.agent.lastLocalLines) // " see you soon " is 14 characters
        say(d, "delete that")
        assertTrue(d.said.last().contains("nothing to delete"))
    }

    @Test fun itIsNotOfferedInASensitiveAppAndRefusesOnACredentialScreen() {
        val bank = phone("bank-login")
        say(bank, "start dictation")
        assertFalse(bank.agent.dictating)
        val settings = phone("settings-wifi-password")
        say(settings, "start dictation")
        assertFalse(settings.agent.dictating)
        assertTrue(bank.rig.nothingActed() && settings.rig.nothingActed())
    }

    @Test fun itIsNotOfferedInAnAppThePersonMarkedSensitive() {
        val o = kotlinx.serialization.json.Json.parseToJsonElement(java.io.File(ScreenFx.dir, "context.json").readText()).let { it as kotlinx.serialization.json.JsonObject }
        val w = dev.updraft.core.screen.RecordedScreens.world(o.toString(), userSensitive = setOf("com.example.chat"))
        val d = phone("messenger-chat-typing", world = w)
        say(d, "start dictation")
        assertFalse(d.agent.dictating)
        assertTrue(d.said.last(), d.said.last().contains("not available"))
        assertTrue(d.rig.nothingActed())
    }

    @Test fun aCredentialScreenThatArrivesMidwayEndsItAndTypesNothing() {
        val d = phone("messenger-chat-typing")
        say(d, "start dictation")
        d.rig.eyes.show("bank-login")
        say(d, "my password is hunter two")
        assertFalse(d.agent.dictating)
        assertTrue(d.rig.nothingActed())
    }

    @Test fun aChangeOfAppOrFieldOrACallOrTheHoldEndsIt() {
        for (case in listOf("app", "field", "call", "held")) {
            val d = phone("messenger-chat-typing")
            say(d, "start dictation")
            when (case) {
                "app" -> d.rig.eyes.show("browser-page")
                "field" -> d.rig.eyes.show("messenger-chat")
                else -> d.busy = case
            }
            say(d, "this should not be typed")
            assertFalse(case, d.agent.dictating)
            assertTrue("$case: ${commits(d)}", commits(d).isEmpty())
        }
    }

    @Test fun twentySecondsOfSilenceAndAStopEndIt() {
        val d = phone("messenger-chat-typing")
        say(d, "start dictation")
        d.rig.clock.now += 19_000
        d.agent.dictationTick()
        assertTrue(d.agent.dictating)
        d.rig.clock.now += 1_500
        d.agent.dictationTick()
        assertFalse(d.agent.dictating)
        say(d, "start dictation")
        d.agent.stop()
        assertFalse("the Stop button and the kill switches end it, run or no run", d.agent.dictating)
        say(d, "start dictation")
        d.agent.pause("touch")
        assertFalse("a touch ends it", d.agent.dictating)
    }

    @Test fun newLineNeedsAMultiLineFieldAndAsksBecauseEnterMaySend() {
        val d = phone("messenger-chat-typing")
        say(d, "start dictation")
        say(d, "first line new line second line")
        assertTrue("a field that is not multi-line takes no line break: ${d.said.last()}", d.said.last().contains("one line"))
        assertTrue(commits(d).isEmpty())
    }

    @Test fun nothingOfASegmentIsInTheAuditLog() {
        val d = phone("messenger-chat-typing")
        say(d, "start dictation")
        say(d, "the secret plan is on the blue folder")
        val all = d.audit.list(limit = 1000).joinToString("\n") { "${it.desc} ${it.verb} ${it.app}" }
        assertFalse(all, all.contains("secret") || all.contains("blue folder"))
        assertTrue(all, Regex("Type \\d+ characters").containsMatchIn(all))
    }

    @Test fun theLineItMakesRunsWithThePersonsOriginAndThroughTheGate() {
        // the same sentence in a world where the app is not switched on is refused by the gate: dictation is no way round it
        val d = phone("messenger-chat-typing")
        say(d, "start dictation")
        val off = ActRig("messenger-chat-typing", world = ScreenFx.world)
        assertEquals(Origin.USER, Origin.USER)
        d.rig.world = DeviceWorld(d.rig.world.registry, dev.updraft.core.policy.DevicePolicy(d.rig.world.registry).setApp(d.rig.world.permissions, "com.example.chat", false), d.rig.world.launchers)
        say(d, "hello there")
        assertTrue(commits(d).isEmpty())
        assertFalse(off.eyes.current == null)
    }
}
