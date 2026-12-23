package dev.updraft.core.agent

import dev.updraft.core.act.ActRig
import dev.updraft.core.act.DeviceReasons
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.driver.Screen
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.Verdict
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
import org.junit.Assert.assertTrue
import org.junit.Test

/** `read` (docs/PHONE-COVERAGE-SPEC.md 5.9, phase C8): what is spoken, what refuses it, and that no model and no network is involved. */
class ReadAloudTest {
    private class Ui : AgentUi {
        val reads = ArrayList<ScreenReading>()
        val said = ArrayList<String>()
        val steps = ArrayList<StepInfo>()
        override fun read(reading: ScreenReading) { reads.add(reading) }
        override fun say(text: String, key: String?) { said.add(text) }
        override fun step(info: StepInfo) { steps.add(info) }
    }

    private class Phone(val rig: ActRig, val agent: Agent, val ui: Ui, val model: Scripted)

    private fun world(readOff: List<String> = emptyList()): DeviceWorld {
        val o = Json.parseToJsonElement(File(ScreenFx.dir, "context.json").readText()).jsonObject
        val m = o.toMutableMap()
        m["readOff"] = JsonArray(readOff.map { JsonPrimitive(it) })
        return RecordedScreens.world(JsonObject(m).toString())
    }

    private fun phone(start: String, w: DeviceWorld = ScreenFx.world, model: Scripted = Scripted("done \"x\"\n"), modelMayAct: Boolean = true): Phone {
        val rig = ActRig(start, world = w, modelMayAct = modelMayAct)
        val ui = Ui()
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = model, policy = { rig.world.permissions }, access = { "" },
            audit = AuditLog(MemoryAuditStore(), 10_000), settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now },
        )
        return Phone(rig, agent, ui, model)
    }

    private fun say(p: Phone, text: String) = runBlocking { p.agent.run(Utterance.spoken(text), Mode.DRIVE) }

    @Test fun theScreenIsReadFromTheTextRowsInReadingOrderAndNothingIsActedOrAsked() {
        val p = phone("news-article-1")
        say(p, "read the screen")
        val r = p.ui.reads.single()
        assertEquals(
            "Council approves new tram line. The council voted on Tuesday night to approve the new tram line. Work is due to start in spring and last about two years. " +
                "Residents may see changes to bus routes in the meantime.",
            r.text,
        )
        assertFalse(r.more)
        assertTrue(p.rig.nothingActed())
        assertTrue("a model was asked: ${p.model.calls.size}", p.model.calls.isEmpty())
        assertTrue("it is not a say", p.ui.said.isEmpty())
        assertEquals("ScreenReading(${r.text.length})", r.toString()) // never the text
    }

    @Test fun readNumberAndReadNameSpeakOneRow() {
        val p = phone("messenger-chat")
        say(p, "read send")
        assertEquals("Send", p.ui.reads.single().text)
        val t = phone("messenger-chat")
        say(t, "read bring the red folder")
        assertEquals("Bring the red folder", t.ui.reads.single().text)
    }

    @Test fun withReadOffNothingIsSpokenAndTheCommandIsRefused() {
        val p = phone("news-article-1", w = world(readOff = listOf("com.example.news")))
        say(p, "read the screen")
        assertTrue(p.ui.reads.isEmpty())
        val refused = p.ui.steps.single { it.status == "refused" }
        assertEquals("perm:read", (refused.decision as Verdict.Refuse).code)
        // reading one row is no way round it
        val one = phone("messenger-chat", w = world(readOff = listOf("com.example.chat")))
        say(one, "read send")
        assertTrue(one.ui.reads.isEmpty())
    }

    @Test fun nothingIsSpokenOnACredentialScreen() {
        for (screen in listOf("bank-login", "settings-wifi-password")) {
            val p = phone(screen)
            say(p, "read the screen")
            assertTrue(screen, p.ui.reads.isEmpty())
            assertTrue(screen, p.ui.steps.any { it.status == "refused" })
        }
    }

    @Test fun aModelsReadLineIsRefusedAndNothingIsSpoken() {
        val p = phone("news-article-1", model = Scripted("read screen\ndone \"x\"\n"))
        runBlocking { p.agent.run(Utterance.typed("what is on the page"), Mode.DRIVE) }
        assertTrue(p.ui.reads.isEmpty())
        val refused = p.ui.steps.filter { it.status == "refused" }
        assertEquals(DeviceReasons.REFUSE_READ_USER_ONLY, (refused.single().decision as Verdict.Refuse).code)
    }

    @Test fun anImportedLineIsRefusedByTheGate() {
        val reg = ScreenFx.world.registry
        val gate = dev.updraft.core.act.NativeDeviceGate({ dev.updraft.core.settings.AskLevel.WHEN_IT_MATTERS }, { emptySet() }, { false }, true, deviceOn = { true })
        val c = dev.updraft.core.commands.parseLine("read screen", dev.updraft.core.commands.ParseOptions(native = true)) as dev.updraft.core.commands.Command
        for (o in listOf(dev.updraft.core.driver.Origin.IMPORTED, dev.updraft.core.driver.Origin.MODEL)) {
            val v = gate.judge(c, Verdict.Run(), dev.updraft.core.driver.DeviceContext(dev.updraft.core.driver.Fidelity.TREE, dev.updraft.core.driver.FrontApp.Known("com.example.news"), reg, "x", o, null, null))
            assertEquals(DeviceReasons.REFUSE_READ_USER_ONLY, (v as Verdict.Refuse).code)
        }
    }

    @Test fun aDryRunSpeaksNothing() {
        val p = phone("news-article-1")
        runBlocking { p.agent.run(Utterance.spoken("read the screen"), Mode.DRY_RUN) }
        assertTrue(p.ui.reads.isEmpty())
    }

    // ---- paging ----

    private fun longArticle(paragraphs: Int, each: Int): String {
        val rows = (0 until paragraphs).joinToString(",") { i ->
            val text = "P$i " + "word ".repeat(each / 5)
            """{"c":"android.widget.TextView","t":"${text.trim()}","b":[40,${300 + i * 90},1040,${380 + i * 90}]}"""
        }
        return """{"id":"long-article","desc":"x","display":[1080,2400],"windows":[{"id":1,"type":"application","pkg":"com.example.news","layer":1,"bounds":[0,0,1080,2400],"active":true,"secure":false,
            "root":{"c":"android.widget.FrameLayout","b":[0,0,1080,2400],"k":[$rows]}}]}"""
    }

    @Test fun aLongScreenIsSpokenInPartsOfAtMost1200CharactersAndContinueGoesOn() {
        val p = phone("news-article-1")
        p.rig.eyes.add("long-article", longArticle(20, 200))
        p.rig.eyes.show("long-article")
        say(p, "read the screen")
        val first = p.ui.reads.single()
        assertTrue(first.text.length <= ReadAloud.MAX_CHARS)
        assertTrue(first.more)
        say(p, "continue")
        val second = p.ui.reads.last()
        assertTrue(second.text.startsWith("P") && second.text != first.text)
        assertFalse("it goes on after the first part", second.text.contains(first.text.substring(0, 40)))
        var guard = 0
        while (p.ui.reads.last().more && guard++ < 20) say(p, "continue")
        assertFalse(p.ui.reads.last().more)
        say(p, "continue")
        assertTrue(p.ui.said.last().contains("nothing more"))
    }

    @Test fun continueIsRefusedWhenTheScreenChangedAndForgotAfterwards() {
        val p = phone("news-article-1")
        p.rig.eyes.add("long-article", longArticle(20, 200))
        p.rig.eyes.show("long-article")
        say(p, "read the screen")
        p.rig.eyes.show("news-article-2")
        say(p, "continue")
        assertEquals(1, p.ui.reads.size)
        assertTrue(p.ui.said.last().contains("changed"))
        say(p, "continue")
        assertTrue("forgotten after that", p.ui.said.last().contains("nothing more"))
    }

    @Test fun thePagesAreCutAtRowBoundariesAndTheFingerprintFollowsTheText() {
        val pieces = (1..10).map { "p$it " + "x".repeat(400) + "." }
        val a = ReadAloud.page(pieces, 0)
        assertEquals(2, a.next)
        assertTrue(a.more)
        assertEquals(pieces.size, ReadAloud.page(pieces, 8).next)
        assertFalse(ReadAloud.page(pieces, 8).more)
        assertEquals(1200, ReadAloud.page(listOf("y".repeat(5000)), 0).text.length)
        assertFalse(ReadAloud.fingerprint(pieces) == ReadAloud.fingerprint(pieces.drop(1)))
    }

    @Test fun onlyTextAndContentRowsAreReadNotControlsAndNotHiddenOnes() {
        val s: Screen = ScreenFx.read("messenger-chat")
        val rows = ReadAloud.rows(s).map { it.name }
        assertEquals(listOf("Mum", "Are you coming on Sunday?", "Yes, around noon", "Bring the red folder"), rows)
        assertTrue(rows.none { it == "Send" || it == "Attach" })
    }
}
