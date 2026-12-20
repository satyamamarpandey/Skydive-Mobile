package dev.updraft.android.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import dev.updraft.android.FakeCapturePort
import dev.updraft.android.FakeVoicePort
import dev.updraft.android.MemoryTextStore
import dev.updraft.android.Rig
import dev.updraft.android.model.Dest
import dev.updraft.android.ui.ComposeHarness.Companion.isInteractive
import dev.updraft.android.ui.ComposeHarness.Companion.label
import dev.updraft.core.capture.Capture
import dev.updraft.core.capture.CaptureKind
import dev.updraft.core.capture.RecordPhase
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A11: the wake-word setting is absent (not disabled) without a model. A12: the capture card on the home screen, its touches and what it offers. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = ComposeHarness.PHONE)
class CaptureWakeScreensTest {
    private fun rig(voice: FakeVoicePort? = FakeVoicePort(), capture: FakeCapturePort? = null): Rig =
        Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true}"""), voice = voice, capture = capture)
            .also { it.controller.scan(silent = true) }

    private fun open(r: Rig, dest: Dest? = null): ComposeHarness {
        dest?.let { r.controller.navigate(it) }
        return ComposeHarness { UpdraftApp(r.controller) }
    }

    // ---------- the wake-word setting ----------

    @Test fun withoutAModelThereIsNoWakeWordSettingAtAll() {
        val h = open(rig(), Dest.Settings)
        val labels = h.nodes().mapNotNull { it.label() } + h.texts()
        assertTrue("the voice section is there", labels.any { it.contains("Keep voice ready") })
        assertTrue("no wake word row, not even a disabled one", labels.none { it.contains("wake word", ignoreCase = true) })
    }

    @Test fun withAModelThereAreTwoSwitchesAndTheFirstNamesThePhrase() {
        val h = open(rig(FakeVoicePort().also { it.wake = true }), Dest.Settings)
        val sw = h.nodes().filter { it.config.contains(SemanticsProperties.ToggleableState) }.mapNotNull { it.label() }
        assertTrue(sw.toString(), sw.any { it.contains("Hey Updraft") })
        assertTrue(sw.any { it.contains("screen off") })
    }

    // ---------- the capture card ----------

    @Test fun thereIsNoCaptureCardWithoutACapturePort() {
        assertTrue(open(rig()).texts().none { it == "Screenshots and recordings" })
    }

    @Test fun theIdleCardOffersThreeRecordLengthsAndNothingElse() {
        val h = open(rig(capture = FakeCapturePort()))
        assertTrue(h.texts().any { it == "Screenshots and recordings" })
        for (n in listOf(10, 20, 30)) assertNotNull("record $n", h.find("Record $n seconds"))
        assertNull(h.find("Share", interactive = true))
        assertNull(h.find("Stop recording", interactive = true))
    }

    @Test fun aRecordButtonIsATouchThatMakesTheRequestOfThatLength() {
        val cap = FakeCapturePort()
        val h = open(rig(capture = cap))
        h.click("Record 20 seconds")
        assertEquals(20, cap.requests.single().seconds)
    }

    @Test fun whileRecordingTheCardShowsStopAndNoRecordButtons() {
        val cap = FakeCapturePort().also { it.phase = RecordPhase.RECORDING }
        val r = rig(capture = cap)
        cap.ui!!.changed()
        val h = open(r)
        assertNotNull(h.find("Stop recording"))
        assertNull(h.find("Record 10 seconds", interactive = true))
        h.click("Stop recording")
        assertEquals(1, cap.stops)
    }

    @Test fun aFinishedCaptureOffersShareAndDeleteAndNothingElse() {
        val cap = FakeCapturePort().also { it.made = Capture(CaptureKind.RECORDING, File("rec-1.mp4"), 0, null) }
        val r = rig(capture = cap)
        cap.ui!!.changed()
        val h = open(r)
        assertTrue(h.texts().any { it.startsWith("Your recording is ready") })
        h.click("Share")
        assertEquals(1, cap.shares)
        h.click("Delete")
        assertEquals(1, cap.deletes)
    }

    @Test fun everyControlOfTheCardIsLabelledWithARole() {
        val cap = FakeCapturePort().also { it.made = Capture(CaptureKind.SCREENSHOT, File("shot-1.png"), 0, null) }
        val r = rig(capture = cap)
        cap.ui!!.changed()
        val h = open(r)
        for (n in h.nodes().filter { it.isInteractive }) {
            assertNotNull("a control has no label: ${n.config}", n.label())
            assertTrue(n.label(), n.config.contains(SemanticsProperties.Role) || n.config.contains(SemanticsActions.SetText))
        }
        assertFalse(h.texts().any { it.startsWith("Your recording") })
        assertTrue(h.texts().any { it.startsWith("Your screenshot is ready") })
    }
}
