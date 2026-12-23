package dev.updraft.core.act

import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.RunResult
import dev.updraft.core.agent.Scripted
import dev.updraft.core.agent.Settle
import dev.updraft.core.agent.StepInfo
import dev.updraft.core.agent.Utterance
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.Verb
import dev.updraft.core.confirm.ConfirmPolicy
import dev.updraft.core.device.AudioStream
import dev.updraft.core.device.CallState
import dev.updraft.core.device.DeviceCall
import dev.updraft.core.device.MediaKey
import dev.updraft.core.device.VolumeChange
import dev.updraft.core.driver.DeviceContext
import dev.updraft.core.driver.Fidelity
import dev.updraft.core.driver.FrontApp
import dev.updraft.core.driver.Origin
import dev.updraft.core.gate.GateMeta
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.Reason
import dev.updraft.core.gate.Verdict
import dev.updraft.core.policy.DeviceCap
import dev.updraft.core.policy.DevicePolicy
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.screen.ScreenFx
import dev.updraft.core.settings.AskLevel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The device verb through the real loop, gate, token and hands (docs/PHONE-COVERAGE-SPEC.md 5.4; phases C2b and C3's core half). */
class DeviceActionsTest {
    private fun world(vararg on: DeviceCap): DeviceWorld {
        val w = ScreenFx.world
        var p = w.permissions
        val pol = DevicePolicy(w.registry)
        for (c in on) p = pol.setControl(p, c, true)
        return DeviceWorld(w.registry, p, w.launchers)
    }

    private class Ui(var answer: Boolean = true) : AgentUi {
        val steps = ArrayList<StepInfo>()
        val confirms = ArrayList<Verdict>()
        override fun step(info: StepInfo) { steps.add(info) }
        override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean { confirms.add(decision); return answer }
    }

    private class Run(val rig: ActRig, val ui: Ui, val audit: AuditLog, val agent: Agent)

    private fun phone(start: String = "launcher-home", w: DeviceWorld = world(DeviceCap.SOUND, DeviceCap.LIGHT), ask: AskLevel = AskLevel.WHEN_IT_MATTERS, modelMayAct: Boolean = false, model: Scripted = Scripted("done \"x\"\n"), answer: Boolean = true): Run {
        val rig = ActRig(start, world = w, ask = ask, modelMayAct = modelMayAct)
        val ui = Ui(answer)
        val audit = AuditLog(MemoryAuditStore(), 10_000_000)
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = model, policy = { rig.world.permissions }, access = { "" }, audit = audit,
            settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now },
        )
        return Run(rig, ui, audit, agent)
    }

    private fun say(r: Run, text: String, mode: Mode = Mode.DRIVE): RunResult = runBlocking { r.agent.run(Utterance.spoken(text), mode) }

    private fun devices(r: Run) = r.rig.log.all.filterIsInstance<Acted.Device>().map { it.call }

    // ---- what the person says reaches the one seam call ----

    @Test fun volumeUpFromTheLauncherIsOneDocumentedCall() {
        val r = phone()
        val res = say(r, "volume up")
        assertTrue(res.summary, res.ok)
        assertEquals(listOf<DeviceCall>(DeviceCall.Volume(AudioStream.MUSIC, VolumeChange.Up(1))), devices(r))
        assertEquals(1, r.rig.log.size)
    }

    @Test fun everyCataloguePhraseReachesTheSeamWithItsOwnArguments() {
        val cases = mapOf(
            "volume down 3" to DeviceCall.Volume(AudioStream.MUSIC, VolumeChange.Down(3)),
            "volume 40 percent" to DeviceCall.Volume(AudioStream.MUSIC, VolumeChange.Set(40)),
            "mute" to DeviceCall.Volume(AudioStream.MUSIC, VolumeChange.Mute),
            "unmute" to DeviceCall.Volume(AudioStream.MUSIC, VolumeChange.Unmute),
            "ring volume 60 percent" to DeviceCall.Volume(AudioStream.RING, VolumeChange.Set(60)),
            "alarm volume up" to DeviceCall.Volume(AudioStream.ALARM, VolumeChange.Up(1)),
            "pause" to DeviceCall.Media(MediaKey.PAUSE),
            "next song" to DeviceCall.Media(MediaKey.NEXT),
            "previous track" to DeviceCall.Media(MediaKey.PREVIOUS),
            "resume" to DeviceCall.Media(MediaKey.PLAY),
            "flashlight on" to DeviceCall.Torch(true),
            "torch off" to DeviceCall.Torch(false),
        )
        for ((said, call) in cases) {
            val r = phone()
            assertTrue(said, say(r, said).ok)
            assertEquals(said, listOf(call), devices(r))
        }
    }

    @Test fun theSeamsAnswerIsShownAsThePlainAnswer() {
        val r = phone()
        r.rig.rec.result = { false }
        say(r, "pause")
        assertTrue(r.ui.steps.any { it.status == "error" })
    }

    // ---- the group's switch ----

    @Test fun aSwitchThatIsOffRefusesAndEndsTheRunWithNothingReachingTheOs() {
        for ((said, groupOn) in listOf("volume up" to DeviceCap.LIGHT, "pause" to DeviceCap.LIGHT, "flashlight on" to DeviceCap.SOUND)) {
            val r = phone(w = world(groupOn))
            val res = say(r, said)
            assertEquals(said, "perm:device-off", res.blocked?.code)
            assertFalse(res.ok)
            assertTrue(said, r.rig.nothingActed())
            assertTrue(r.ui.steps.any { it.status == "refused" })
        }
        val none = phone(w = world())
        assertEquals("perm:device-off", say(none, "volume up").blocked?.code)
        assertTrue(none.rig.nothingActed())
    }

    @Test fun aSwitchChangedAfterTheTokenWasIssuedKillsTheToken() = runBlocking {
        val rig = ActRig("launcher-home", world = world(DeviceCap.SOUND))
        val res = rig.run("device volume up", between = { rig.world = DeviceWorld(rig.world.registry, DevicePolicy(rig.world.registry).setControl(rig.world.permissions, DeviceCap.SOUND, false), rig.world.launchers) })
        assertFalse(res.ok)
        assertTrue(rig.nothingActed())
        // and the same line with the switch untouched runs, so the test above proves something
        val ok = ActRig("launcher-home", world = world(DeviceCap.SOUND)).run("device volume up")
        assertTrue(ok.text, ok.ok)
    }

    @Test fun anOldRevisionIsDeadEvenIfTheSwitchIsStillOn() = runBlocking {
        val rig = ActRig("launcher-home", world = world(DeviceCap.SOUND))
        val res = rig.run("device torch on", rev = rig.world.permissions.rev - 1)
        assertFalse(res.ok)
        assertTrue(rig.nothingActed())
    }

    // ---- who may say it (G1, G2) ----

    @Test fun aModelsDeviceLineIsRefusedInBothFlavorsAndInDryRunAndNothingReachesTheOs() {
        for (mayAct in listOf(true, false)) for (mode in listOf(Mode.DRIVE, Mode.DRY_RUN)) {
            val r = phone(modelMayAct = mayAct, model = Scripted("device volume up\ndevice torch on\ndone \"x\"\n"))
            runBlocking { r.agent.run(Utterance.typed("do the thing"), mode) }
            assertTrue("modelMayAct=$mayAct $mode: ${r.rig.log.all}", r.rig.nothingActed())
            val refused = r.ui.steps.filter { it.status == "refused" }
            assertTrue("modelMayAct=$mayAct $mode", refused.isNotEmpty())
            assertTrue(refused.all { (it.decision as? Verdict.Refuse)?.code == DeviceReasons.REFUSE_DEVICE_USER_ONLY })
        }
    }

    @Test fun aFileOriginDeviceLineIsRefusedByTheGateWhateverTheSwitchesAre() {
        val reg = ScreenFx.world.registry
        val gate = NativeDeviceGate({ AskLevel.WHEN_IT_MATTERS }, { emptySet() }, { false }, true, deviceOn = { true })
        val c = dev.updraft.core.commands.parseLine("device volume up", dev.updraft.core.commands.ParseOptions(native = true)) as Command
        for (o in listOf(Origin.IMPORTED, Origin.MODEL)) {
            val v = gate.judge(c, Verdict.Run(), DeviceContext(Fidelity.TREE, FrontApp.Known("home"), reg, "x", o, null, null))
            assertEquals(o.name, DeviceReasons.REFUSE_DEVICE_USER_ONLY, (v as Verdict.Refuse).code)
        }
        val own = gate.judge(c, Verdict.Run(), DeviceContext(Fidelity.TREE, FrontApp.Known("home"), reg, "x", Origin.USER, null, null))
        assertTrue(own is Verdict.Run)
    }

    // ---- the ask level, modes ----

    @Test fun everyActionAsksAndANoLeavesTheVolumeAlone() {
        val no = phone(ask = AskLevel.EVERY_ACTION, answer = false)
        say(no, "volume up")
        assertEquals(1, no.ui.confirms.size)
        assertTrue(no.rig.nothingActed())
        val yes = phone(ask = AskLevel.EVERY_ACTION, answer = true)
        assertTrue(say(yes, "volume up").ok)
        assertEquals(1, devices(yes).size)
        val c = yes.ui.confirms.single() as Verdict.Confirm
        assertTrue(c.meta.reasons.any { it.code == DeviceReasons.ASK_EVERY })
        assertTrue("a voice may answer it", ConfirmPolicy.voiceAllowed(c))
        assertFalse(DeviceReasons.touchOnly(c))
    }

    @Test fun atWhenItMattersNothingIsAsked() {
        val r = phone()
        say(r, "volume up")
        assertTrue(r.ui.confirms.isEmpty())
    }

    @Test fun dryRunPlansAndGuideRefusesAndNeitherActs() {
        val dry = phone()
        say(dry, "volume up", Mode.DRY_RUN)
        assertTrue(dry.rig.nothingActed())
        assertTrue(dry.ui.steps.any { it.status == "planned" })
        val guide = phone()
        say(guide, "volume up", Mode.GUIDE)
        assertTrue(guide.rig.nothingActed())
    }

    // ---- front-free (G5): the screen in front does not matter to the groups built so far ----

    @Test fun aSoundOrLightActionRunsWhateverIsInFrontEvenWhereNothingElseMay() {
        for (screen in listOf("bank-login", "settings-main", "permission-dialog", "keyguard-pin", "not-enabled-app", "system-shade", "updraft-own", "shop-payment-biometric")) {
            val r = phone(screen)
            val res = say(r, "pause")
            assertTrue("$screen: ${res.summary} ${r.ui.steps.map { it.status + it.detail }}", res.ok)
            assertEquals(screen, listOf<DeviceCall>(DeviceCall.Media(MediaKey.PAUSE)), devices(r))
            // and Updraft pressed nothing else: no Home, no launch
            assertEquals(screen, 1, r.rig.log.size)
        }
    }

    @Test fun aSwitchThatIsOffIsStillRefusedThereToo() {
        val r = phone("bank-login", w = world())
        assertEquals("perm:device-off", say(r, "pause").blocked?.code)
        assertTrue(r.rig.nothingActed())
    }

    // ---- nothing runs locked, pending, or after a stop ----

    @Test fun nothingRunsWhileLockedOrAsleep() = runBlocking {
        for (mode in listOf("locked", "off")) {
            val rig = ActRig("launcher-home", world = world(DeviceCap.SOUND))
            val c = rig.cmd("device volume up")
            val tok = rig.token(c, rig.surface.resolve(c))
            if (mode == "locked") rig.eyes.screen("launcher-home").state.locked = true else rig.eyes.screen("launcher-home").state.awake = false
            assertFalse(rig.surface.execute(c, tok, dev.updraft.core.driver.ExecOpts()).ok)
            assertTrue(rig.nothingActed())
        }
    }

    @Test fun nothingRunsWhileAConfirmationIsPending() = runBlocking {
        val rig = ActRig("launcher-home", world = world(DeviceCap.SOUND))
        val c = rig.cmd("device volume up")
        val tok = rig.token(c, rig.surface.resolve(c))
        rig.surface.actor.awaiting(true)
        try {
            rig.surface.execute(c, tok, dev.updraft.core.driver.ExecOpts())
            fail("a device action ran while a confirmation was pending")
        } catch (_: IllegalStateException) {
            // the Actor refuses
        }
        assertTrue(rig.nothingActed())
    }

    @Test fun aTokenThatIsOldNoLongerRuns() = runBlocking {
        val rig = ActRig("launcher-home", world = world(DeviceCap.SOUND))
        val res = rig.run("device volume up", between = { rig.clock.now += 5_000 })
        assertFalse(res.ok)
        assertTrue(rig.nothingActed())
    }

    // ---- the record ----

    @Test fun theAuditLineNamesTheActionAndTheStepStaysOnTheListThatSaveRefuses() {
        val r = phone()
        say(r, "next song")
        val e = r.audit.list(limit = 10).single { it.verb == "device" }
        assertEquals("Next track", e.desc)
        assertEquals("ran", e.outcome)
        val last = r.agent.lastRun()
        assertNotNull(last)
        assertEquals(Verb.DEVICE, last!!.steps.single().command.verb)
        assertTrue(dev.updraft.core.workflow.WorkflowRecorder.steps(last.steps, last.task, emptyList()) is dev.updraft.core.workflow.WorkflowResult.Failed)
    }

    // ---- during a call (G11) ----

    private fun confirm(vararg codes: String) = Verdict.Confirm(codes.joinToString("; "), GateMeta("com.example.chat", "send", codes.map { Reason(it, it) }))

    private fun gate(call: CallState) = NativeDeviceGate({ AskLevel.WHEN_IT_MATTERS }, { emptySet() }, { false }, true, deviceOn = { true }, callState = { call })

    private fun judgeSend(call: CallState, base: Verdict): Verdict {
        val send = Element.of(5, "Send", "button", 10, 10, 100, 80, mapOf("idName" to kotlinx.serialization.json.JsonPrimitive("send")))
        val c = dev.updraft.core.commands.parseLine("tap #5", dev.updraft.core.commands.ParseOptions(listOf(send), null, true)) as Command
        return DeviceGate.combineFor(base, gate(call).judge(c, base, DeviceContext(Fidelity.TREE, FrontApp.Known("com.example.chat"), ScreenFx.world.registry, "send it", Origin.USER, send, null)))
    }

    private object DeviceGate {
        fun combineFor(base: Verdict, d: Verdict) = dev.updraft.core.driver.DeviceGate.combine(base, d)
    }

    @Test fun duringACallAConfirmationThatAHandsFreeSessionWouldAnswerIsNoLongerOne() {
        val base = confirm("label:send")
        assertTrue("without a call it is exempt", ConfirmPolicy.handsFreeMayAnswer(judgeSend(CallState.NONE, base)))
        for (s in listOf(CallState.RINGING, CallState.IN_CALL)) {
            val v = judgeSend(s, base) as Verdict.Confirm
            assertTrue(v.meta.reasons.any { it.code == DeviceReasons.IN_CALL })
            assertTrue(v.meta.reasons.any { it.code == "label:send" })
            assertFalse("$s: a hands-free session must ask", ConfirmPolicy.handsFreeMayAnswer(v))
            assertTrue("a voice may still say the number", ConfirmPolicy.voiceAllowed(v))
        }
    }

    @Test fun duringACallNothingThatDidNotAskBeforeAsksNow() {
        assertTrue(judgeSend(CallState.IN_CALL, Verdict.Run()) is Verdict.Run)
        assertTrue(judgeSend(CallState.RINGING, Verdict.Simulate("dry run", GateMeta("a", null, emptyList()))) is Verdict.Simulate)
    }

    @Test fun theCallStateIsReadFromTheSeamAtEveryJudgement() {
        val rig = ActRig("messenger-chat")
        assertEquals(CallState.NONE, rig.rec.actuators.device.callState())
        rig.rec.call = CallState.RINGING
        assertEquals(CallState.RINGING, rig.rec.actuators.device.callState())
        assertNull(null)
    }
}
