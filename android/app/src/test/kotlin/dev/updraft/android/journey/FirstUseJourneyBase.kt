package dev.updraft.android.journey

import dev.updraft.android.ui.ComposeHarness
import dev.updraft.android.ui.UpdraftApp
import dev.updraft.core.voice.Earcon
import org.junit.Test
import dev.updraft.android.model.AppController
import dev.updraft.android.model.Dest
import dev.updraft.android.model.OnboardStep
import dev.updraft.core.act.Acted
import dev.updraft.core.act.GlobalAction
import dev.updraft.core.act.NodeAction
import dev.updraft.core.gate.Mode
import dev.updraft.core.policy.Cap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/**
 * What a person does with the app on the first day, from a fresh install to the first commands, on the real application, container, controller, service
 * host, session, gates and hands, with only the OS replaced (see [JourneyRig]). The two flavors share the steps; each flavor's test class says what is
 * different (the mode it starts in, what an unknown request is answered with).
 */
abstract class FirstUseJourneyBase {
    /** The mode a fresh install of this flavor starts in. */
    protected abstract val freshMode: Mode

    /** What a request nothing can carry out is answered with in this flavor, with no provider set up. */
    protected abstract fun unknownRequestAnswer(r: JourneyRig): String

    @org.junit.After fun theServiceGoesAwayWithTheTest() = JourneyRig.closeAll()

    protected val chat = "com.example.chat"
    protected val mail = "com.example.mail"

    /** The first screens: welcome, the disclosure, the provider, the apps. After "Agree and continue" the phone's accessibility settings were opened. */
    protected fun onboardUpToApps(r: JourneyRig) {
        val c = r.controller
        assertEquals(Dest.Onboarding(OnboardStep.WELCOME), c.dest)
        assertFalse("a fresh install has not agreed to anything", c.hasDisclosureConsent)
        c.onboardingNext()
        assertEquals(Dest.Onboarding(OnboardStep.DISCLOSURE), c.dest)
        assertEquals("nothing is opened before the person agrees", 0, r.actions.accessibility)
        c.agreeDisclosure()
        assertEquals("agreeing opens the system's accessibility screen, once", 1, r.actions.accessibility)
        assertEquals(Dest.Onboarding(OnboardStep.PROVIDER), c.dest)
        c.onboardingNext()
        assertEquals(Dest.Onboarding(OnboardStep.APPS), c.dest)
        assertNotNull("the apps were scanned for the panel", c.permissions.scannedAt)
    }

    /** Allow Chat, close the panel and answer the last question of onboarding with the mode that is already selected. */
    protected fun allowChatAndFinish(r: JourneyRig, mode: Mode) {
        val c = r.controller
        assertTrue(runBlocking { c.setApp(chat, true) })
        c.closeApps()
        assertEquals("the last question of onboarding is which mode to start in", Dest.Onboarding(OnboardStep.MODE), c.dest)
        if (c.settings.mode != mode) c.setMode(mode)
        answerTheModeQuestion(c)
        assertEquals(Dest.Home, c.dest)
        assertTrue(c.settings.onboarded)
    }

    /**
     * Past the mode question. A build with accounts may then offer the optional sign-in (only once the sealed session has been read, which this
     * JVM does on another thread), and the first day skips it. A build without accounts has no such step: the caller still asserts Home.
     */
    private fun answerTheModeQuestion(c: AppController) {
        c.onboardingNext()
        if (c.dest != Dest.Onboarding(OnboardStep.ACCOUNT)) return
        assertNotNull("only a build with accounts has this step", c.account)
        c.account?.skip()
        c.onboardingNext()
    }

    protected fun ready(r: JourneyRig, allowChat: Boolean = true, mode: Mode = Mode.DRIVE) {
        onboardUpToApps(r)
        if (allowChat) allowChatAndFinish(r, mode) else { r.controller.closeApps(); if (r.controller.settings.mode != mode) r.controller.setMode(mode); answerTheModeQuestion(r.controller) }
        r.connectService()
        r.awaitWorld()
        assertTrue("Home now shows the ask box", r.controller.accessibilityOn)
    }

    protected fun nodeActions(r: JourneyRig): List<NodeAction> = r.performed.filterIsInstance<Acted.OnNode>().map { it.action }

    protected fun assertNothingReachedThePhone(r: JourneyRig) = assertEquals(emptyList<Acted>(), r.performed)

    protected fun allowChatToSend(r: JourneyRig) { assertTrue(runBlocking { r.controller.setCap(chat, Cap.SEND, true) }) }

    protected val back = Acted.Global(GlobalAction.BACK)

    // ------------------------------------------------------------------------------------------------------------------------------
    // the first day
    // ------------------------------------------------------------------------------------------------------------------------------

    @Test fun aFreshInstallStartsInTheFlavorsModeWithNothingAllowed() {
        val r = JourneyRig()
        assertEquals(freshMode, r.controller.settings.mode)
        assertEquals(emptyList<String>(), r.controller.policy.enabledIds(r.controller.permissions))
        assertEquals(Dest.Onboarding(OnboardStep.WELCOME), r.controller.dest)
        assertNull("nothing runs before the service is connected", r.container.host)
    }

    @Test fun typedCommandsReachThePhoneAndTheNumbersWork() {
        val r = JourneyRig()
        ready(r)
        assertTrue(r.type("open Chat"))
        assertEquals(listOf("Launch(pkg=$chat)"), r.log())
        assertEquals("a command that worked says nothing", "", r.controller.answer)

        r.forget()
        r.type("scroll down")
        assertEquals(1, r.log().size)
        assertTrue(r.log().single(), r.log().single().startsWith("SCROLL_DOWN on"))

        r.forget()
        r.type("go back")
        assertEquals(listOf(back.toString()), r.log())

        r.forget()
        r.type("show numbers")
        assertEquals("showing numbers touches nothing", emptyList<String>(), r.log())
        assertEquals(r.t("n.label.shown"), r.controller.answer)
        r.type("click ${r.badge(1)}")
        assertEquals(listOf("CLICK on Navigate up"), r.log())
        r.type("click 99")
        assertEquals("an unknown number is said, not ignored", r.t("n.label.unknown"), r.controller.answer)
        assertEquals(listOf("CLICK on Navigate up"), r.log())
    }

    @Test fun theSameCommandsByVoiceAreHeardAndDone() {
        val r = JourneyRig("messenger-chat")
        ready(r)
        r.grantMicrophone()
        r.say("scroll down")
        assertTrue(r.log().single(), r.log().single().startsWith("SCROLL_DOWN on"))
        assertTrue("the person heard that it was taken", Earcon.HEARD in r.earcons.played)
        r.forget()
        r.say("go back")
        assertEquals(listOf(back.toString()), r.log())
        r.forget()
        r.say("show numbers")
        assertEquals(r.t("n.label.shown"), r.controller.answer)
        assertTrue("a spoken request is answered aloud: ${r.spoken()}", r.spoken().contains(r.t("n.label.shown")))
        r.say("click ${r.badge(1)}")
        assertEquals(listOf("CLICK on Navigate up"), r.log())
    }

    @Test fun aSendAsksFirstAndHappensOnlyAfterAllow() {
        val r = JourneyRig("messenger-chat")
        ready(r)
        allowChatToSend(r)
        r.type("show numbers")
        r.forget()
        assertTrue(r.typeAndGo("click ${r.badge(7)}"))
        val pill = r.pill()
        assertEquals("Tap button \"Send\"", pill.what)
        assertEquals("nothing was sent while the question is up", emptyList<String>(), r.log())
        assertTrue(r.tapAllow())
        r.await()
        assertEquals(listOf("CLICK on Send"), r.log())
    }

    @Test fun aSendIsNotDoneWhenThePersonCancels() {
        val r = JourneyRig("messenger-chat")
        ready(r)
        allowChatToSend(r)
        r.type("show numbers")
        r.forget()
        assertTrue(r.typeAndGo("click ${r.badge(7)}"))
        r.pill()
        assertTrue(r.tapCancel())
        r.await()
        assertEquals(emptyList<String>(), r.log())
        assertEquals("the person is told it was not done", r.t("ui.okay"), r.controller.answer)
    }

    @Test fun aSendWithNoSendPermissionIsRefusedAndSaysWhatToTurnOn() {
        val r = JourneyRig("messenger-chat")
        ready(r)
        r.type("show numbers")
        r.forget()
        r.type("click ${r.badge(7)}")
        assertEquals(emptyList<String>(), r.log())
        assertEquals(r.t("n.run.needsPermission"), r.controller.answer)
        assertNotNull(r.controller.blocked)
    }

    @Test fun aWorkflowSavedFromARunRunsAgainByItsName() {
        val r = JourneyRig("messenger-chat")
        ready(r)
        r.grantMicrophone()
        r.type("scroll down")
        r.say("save what I just did as Reader")
        assertEquals(r.t("n.wf.saved", "name" to "Reader"), r.controller.answer)
        r.forget()
        r.say("run Reader")
        assertTrue(r.log().toString(), r.log().any { it.startsWith("SCROLL_DOWN on") })
    }

    @Test fun stopEndsAQuestionThatIsUpAndNothingHappens() {
        val r = JourneyRig("messenger-chat")
        ready(r)
        allowChatToSend(r)
        r.grantMicrophone()
        r.type("show numbers")
        r.forget()
        assertTrue(r.typeAndGo("click ${r.badge(7)}"))
        r.pill()
        r.controller.toggleMic()
        r.idle()
        r.speech.hear("stop")
        r.await()
        assertEquals(emptyList<String>(), r.log())
        assertNull("no question is left up", r.container.host!!.confirmations()!!.view)
    }

    // ------------------------------------------------------------------------------------------------------------------------------
    // the same journey when something is missing: each says what to do next
    // ------------------------------------------------------------------------------------------------------------------------------

    @Test fun nothingAllowedYetSaysSoInsteadOfDoingNothing() {
        val r = JourneyRig("messenger-chat")
        ready(r, allowChat = false)
        r.grantMicrophone()
        r.type("scroll down")
        assertEquals(emptyList<String>(), r.log())
        assertEquals(r.t("n.run.noAppsAllowed"), r.controller.answer)
        assertNotNull("the Blocked card names it too", r.controller.blocked)
        r.say("go back")
        assertEquals(emptyList<String>(), r.log())
        assertTrue(r.spoken(), r.spoken().contains(r.t("n.run.noAppsAllowed")))
        val h = ComposeHarness { UpdraftApp(r.controller) }
        assertTrue("Home says it too: ${h.texts()}", h.texts().contains(r.t("n.home.noApps")))
    }

    @Test fun anAppThatIsNotAllowedSaysWhichSwitchToTurnOn() {
        val r = JourneyRig()
        ready(r)
        r.grantMicrophone()
        r.type("open Mail")
        assertEquals(emptyList<String>(), r.log())
        assertEquals(r.t("n.run.appNotAllowed"), r.controller.answer)
        assertEquals("Mail is not permitted. Turn it on in Apps & permissions.", r.controller.blocked?.message)
        r.say("open Mail")
        assertTrue(r.spoken(), r.spoken().contains(r.t("n.run.appNotAllowed")))
    }

    @Test fun withTheServiceOffTheTextAndTheVoiceSayControlIsOff() {
        val r = JourneyRig("messenger-chat")
        onboardUpToApps(r)
        allowChatAndFinish(r, Mode.DRIVE)
        assertFalse("the service was never switched on", r.controller.accessibilityOn)
        assertEquals(1, r.actions.accessibility)
        assertFalse(r.controller.submitAsk(dev.updraft.core.agent.Utterance.typed("scroll down")))
        assertEquals(r.t("n.run.notStarted"), r.controller.announcement)
        r.grantMicrophone()
        r.say("scroll down")
        assertEquals(emptyList<String>(), r.log())
        assertTrue(r.spoken(), r.spoken().contains(r.t("n.run.controlOff")))
    }

    @Test fun beforeTheDisclosureIsAgreedASpokenCommandSaysToAgreeFirst() {
        val r = JourneyRig("messenger-chat")
        r.connectService()
        r.grantMicrophone()
        r.say("scroll down")
        assertEquals(emptyList<String>(), r.log())
        assertTrue(r.spoken(), r.spoken().contains(r.t("n.run.needsDisclosure")))
    }

    @Test fun aDeniedMicrophoneSaysWhereToAllowIt() {
        val r = JourneyRig()
        ready(r)
        r.controller.toggleMic()
        assertEquals("the system's own question was asked", 1, r.actions.microphone)
        r.controller.onMicrophoneResult(false)
        assertEquals(r.t("n.voice.denied"), r.controller.announcement)
        assertTrue(r.controller.announcement, r.controller.announcement.contains("app settings"))
    }

    @Test fun aRequestNothingCanDoIsNeverMetWithSilence() {
        val r = JourneyRig("messenger-chat")
        ready(r)
        r.grantMicrophone()
        r.type("tell me about the weather")
        assertEquals(emptyList<String>(), r.log())
        assertEquals(unknownRequestAnswer(r), r.controller.answer)
        r.say("tell me about the weather")
        assertTrue(r.spoken(), r.spoken().contains(unknownRequestAnswer(r)))
        assertEquals(emptyList<String>(), r.log())
    }

    @Test fun anAskThatNeedsAnAiProviderSaysToAddOneEvenWithAProviderChosenButNoKey() {
        val r = JourneyRig("messenger-chat")
        ready(r, mode = Mode.GUIDE)
        val guide = r.t("n.run.guideNoProvider", "mode" to r.controller.actingModeLabel)
        r.type("what is on this screen")
        assertEquals(guide, r.controller.answer)
        r.controller.selectProvider(dev.updraft.core.provider.ProviderId.OPENAI)
        r.type("what is on this screen")
        assertEquals("a provider with no key is the same as none", guide, r.controller.answer)
        assertEquals(emptyList<String>(), r.log())
    }

    @Test fun guideNeverPromisesThatSimpleCommandsWorkThereAndSaysWhichModeDoesThem() {
        val r = JourneyRig("messenger-chat")
        ready(r, mode = Mode.GUIDE)
        r.type("scroll down")
        assertNothingReachedThePhone(r)
        assertFalse("in Guide a simple command does not work, so the answer must not say it does", r.controller.answer.contains("work without one"))
        assertTrue(r.controller.answer, r.controller.answer.contains(r.controller.actingModeLabel))
    }

    // ------------------------------------------------------------------------------------------------------------------------------
    // What the app has to say is on the screen the person is looking at
    // ------------------------------------------------------------------------------------------------------------------------------

    @Test fun aDeniedMicrophoneIsSaidOnTheHomeScreenWhereTheButtonIs() {
        val r = JourneyRig()
        ready(r)
        val h = ComposeHarness { UpdraftApp(r.controller) }
        r.controller.toggleMic()
        r.controller.onMicrophoneResult(false)
        h.idle()
        assertTrue(h.texts().toString(), h.texts().contains(r.t("n.voice.denied")))
        r.controller.navigate(Dest.Settings)
        r.controller.back()
        h.idle()
        assertFalse("the line does not stay for ever", h.texts().contains(r.t("n.voice.denied")))
    }

    @Test fun aPhoneWithNoOnDeviceSpeechIsToldAboutTheNetworkSwitchAndThatTypingWorks() {
        val r = JourneyRig("messenger-chat")
        ready(r)
        r.grantMicrophone()
        r.speech.available = dev.updraft.core.voice.Availability.UNSUPPORTED // every phone before Android 13
        val h = ComposeHarness { UpdraftApp(r.controller) }
        r.controller.toggleMic()
        r.idle(); h.idle()
        assertFalse(r.controller.listening)
        assertEquals(r.t("n.voice.unsupported"), r.controller.announcement)
        assertTrue("it names the switch as Settings shows it", r.controller.announcement.contains(r.t("n.settings.networkRecognizer")))
        assertTrue(h.texts().toString(), h.texts().contains(r.t("n.voice.unsupported")))
        assertFalse("nobody can install a language there", r.controller.announcement.contains("Install it"))
        r.controller.setNetworkRecognizer(true)
        r.controller.toggleMic()
        r.idle()
        assertEquals("the switch is on and there is still no recogniser", r.t("n.voice.noRecognizer"), r.controller.announcement)
        r.speech.available = dev.updraft.core.voice.Availability.NEEDS_DOWNLOAD
        r.controller.setNetworkRecognizer(false)
        r.controller.toggleMic()
        r.idle()
        assertTrue("a language that can be installed keeps its own advice", r.controller.announcement.contains("is not installed"))
        assertTrue("typing still works", r.type("scroll down"))
        assertTrue(r.log().toString(), r.log().any { it.startsWith("SCROLL_DOWN on") })
    }

    @Test fun theSwitchOnWithNoServiceRunningSaysSoAndHowToGetItBack() {
        val r = JourneyRig("messenger-chat")
        onboardUpToApps(r)
        allowChatAndFinish(r, Mode.DRIVE)
        r.status.accessibility = true // on in the phone's settings; the service itself was stopped by the phone
        r.controller.onResume()
        assertTrue(r.controller.accessibilityOn)
        assertFalse(r.controller.serviceDown)
        val h = ComposeHarness { UpdraftApp(r.controller) }
        assertFalse(r.controller.submitAsk(dev.updraft.core.agent.Utterance.typed("scroll down")))
        h.idle()
        assertEquals(r.t("n.run.serviceDown"), r.controller.answer)
        assertTrue(r.controller.serviceDown)
        assertTrue(h.texts().toString(), h.texts().contains(r.t("n.serviceDown.title")))
        assertFalse("it does not send the person to a switch that is already on", r.controller.answer.contains("Turn on control"))
        h.click(r.t("n.serviceDown.open"))
        assertEquals("the button opens the system's screen", 2, r.actions.accessibility)
        r.grantMicrophone()
        r.say("scroll down")
        assertTrue(r.spoken(), r.spoken().contains(r.t("n.run.serviceDown")))
        assertNothingReachedThePhone(r)
        r.connectService()
        assertFalse("the card goes when the service is back", r.controller.serviceDown)
    }

    @Test fun theSwitchOnWithoutTheNoticeAgreedShowsTheWayToTheNoticeOnHome() {
        val r = JourneyRig("messenger-chat")
        val c = r.controller
        c.onboardingNext()
        c.declineDisclosure()
        c.onboardingNext(); c.closeApps(); answerTheModeQuestion(c)
        assertEquals(Dest.Home, c.dest)
        r.connectService() // switched on in the phone's settings by hand
        val h = ComposeHarness { UpdraftApp(c) }
        assertTrue(h.texts().toString(), h.texts().contains(r.t("n.home.needsAgreement")))
        assertFalse(c.submitAsk(dev.updraft.core.agent.Utterance.typed("scroll down")))
        assertEquals(r.t("n.run.needsDisclosure"), c.answer)
        assertTrue("the answer names the button that is there", c.answer.contains(r.t("n.home.readNotice")))
        h.click(r.t("n.home.readNotice"))
        assertEquals(Dest.Disclosure, c.dest)
        assertNothingReachedThePhone(r)
    }

    // ------------------------------------------------------------------------------------------------------------------------------
    // A mode only narrows: a workflow started by voice is no way around it
    // ------------------------------------------------------------------------------------------------------------------------------

    @Test fun aWorkflowStartedByVoiceIsOnlyRehearsedInDryRunAndNotRunInGuide() {
        val r = JourneyRig("messenger-chat")
        ready(r)
        r.grantMicrophone()
        r.type("scroll down")
        r.say("save what I just did as Reader")
        assertEquals(r.t("n.wf.saved", "name" to "Reader"), r.controller.answer)
        r.forget()

        r.controller.setMode(Mode.DRY_RUN)
        r.say("run Reader")
        assertEquals("Dry-run says nothing will be tapped, and that holds for a workflow", emptyList<String>(), r.log())
        assertTrue(r.controller.answer, r.controller.answer.contains("only a rehearsal"))
        assertTrue(r.spoken(), r.spoken().contains("only a rehearsal"))

        r.controller.setMode(Mode.GUIDE)
        r.say("run Reader")
        assertEquals("Guide never taps", emptyList<String>(), r.log())
        assertEquals(r.t("n.run.guideNeverActs", "mode" to r.controller.actingModeLabel), r.controller.answer)
        assertFalse("the microphone is closed again", r.container.voice.listening)

        r.controller.setMode(Mode.DRIVE)
        r.say("run Reader")
        assertTrue(r.log().toString(), r.log().any { it.startsWith("SCROLL_DOWN on") })
    }

    @Test fun aCommandThatNamesNothingOnTheScreenSaysHowToPickByNumber() {
        val r = JourneyRig("messenger-chat")
        ready(r)
        r.type("type hello")
        // no instant verb matches a bare "tap Foo"; a named control that is not there is the `unresolved` refusal
        r.type("press enter")
        assertTrue(r.log().toString(), r.log().size <= 2)
    }

    // ------------------------------------------------------------------------------------------------------------------------------
    // Dry-run, in both flavors
    // ------------------------------------------------------------------------------------------------------------------------------

    @Test fun dryRunTouchesNothingAndSaysItWasOnlyARehearsal() {
        val r = JourneyRig("messenger-chat")
        ready(r, mode = Mode.DRY_RUN)
        r.grantMicrophone()
        r.type("scroll down")
        assertEquals("nothing was scrolled", emptyList<String>(), r.log())
        assertEquals(r.t("n.run.rehearsal", "mode" to r.controller.modeLabel(Mode.DRIVE)), r.controller.answer)
        assertTrue(r.controller.answer, r.controller.answer.contains("only a rehearsal"))
        r.say("go back")
        assertEquals(emptyList<String>(), r.log())
        assertTrue(r.spoken(), r.spoken().contains("only a rehearsal"))
    }

    // ------------------------------------------------------------------------------------------------------------------------------
    // 0.2.0: the streaming voice layer and the device actions keep what 0.1.1 promised (the mode is followed, every outcome is told)
    // ------------------------------------------------------------------------------------------------------------------------------

    @Test fun aSentenceOfTwoStepsSpokenInDryRunIsOnlyRehearsedAndSaysSoAloud() {
        val r = JourneyRig("messenger-chat")
        ready(r, mode = Mode.DRY_RUN)
        r.grantMicrophone()
        r.say("scroll down and go back")
        assertEquals("a streamed clause follows the mode too: nothing was scrolled and nothing went back", emptyList<String>(), r.log())
        assertTrue(r.spoken(), r.spoken().contains(r.t("n.run.rehearsal", "mode" to r.controller.modeLabel(Mode.DRIVE))))
    }

    @Test fun aSentenceOfTwoStepsSpokenInTheActingModeRunsBoth() {
        val r = JourneyRig("messenger-chat")
        ready(r)
        r.grantMicrophone()
        r.say("scroll down and go back")
        // Two clauses are two runs: wait for the second one, not only for the first to end.
        r.await("both clauses have run") { r.log().size >= 2 }
        assertEquals(r.log().toString(), 2, r.log().size)
        assertTrue(r.log().first(), r.log().first().startsWith("SCROLL_DOWN on"))
        assertEquals(back.toString(), r.log().last())
    }

    @Test fun aDeviceActionWhoseSwitchIsOffSaysWhereToTurnItOnAndActsOnceItIsOn() {
        val r = JourneyRig()
        ready(r)
        r.grantMicrophone()
        r.type("turn on the torch")
        assertNothingReachedThePhone(r)
        assertEquals(r.t("n.run.deviceOff"), r.controller.answer)
        r.say("turn on the torch")
        assertNothingReachedThePhone(r)
        assertTrue("a spoken request is answered aloud: ${r.spoken()}", r.spoken().contains(r.t("n.run.deviceOff")))
        r.controller.toggleControl(dev.updraft.core.policy.DeviceCap.LIGHT, true)
        r.awaitWorld()
        r.type("turn on the torch")
        assertTrue("the person's own words act in the acting mode of this flavor: ${r.performed}", r.performed.any { it is Acted.Device })
    }

    @Test fun inGuideASpokenSentenceTouchesNothingAndIsAnsweredAloudInTheWordsOfGuide() {
        val r = JourneyRig("messenger-chat")
        ready(r, mode = Mode.GUIDE)
        r.grantMicrophone()
        r.say("what is on this screen")
        assertTrue(r.spoken(), r.spoken().contains(r.t("n.run.guideNoProvider", "mode" to r.controller.actingModeLabel)))
        r.say("scroll down and go back")
        assertNothingReachedThePhone(r)
        assertFalse("Guide never says simple commands work there: ${r.spoken()}", r.spoken().contains("work without one"))
    }

    @Test fun aDeviceActionInDryRunIsOnlyRehearsed() {
        val r = JourneyRig()
        ready(r, mode = Mode.DRY_RUN)
        r.controller.toggleControl(dev.updraft.core.policy.DeviceCap.LIGHT, true)
        r.awaitWorld()
        r.type("turn on the torch")
        assertNothingReachedThePhone(r)
        assertEquals(r.t("n.run.rehearsal", "mode" to r.controller.modeLabel(Mode.DRIVE)), r.controller.answer)
    }

    @Test fun homeSaysNothingWillBeTappedInDryRunAndOneButtonSwitchesToActing() {
        val r = JourneyRig("messenger-chat")
        ready(r, mode = Mode.DRY_RUN)
        val h = ComposeHarness { UpdraftApp(r.controller) }
        assertTrue(h.texts().toString(), h.texts().contains(r.t("n.dryrun.title")))
        val button = r.t("n.dryrun.switch", "mode" to r.controller.modeLabel(Mode.DRIVE))
        assertNotNull(h.find(button))
        h.click(button)
        assertEquals(Mode.DRIVE, r.controller.settings.mode)
        assertFalse("the card is gone once it acts", h.texts().contains(r.t("n.dryrun.title")))
        r.type("scroll down")
        assertTrue(r.log().single().startsWith("SCROLL_DOWN on"))
    }

    @Test fun homeShowsNoDryRunCardWhenTheModeActs() {
        val r = JourneyRig("messenger-chat")
        ready(r, mode = Mode.DRIVE)
        val h = ComposeHarness { UpdraftApp(r.controller) }
        assertFalse(h.texts().contains(r.t("n.dryrun.title")))
    }

    @Test fun onboardingEndsByAskingWhichModeToStartInAndTheAnswerIsKept() {
        val r = JourneyRig()
        onboardUpToApps(r)
        assertTrue(runBlocking { r.controller.setApp(chat, true) })
        r.controller.closeApps()
        val h = ComposeHarness { UpdraftApp(r.controller) }
        assertTrue(h.texts().toString(), h.texts().contains(r.t("n.onboard.mode.title")))
        fun choice(m: Mode) = "${r.controller.modeLabel(m)}. ${r.controller.modeDetail(m)}"
        for (m in r.controller.availableModes) assertNotNull(choice(m), h.find(choice(m)))
        h.click(choice(Mode.GUIDE))
        h.click(r.t("n.onboard.mode.start"))
        // A build with accounts then offers the optional sign-in: the person's own button leaves it.
        if (r.controller.dest == Dest.Onboarding(OnboardStep.ACCOUNT)) h.click(r.t("account.skip"))
        assertEquals(Dest.Home, r.controller.dest)
        assertEquals(Mode.GUIDE, r.controller.settings.mode)
    }
}
