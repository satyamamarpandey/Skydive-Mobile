package dev.updraft.android.service

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.UpdraftAccessibilityService
import dev.updraft.android.UpdraftApplication
import dev.updraft.core.agent.Utterance
import dev.updraft.core.settings.Settings
import dev.updraft.core.settings.SettingsSanitizer
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Reading the screen aloud and dictation on the real service host (docs/PHONE-COVERAGE-SPEC.md 5.6 and 5.9, phases C6c and C8). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReadAndDictationHostTest {
    private val container get() = (ApplicationProvider.getApplicationContext<Application>() as UpdraftApplication).container

    private fun agree() {
        File(ApplicationProvider.getApplicationContext<UpdraftApplication>().filesDir, "settings.json")
            .writeText(SettingsSanitizer.encode(Settings().copy(disclosureVersion = dev.updraft.android.model.DISCLOSURE_VERSION), null)!!)
    }

    private fun code(path: String): String = File("src/main/kotlin/dev/updraft/android/$path").readText().lines().map { it.trim() }.filter { !it.startsWith("*") && !it.startsWith("/*") && !it.startsWith("//") }.joinToString("\n")

    @Test fun noDictationIsOpenOnAFreshServiceAndSayingStartWithNothingInFrontOpensNone() {
        agree()
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        val until = System.nanoTime() + 5_000_000_000L
        while (container.worldFeed.world == null && System.nanoTime() < until) Thread.sleep(5)
        val host = container.host!!
        assertFalse(host.dictating())
        host.start(Utterance.spoken("start dictation"))
        val t = System.nanoTime() + 8_000_000_000L
        while (host.running() && System.nanoTime() < t) Thread.sleep(5)
        assertFalse("no field to dictate into", host.dictating())
        assertFalse(container.voice.let { true } && host.dictating())
        c.destroy()
    }

    @Test fun theHostKeepsTheServiceRunningWhileADictationIsOpenAndLetsGoWithTheKillSwitches() {
        val host = code("service/ServiceHost.kt")
        assertTrue(host.contains("val on = runActive || labels.open || liveOn || dictationOn"))
        assertTrue("a touch ends it (the pause path)", host.contains("if (runActive || labels.open || dictationOn) return true"))
        assertTrue("going dormant clears it", host.contains("dictationOn = false; syncState()"))
        assertTrue("the clock ends it after the silence", host.contains("activeSession?.agent?.dictationTick()"))
        assertTrue("a locked or sleeping screen ends it", host.contains("activeSession?.agent?.endDictation()"))
    }

    @Test fun theScreenReadAloudIsSpokenOnTheRequestAndOnlyWhenReadIsAllowed() {
        val host = code("service/ServiceHost.kt")
        val read = host.substringAfter("speakScreen = { text, more ->").substringBefore("onDictation =")
        assertTrue(read.contains("container.voice.speakScreen(text, readAllowed())"))
        assertFalse("the person asked for it: it does not wait for the speak-replies switch", read.contains("speakReplies"))
        assertTrue(read.contains("n.read.more"))
        val rt = code("voice/VoiceRuntime.kt")
        assertTrue(rt.contains("fun speakScreen(text: String, readAllowed: Boolean)"))
        assertTrue(rt.contains("speaker.speak(SpokenText.screen(text), readAllowed)"))
    }

    @Test fun theVoiceCodeIsToldAboutDictationFromTheHost() {
        assertTrue(code("voice/VoiceRuntime.kt").contains("override fun dictating(): Boolean = container.host?.dictating() == true"))
        assertTrue(code("service/ServiceHost.kt").contains("override fun dictating(): Boolean = dictationOn"))
    }

    @Test fun theOneStringTheReadPathAnnouncesIsInTheCatalog() {
        val en = File("../../shared/data/native-locales/en.json").readText()
        assertTrue(en.contains("\"n.read.more\""))
        assertEquals(1, Regex("\"n.read.more\"").findAll(en).count())
        assertNotNull(container)
    }
}
