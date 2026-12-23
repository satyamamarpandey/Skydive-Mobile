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
import dev.updraft.core.confirm.ConfirmPolicy
import dev.updraft.core.device.CallState
import dev.updraft.core.device.HandOff
import dev.updraft.core.device.LaunchCall
import dev.updraft.core.device.PanelKind
import dev.updraft.core.device.SettingsPage
import dev.updraft.core.driver.DeviceContext
import dev.updraft.core.driver.Fidelity
import dev.updraft.core.driver.FrontApp
import dev.updraft.core.driver.Origin
import dev.updraft.core.gate.Mode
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
import org.junit.Test

/**
 * The hand-offs of docs/PHONE-COVERAGE-SPEC.md 5.3 through the real loop, gate, token and hands (phase C4a): the closed catalogue, the gate rules G1 to G6
 * for it, the one `start` call, and what happens to the run afterwards (invariant C-3).
 */
class HandOffRunTest {
    private fun world(vararg on: DeviceCap): DeviceWorld {
        val w = ScreenFx.world
        val pol = DevicePolicy(w.registry)
        var p = w.permissions
        for (c in on) p = pol.setControl(p, c, true)
        return DeviceWorld(w.registry, p, w.launchers)
    }

    /** The recorded phone with some apps left out of the switched-on list (and some left out of the installed list). */
    private fun patched(disable: Set<String> = emptySet(), uninstall: Set<String> = emptySet(), vararg on: DeviceCap): DeviceWorld {
        val ctx = kotlinx.serialization.json.Json.parseToJsonElement(java.io.File(ScreenFx.dir, "context.json").readText()) as kotlinx.serialization.json.JsonObject
        val apps = (ctx["apps"] as kotlinx.serialization.json.JsonArray).filter { (it as kotlinx.serialization.json.JsonObject)["pkg"]!!.toString().trim('"') !in uninstall }
        val enabled = (ctx["enabled"] as kotlinx.serialization.json.JsonArray).filter { it.toString().trim('"') !in disable }
        val o = kotlinx.serialization.json.JsonObject(ctx + ("apps" to kotlinx.serialization.json.JsonArray(apps)) + ("enabled" to kotlinx.serialization.json.JsonArray(enabled)))
        val w0 = dev.updraft.core.screen.RecordedScreens.world(o.toString())
        val pol = DevicePolicy(w0.registry)
        return DeviceWorld(w0.registry, on.fold(w0.permissions) { p, c -> pol.setControl(p, c, true) }, w0.launchers)
    }

    private class Ui(var answer: Boolean = true) : AgentUi {
        val steps = ArrayList<StepInfo>()
        val confirms = ArrayList<Verdict>()
        val said = ArrayList<String>()
        override fun step(info: StepInfo) { steps.add(info) }
        override fun say(text: String, key: String?) { said.add(text) }
        override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean { confirms.add(decision); return answer }
    }

    private class Run(val rig: ActRig, val ui: Ui, val audit: AuditLog, val agent: Agent)

    private fun phone(start: String = "launcher-home", w: DeviceWorld = world(DeviceCap.HANDOFF), ask: AskLevel = AskLevel.WHEN_IT_MATTERS, answer: Boolean = true): Run {
        val rig = ActRig(start, world = w, ask = ask, modelMayAct = false)
        val ui = Ui(answer)
        val audit = AuditLog(MemoryAuditStore(), 10_000_000)
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = Scripted("done \"x\"\n"), policy = { rig.world.permissions }, access = { "" }, audit = audit,
            settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now },
        )
        return Run(rig, ui, audit, agent)
    }

    private fun say(r: Run, text: String, typed: Boolean = false): RunResult =
        runBlocking { r.agent.run(if (typed) Utterance.typed(text) else Utterance.spoken(text), Mode.DRIVE) }

    private fun handOffs(r: Run) = r.rig.log.all.filterIsInstance<Acted.HandOff>()

    // ---- every row of the catalogue, from the person's words to the one seam call ----

    @Test fun everyHandOffPhraseReachesTheSeamWithItsOwnSlots() {
        val cases = listOf(
            "dial 555 0100" to HandOff.Dial("555 0100"),
            "dial five five five oh one zero zero" to HandOff.Dial("5550100"),
            "dial plus 44 20 7946 0000" to HandOff.Dial("+44 20 7946 0000"),
            "show on the map the central station" to HandOff.MapPlace("central station"),
            "navigate to 12 elm street" to HandOff.Navigate("12 elm street"),
            "directions to the airport" to HandOff.Navigate("airport"),
            "search the web for trail shoes" to HandOff.Search("trail shoes"),
            "play the song blue hour" to HandOff.Play("blue hour"),
            "camera in video mode" to HandOff.Camera(true),
            "show my alarms" to HandOff.Alarms,
            "show my timers" to HandOff.Timers,
            "open display settings" to HandOff.Settings(SettingsPage.DISPLAY),
            "bluetooth settings" to HandOff.Settings(SettingsPage.BLUETOOTH),
            "airplane mode settings" to HandOff.Settings(SettingsPage.AIRPLANE),
            "wifi panel" to HandOff.Panel(PanelKind.WIFI),
            "text 555 0100 saying running late" to HandOff.Sms("555 0100", "running late"),
            "email pat at example dot org about lunch" to HandOff.Email("pat@example.org", "lunch"),
            "email pat at example dot org" to HandOff.Email("pat@example.org", null),
            "new contact Sam 555 0100" to HandOff.Contact("Sam", "555 0100"),
            "new contact Sam" to HandOff.Contact("Sam", null),
        )
        for ((said, call) in cases) {
            val r = phone()
            val res = say(r, said)
            assertTrue("$said: ${res.summary}", res.ok && res.handedOff)
            assertEquals(said, listOf(call), handOffs(r).map { it.call })
            assertEquals(said, 1, r.rig.log.size)
        }
    }

    @Test fun openTheCameraIsTheAppCalledCameraWhenThePhoneHasOneAndTheCameraHandOffWhenItHasNot() {
        val withApp = phone()
        say(withApp, "open the camera")
        assertTrue("the instant grammar opens the app: ${withApp.rig.log.all}", withApp.rig.log.all.none { it is Acted.HandOff })
        assertEquals("open \"camera\"\n", withApp.agent.lastLocalLines)

        val w = patched(emptySet(), setOf("com.android.camera2"), DeviceCap.HANDOFF)
        for (said in listOf("open the camera", "open camera", "launch the camera")) {
            val without = phone(w = w)
            assertTrue(said, say(without, said).handedOff)
            assertEquals(said, listOf<LaunchCall>(HandOff.Camera(false)), handOffs(without).map { it.call })
        }
    }

    @Test fun aSpokenWebAddressAsksFirstAndATypedOneRuns() {
        val spoken = phone()
        say(spoken, "open the website example dot org")
        assertEquals(1, spoken.ui.confirms.size)
        val c = spoken.ui.confirms.single() as Verdict.Confirm
        assertTrue(c.meta.reasons.any { it.code == DeviceReasons.SPOKEN_ADDRESS })
        assertEquals(listOf<LaunchCall>(HandOff.Web("example.org")), handOffs(spoken).map { it.call })
        // the person may say the number; a hands-free session does not skip it; it is not touch only
        assertTrue(ConfirmPolicy.voiceAllowed(c))
        assertFalse(ConfirmPolicy.handsFreeMayAnswer(c))
        assertFalse(DeviceReasons.touchOnly(c))

        val typed = phone()
        say(typed, "open the website example dot org", typed = true)
        assertTrue(typed.ui.confirms.isEmpty())
        assertEquals(1, handOffs(typed).size)

        val no = phone(answer = false)
        say(no, "open the website example dot org")
        assertTrue(no.rig.nothingActed())

        // the other hand-offs commit nothing and ask nothing
        val other = phone()
        say(other, "dial 555 0100")
        assertTrue(other.ui.confirms.isEmpty())
    }

    // ---- the run ends, Home is not pressed (C-3) ----

    @Test fun aHandOffEndsTheRunAndIsAnnouncedAndNoHomeIsPressed() {
        val r = phone()
        val res = say(r, "dial 555 0100")
        assertTrue(res.handedOff && res.ok)
        assertEquals("handed off", res.summary)
        assertTrue("no Home: ${r.rig.log.all}", r.rig.log.all.none { it is Acted.Global })
        val spoken = r.ui.said.joinToString(" ")
        assertTrue(spoken, spoken.contains("Opening the dialer with 555 0100"))
        // the package is not switched on for Updraft: the person is told the rest is theirs
        assertTrue(spoken, spoken.contains("It is not switched on for Updraft, so the rest is yours."))
    }

    @Test fun aHandOffToAnAppThatIsSwitchedOnIsAnnouncedWithoutTheWarning() {
        val r = phone()
        r.rig.rec.handler = { HandOffTarget("com.example.maps") }
        say(r, "navigate to elm street")
        val spoken = r.ui.said.joinToString(" ")
        assertTrue(spoken, spoken.contains("Getting directions to elm street"))
        assertFalse(spoken, spoken.contains("not switched on"))
    }

    @Test fun theAuditEntryHasTheActionIdAndThePackageAndNeverTheWords() {
        val r = phone()
        say(r, "text 555 0100 saying meet me at the secret place")
        val e = r.audit.list(limit = 10).single { it.verb == "device" }
        assertEquals("handed-off", e.outcome)
        assertTrue(e.desc, e.desc.contains("Hand-off: sms") && e.desc.contains("com.example.handler.sms"))
        val all = r.audit.list(limit = 100).joinToString(" ") { it.desc + it.app + it.code }
        assertFalse(all, all.contains("secret") || all.contains("555"))
    }

    @Test fun anExistingContainmentStillPressesHomeForAnythingThatIsNotAHandOff() {
        // the same phone, the same app that is not switched on: a model's `open` into it is contained, as before
        val rig = ActRig("launcher-home", world = patched(setOf("com.android.systemui"), emptySet(), DeviceCap.HANDOFF, DeviceCap.SYSTEM), modelMayAct = true)
        val ui = Ui()
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = Scripted("press notifications\n", "done \"x\"\n"), policy = { rig.world.permissions }, access = { "" },
            audit = AuditLog(MemoryAuditStore(), 10_000), settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now },
        )
        rig.eyes.on({ it == Acted.Global(GlobalAction.NOTIFICATIONS) }, "system-shade")
        runBlocking { agent.run(Utterance.typed("check what is new on the phone"), Mode.DRIVE) }
        assertTrue("a model's press of the shade is contained: ${rig.log.all} ${ui.steps.map { it.status + it.detail }}", rig.log.all.contains(Acted.Global(GlobalAction.HOME)))
    }

    // ---- the switch, the person ----

    @Test fun aHandOffWithItsSwitchOffIsRefusedAndNothingStarts() {
        val r = phone(w = world(DeviceCap.SOUND, DeviceCap.CLOCK, DeviceCap.SYSTEM))
        val res = say(r, "dial 555 0100")
        assertEquals("perm:device-off", res.blocked?.code)
        assertTrue(r.rig.nothingActed())
        assertTrue(r.ui.said.isEmpty())
    }

    @Test fun aSwitchChangedAfterTheTokenWasIssuedKillsTheHandOff() = runBlocking {
        val rig = ActRig("launcher-home", world = world(DeviceCap.HANDOFF))
        val res = rig.run("device dial \"555 0100\"", between = { rig.world = DeviceWorld(rig.world.registry, DevicePolicy(rig.world.registry).setControl(rig.world.permissions, DeviceCap.HANDOFF, false), rig.world.launchers) })
        assertFalse(res.ok)
        assertTrue(rig.nothingActed())
    }

    @Test fun aModelsAndAFilesHandOffAreRefused() {
        val reg = ScreenFx.world.registry
        val gate = NativeDeviceGate({ AskLevel.WHEN_IT_MATTERS }, { emptySet() }, { false }, true, deviceOn = { true }, handOffTarget = { HandOffTarget("com.example.handler") })
        val c = dev.updraft.core.commands.parseLine("device dial \"555 0100\"", dev.updraft.core.commands.ParseOptions(native = true)) as Command
        for (o in listOf(Origin.MODEL, Origin.IMPORTED)) {
            val v = gate.judge(c, Verdict.Run(), DeviceContext(Fidelity.TREE, FrontApp.Known("home"), reg, "x", o, null, null))
            assertEquals(o.name, DeviceReasons.REFUSE_DEVICE_USER_ONLY, (v as Verdict.Refuse).code)
        }
    }

    // ---- the handler (rule 2 of 5.3) ----

    @Test fun noHandlerMeansNothingStartsAndTheAnswerIsPlain() {
        val r = phone()
        r.rig.rec.handler = { null }
        val res = say(r, "dial 555 0100")
        assertTrue(r.rig.nothingActed())
        assertFalse(res.handedOff)
        assertTrue(r.ui.steps.any { it.status == "refused" && (it.decision as? Verdict.Refuse)?.code == DeviceReasons.REFUSE_NO_HANDLER })
        assertNull("not terminal: the run is not blocked", res.blocked)
    }

    @Test fun aHandlerInAProtectedPackageIsRefused() {
        for (pkg in listOf("com.google.android.permissioncontroller", "com.android.packageinstaller", "dev.updraft.android")) {
            val r = phone()
            r.rig.rec.handler = { HandOffTarget(pkg) }
            val res = say(r, "search the web for trail shoes")
            assertEquals(pkg, "perm:protected", res.blocked?.code)
            assertTrue(pkg, r.rig.nothingActed())
        }
    }

    @Test fun theSystemChooserIsAllowedAndThePersonPicksWithAFinger() {
        val r = phone()
        r.rig.rec.handler = { HandOffTarget("android", chooser = true) }
        val res = say(r, "search the web for trail shoes")
        assertTrue(res.handedOff)
        assertEquals(1, handOffs(r).size)
        assertTrue(r.ui.said.joinToString(" ").contains("Opened that app"))
    }

    @Test fun theHandlerChangingBetweenTheGateAndTheHandsStartsNothing() = runBlocking {
        val rig = ActRig("launcher-home", world = world(DeviceCap.HANDOFF))
        val res = rig.run("device dial \"555 0100\"", between = { rig.rec.handler = { HandOffTarget("com.example.other") } })
        assertFalse(res.ok)
        assertEquals(AccessibilityHands.CHANGED, res.text)
        assertTrue(rig.nothingActed())
        // and the same line with nothing changed starts
        val ok = ActRig("launcher-home", world = world(DeviceCap.HANDOFF)).run("device dial \"555 0100\"")
        assertTrue(ok.text, ok.ok)
        assertEquals("com.example.handler.dial", ok.target)
    }

    @Test fun aHandlerThatBecameProtectedAtTheHandsStartsNothing() = runBlocking {
        val rig = ActRig("launcher-home", world = world(DeviceCap.HANDOFF))
        // the hands look once more and find a protected package (the gate is not in this path: the hands are the last lock)
        rig.rec.handler = { HandOffTarget("com.android.packageinstaller") }
        val res = rig.run("device dial \"555 0100\"")
        assertFalse(res.ok)
        assertTrue(rig.nothingActed())
    }

    // ---- G5: not from a screen that must not be acted on ----

    @Test fun nothingIsOpenedFromAProtectedSurfaceACredentialScreenOrAnUnreadableOne() {
        for ((screen, code) in listOf(
            "permission-dialog" to "perm:protected", "package-installer" to "perm:protected", "keyguard-pin" to "perm:protected",
            "updraft-own" to "perm:protected", "bank-login" to "perm:secure-screen", "bank-secure-window" to "perm:secure-screen",
        )) {
            val r = phone(screen)
            val res = say(r, "dial 555 0100")
            assertEquals(screen, code, res.blocked?.code)
            assertTrue(screen, r.rig.nothingActed())
        }
        // an app that is simply not switched on is a screen like any other: the person is allowed to leave it
        val off = phone("not-enabled-app")
        assertTrue(say(off, "dial 555 0100").handedOff)
    }

    @Test fun theHandsLookAtTheScreenOnceMoreBeforeStarting() = runBlocking {
        val rig = ActRig("launcher-home", world = world(DeviceCap.HANDOFF))
        val res = rig.run("device dial \"555 0100\"", between = { rig.eyes.show("permission-dialog") })
        assertFalse(res.ok)
        assertTrue(rig.nothingActed())
    }

    // ---- G6: a hand-off is the last thing said ----

    @Test fun aHandOffFollowedByAnotherCommandIsRefused() {
        val reg = ScreenFx.world.registry
        val gate = NativeDeviceGate({ AskLevel.WHEN_IT_MATTERS }, { emptySet() }, { false }, true, deviceOn = { true }, handOffTarget = { HandOffTarget("com.example.handler") })
        val c = dev.updraft.core.commands.parseLine("device dial \"555 0100\"", dev.updraft.core.commands.ParseOptions(native = true)) as Command
        val front = FrontApp.Known("home")
        val last = gate.judge(c, Verdict.Run(), DeviceContext(Fidelity.TREE, front, reg, "x", Origin.USER, null, null, spoken = false, last = true))
        assertTrue(last is Verdict.Run)
        val notLast = gate.judge(c, Verdict.Run(), DeviceContext(Fidelity.TREE, front, reg, "x", Origin.USER, null, null, spoken = false, last = false)) as Verdict.Refuse
        assertEquals(DeviceReasons.REFUSE_BAD_SLOT, notLast.code)
        assertFalse("not terminal", notLast.terminal)
    }

    // ---- the ask level, dry run ----

    @Test fun everyActionAsksAndANoStartsNothing() {
        val no = phone(ask = AskLevel.EVERY_ACTION, answer = false)
        say(no, "dial 555 0100")
        assertEquals(1, no.ui.confirms.size)
        assertTrue(no.rig.nothingActed())
        val yes = phone(ask = AskLevel.EVERY_ACTION)
        assertTrue(say(yes, "dial 555 0100").handedOff)
    }

    @Test fun dryRunPlansAndStartsNothing() {
        val r = phone()
        runBlocking { r.agent.run(Utterance.spoken("dial 555 0100"), Mode.DRY_RUN) }
        assertTrue(r.rig.nothingActed())
    }

    // ---- no phone call state matters to a hand-off, and the gate reads the live one ----

    @Test fun theGateAsksForTheHandlerEveryTimeItJudges() {
        var asked = 0
        val reg = ScreenFx.world.registry
        val gate = NativeDeviceGate({ AskLevel.WHEN_IT_MATTERS }, { emptySet() }, { false }, true, deviceOn = { true }, callState = { CallState.NONE }, handOffTarget = { asked++; HandOffTarget("com.example.handler") })
        val c = dev.updraft.core.commands.parseLine("device search \"x\"", dev.updraft.core.commands.ParseOptions(native = true)) as Command
        repeat(3) { gate.judge(c, Verdict.Run(), DeviceContext(Fidelity.TREE, FrontApp.Known("home"), reg, "x", Origin.USER, null, null, false)) }
        assertEquals(3, asked)
        assertNotNull(gate)
    }
}
