package dev.updraft.android.model

import dev.updraft.android.FakeCapturePort
import dev.updraft.android.FakeVoicePort
import dev.updraft.android.MemoryTextStore
import dev.updraft.android.Rig
import dev.updraft.core.capture.Capture
import dev.updraft.core.capture.CaptureKind
import dev.updraft.core.capture.RecordPhase
import dev.updraft.core.capture.RecordRequest
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A11 (the wake-word setting) and A12 (screenshots and recordings) as the screens' controller sees them. */
@OptIn(ExperimentalCoroutinesApi::class)
class CaptureAndWakeControllerTest {
    // ---------- the wake word ----------

    @Test fun withoutAVerifiedModelTheSettingIsNotAvailableAndATapChangesNothing() = runTest(UnconfinedTestDispatcher()) {
        val voice = FakeVoicePort()
        val rig = Rig(scope = this, voice = voice)
        assertFalse(rig.controller.wakeAvailable)
        rig.controller.setWakeWord(true)
        rig.controller.setWakeScreenOff(true)
        assertFalse(rig.controller.settings.wakeWord)
        assertFalse(rig.controller.settings.wakeScreenOff)
        assertEquals(0, voice.wakeChanges)
    }

    @Test fun withAModelTheSwitchesPersistAndTheRuntimeLooksAtThePolicyAgain() = runTest(UnconfinedTestDispatcher()) {
        val voice = FakeVoicePort().also { it.wake = true }
        val store = MemoryTextStore()
        val rig = Rig(scope = this, voice = voice, settingsStore = store)
        assertEquals("Hey Updraft", rig.controller.wakePhrase)
        rig.controller.setWakeWord(true)
        rig.controller.setWakeScreenOff(true)
        assertTrue(rig.controller.settings.wakeWord && rig.controller.settings.wakeScreenOff)
        assertEquals(2, voice.wakeChanges)
        assertTrue(store.read()!!.contains("\"wakeWord\":true"))
    }

    @Test fun theWakeWordIsOffByDefaultEvenWithAModel() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this, voice = FakeVoicePort().also { it.wake = true })
        assertFalse(rig.controller.settings.wakeWord)
        assertFalse(rig.controller.settings.wakeScreenOff)
    }

    // ---------- captures ----------

    @Test fun aRecordButtonPassesTheTouchRequestToThePortAndAFailureIsAnnounced() = runTest(UnconfinedTestDispatcher()) {
        val cap = FakeCapturePort()
        val rig = Rig(scope = this, capture = cap)
        rig.controller.record(RecordRequest.fromTouch(20))
        assertEquals(20, cap.requests.single().seconds)
        assertEquals("", rig.controller.announcement)
        cap.accept = false
        rig.controller.record(RecordRequest.fromTouch(10))
        assertEquals(rig.controller.t("n.capture.failed"), rig.controller.announcement)
    }

    @Test fun theCardFollowsThePortsPhaseAndWhatIsWaiting() = runTest(UnconfinedTestDispatcher()) {
        val cap = FakeCapturePort()
        val rig = Rig(scope = this, capture = cap)
        assertTrue(rig.controller.captureAvailable)
        assertEquals(RecordPhase.IDLE, rig.controller.capturePhase)
        cap.phase = RecordPhase.RECORDING
        cap.ui!!.changed()
        assertEquals(RecordPhase.RECORDING, rig.controller.capturePhase)
        cap.phase = RecordPhase.READY
        cap.made = Capture(CaptureKind.RECORDING, File("rec-1.mp4"), 0, null)
        cap.ui!!.changed()
        assertEquals(CaptureKind.RECORDING, rig.controller.capturePending)
        rig.controller.shareCapture()
        rig.controller.deleteCapture()
        rig.controller.stopRecording()
        assertEquals(listOf(1, 1, 1), listOf(cap.shares, cap.deletes, cap.stops))
        assertNull(cap.made)
    }

    @Test fun withoutACapturePortThereIsNoCardAndNothingHappens() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        assertFalse(rig.controller.captureAvailable)
        rig.controller.record(RecordRequest.fromTouch(5))
        rig.controller.shareCapture()
        assertNull(rig.controller.capturePending)
    }

    @Test fun closingTheControllerDetachesFromThePort() = runTest(UnconfinedTestDispatcher()) {
        val cap = FakeCapturePort()
        val rig = Rig(scope = this, capture = cap)
        rig.controller.close()
        assertNull(cap.ui)
    }
}
