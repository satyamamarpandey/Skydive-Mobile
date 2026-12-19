package dev.updraft.core.act

import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.RunResult
import dev.updraft.core.agent.Scripted
import dev.updraft.core.agent.Settle
import dev.updraft.core.agent.StepInfo
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.Verdict
import dev.updraft.core.provider.ModelRequest
import dev.updraft.core.provider.ModelStream
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dry-run, Drive and Guide end to end: a scripted model on `ReplayEyes` over the recorded screens, through the real loop, gates and hands. */
class EndToEndTest {
    private class Ui : AgentUi {
        val steps = ArrayList<StepInfo>()
        val confirms = ArrayList<Pair<Command, Verdict>>()
        var answer = false
        override fun step(info: StepInfo) { steps.add(info) }
        override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean { confirms.add(cmd to decision); return answer }
    }

    private class Session(start: String, model: ModelStream, mode: Mode, modelMayAct: Boolean = true, val ui: Ui = Ui()) {
        val rig = ActRig(start, modelMayAct = modelMayAct)
        val audit = AuditLog(MemoryAuditStore())
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = model, policy = { rig.world.permissions },
            access = { "" }, audit = audit, settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now },
        )
        val mode = mode
        suspend fun run(task: String): RunResult { rig.surface.newRun(); return agent.run(task, mode) }
    }

    private fun script(vararg replies: String) = Scripted(*replies)

    private val never = ModelStream { _: ModelRequest -> emptyFlow() }

    // ---------- Dry-run ----------

    @Test fun aDryRunPlansEveryStepAndTouchesNothing() = runBlocking {
        val s = Session("messenger-chat", script("tap #5\ntype #6 \"hello\"\npress back\ndone \"planned\"\n"), Mode.DRY_RUN)
        val r = s.run("write hello")
        assertTrue(r.summary, r.ok)
        assertTrue(s.rig.nothingActed())
        assertTrue(s.ui.steps.any { it.status == "planned" })
    }

    @Test fun aDryRunOfARiskyStepSaysItWouldAskFirstAndStillTouchesNothing() = runBlocking {
        val s = Session("bank-accounts", script("tap #1\n"), Mode.DRY_RUN)
        s.run("look at the first account")
        assertTrue(s.rig.nothingActed())
        assertTrue(s.ui.steps.none { it.status == "ok" && it.desc.startsWith("Tap") })
    }

    // ---------- Drive ----------

    @Test fun driveTapsAControlThroughTheTokenAndTheNodeAction() = runBlocking {
        val s = Session("messenger-chat", script("tap #5\ndone \"ok\"\n"), Mode.DRIVE)
        val r = s.run("attach something")
        assertTrue(r.summary, r.ok)
        assertEquals(listOf(NodeAction.CLICK), s.rig.nodeActions().map { it.action })
        assertTrue(s.audit.list().any { it.outcome == "ran" })
    }

    @Test fun driveTypesIntoAFieldWithoutAsking() = runBlocking {
        val s = Session("messenger-chat", script("type #6 \"hello\"\ndone \"typed\"\n"), Mode.DRIVE)
        val r = s.run("write a greeting in the message box")
        assertTrue(r.summary, r.ok)
        assertEquals(NodeAction.SET_TEXT, s.rig.nodeActions().single().action)
        assertTrue(s.ui.confirms.isEmpty())
    }

    @Test fun driveRefusesASendTheSendPermissionDoesNotCover() = runBlocking {
        val s = Session("messenger-chat", script("tap #7\n"), Mode.DRIVE)
        val r = s.run("send it")
        assertFalse(r.ok)
        assertEquals("perm:send", r.blocked?.code)
        assertTrue(s.rig.nothingActed())
    }

    @Test fun driveInASensitiveAppAsksAndDoesNothingWhenDeclined() = runBlocking {
        val s = Session("bank-accounts", script("tap #1\n"), Mode.DRIVE)
        val r = s.run("check the first account")
        assertEquals(1, s.ui.confirms.size)
        assertTrue(DeviceReasons.touchOnly(s.ui.confirms[0].second))
        assertTrue(s.rig.nothingActed())
        assertFalse(r.ok)
    }

    @Test fun driveInASensitiveAppRunsWhenThePersonAllows() = runBlocking {
        val ui = Ui().also { it.answer = true }
        val s = Session("bank-accounts", script("tap #1\ndone \"ok\"\n"), Mode.DRIVE, ui = ui)
        s.run("check the first account")
        assertEquals(1, ui.confirms.size)
        assertEquals(1, s.rig.nodeActions().size)
        assertTrue(s.audit.list().any { it.confirmed })
    }

    @Test fun anInstantCommandRunsAsThePersonsOwnWordsWithoutAskingTheModel() = runBlocking {
        val model = script("done \"model was asked\"\n")
        val s = Session("messenger-chat", model, Mode.DRIVE)
        val r = s.run("go back")
        assertTrue(r.summary, r.instant)
        assertEquals(listOf<Acted>(Acted.Global(GlobalAction.BACK)), s.rig.log.all)
        assertTrue(model.calls.isEmpty())
    }

    @Test fun aNamelessTapTheModelChoseAsksButTheSameTapByTheModelOnANamedRowDoesNot() = runBlocking {
        val s = Session("messenger-chat", script("tap 600 1000\n"), Mode.DRIVE)
        s.run("do something")
        assertEquals(1, s.ui.confirms.size)
        assertTrue(s.ui.confirms[0].second.let { it is Verdict.Confirm && it.meta.reasons.any { r -> r.code == DeviceReasons.NAMELESS } })
        assertTrue(s.rig.nothingActed())
    }

    @Test fun driveStopsWhenTheScreenChangesBetweenTheCheckAndTheAction() = runBlocking {
        val s = Session("messenger-chat", script("tap #5\n", "done \"stopped\"\n"), Mode.DRIVE)
        s.rig.surface.actor.beforeExecute = { s.rig.eyes.show("shop-home") }
        val r = s.run("attach")
        assertTrue(s.rig.nothingActed())
        assertTrue(r.summary, s.ui.steps.any { it.status == "error" && it.detail == AccessibilityHands.CHANGED })
    }

    @Test fun enteringAnAppThatIsNotPermittedSendsThePhoneHomeAndEndsTheRunContained() = runBlocking {
        val s = Session("messenger-chat", script("tap #5\n"), Mode.DRIVE)
        s.rig.eyes.on({ it is Acted.OnNode && it.action == NodeAction.CLICK }, "not-enabled-app")
        val r = s.run("attach")
        assertTrue(s.rig.log.all.any { it == Acted.Global(GlobalAction.HOME) })
        assertTrue(s.audit.list().any { it.outcome == "contained" })
        assertEquals("perm:app", r.blocked?.code)
    }

    @Test fun twoTurnsDriveAcrossApps() = runBlocking {
        val s = Session("launcher-home", script("open \"Browser\"\n", "tap \"Wikipedia\"\ndone \"ok\"\n"), Mode.DRIVE)
        s.rig.eyes.on({ it is Acted.Launch }, "browser-home")
        val r = s.run("open the browser and tap wikipedia")
        assertTrue(r.summary, r.ok)
        assertEquals(Acted.Launch("com.example.browser"), s.rig.log.all[0])
        assertEquals(NodeAction.CLICK, (s.rig.log.all[1] as Acted.OnNode).action)
    }

    @Test fun textReadInOneAppAndTypedByTheModelIntoAnotherAsksAndCanBeDeclined() = runBlocking {
        val s = Session("messenger-chat", script("open \"Home\"\n", "open \"Browser\"\n", "type #1 \"Are you coming on Sunday\"\n"), Mode.DRIVE)
        s.rig.eyes.on({ it == Acted.Global(GlobalAction.HOME) }, "launcher-home")
        s.rig.eyes.on({ it is Acted.Launch }, "browser-home")
        s.run("find something")
        assertTrue("what was read in Chat is remembered", s.rig.surface.readFrom.contains("com.example.chat"))
        val ask = s.ui.confirms.singleOrNull()
        assertTrue(ask != null && (ask.second as Verdict.Confirm).meta.reasons.any { it.code == DeviceReasons.CROSS_APP_TEXT })
        assertTrue(s.rig.log.all.none { it is Acted.OnNode && it.action == NodeAction.SET_TEXT })
    }

    // ---------- Guide ----------

    @Test fun guideRefusesEveryActingVerbInCode() = runBlocking {
        val s = Session("messenger-chat", script("tap #5\ntype #6 \"x\"\npress back\nopen \"Mail\"\nscroll down\n"), Mode.GUIDE)
        val r = s.run("show me")
        assertTrue(s.rig.nothingActed())
        assertFalse(r.ok)
        assertTrue(s.ui.steps.count { it.status == "refused" } >= 1)
    }

    @Test fun guideStillShowsAndSpeaks() = runBlocking {
        val s = Session("messenger-chat", script("say \"this is the attach button\"\npoint #5\ndone \"shown\"\n"), Mode.GUIDE)
        val r = s.run("what is this")
        assertTrue(r.summary, r.ok)
        assertTrue(s.rig.nothingActed())
    }

    // ---------- the play flavor: the model cannot reach the executor ----------

    @Test fun withoutModelDrivePermissionTheModelsActionsNeverReachTheHands() = runBlocking {
        val s = Session("messenger-chat", script("tap #5\ntype #6 \"x\"\npress back\n"), Mode.DRIVE, modelMayAct = false)
        val r = s.run("do things")
        assertTrue(s.rig.nothingActed())
        assertFalse(r.ok)
        assertTrue(s.ui.steps.any { it.status == "refused" && it.detail.contains("does not act on what a model plans") })
    }

    @Test fun withoutModelDrivePermissionThePersonsInstantCommandsStillRun() = runBlocking {
        val s = Session("messenger-chat", script("tap #5\n"), Mode.DRIVE, modelMayAct = false)
        s.run("go back")
        assertEquals(listOf<Acted>(Acted.Global(GlobalAction.BACK)), s.rig.log.all)
    }

    @Test fun withoutModelDrivePermissionADryRunWithAModelStillPlans() = runBlocking {
        val s = Session("messenger-chat", script("tap #5\ndone \"planned\"\n"), Mode.DRY_RUN, modelMayAct = false)
        val r = s.run("attach")
        assertTrue(r.summary, r.ok)
        assertTrue(s.ui.steps.any { it.status == "planned" })
        assertNull(s.rig.log.all.firstOrNull())
    }

    @Test fun neverAModelIsAskedInDriveWhenItsStreamIsEmpty() = runBlocking {
        val s = Session("messenger-chat", never, Mode.DRIVE, modelMayAct = false)
        val r = s.run("do things")
        assertTrue(s.rig.nothingActed())
        assertFalse(r.ok)
    }
}
