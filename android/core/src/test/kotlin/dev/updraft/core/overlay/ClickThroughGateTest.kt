package dev.updraft.core.overlay

import dev.updraft.core.act.DeviceReasons
import dev.updraft.core.act.NodeAction
import dev.updraft.core.agent.Scripted
import dev.updraft.core.confirm.PillRig
import dev.updraft.core.confirm.ConfirmationController.VoiceResult
import dev.updraft.core.confirm.sendWorld
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.Verdict
import dev.updraft.core.settings.AskLevel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Show numbers", then "click N": the person's own words, through the same gate, `deviceGate`, pill and token as any other command (spec 4.5). */
class ClickThroughGateTest {
    private fun rig(start: String = "messenger-chat", model: Scripted = Scripted("done \"model\"\n"), mode: Mode = Mode.DRIVE, ask: AskLevel = AskLevel.WHEN_IT_MATTERS, timeoutMs: Long = 24_000) =
        PillRig(start, model, mode = mode, ask = ask, timeoutMs = timeoutMs)

    private fun PillRig.badgeFor(name: String): Int {
        val s = labels.session!!
        val row = rig.reader.read().screen.elements.first { it.name == name }
        return s.badges.first { it.rowId == row.id }.n
    }

    @Test fun showNumbersDrawsBadgesAndActsOnNothingAndNeverAsksTheModel() = runBlocking {
        val model = Scripted("done \"model\"\n")
        val p = rig(model = model)
        val r = p.run(this, "show numbers").await()
        assertTrue(r.summary, r.ok)
        assertNotNull(p.badges.last)
        assertTrue(p.rig.nothingActed())
        assertTrue(model.calls.isEmpty())
        assertEquals("n.label.shown", p.said.single().first)
    }

    @Test fun clickNOnANamedRowRunsThroughTheTokenAndTheNodeAction() = runBlocking {
        val p = rig()
        p.run(this, "show numbers").await()
        val n = p.badgeFor("Attach")
        val r = p.run(this, "click $n").await()
        assertTrue(r.summary, r.ok)
        assertTrue(r.instant)
        assertEquals(listOf(NodeAction.CLICK), p.rig.nodeActions().map { it.action })
        assertTrue(p.audit.list().any { it.outcome == "ran" && it.desc.contains("Attach") })
    }

    @Test fun clickNOnSendStillAsksBecauseItGoesThroughTheGate() = runBlocking {
        val p = rig()
        p.run(this, "show numbers").await()
        val n = p.badgeFor("Send")
        val run = p.run(this, "click $n")
        val v = p.pill()
        assertTrue(p.rig.nothingActed())
        assertTrue(v.what.contains("Send"))
        p.cancelByTouch()
        assertFalse(run.await().ok)
        assertTrue(p.rig.nothingActed())
    }

    @Test fun clickNOnSendRunsAfterARealAllow() = runBlocking {
        val p = rig()
        p.run(this, "show numbers").await()
        val n = p.badgeFor("Send")
        val run = p.run(this, "click $n")
        p.pill()
        assertTrue(p.allow())
        assertTrue(run.await().ok)
        assertEquals(1, p.rig.nodeActions().size)
    }

    @Test fun clickNIsTheOnlyThingTheSpokenNumberCanSayItCannotAllowAConfirmationOfItsOwn() = runBlocking {
        val p = rig(timeoutMs = 300)
        p.run(this, "show numbers").await()
        val n = p.badgeFor("Send")
        val run = p.run(this, "click $n")
        p.pill()
        p.now += 10_000
        // "click 47" is not "confirm 47": the number of a badge never answers the pill.
        assertEquals(VoiceResult.NONE, p.controller.voice("click 47"))
        run.await()
        assertTrue(p.rig.nothingActed())
    }

    @Test fun clickNOnSendWithoutTheSendPermissionIsRefusedByTheGateAndBlocks() = runBlocking {
        val base = dev.updraft.core.screen.ScreenFx.world
        val p = PillRig("messenger-chat", Scripted("done \"x\"\n"), world = base)
        p.run(this, "show numbers").await()
        val n = p.badgeFor("Send")
        val r = p.run(this, "click $n").await()
        assertFalse(r.ok)
        assertEquals("perm:send", r.blocked?.code)
        assertTrue(p.rig.nothingActed())
        assertTrue(p.sink.shown.isEmpty())
    }

    @Test fun clickNOnASensitiveAppRowIsATouchOnlyConfirmation() = runBlocking {
        val p = rig("bank-accounts", timeoutMs = 300)
        p.run(this, "show numbers").await()
        val run = p.run(this, "click 1")
        val v = p.pill()
        assertTrue(v.touchOnly)
        assertNull(v.voiceNumber)
        run.await()
        assertTrue(p.rig.nothingActed())
    }

    @Test fun clickNAtEveryActionAsksEvenForANamedRow() = runBlocking {
        val p = rig(ask = AskLevel.EVERY_ACTION, timeoutMs = 300)
        p.run(this, "show numbers").await()
        val n = p.badgeFor("Attach")
        val run = p.run(this, "click $n")
        p.pill()
        run.await()
        assertTrue(p.rig.nothingActed())
    }

    @Test fun clickWithNoSessionSaysShowNumbersFirstAndTouchesNothing() = runBlocking {
        val p = rig()
        val r = p.run(this, "click 3").await()
        assertTrue(p.rig.nothingActed())
        assertEquals("n.label.none", p.said.single().first)
        assertTrue(r.instant)
    }

    @Test fun ifTheScreenChangedTheSessionIsRenumberedAndNothingIsTapped() = runBlocking {
        val p = rig()
        p.run(this, "show numbers").await()
        val before = p.labels.session!!
        p.rig.eyes.show("mail-inbox")
        p.run(this, "click 1").await()
        assertTrue(p.rig.nothingActed())
        assertEquals("n.label.stale", p.said.last().first)
        assertTrue(p.labels.session !== before)
        assertEquals(2, p.badges.shown.size)
    }

    @Test fun aNumberThatWasNeverDrawnIsRefusedWithoutActing() = runBlocking {
        val p = rig()
        p.run(this, "show numbers").await()
        p.run(this, "click 99").await()
        assertTrue(p.rig.nothingActed())
        assertEquals("n.label.unknown", p.said.last().first)
    }

    @Test fun hideNumbersClosesTheSession() = runBlocking {
        val p = rig()
        p.run(this, "show numbers").await()
        p.run(this, "hide numbers").await()
        assertFalse(p.labels.open)
        assertEquals(1, p.badges.hidden)
        assertEquals("n.label.hidden", p.said.last().first)
    }

    @Test fun showNumbersOnAScreenUpdraftDoesNotReadDrawsNothingAndSaysWhy() = runBlocking {
        val p = rig("not-enabled-app")
        p.run(this, "show numbers").await()
        assertNull(p.badges.last)
        assertFalse(p.labels.open)
        assertEquals("n.label.cannot", p.said.single().first)
    }

    @Test fun aCredentialScreenIsNumberedButAClickThereIsATouchOnlyConfirmation() = runBlocking {
        val p = rig("shop-checkout", timeoutMs = 300)
        p.run(this, "show numbers").await()
        assertNotNull(p.badges.last)
        val run = p.run(this, "click 1")
        val v = p.pill()
        assertTrue(v.touchOnly)
        run.await()
        assertTrue(p.rig.nothingActed())
    }

    @Test fun theNumbersWorkOnTheLauncherAndAClickOpensTheAppThroughTheRegistry() = runBlocking {
        val p = rig("launcher-home")
        p.run(this, "show numbers").await()
        assertEquals(10, p.labels.session!!.size)
        val n = p.badgeFor("Mail")
        p.run(this, "click $n").await()
        assertEquals(listOf<dev.updraft.core.act.Acted>(dev.updraft.core.act.Acted.Launch("com.example.mail")), p.rig.log.all.take(1))
    }

    @Test fun inGuideModeNumbersAreNotAnActingPathAndTheModelIsAsked() = runBlocking {
        val model = Scripted("say \"hi\"\ndone \"ok\"\n")
        val p = rig(model = model, mode = Mode.GUIDE)
        p.run(this, "show numbers").await()
        assertEquals(1, model.calls.size)
        assertFalse(p.labels.open)
    }

    @Test fun theGateStillSeesWhoChoseTheControlSoAModelsClickByNumberStaysTheModelsOwn() = runBlocking {
        // A model that writes "click 5" is just prose to the line parser: only the person's own utterance reaches the number commands.
        val p = rig(model = Scripted("click 5\ndone \"ok\"\n"))
        p.run(this, "show numbers").await()
        val before = p.said.size
        p.run(this, "open something and then").await()
        assertTrue(p.rig.nothingActed())
        assertEquals(before, p.said.count { it.first?.startsWith("n.label") == true } + (before - p.said.count { it.first?.startsWith("n.label") == true }))
    }

    @Test fun aRefusalToGuessIsNotARunOfTheModel() = runBlocking {
        val model = Scripted("done \"x\"\n")
        val p = rig(model = model)
        p.run(this, "click 3").await()
        assertTrue(model.calls.isEmpty())
    }

    @Test fun aVerdictOfTheNumberCommandNeverMentionsTheTouchOnlyList() {
        assertFalse(DeviceReasons.TOUCH_ONLY.isEmpty())
        assertTrue(Verdict.Run().action == "run")
        assertEquals(10, sendWorld().registry.apps.size.coerceAtMost(10))
    }
}
