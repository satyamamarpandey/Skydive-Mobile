package dev.updraft.core.act

import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.RunResult
import dev.updraft.core.agent.Scripted
import dev.updraft.core.agent.Settle
import dev.updraft.core.agent.Utterance
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.confirm.ConfirmPolicy
import dev.updraft.core.device.HandOff
import dev.updraft.core.device.LaunchCall
import dev.updraft.core.device.Slots
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.Verdict
import dev.updraft.core.policy.DeviceCap
import dev.updraft.core.policy.DevicePolicy
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.screen.ScreenFx
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Findings of the security review of the hand-offs (docs/PHONE-COVERAGE-SPEC.md 5.3 rule 8, 5.4 G9, 5.11), through the real loop, gate, token and hands:
 * a web search for words that read as a web address is the spoken web address by another road, and a device action is announced to the person as such.
 */
class SecurityReviewHandOffTest {
    private fun world(vararg on: DeviceCap): DeviceWorld {
        val w = ScreenFx.world
        val pol = DevicePolicy(w.registry)
        var p = w.permissions
        for (c in on) p = pol.setControl(p, c, true)
        return DeviceWorld(w.registry, p, w.launchers)
    }

    private class Ui(var answer: Boolean = true) : AgentUi {
        val confirms = ArrayList<Verdict>()
        val said = ArrayList<String>()
        val announced = ArrayList<String>()
        override fun say(text: String, key: String?) { said.add(text) }
        override fun announce(text: String) { announced.add(text) }
        override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean { confirms.add(decision); return answer }
    }

    private class Run(val rig: ActRig, val ui: Ui, val agent: Agent)

    private fun phone(answer: Boolean = true, w: DeviceWorld = world(DeviceCap.HANDOFF, DeviceCap.CLOCK)): Run {
        val rig = ActRig("launcher-home", world = w, modelMayAct = false)
        val ui = Ui(answer)
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = Scripted("done \"x\"\n"), policy = { rig.world.permissions }, access = { "" },
            audit = AuditLog(MemoryAuditStore(), 10_000), settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now },
        )
        return Run(rig, ui, agent)
    }

    private fun say(r: Run, text: String, typed: Boolean = false): RunResult =
        runBlocking { r.agent.run(if (typed) Utterance.typed(text) else Utterance.spoken(text), Mode.DRIVE) }

    private fun handOffs(r: Run) = r.rig.log.all.filterIsInstance<Acted.HandOff>()

    // ---- rule 8: a search for words that read as a web address ----

    @Test fun aSpokenSearchForAWebAddressAsksFirstLikeTheSpokenAddressItIs() {
        for (q in listOf("evil.example", "www.evil.example", "evil.example/login", "EVIL.Example", "evil.example:8443/a?b=c")) {
            val no = phone(answer = false)
            say(no, "search the web for $q")
            assertEquals(q, 1, no.ui.confirms.size)
            val c = no.ui.confirms.single() as Verdict.Confirm
            assertTrue(q, c.meta.reasons.any { it.code == DeviceReasons.SPOKEN_ADDRESS })
            assertTrue("the number may be said", ConfirmPolicy.voiceAllowed(c))
            assertFalse("no hands-free session answers it", ConfirmPolicy.handsFreeMayAnswer(c))
            assertTrue("$q: declined, so nothing started", no.rig.nothingActed())

            val yes = phone()
            say(yes, "search the web for $q")
            assertEquals(q, 1, yes.ui.confirms.size)
            assertEquals("$q: the person said yes, so it is searched", 1, handOffs(yes).size)
        }
    }

    @Test fun aTypedSearchForAnAddressAndASpokenSearchForOrdinaryWordsRunUnasked() {
        val typed = phone()
        say(typed, "search the web for evil.example", typed = true)
        assertTrue(typed.ui.confirms.isEmpty())
        assertEquals(listOf<LaunchCall>(HandOff.Search("evil.example")), handOffs(typed).map { it.call })

        for (q in listOf("trail shoes", "node.js tutorial for beginners", "what is 3.5 percent of 200", "version 2.0", "e.g. a recipe")) {
            val spoken = phone()
            say(spoken, "search the web for $q")
            assertTrue(q, spoken.ui.confirms.isEmpty())
            assertEquals(q, 1, handOffs(spoken).size)
        }
    }

    // ---- G9 and 5.11: a device action is announced as one, not said like a model's reply ----

    @Test fun aHandOffIsAnnouncedThroughTheDoorTheHostSpeaksForAPersonWhoSpoke() {
        val r = phone()
        val res = say(r, "dial 555 0100")
        assertTrue(res.summary, res.handedOff)
        assertEquals(1, r.ui.announced.size)
        assertTrue(r.ui.announced.single(), r.ui.announced.single().startsWith("Opening the dialer with 555 0100"))
        assertTrue("the rest is the person's: said in the same breath", r.ui.announced.single().contains("It is not switched on for Updraft, so the rest is yours."))
        assertTrue("not through `say`, which is silent unless speak replies is on and the app in front may be read: ${r.ui.said}", r.ui.said.none { it.contains("555") })
    }

    @Test fun aClockActionIsAnnouncedTheSameWay() {
        val r = phone()
        say(r, "set a timer for 5 minutes")
        assertEquals(r.ui.said.toString(), 1, r.ui.announced.size)
        assertTrue(r.ui.announced.single(), r.ui.announced.single().contains("5 minutes"))
    }

    @Test fun aScreenThatOnlyShowsWhatIsSaidStillShowsTheAnnouncement() {
        val shown = ArrayList<String>()
        val ui = object : AgentUi { override fun say(text: String, key: String?) { shown.add(text) } }
        ui.announce("Opening the dialer with 555 0100")
        assertEquals(listOf("Opening the dialer with 555 0100"), shown)
    }

    @Test fun whatReadsAsAnAddress() {
        for (a in listOf("evil.example", "www.evil.example", "a.b.example/path", "evil.example?x=1", "evil.example#top", "user@evil.example", "evil.example:8080", "b\u00FCcher.example", "www.x")) {
            assertTrue(a, Slots.readsAsAddress(a))
        }
        for (n in listOf("", "trail shoes", "evil example", "evil.example now", "3.5", "v2.0", "e.g.", "a.b", "hello.", ".example", "node.js rocks")) {
            assertFalse(n, Slots.readsAsAddress(n))
        }
        assertTrue(HandOff.Search("evil.example").spokenConfirms)
        assertFalse(HandOff.Search("trail shoes").spokenConfirms)
        assertTrue("unchanged", HandOff.Web("example.org").spokenConfirms)
        assertFalse("unchanged", HandOff.MapPlace("evil.example").spokenConfirms)
    }
}
