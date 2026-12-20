package dev.updraft.core.voice

import dev.updraft.core.agent.UtteranceSource
import dev.updraft.core.confirm.ConfirmationController
import dev.updraft.core.confirm.ConfirmationController.VoiceResult
import dev.updraft.core.confirm.PillFx
import dev.updraft.core.confirm.RecordingSink
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The voice path end to end with every port a fake: engine, microphone, speech, earcons, the run side. */
class VoiceControllerTest {
    // ---------- start ----------

    @Test fun theMicStartsOnTheDeviceEngineAndTheHubFeedsIt() {
        val r = VoiceRig()
        assertEquals(StartOutcome.STARTED, r.listen())
        assertEquals(1, r.engine.starts)
        assertEquals(listOf("en-US"), r.engine.tags)
        assertTrue(r.hub.opened)
        assertEquals(listOf(SinkKind.RECOGNISER), r.hub.sinkKinds)
        assertTrue(r.controller.listening)
        assertEquals(listOf(Earcon.LISTENING), r.earcons.played)
        assertEquals(listOf(true), r.ui.listeningStates)
    }

    @Test fun aRecogniserThatRecordsForItselfGetsTheMicrophoneReleased() {
        val r = VoiceRig(engine = FakeEngine(sink = null))
        r.hub.open()
        r.listen()
        assertFalse(r.hub.opened)
        assertTrue(r.hub.sinkKinds.isEmpty())
    }

    @Test fun theSlowerPathIsTimedAsListenOwnMic() {
        val r = VoiceRig(engine = FakeEngine(sink = null))
        r.controller.start(ListenOrigin.ASK_MIC)
        r.clock.now += 300
        r.engine.ready()
        assertEquals(300L, r.perf.list().single { it.stage == VoiceStage.LISTEN_OWN_MIC }.ms)
    }

    @Test fun theTimeFromTheMicToListeningIsRecorded() {
        val r = VoiceRig()
        r.controller.start(ListenOrigin.ASK_MIC)
        r.clock.now += 70
        r.engine.ready()
        assertEquals(70L, r.perf.list().single { it.stage == VoiceStage.MIC_TO_LISTENING }.ms)
    }

    @Test fun aMicThatCannotBeOpenedIsReportedAndNothingStarts() {
        val r = VoiceRig(hubSource = ScriptSource(canOpen = false))
        assertEquals(StartOutcome.NO_MICROPHONE, r.controller.start(ListenOrigin.ASK_MIC))
        assertEquals(0, r.engine.starts)
        assertEquals(listOf(SpeechError.DENIED), r.ui.failures)
        assertEquals(listOf(Earcon.FAILED), r.earcons.played)
    }

    @Test fun aSecondStartWhileListeningDoesNothing() {
        val r = VoiceRig()
        r.listen()
        assertEquals(StartOutcome.ALREADY, r.controller.start(ListenOrigin.ASK_MIC))
        assertEquals(1, r.engine.starts)
    }

    @Test fun aLanguageThatIsNotInstalledIsNotDownloadedAndNothingListens() {
        val r = VoiceRig(engine = FakeEngine(available = Availability.NEEDS_DOWNLOAD))
        assertEquals(StartOutcome.LANGUAGE_UNAVAILABLE, r.controller.start(ListenOrigin.ASK_MIC))
        assertEquals(listOf("en-US"), r.ui.unavailable)
        assertEquals(0, r.engine.starts)
        assertFalse(r.hub.opened)
        assertTrue(r.perf.list().isEmpty())
    }

    @Test fun theNetworkRecogniserIsUsedOnlyWhenItsSwitchIsOn() {
        val net = FakeEngine(id = EngineId.PLATFORM_NETWORK, usesNetwork = true)
        val off = VoiceRig(engine = FakeEngine(available = Availability.UNSUPPORTED), network = net)
        assertEquals(StartOutcome.LANGUAGE_UNAVAILABLE, off.controller.start(ListenOrigin.ASK_MIC))
        assertEquals(0, net.starts)
        val net2 = FakeEngine(id = EngineId.PLATFORM_NETWORK, usesNetwork = true)
        val on = VoiceRig(engine = FakeEngine(available = Availability.UNSUPPORTED), network = net2, settings = VoiceSettings("en-US", listOf("en-US"), networkOn = true))
        assertEquals(StartOutcome.STARTED, on.controller.start(ListenOrigin.ASK_MIC))
        assertEquals(1, net2.starts)
    }

    @Test fun thePreRollGoesOnlyToAWakeWordStart() {
        val pre = CountingSink(SinkKind.RECOGNISER)
        val r = VoiceRig(engine = FakeEngine(sink = pre))
        r.hub.open(); r.hubSource.feed(3); repeat(3) { r.hub.step() }
        r.controller.start(ListenOrigin.WAKE_WORD)
        assertEquals(3, pre.frames.size)
        val pre2 = CountingSink(SinkKind.RECOGNISER)
        val r2 = VoiceRig(engine = FakeEngine(sink = pre2))
        r2.hub.open(); r2.hubSource.feed(3); repeat(3) { r2.hub.step() }
        r2.controller.start(ListenOrigin.PILL_MIC)
        assertEquals(0, pre2.frames.size)
    }

    @Test fun startingTheMicCutsSpeechOff() {
        val r = VoiceRig()
        r.speak()
        r.listen()
        assertEquals(BargeIn.MIC, r.speaker.lastBarge)
        assertFalse(r.speaker.speaking())
    }

    // ---------- results become runs ----------

    @Test fun aFinalResultStartsARunAsTheSpokenWordsOfThePerson() {
        val r = VoiceRig()
        r.listen()
        r.engine.final("open the calendar")
        val u = r.targets.runs.single()
        assertEquals("open the calendar", u.text)
        assertEquals(UtteranceSource.VOICE, u.source)
    }

    @Test fun theEndOfSpeechToActionHandOverIsRecorded() {
        val r = VoiceRig()
        r.listen()
        r.engine.final("open the calendar")
        assertTrue(r.perf.list().any { it.stage == VoiceStage.END_OF_SPEECH_TO_FIRST_ACTION_INSTANT })
    }

    @Test fun anAskMicListensForOneUtteranceThenCloses() {
        val r = VoiceRig()
        r.listen(ListenOrigin.ASK_MIC)
        r.targets.running = false
        r.engine.final("what time is it")
        r.controller.onRunEnded()
        assertFalse(r.controller.listening)
        assertFalse(r.hub.opened)
        assertEquals(listOf(true, false), r.ui.listeningStates)
    }

    @Test fun aRunStartedByVoiceKeepsTheMicrophoneOnForTheStopWordUntilItEnds() {
        val r = VoiceRig()
        r.listen(ListenOrigin.ASK_MIC)
        r.engine.final("open the calendar")
        assertTrue(r.controller.listening)
        assertEquals(2, r.engine.starts) // listening again, for stop
        r.controller.onRunEnded()
        assertFalse(r.controller.listening)
    }

    @Test fun thePillMicListensUntilSwitchedOff() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.engine.final("open the calendar")
        r.controller.onRunEnded()
        assertTrue(r.controller.listening)
        r.engine.final("go back")
        assertEquals(2, r.targets.runs.size)
        r.controller.stopListening()
        assertFalse(r.controller.listening)
    }

    @Test fun anEmptyResultStartsNothing() {
        val r = VoiceRig()
        r.listen()
        r.engine.final("   ")
        assertTrue(r.targets.runs.isEmpty())
    }

    @Test fun partialsAreShownInTheAskBox() {
        val r = VoiceRig()
        r.listen()
        r.engine.partial("open the")
        r.engine.partial("open the cal")
        assertEquals(listOf("open the", "open the cal"), r.ui.partials)
    }

    @Test fun aRunThatCouldNotStartPlaysTheFailedSound() {
        val r = VoiceRig()
        r.targets.canStart = false
        r.listen()
        r.engine.final("open the calendar")
        assertTrue(Earcon.FAILED in r.earcons.played)
    }

    @Test fun whileARunIsOnOtherUtterancesAreDroppedNotQueued() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.targets.running = true
        r.engine.final("open the calendar")
        assertTrue(r.targets.runs.isEmpty())
    }

    // ---------- early instant matching ----------

    @Test fun scrollRunsOnThePartialWithoutWaitingForTheEnd() {
        val r = VoiceRig()
        r.listen()
        r.engine.partial("scroll down")
        assertEquals("scroll down", r.targets.runs.single().text)
        assertTrue(r.engine.cancels >= 1)
        assertTrue(r.perf.list().any { it.stage == VoiceStage.EARLY_DECISION_TO_ACTION })
    }

    @Test fun theLaterFinalOfAnEarlyCommandDoesNotRunItTwice() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.engine.partial("scroll down")
        r.targets.running = true
        r.engine.final("scroll down")
        assertEquals(1, r.targets.runs.size)
    }

    @Test fun goBackWaitsForItsPartialToSettleThenRuns() {
        val r = VoiceRig()
        r.listen()
        r.engine.partial("go back")
        assertTrue(r.targets.runs.isEmpty())
        r.clock.now += 100; r.controller.tick()
        assertTrue(r.targets.runs.isEmpty())
        r.clock.now += 60; r.controller.tick()
        assertEquals("go back", r.targets.runs.single().text)
    }

    @Test fun aPartialThatGrowsBeforeTheHoldIsNotRunEarly() {
        val r = VoiceRig()
        r.listen()
        r.engine.partial("go back")
        r.clock.now += 100
        r.engine.partial("go back to the mail app and reply")
        r.clock.now += 200; r.controller.tick()
        assertTrue(r.targets.runs.none { it.text == "go back" })
    }

    @Test fun anEarlyCommandIsNotRunWhileUpdraftSpeaks() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.speak()
        r.engine.partial("scroll down")
        assertTrue(r.targets.runs.isEmpty())
    }

    @Test fun confirmNumberIsNeverRunEarly() {
        val r = VoiceRig()
        r.listen()
        r.engine.partial("confirm 4")
        r.clock.now += 300; r.controller.tick()
        assertTrue(r.targets.runs.isEmpty())
    }

    @Test fun theStableTextRuleEndsAnUtteranceTheRecogniserDoesNotFinish() {
        val r = VoiceRig()
        r.listen()
        r.engine.partial("open the calendar")
        r.clock.now += 349; r.controller.tick()
        assertTrue(r.targets.runs.isEmpty())
        r.clock.now += 1; r.controller.tick()
        assertEquals("open the calendar", r.targets.runs.single().text)
    }

    @Test fun theStableRuleIsAdjustable() {
        val r = VoiceRig(settings = VoiceSettings("en-US", listOf("en-US"), stableMs = 600))
        r.listen()
        r.engine.partial("open the calendar")
        r.clock.now += 599; r.controller.tick()
        assertTrue(r.targets.runs.isEmpty())
        r.clock.now += 1; r.controller.tick()
        assertEquals(1, r.targets.runs.size)
    }

    // ---------- stop and cancel by voice ----------

    @Test fun aSpokenStopStopsTheRunOnThePartial() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.targets.running = true
        r.engine.partial("stop")
        assertEquals(1, r.targets.stops)
        assertFalse(r.targets.running)
    }

    @Test fun aSpokenStopCutsSpeechOffAndStopsTheRun() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.targets.running = true
        r.speak()
        r.engine.partial("stop")
        assertEquals(BargeIn.STOP_WORD, r.speaker.lastBarge)
        assertEquals(1, r.targets.stops)
    }

    @Test fun aSpokenStopWorksInEveryLanguageOfTheSettings() {
        val r = VoiceRig(settings = VoiceSettings("de-DE", listOf("de-DE")))
        r.listen(ListenOrigin.PILL_MIC)
        r.engine.partial("stopp")
        assertEquals(1, r.targets.stops)
    }

    @Test fun aSpokenCancelDuringAConfirmationAnswersNo() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.targets.pending = true
        r.targets.running = true
        r.engine.partial("cancel")
        assertEquals(1, r.targets.cancels)
        assertEquals(0, r.targets.stops)
    }

    @Test fun aSpokenCancelAndNoAreHonouredWhileUpdraftSpeaksItsOwnPrompt() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.targets.pending = true
        r.speak()
        r.engine.partial("no")
        assertEquals(1, r.targets.cancels)
    }

    @Test fun aSpokenCancelWithNothingPendingEndsARunThatIsGoing() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.targets.running = true
        r.engine.final("cancel")
        assertEquals(1, r.targets.stops)
    }

    @Test fun aSpokenCancelWithNothingGoingDoesNothing() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.engine.final("cancel")
        assertEquals(0, r.targets.stops)
        assertEquals(0, r.targets.cancels)
        assertTrue(r.targets.runs.isEmpty())
    }

    @Test fun stopAndCancelNeverStartARun() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.engine.final("stop"); r.engine.final("cancel"); r.engine.final("no")
        assertTrue(r.targets.runs.isEmpty())
    }

    // ---------- own speech discard ----------

    @Test fun whatTheRecogniserHearsWhileUpdraftSpeaksIsDiscarded() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.speak()
        r.engine.final("open the calendar")
        assertTrue(r.targets.runs.isEmpty())
        assertEquals(1, r.controller.discarded)
    }

    @Test fun aConfirmNumberHeardWhileSpeakingIsNotGivenToThePill() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.targets.pending = true
        r.speak("Say confirm 47 to continue")
        r.engine.final("confirm 47")
        assertTrue(r.targets.confirmed.isEmpty())
    }

    @Test fun afterTheTailTheNextResultIsTheirs() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.speak("One.")
        r.tts.doneAll()
        r.engine.final("open the calendar")
        assertTrue(r.targets.runs.isEmpty())
        r.clock.now += Speaker.TAIL_MS
        r.controller.tick() // the recognition that overlapped the speech is thrown away; the next one is the person's
        r.engine.ready()
        r.engine.final("open the calendar")
        assertEquals(1, r.targets.runs.size)
    }

    @Test fun aConfirmNumberIsPassedToThePillWhenNothingSpeaks() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.targets.pending = true
        r.engine.final("confirm 47")
        assertEquals(listOf("confirm 47"), r.targets.confirmed)
        assertTrue(r.targets.runs.isEmpty())
    }

    @Test fun theHubSwitchesToTheEchoCancellingSourceWhileSpeaking() {
        val r = VoiceRig()
        r.listen()
        r.controller.onSpeaking(true)
        assertEquals(MicSource.VOICE_COMMUNICATION, r.hub.micSource)
        r.controller.onSpeaking(false)
        assertEquals(MicSource.VOICE_RECOGNITION, r.hub.micSource)
    }

    // ---------- errors ----------

    @Test fun noMatchEndsAnAskMicQuietly() {
        val r = VoiceRig()
        r.listen()
        r.engine.error(SpeechError.NO_MATCH)
        assertFalse(r.controller.listening)
        assertTrue(r.ui.failures.isEmpty())
        assertEquals(Earcon.CLOSED, r.earcons.played.last())
    }

    @Test fun aPillMicListensAgainAfterNoMatch() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.engine.error(SpeechError.NO_MATCH)
        assertTrue(r.controller.listening)
        assertEquals(2, r.engine.starts)
    }

    @Test fun repeatedSilenceEventuallyClosesThePillMic() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        repeat(VoiceController.MAX_QUIET_RESTARTS + 1) { r.engine.error(SpeechError.TIMEOUT) }
        assertFalse(r.controller.listening)
    }

    @Test fun aRealErrorIsReportedAndClosesTheMicrophone() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.engine.error(SpeechError.DENIED)
        assertEquals(listOf(SpeechError.DENIED), r.ui.failures)
        assertFalse(r.hub.opened)
        assertEquals(Earcon.FAILED, r.earcons.played.last())
    }

    @Test fun stopListeningClosesEverythingAndCancelsTheEngine() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.controller.stopListening()
        assertFalse(r.hub.opened)
        assertTrue(r.hub.sinkKinds.isEmpty())
        assertTrue(r.engine.cancels >= 1)
        assertEquals(listOf(true, false), r.ui.listeningStates)
    }

    @Test fun finishAsksTheEngineForItsFinalResult() {
        val r = VoiceRig()
        r.listen()
        r.controller.finish()
        assertEquals(1, r.engine.finishes)
    }

    @Test fun resultsAfterListeningEndedAreIgnored() {
        val r = VoiceRig()
        r.listen()
        r.controller.stopListening()
        r.engine.final("open the calendar")
        assertTrue(r.targets.runs.isEmpty())
    }

    @Test fun noAudioReachesAnySinkWhenTheMicIsClosed() {
        val r = VoiceRig()
        r.listen()
        r.controller.stopListening()
        r.hubSource.feed(3)
        assertFalse(r.hub.step())
    }

    @Test fun aRecogniserThatRefusesTheHubsAudioMakesTheHubLetGoAndListensWithItsOwnMic() {
        val eng = FakeEngine()
        val r = VoiceRig(engine = eng)
        r.listen()
        assertTrue(r.hub.opened)
        eng.sink = null // the engine now records for itself
        eng.error(SpeechError.AUDIO_SOURCE)
        assertFalse(r.hub.opened)
        assertTrue(r.hub.sinkKinds.isEmpty())
        assertEquals(2, eng.starts)
        assertTrue(r.ui.failures.isEmpty())
        eng.ready()
        assertTrue(r.controller.listening)
        assertTrue(r.perf.list().any { it.stage == VoiceStage.LISTEN_OWN_MIC })
    }

    @Test fun anAudioSourceErrorFromAnEngineThatStillUsesTheHubIsAnOrdinaryFailure() {
        val r = VoiceRig()
        r.listen()
        r.engine.error(SpeechError.AUDIO_SOURCE)
        assertFalse(r.controller.listening)
        assertEquals(listOf(SpeechError.AUDIO_SOURCE), r.ui.failures)
    }

    @Test fun theSecondListeningDoesNotPlayTheListeningSoundAgain() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.engine.final("go back")
        r.engine.ready()
        assertEquals(1, r.earcons.played.count { it == Earcon.LISTENING })
    }

    @Test fun whatWasHandledIsNotReplayedToTheNextRecognition() {
        val pre = CountingSink(SinkKind.RECOGNISER)
        val r = VoiceRig(engine = FakeEngine(sink = pre))
        r.listen(ListenOrigin.PILL_MIC)
        r.hubSource.feed(4); repeat(4) { r.hub.step() }
        val before = pre.frames.size
        r.engine.final("go back")
        r.hubSource.feed(1); r.hub.step()
        assertEquals(before + 1, pre.frames.size) // one new frame, no pre-roll replay of the four old ones
    }

    @Test fun theStableRuleDoesNotFireAfterTheRecogniserEndedTheUtterance() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.engine.partial("open the calendar")
        r.engine.final("open the calendar")
        r.clock.now += 1000; r.controller.tick()
        assertEquals(1, r.targets.runs.size)
    }

    // ---------- with the real confirmation controller ----------

    @OptIn(ExperimentalCoroutinesApi::class)
    private class Pill(val confirm: ConfirmationController, var running: Boolean = true) : VoiceTargets {
        val runs = ArrayList<String>()
        override fun running() = running
        override fun confirmationPending() = confirm.view != null
        override fun confirmVoice(text: String, langs: List<String>?) = confirm.voice(text, langs)
        override fun cancelConfirmation() = confirm.cancel(dev.updraft.core.confirm.CancelCause.USER)
        override fun stop() { confirm.cancel(dev.updraft.core.confirm.CancelCause.STOP); running = false }
        override fun startRun(u: dev.updraft.core.agent.Utterance): Boolean { runs.add(u.text); return true }
    }

    private fun realPill(rig: VoiceRig, number: Int = 47, speaking: () -> Boolean = { false }): Pill =
        Pill(ConfirmationController(RecordingSink(), { true }, clock = { rig.clock.now }, random = { _, _ -> number }, speaking = speaking))

    private fun controllerFor(rig: VoiceRig, t: VoiceTargets) = VoiceController(rig.engine, null, rig.hub, rig.speaker, rig.earcons, rig.perf, t, rig.early, { rig.settings }, rig.ui, rig.clock)

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun aSpokenCancelAnswersNoToTheRealPillAndTheActionIsNotAllowed() = runTest {
        val rig = VoiceRig()
        val pill = realPill(rig)
        val vc = controllerFor(rig, pill)
        vc.start(ListenOrigin.PILL_MIC); rig.engine.ready()
        val answer = async(start = CoroutineStart.UNDISPATCHED) { pill.confirm.ask(PillFx.cmd("tap #1", PillFx.sendButton), PillFx.confirm("label:send", cap = "send"), PillFx.sendButton, PillFx.info) }
        rig.clock.now += 900
        rig.engine.partial("cancel")
        assertFalse(answer.await())
        assertEquals(dev.updraft.core.confirm.CancelCause.USER, pill.confirm.lastCause)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun aSpokenCancelAnswersNoEvenWhenThePillIsTouchOnly() = runTest {
        val rig = VoiceRig()
        val pill = realPill(rig)
        val vc = controllerFor(rig, pill)
        vc.start(ListenOrigin.PILL_MIC); rig.engine.ready()
        val answer = async(start = CoroutineStart.UNDISPATCHED) { pill.confirm.ask(PillFx.cmd("tap #1", PillFx.sendButton), PillFx.confirm("label:pay", cap = "pay"), PillFx.sendButton, PillFx.info) }
        assertNull(pill.confirm.view!!.voiceNumber) // payments are touch only
        rig.engine.final("no")
        assertFalse(answer.await())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun aSpokenStopCompletesTheRealPillWithNoAndStopsTheRun() = runTest {
        val rig = VoiceRig()
        val pill = realPill(rig)
        val vc = controllerFor(rig, pill)
        vc.start(ListenOrigin.PILL_MIC); rig.engine.ready()
        val answer = async(start = CoroutineStart.UNDISPATCHED) { pill.confirm.ask(PillFx.cmd("tap #1", PillFx.sendButton), PillFx.confirm("label:send", cap = "send"), PillFx.sendButton, PillFx.info) }
        rig.engine.partial("stop")
        assertFalse(answer.await())
        assertFalse(pill.running)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun theRightNumberAllowsAndIsDiscardedWhileTheRealPillIsBeingSpoken() = runTest {
        val rig = VoiceRig()
        val pill = realPill(rig, 47) { rig.speaker.speaking() }
        val vc = controllerFor(rig, pill)
        vc.start(ListenOrigin.PILL_MIC); rig.engine.ready()
        val answer = async(start = CoroutineStart.UNDISPATCHED) { pill.confirm.ask(PillFx.cmd("tap #1", PillFx.sendButton), PillFx.confirm("label:send", cap = "send"), PillFx.sendButton, PillFx.info) }
        rig.clock.now += 900
        rig.speak("Say confirm 47 to send")
        rig.engine.final("confirm 47")
        assertTrue(pill.confirm.view != null) // its own voice cannot answer the question
        rig.tts.doneAll(); rig.clock.now += Speaker.TAIL_MS
        vc.tick(); rig.engine.ready() // a recognition that overlapped the speech is not the person's; a clean one starts after the tail
        rig.engine.final("confirm 47")
        assertTrue(answer.await())
        assertEquals(VoiceResult.NONE, pill.confirm.voice("confirm 47"))
    }
}
