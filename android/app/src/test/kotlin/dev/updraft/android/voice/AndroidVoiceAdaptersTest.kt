package dev.updraft.android.voice

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.service.RunEvents
import dev.updraft.android.service.RunListener
import dev.updraft.android.service.RunUi
import dev.updraft.core.agent.Blocked
import dev.updraft.core.agent.RunResult
import dev.updraft.core.voice.Availability
import dev.updraft.core.voice.Earcon
import dev.updraft.core.voice.EngineId
import dev.updraft.core.voice.SinkKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The thin Android adapters behind the voice interfaces, and the run UI that connects a run to the screens and to speech. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidVoiceAdaptersTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    @Test fun theOnDeviceEngineIsMarkedAsNotUsingTheNetworkAndTheOtherAsUsingIt() {
        val on = PlatformSpeechEngine(context, onDevice = true)
        val net = PlatformSpeechEngine(context, onDevice = false)
        assertEquals(EngineId.PLATFORM_ON_DEVICE, on.id)
        assertFalse(on.usesNetwork)
        assertEquals(EngineId.PLATFORM_NETWORK, net.id)
        assertTrue(net.usesNetwork)
    }

    @Test fun theNetworkEngineNeverHandsOverTheHubsAudio() {
        assertNull(PlatformSpeechEngine(context, onDevice = false).frameSink())
    }

    @Test fun theOnDeviceEngineHandsOverThroughARecogniserSinkOnApi33AndLater() {
        val s = PlatformSpeechEngine(context, onDevice = true).frameSink()
        assertNotNull(s)
        assertEquals(SinkKind.RECOGNISER, s!!.kind)
    }

    @Test fun aLanguageThatWasNeverCheckedIsUnknownNotInstalled() {
        val a = PlatformSpeechEngine(context, onDevice = true).availability("fr-FR")
        assertTrue(a == Availability.UNKNOWN || a == Availability.UNSUPPORTED)
    }

    @Test fun earconsPlayEveryToneWithoutAFile() {
        val e = AndroidEarcons()
        for (x in Earcon.entries) e.play(x)
        e.release()
    }

    @Test fun theAudioSourceRefusesWithoutThePermission() {
        val src = AndroidAudioSource(context)
        org.robolectric.Shadows.shadowOf(context).denyPermissions(android.Manifest.permission.RECORD_AUDIO)
        assertFalse(src.open(dev.updraft.core.voice.MicSource.VOICE_RECOGNITION))
        assertEquals(-1, src.read(ShortArray(10)))
        src.close()
    }

    @Test fun theSentenceSplitterUsesIcuAndKeepsTheOrder() {
        val parts = AndroidSentences.split("One. Two! Three?", java.util.Locale.ENGLISH)
        assertEquals(listOf("One.", "Two!", "Three?"), parts)
    }

    // ---------- the run UI ----------

    @Test fun aSayGoesToTheScreensAndIsOfferedToSpeech() {
        val events = RunEvents()
        val said = ArrayList<String>()
        val heard = ArrayList<String>()
        events.add(object : RunListener { override fun say(text: String) { heard.add(text) } })
        RunUi(events) { said.add(it) }.say("Opened the calendar.")
        assertEquals(listOf("Opened the calendar."), heard)
        assertEquals(listOf("Opened the calendar."), said)
    }

    @Test fun anAnswerAndAnErrorGoToTheScreensButAreNotSpoken() {
        val events = RunEvents()
        val said = ArrayList<String>()
        val log = ArrayList<String>()
        events.add(object : RunListener {
            override fun answer(text: String) { log.add("a:$text") }
            override fun error(message: String) { log.add("e:$message") }
            override fun blocked(b: Blocked) { log.add("b:${b.code}") }
        })
        val ui = RunUi(events) { said.add(it) }
        ui.answer("It is noon.")
        ui.error("boom")
        ui.blocked(Blocked("app", "send", "perm:send", "Off"), RunResult())
        assertEquals(listOf("a:It is noon.", "e:boom", "b:perm:send"), log)
        assertTrue(said.isEmpty())
    }

    @Test fun aListenerThatThrowsDoesNotStopTheOthers() {
        val events = RunEvents()
        var got = 0
        events.add(object : RunListener { override fun answer(text: String) { throw IllegalStateException("screen gone") } })
        events.add(object : RunListener { override fun answer(text: String) { got++ } })
        RunUi(events) {}.answer("x")
        assertEquals(1, got)
    }

    @Test fun aRemovedListenerHearsNothingMore() {
        val events = RunEvents()
        var got = 0
        val l = object : RunListener { override fun answer(text: String) { got++ } }
        events.add(l); events.add(l)
        events.each { it.answer("x") }
        events.remove(l)
        events.each { it.answer("x") }
        assertEquals(1, got)
    }
}
