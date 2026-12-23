package dev.updraft.android.model

import dev.updraft.android.Rig
import dev.updraft.core.settings.Settings
import dev.updraft.core.settings.SettingsSanitizer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The three settings of the real-time voice layer: on by default (owner decision), each one switch, saved at once, a garbage value never turns anything off or on by accident. */
@OptIn(ExperimentalCoroutinesApi::class)
class StreamSettingsTest {
    @Test fun streamingAndEarlyOpenAreOnByDefaultAndTheToneIsOff() = runTest(UnconfinedTestDispatcher()) {
        val s = Rig(scope = this).controller.settings
        assertTrue(s.streamVoice)
        assertTrue(s.earlyOpen)
        assertFalse(s.streamTone)
    }

    @Test fun eachSwitchIsSavedAtOnceAndReadBackByANewController() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        c.setStreamVoice(false); c.setEarlyOpen(false); c.setStreamTone(true)
        val s = Rig(scope = this, settingsStore = rig.settingsStore).controller.settings
        assertFalse(s.streamVoice)
        assertFalse(s.earlyOpen)
        assertTrue(s.streamTone)
    }

    @Test fun theSanitiserKeepsABooleanAndIgnoresAnythingElse() {
        fun load(json: String) = SettingsSanitizer.sanitize(Json.parseToJsonElement(json))
        val off = load("""{"streamVoice":false,"earlyOpen":false,"streamTone":true}""")
        assertFalse(off.streamVoice); assertFalse(off.earlyOpen); assertTrue(off.streamTone)
        val junk = load("""{"streamVoice":"no","earlyOpen":0,"streamTone":"yes"}""")
        assertTrue(junk.streamVoice); assertTrue(junk.earlyOpen); assertFalse(junk.streamTone)
        val none = load("""{}""")
        assertEquals(Settings().streamVoice, none.streamVoice)
        assertEquals(Settings().earlyOpen, none.earlyOpen)
    }

    @Test fun theSettingsTravelThroughTheFile() {
        val s = Settings(streamVoice = false, earlyOpen = false, streamTone = true)
        val back = SettingsSanitizer.sanitize(s.toJson())
        assertEquals(s.streamVoice, back.streamVoice); assertEquals(s.earlyOpen, back.earlyOpen); assertEquals(s.streamTone, back.streamTone)
    }
}
