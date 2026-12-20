package dev.updraft.android.model

import dev.updraft.android.FakeVoicePort
import dev.updraft.android.Rig
import dev.updraft.android.service.RunEvents
import dev.updraft.core.agent.Blocked
import dev.updraft.core.agent.Utterance
import dev.updraft.core.agent.UtteranceSource
import dev.updraft.core.voice.Availability
import dev.updraft.core.voice.SpeechError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A10, A14: the ask box and the microphone are the two ways a person's words start a run; both end in one `startRun` taking an [Utterance]. */
@OptIn(ExperimentalCoroutinesApi::class)
class AskAndMicTest {
    @Test fun sendStartsARunWithTheTypedWords() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        rig.controller.editAsk("open settings")
        assertTrue(rig.controller.submitAsk(Utterance.typed(rig.controller.askText.trim())))
        assertEquals(UtteranceSource.TYPED, rig.runs.single().source)
        assertEquals("open settings", rig.runs.single().text)
        assertEquals("", rig.controller.askText)
    }

    @Test fun anEmptyAskStartsNothing() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        assertFalse(rig.controller.submitAsk(Utterance.typed("")))
        assertTrue(rig.runs.isEmpty())
    }

    @Test fun aRunThatCouldNotStartSaysSoAndKeepsTheText() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this, runStarts = false)
        rig.controller.editAsk("go back")
        assertFalse(rig.controller.submitAsk(Utterance.typed("go back")))
        assertEquals(rig.controller.t("n.run.notStarted"), rig.controller.announcement)
        assertEquals("go back", rig.controller.askText)
    }

    @Test fun theAskTextIsBounded() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        rig.controller.editAsk("x".repeat(5000))
        assertEquals(AppController.ASK_MAX, rig.controller.askText.length)
    }

    @Test fun theMicrophoneAsksTheSystemWhenItIsNotAllowedYet() = runTest(UnconfinedTestDispatcher()) {
        val voice = FakeVoicePort(granted = false, next = MicOutcome.NEEDS_PERMISSION)
        val rig = Rig(scope = this, voice = voice)
        rig.controller.toggleMic()
        assertEquals(1, rig.actions.microphone)
    }

    @Test fun theMicrophoneStartsListeningThroughThePort() = runTest(UnconfinedTestDispatcher()) {
        val voice = FakeVoicePort()
        val rig = Rig(scope = this, voice = voice)
        rig.controller.toggleMic()
        assertEquals(1, voice.toggles)
        assertEquals(0, rig.actions.microphone)
    }

    @Test fun aRefusedServiceStartIsSaid() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this, voice = FakeVoicePort(next = MicOutcome.SERVICE_REFUSED))
        rig.controller.toggleMic()
        assertEquals(rig.controller.t("n.voice.notStarted"), rig.controller.announcement)
    }

    @Test fun thePartialResultShowsInTheAskBoxAndListeningFollowsTheEngine() = runTest(UnconfinedTestDispatcher()) {
        val voice = FakeVoicePort()
        val rig = Rig(scope = this, voice = voice)
        voice.ui!!.listening(true)
        assertTrue(rig.controller.listening)
        voice.ui!!.partial("open the cal")
        assertEquals("open the cal", rig.controller.askText)
        voice.ui!!.listening(false)
        assertFalse(rig.controller.listening)
    }

    @Test fun anUnavailableLanguageIsSaidAndNothingIsDownloaded() = runTest(UnconfinedTestDispatcher()) {
        val voice = FakeVoicePort()
        val rig = Rig(scope = this, voice = voice)
        voice.ui!!.unavailable("fr-FR", Availability.NEEDS_DOWNLOAD)
        assertTrue(rig.controller.announcement.contains("fr-FR"))
        assertEquals(0, rig.actions.accessibility + rig.actions.appInfo)
    }

    @Test fun aDeniedMicrophoneIsSaid() = runTest(UnconfinedTestDispatcher()) {
        val voice = FakeVoicePort()
        val rig = Rig(scope = this, voice = voice)
        voice.ui!!.failed(SpeechError.DENIED)
        assertEquals(rig.controller.t("n.voice.denied"), rig.controller.announcement)
        voice.ui!!.failed(SpeechError.OTHER)
        assertEquals(rig.controller.t("n.voice.error"), rig.controller.announcement)
    }

    @Test fun theSwitchNeedsTheMicrophonePermissionFirst() = runTest(UnconfinedTestDispatcher()) {
        val voice = FakeVoicePort(granted = false)
        val rig = Rig(scope = this, voice = voice)
        rig.controller.switchVoiceReady(true)
        assertEquals(1, rig.actions.microphone)
        assertTrue(voice.readyCalls.isEmpty())
    }

    @Test fun theSwitchTurnsVoiceOnAndOff() = runTest(UnconfinedTestDispatcher()) {
        val voice = FakeVoicePort()
        val rig = Rig(scope = this, voice = voice)
        rig.controller.switchVoiceReady(true)
        assertTrue(rig.controller.voiceReady)
        rig.controller.switchVoiceReady(false)
        assertFalse(rig.controller.voiceReady)
        assertEquals(listOf(true, false), voice.readyCalls)
    }

    @Test fun withNoVoiceInTheBuildTheControlsAreAbsent() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        assertFalse(rig.controller.voiceAvailable)
        rig.controller.toggleMic()
        rig.controller.switchVoiceReady(true)
    }

    @Test fun aRunAnswerAndABlockedCardReachTheScreen() = runTest(UnconfinedTestDispatcher()) {
        val events = RunEvents()
        val rig = Rig(scope = this, runEvents = events)
        events.each { it.answer("It is noon.") }
        assertEquals("It is noon.", rig.controller.answer)
        events.each { it.blocked(Blocked("com.example.chat", "send", "perm:cap", "Sending is off for Chat.")) }
        assertEquals("Sending is off for Chat.", rig.controller.blocked?.message)
        events.each { it.running(true) }
        assertTrue(rig.controller.running)
        events.each { it.running(false) }
        assertFalse(rig.controller.running)
    }

    @Test fun closingTheControllerStopsEventsReachingIt() = runTest(UnconfinedTestDispatcher()) {
        val events = RunEvents()
        val voice = FakeVoicePort()
        val rig = Rig(scope = this, runEvents = events, voice = voice)
        rig.controller.close()
        events.each { it.answer("late") }
        assertEquals("", rig.controller.answer)
        assertNull(voice.ui)
    }

    @Test fun theControllerOffersAModelSourceThatIsNullWithoutConsent() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        assertEquals(1, rig.modelSources.size)
        assertNull(rig.modelSources.single().invoke())
    }

    @Test fun diagnosticsCarryTheVoiceLanguageAndNoText() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val d = rig.controller.diagnostics("1", "full").toMap()
        assertNotNull(d["voiceLang"])
        assertNotNull(d["voiceEngine"])
        assertFalse(d.values.any { it.contains("open settings") })
    }
}
