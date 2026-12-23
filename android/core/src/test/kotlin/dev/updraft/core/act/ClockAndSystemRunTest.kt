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
import dev.updraft.core.commands.KEYS
import dev.updraft.core.commands.NATIVE_KEYS
import dev.updraft.core.commands.normalizeKey
import dev.updraft.core.confirm.ConfirmPolicy
import dev.updraft.core.device.CallAction
import dev.updraft.core.device.CallOp
import dev.updraft.core.device.CallState
import dev.updraft.core.device.ClockCall
import dev.updraft.core.device.DeviceCall
import dev.updraft.core.device.FrontHistory
import dev.updraft.core.device.SystemCall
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The clock actions (phase C4c) and the system surfaces and calls (phase C5) through the real loop, gate, token and hands. */
class ClockAndSystemRunTest {
    private fun patched(disable: Set<String> = emptySet(), vararg on: DeviceCap): DeviceWorld {
        val ctx = kotlinx.serialization.json.Json.parseToJsonElement(java.io.File(ScreenFx.dir, "context.json").readText()) as kotlinx.serialization.json.JsonObject
        val enabled = (ctx["enabled"] as kotlinx.serialization.json.JsonArray).filter { it.toString().trim('"') !in disable }
        val o = kotlinx.serialization.json.JsonObject(ctx + ("enabled" to kotlinx.serialization.json.JsonArray(enabled)))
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

    private fun phone(start: String = "launcher-home", w: DeviceWorld, ask: AskLevel = AskLevel.WHEN_IT_MATTERS, answer: Boolean = true, model: Scripted = Scripted("done \"x\"\n"), modelMayAct: Boolean = false): Run {
        val rig = ActRig(start, world = w, ask = ask, modelMayAct = modelMayAct)
        val ui = Ui(answer)
        val audit = AuditLog(MemoryAuditStore(), 10_000_000)
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = model, policy = { rig.world.permissions }, access = { "" }, audit = audit,
            settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now },
        )
        return Run(rig, ui, audit, agent)
    }

    private fun say(r: Run, text: String): RunResult = runBlocking { r.agent.run(Utterance.spoken(text), Mode.DRIVE) }

    private fun devices(r: Run) = r.rig.log.all.filterIsInstance<Acted.Device>().map { it.call }

    private val clockOn get() = patched(emptySet(), DeviceCap.CLOCK)

    // ---- clock: a time that could be two is asked, never guessed ----

    @Test fun anAmbiguousTimeAsksAndSetsNothingAndTheNextUtteranceAnswers() {
        val r = phone(w = clockOn)
        val first = say(r, "set an alarm for 7 30")
        assertTrue(first.instant)
        assertEquals(listOf("Morning or evening?"), r.ui.said)
        assertTrue("nothing was set: ${r.rig.log.all}", r.rig.nothingActed())
        assertTrue(r.ui.confirms.isEmpty())

        say(r, "evening")
        assertEquals(listOf<DeviceCall>(ClockCall.Alarm(19, 30, null)), devices(r))
        assertEquals("the parsed time is spoken back", "Alarm at 7:30 in the evening", r.ui.said.last())
        // the answer works once
        say(r, "evening")
        assertEquals(1, devices(r).size)
    }

    @Test fun theMorningAnswerSetsTheMorningAndAWordsThatAreNotAnAnswerLeaveItUnanswered() {
        val r = phone(w = clockOn)
        say(r, "wake me at 6")
        say(r, "in the morning")
        assertEquals(listOf<DeviceCall>(ClockCall.Alarm(6, 0, null)), devices(r))
        val r2 = phone(w = clockOn)
        say(r2, "wake me at 6")
        say(r2, "what time is it")
        say(r2, "morning")
        assertTrue("another utterance in between ends the question: ${r2.rig.log.all}", r2.rig.nothingActed())
    }

    @Test fun theQuestionIsForgottenAfterThirtySeconds() {
        val r = phone(w = clockOn)
        say(r, "set an alarm for 8")
        r.rig.clock.now += 31_000
        say(r, "evening")
        assertTrue(r.rig.nothingActed())
        val r2 = phone(w = clockOn)
        say(r2, "set an alarm for 8")
        r2.rig.clock.now += 29_000
        say(r2, "evening")
        assertEquals(listOf<DeviceCall>(ClockCall.Alarm(20, 0, null)), devices(r2))
    }

    @Test fun aTimeWithAMarkerOrIn24HoursNeverAsksAndIsSpokenBack() {
        for ((said, call, back) in listOf(
            Triple("set an alarm for 7 30 in the morning", ClockCall.Alarm(7, 30, null), "Alarm at 7:30 in the morning"),
            Triple("wake me up at 6 pm", ClockCall.Alarm(18, 0, null), "Alarm at 6 in the evening"),
            Triple("alarm for 19:45", ClockCall.Alarm(19, 45, null), "Alarm at 7:45 in the evening"),
            Triple("set an alarm for noon", ClockCall.Alarm(12, 0, null), "Alarm at noon"),
            Triple("set an alarm for midnight", ClockCall.Alarm(0, 0, null), "Alarm at midnight"),
        )) {
            val r = phone(w = clockOn)
            say(r, said)
            assertEquals(said, listOf<DeviceCall>(call), devices(r))
            assertEquals(said, back, r.ui.said.last())
            assertTrue(said, r.ui.confirms.isEmpty())
        }
    }

    @Test fun aTimerIsSecondsInRangeAndOutOfRangeIsSaidAndSetsNothing() {
        for ((said, secs) in listOf("timer 10 minutes" to 600, "set a timer for 90 seconds" to 90, "start a timer for an hour and a half" to 5400, "set a timer for 24 hours" to 86_400, "10 minute timer" to 600, "timer for 1 second" to 1)) {
            val r = phone(w = clockOn)
            say(r, said)
            assertEquals(said, listOf<DeviceCall>(ClockCall.Timer(secs, null)), devices(r))
        }
        for (said in listOf("timer 25 hours", "set a timer for 100 hours", "timer 0 seconds")) {
            val r = phone(w = clockOn)
            say(r, said)
            assertTrue(said, r.rig.nothingActed())
            assertEquals(said, listOf("A timer can be from 1 second to 24 hours."), r.ui.said)
        }
    }

    @Test fun dismissAndSnoozeAreTheClockGroupAndFrontFree() {
        for ((said, call) in listOf("dismiss the alarm" to ClockCall.Dismiss, "turn off the alarm" to ClockCall.Dismiss, "snooze" to ClockCall.Snooze)) {
            // the clock app is in front and is not switched on: nothing about that screen is read, the action touches none of it
            val r = phone("clock-ringing", w = patched(setOf("com.google.android.deskclock"), DeviceCap.CLOCK))
            val res = say(r, said)
            assertTrue(said, res.ok)
            assertEquals(said, listOf<DeviceCall>(call), devices(r))
            assertFalse("a clock action is not a hand-off", res.handedOff)
        }
    }

    @Test fun theClockSwitchOffRefusesAndEndsTheRun() {
        val r = phone(w = patched(emptySet(), DeviceCap.HANDOFF, DeviceCap.SOUND))
        val res = say(r, "timer 10 minutes")
        assertEquals("perm:device-off", res.blocked?.code)
        assertTrue(r.rig.nothingActed())
        // a missing handler for the clock is the same plain answer as for a hand-off
        val none = phone(w = clockOn)
        none.rig.rec.handler = { null }
        say(none, "timer 10 minutes")
        assertTrue(none.rig.nothingActed())
    }

    @Test fun theClockAuditLineNeverHoldsTheTimeOrTheLabel() {
        val r = phone(w = clockOn)
        say(r, "set an alarm for 7 30 in the morning")
        val all = r.audit.list(limit = 100).joinToString(" ") { it.desc }
        assertTrue(all, all.contains("Set an alarm") && !all.contains("7:30") && !all.contains("07"))
    }

    // ---- system surfaces ----

    private fun sys(vararg extra: DeviceCap) = patched(emptySet(), DeviceCap.SYSTEM, *extra)

    @Test fun eachSystemActionIsOneGlobalActionAndNothingElse() {
        for ((said, g) in listOf(
            "close notifications" to GlobalAction.DISMISS_SHADE, "show all apps" to GlobalAction.ALL_APPS, "split screen" to GlobalAction.SPLIT_SCREEN, "lock the phone" to GlobalAction.LOCK_SCREEN,
        )) {
            val r = phone("messenger-chat", w = sys())
            val res = say(r, said)
            assertTrue(said, res.ok)
            assertEquals(said, listOf<Acted>(Acted.Global(g)), r.rig.log.all)
        }
    }

    @Test fun aSystemActionWithItsSwitchOffIsRefusedAndNothingReachesTheOs() {
        for (said in listOf("close notifications", "show all apps", "split screen", "lock the phone", "previous app")) {
            val r = phone("messenger-chat", w = patched(emptySet(), DeviceCap.SOUND, DeviceCap.HANDOFF, DeviceCap.CLOCK, DeviceCap.CALLS))
            val res = say(r, said)
            assertEquals(said, "perm:device-off", res.blocked?.code)
            assertTrue(said, r.rig.nothingActed())
        }
    }

    @Test fun lockRunsFromAnyScreenAndTheOthersNeedAReadableOne() {
        for (screen in listOf("bank-login", "permission-dialog", "keyguard-pin")) {
            val lock = phone(screen, w = sys())
            assertTrue(screen, say(lock, "lock the phone").ok)
            assertEquals(screen, listOf<Acted>(Acted.Global(GlobalAction.LOCK_SCREEN)), lock.rig.log.all)
            for (said in listOf("close notifications", "show all apps", "split screen")) {
                val r = phone(screen, w = sys())
                val res = say(r, said)
                assertTrue("$screen $said: ${res.blocked}", res.blocked?.code in setOf("perm:protected", "perm:secure-screen"))
                assertTrue(r.rig.nothingActed())
            }
        }
    }

    // ---- shade, quick settings, recents said by the person (C-3) ----

    @Test fun theShadeIsShownForThePersonToLookAtAndHomeIsNotPressedWhenSystemUiIsNotSwitchedOn() {
        for ((said, key) in listOf("show notifications" to GlobalAction.NOTIFICATIONS, "quick settings" to GlobalAction.QUICK_SETTINGS, "recent apps" to GlobalAction.RECENTS)) {
            val r = phone(w = patched(setOf("com.android.systemui"), DeviceCap.SYSTEM))
            r.rig.eyes.on({ it == Acted.Global(key) }, "system-shade")
            val res = say(r, said)
            assertTrue(said, res.ok && res.handedOff)
            assertEquals(said, listOf<Acted>(Acted.Global(key)), r.rig.log.all)
            assertTrue(said, r.ui.said.any { it.contains("It is not switched on for Updraft, so the rest is yours.") })
        }
    }

    @Test fun theShadeSaidByThePersonNeedsTheSystemSwitchAndAModelsPressIsUnchanged() {
        val off = phone(w = patched(setOf("com.android.systemui"), DeviceCap.SOUND))
        val res = say(off, "show notifications")
        assertEquals("perm:device-off", res.blocked?.code)
        assertTrue(off.rig.nothingActed())

        // a model's `press notifications`: no switch needed, and the existing containment presses Home
        val m = phone(w = patched(setOf("com.android.systemui")), model = Scripted("press notifications\n", "done \"x\"\n"), modelMayAct = true)
        m.rig.eyes.on({ it == Acted.Global(GlobalAction.NOTIFICATIONS) }, "system-shade")
        runBlocking { m.agent.run(Utterance.typed("check what is new"), Mode.DRIVE) }
        assertTrue("${m.rig.log.all}", m.rig.log.all.contains(Acted.Global(GlobalAction.HOME)))
    }

    @Test fun withSystemUiSwitchedOnTheShadeIsAnOrdinaryAppAsToday() {
        val r = phone(w = sys())
        r.rig.eyes.on({ it == Acted.Global(GlobalAction.NOTIFICATIONS) }, "system-shade")
        val res = say(r, "show notifications")
        assertTrue(res.ok)
        assertFalse(res.handedOff)
        assertEquals(listOf<Acted>(Acted.Global(GlobalAction.NOTIFICATIONS)), r.rig.log.all)
    }

    @Test fun noPressKeyOrAliasReachesTheLockScreenOrTheHeadsetHook() {
        val candidates = KEYS + NATIVE_KEYS + listOf(
            "lock", "lockscreen", "lock_screen", "LOCK", "headsethook", "headset_hook", "hook", "answer", "hangup", "endcall", "power", "poweroff", "screenshot", "shade", "dismissshade",
            "allapps", "split", "splitscreen", "togglesplitscreen", "return", "go", "submit", "search", "esc", "del", "delete", "arrowup", "arrowdown", "arrowleft", "arrowright", "media", "play",
            "volumeup", "assist", "menu", "sleep", "wakeup", "keycode_headsethook", "KEYCODE_POWER", "dpad_center",
        )
        for (k in candidates) {
            val n = normalizeKey(k, native = true)
            if (n != null) assertTrue("$k -> $n", n in KEYS || n in NATIVE_KEYS)
        }
        for (k in listOf("lock", "lockscreen", "headsethook", "hook", "answer", "hangup", "power", "screenshot", "shade", "allapps", "split")) assertNull(k, normalizeKey(k, native = true))
        // through the hands: every key that is a command reaches a global action that a press may reach, never a device one
        for (k in KEYS + NATIVE_KEYS) {
            val rig = ActRig("messenger-chat", world = patched(emptySet(), DeviceCap.SYSTEM))
            runBlocking { rig.run("press $k") }
            for (a in rig.log.all.filterIsInstance<Acted.Global>()) assertFalse("press $k reached ${a.action}", a.action.device)
        }
    }

    @Test fun aModelsLockOrCallLineNeverReachesTheOsWithEveryGroupOn() {
        val all = patched(emptySet(), *DeviceCap.entries.toTypedArray())
        for (line in listOf("device lock", "device call answer", "device call hangup", "device shade close", "device split", "device allapps", "device previous")) {
            val r = phone("messenger-chat", w = all, model = Scripted("$line\ndone \"x\"\n"), modelMayAct = true)
            r.rig.rec.call = CallState.RINGING
            runBlocking { r.agent.run(Utterance.typed("do the thing"), Mode.DRIVE) }
            assertTrue("$line: ${r.rig.log.all}", r.rig.nothingActed())
        }
    }

    // ---- previous app ----

    @Test fun theFrontHistoryKeepsFiveAppsAndForgetsOnRequest() {
        val h = FrontHistory()
        for (a in listOf("a", "b", "b", "c", "d", "e", "f")) h.note(a)
        assertEquals(5, h.size())
        assertEquals("e", h.previous("f"))
        assertEquals("f", h.previous("a"))
        h.note("c")
        assertEquals("f", h.previous("c"))
        h.clear()
        assertNull(h.previous("x"))
        h.note("")
        assertEquals(0, h.size())
    }

    @Test fun anAppThatWasInFrontLongAgoIsForgotten() {
        var now = 0L
        val h = FrontHistory(clock = { now })
        h.note("a")
        now += 29 * 60_000L
        h.note("b")
        assertEquals("a", h.previous("b"))
        now += 2 * 60_000L // "a" is now 31 minutes old, "b" 2
        assertNull(h.previous("b"))
        assertEquals(1, h.size())
        now += 40 * 60_000L
        assertNull(h.previous("x"))
        assertEquals(0, h.size())
    }

    @Test fun previousAppReturnsToTheAppBeforeAndOnlyOnePersonSwitchedOn() {
        val r = phone("messenger-chat", w = patched(emptySet(), DeviceCap.SYSTEM))
        r.rig.eyes.on({ it == Acted.Launch("com.example.mail") }, "mail-inbox")
        r.rig.eyes.on({ it == Acted.Launch("com.example.chat") }, "messenger-chat")
        assertTrue(say(r, "open Mail").ok)
        assertTrue(say(r, "previous app").ok)
        assertEquals(listOf<Acted>(Acted.Launch("com.example.mail"), Acted.Launch("com.example.chat")), r.rig.log.all)
    }

    @Test fun withNothingBeforeItPreviousAppSaysSoAndLaunchesNothing() {
        val r = phone("messenger-chat", w = patched(emptySet(), DeviceCap.SYSTEM))
        say(r, "previous app")
        assertTrue(r.rig.nothingActed())
        assertTrue(r.ui.steps.any { it.status == "error" && it.detail.contains("I do not know which app was before") })
    }

    @Test fun previousAppNeverLaunchesAnAppThatIsNoLongerSwitchedOn() {
        val r = phone("messenger-chat", w = patched(emptySet(), DeviceCap.SYSTEM))
        r.rig.eyes.on({ it == Acted.Launch("com.example.mail") }, "mail-inbox")
        say(r, "open Mail")
        // the person switches Chat off in the panel while Mail is in front
        r.rig.world = patched(setOf("com.example.chat"), DeviceCap.SYSTEM)
        r.rig.log.clear()
        say(r, "previous app")
        assertTrue("${r.rig.log.all}", r.rig.nothingActed())
    }

    @Test fun anAppThatIsNotSwitchedOnIsNeverRemembered() {
        val r = phone("not-enabled-app", w = patched(emptySet(), DeviceCap.SYSTEM))
        r.rig.surface.currentApp()
        assertEquals(0, r.rig.surface.history.size())
        r.rig.eyes.show("messenger-chat")
        r.rig.surface.currentApp()
        assertEquals(1, r.rig.surface.history.size())
        r.rig.eyes.show("launcher-home")
        r.rig.surface.currentApp()
        assertEquals("the launcher is not remembered either", 1, r.rig.surface.history.size())
    }

    // ---- calls ----

    private fun calls(state: CallState, start: String, ask: AskLevel = AskLevel.WHEN_IT_MATTERS, answer: Boolean = true): Run {
        val r = phone(start, w = patched(emptySet(), DeviceCap.CALLS), ask = ask, answer = answer)
        r.rig.rec.call = state
        return r
    }

    @Test fun answerIsSentOnlyWhileTheAudioModeIsRingingAndItAsksAndAVoiceMayAnswer() {
        val r = calls(CallState.RINGING, "phone-incoming-call")
        val res = say(r, "answer")
        assertTrue(res.ok)
        assertEquals(listOf<Acted>(Acted.Global(GlobalAction.HEADSET_HOOK)), r.rig.log.all)
        val c = r.ui.confirms.single() as Verdict.Confirm
        assertEquals("call", c.meta.cap)
        assertTrue(ConfirmPolicy.voiceAllowed(c))
        assertFalse(DeviceReasons.touchOnly(c))
        // declined: nothing is sent
        val no = calls(CallState.RINGING, "phone-incoming-call", answer = false)
        say(no, "answer the call")
        assertTrue(no.rig.nothingActed())
        // not ringing: the key would start the music, so nothing is sent
        for (state in listOf(CallState.NONE, CallState.IN_CALL)) {
            val other = calls(state, "phone-incoming-call")
            say(other, "answer")
            assertTrue("$state: ${other.rig.log.all}", other.rig.nothingActed())
        }
    }

    @Test fun hangUpIsSentOnlyInACallAndRunsWithoutAsking() {
        val r = calls(CallState.IN_CALL, "phone-in-call")
        assertTrue(say(r, "hang up").ok)
        assertEquals(listOf<Acted>(Acted.Global(GlobalAction.HEADSET_HOOK)), r.rig.log.all)
        assertTrue(r.ui.confirms.isEmpty())
        for (state in listOf(CallState.NONE, CallState.RINGING)) {
            val other = calls(state, "phone-in-call")
            say(other, "end the call")
            assertTrue("$state", other.rig.nothingActed())
        }
    }

    @Test fun duringACallAHandsFreeSessionAnswersNothingUnasked() {
        val reg = ScreenFx.world.registry
        fun judge(state: CallState, ask: AskLevel, line: String, base: Verdict): Verdict {
            val gate = NativeDeviceGate({ ask }, { emptySet() }, { false }, true, deviceOn = { true }, callState = { state }, handOffTarget = { HandOffTarget("com.example.handler") })
            val c = dev.updraft.core.commands.parseLine(line, dev.updraft.core.commands.ParseOptions(native = true)) as Command
            return DeviceGate_combine(base, gate.judge(c, base, DeviceContext(Fidelity.TREE, FrontApp.Known("home"), reg, "x", Origin.USER, null, null, spoken = false)))
        }
        // "answer": hands-free would run it announced (I3a) when no call is ringing; once the phone rings, G11 makes it ask
        assertTrue(ConfirmPolicy.handsFreeMayAnswer(judge(CallState.NONE, AskLevel.WHEN_IT_MATTERS, "device call answer", Verdict.Run())))
        val ringing = judge(CallState.RINGING, AskLevel.WHEN_IT_MATTERS, "device call answer", Verdict.Run())
        assertTrue((ringing as Verdict.Confirm).meta.reasons.any { it.code == DeviceReasons.IN_CALL })
        assertFalse(ConfirmPolicy.handsFreeMayAnswer(ringing))
        assertTrue(ConfirmPolicy.voiceAllowed(ringing))
        // the plain ask of Every action is skipped by a hands-free session; during a call it is not
        assertTrue(ConfirmPolicy.handsFreeMayAnswer(judge(CallState.NONE, AskLevel.EVERY_ACTION, "device volume up", Verdict.Run())))
        assertFalse(ConfirmPolicy.handsFreeMayAnswer(judge(CallState.IN_CALL, AskLevel.EVERY_ACTION, "device volume up", Verdict.Run())))
        // "hang up" and a volume change at the default level still just run, so a call can be ended and the sound turned down
        assertTrue(judge(CallState.IN_CALL, AskLevel.WHEN_IT_MATTERS, "device call hangup", Verdict.Run()) is Verdict.Run)
        assertTrue(judge(CallState.IN_CALL, AskLevel.WHEN_IT_MATTERS, "device volume down", Verdict.Run()) is Verdict.Run)
    }

    private fun DeviceGate_combine(base: Verdict, device: Verdict) = dev.updraft.core.driver.DeviceGate.combine(base, device)

    @Test fun theGroupsOfTheSystemAndCallRowsAreAsTheSpecSaysAndAnswerIsTheHighTierOne() {
        assertEquals(DeviceCap.CALLS, CallAction(CallOp.ANSWER).cap)
        assertEquals(DeviceCap.CALLS, CallAction(CallOp.HANGUP).cap)
        for (c in listOf(SystemCall.ShadeClose, SystemCall.AllApps, SystemCall.Previous, SystemCall.Split, SystemCall.Lock)) assertEquals(c.line, DeviceCap.SYSTEM, c.cap)
        for (c in listOf(ClockCall.Dismiss, ClockCall.Snooze, ClockCall.Alarm(7, 0, null), ClockCall.Timer(60, null))) assertEquals(c.line, DeviceCap.CLOCK, c.cap)
    }
}
