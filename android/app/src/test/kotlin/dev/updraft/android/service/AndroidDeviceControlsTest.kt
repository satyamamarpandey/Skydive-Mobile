package dev.updraft.android.service

import android.hardware.camera2.CameraAccessException
import android.media.AudioManager
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import dev.updraft.core.device.AudioStream
import dev.updraft.core.device.CallState
import dev.updraft.core.device.MediaKey
import dev.updraft.core.device.VolumeChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** `AndroidDeviceControls` (docs/PHONE-COVERAGE-SPEC.md 5.3, phase C3): each action is exactly the documented call with the documented arguments. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 37])
class AndroidDeviceControlsTest {
    /** Writes down each call. [volumes] and [max] are the state of the streams. */
    private class FakeAudio : AudioApi {
        val calls = ArrayList<String>()
        var fixed = false
        var mode = AudioManager.MODE_NORMAL
        var denied = false
        val volumes = mutableMapOf(AudioManager.STREAM_MUSIC to 9, AudioManager.STREAM_RING to 4, AudioManager.STREAM_ALARM to 5)
        val max = mutableMapOf(AudioManager.STREAM_MUSIC to 15, AudioManager.STREAM_RING to 7, AudioManager.STREAM_ALARM to 7)
        val keys = ArrayList<Pair<Int, Int>>()
        override fun isVolumeFixed() = fixed
        override fun volume(stream: Int) = volumes.getValue(stream)
        override fun maxVolume(stream: Int) = max.getValue(stream)
        override fun adjust(stream: Int, direction: Int, flags: Int) { if (denied) throw SecurityException("no"); calls.add("adjust $stream $direction $flags") }
        override fun set(stream: Int, index: Int, flags: Int) { if (denied) throw SecurityException("no"); calls.add("set $stream $index $flags") }
        override fun dispatchKey(event: KeyEvent) { keys.add(event.action to event.keyCode); calls.add("key ${event.action} ${event.keyCode}") }
        override fun mode() = mode
    }

    private class FakeTorch(var id: String? = "0", var busy: Boolean = false, var denied: Boolean = false) : TorchApi {
        val calls = ArrayList<String>()
        override fun flashCameraId() = id
        override fun setTorchMode(id: String, on: Boolean) {
            if (busy) throw CameraAccessException(CameraAccessException.CAMERA_IN_USE)
            if (denied) throw SecurityException("no")
            calls.add("torch $id $on")
        }
    }

    private val show = AudioManager.FLAG_SHOW_UI
    private fun controls(a: FakeAudio = FakeAudio(), t: FakeTorch = FakeTorch()) = Triple(AndroidDeviceControls(a, t), a, t)

    @Test fun musicVolumeUpAndDownAreTheDocumentedAdjustCallWithTheUiFlag() {
        val (c, a, _) = controls()
        assertTrue(c.volume(AudioStream.MUSIC, VolumeChange.Up(1)).ok)
        assertTrue(c.volume(AudioStream.MUSIC, VolumeChange.Down(3)).ok)
        assertEquals(
            listOf("adjust ${AudioManager.STREAM_MUSIC} ${AudioManager.ADJUST_RAISE} $show") +
                List(3) { "adjust ${AudioManager.STREAM_MUSIC} ${AudioManager.ADJUST_LOWER} $show" },
            a.calls,
        )
    }

    @Test fun musicVolumeToALevelIsSetStreamVolumeOfThatPercentOfTheRange() {
        val (c, a, _) = controls()
        c.volume(AudioStream.MUSIC, VolumeChange.Set(40))
        c.volume(AudioStream.MUSIC, VolumeChange.Set(0))
        c.volume(AudioStream.MUSIC, VolumeChange.Set(100))
        assertEquals(listOf("set ${AudioManager.STREAM_MUSIC} 6 $show", "set ${AudioManager.STREAM_MUSIC} 0 $show", "set ${AudioManager.STREAM_MUSIC} 15 $show"), a.calls)
    }

    @Test fun muteAndUnmuteAreTheDocumentedAdjustCalls() {
        val (c, a, _) = controls()
        c.volume(AudioStream.MUSIC, VolumeChange.Mute)
        c.volume(AudioStream.MUSIC, VolumeChange.Unmute)
        assertEquals(listOf("adjust ${AudioManager.STREAM_MUSIC} ${AudioManager.ADJUST_MUTE} $show", "adjust ${AudioManager.STREAM_MUSIC} ${AudioManager.ADJUST_UNMUTE} $show"), a.calls)
    }

    @Test fun ringAndAlarmNeverGoBelowOneAndNeverUseTheLowerAdjust() {
        for ((stream, type) in listOf(AudioStream.RING to AudioManager.STREAM_RING, AudioStream.ALARM to AudioManager.STREAM_ALARM)) {
            val (c, a, _) = controls()
            a.volumes[type] = 2
            c.volume(stream, VolumeChange.Down(5))
            c.volume(stream, VolumeChange.Set(0))
            assertEquals(listOf("set $type 1 $show", "set $type 1 $show"), a.calls)
            a.calls.clear()
            a.volumes[type] = 1
            val r = c.volume(stream, VolumeChange.Down(1))
            assertFalse(r.ok)
            assertEquals("already at the lowest", r.text)
            assertTrue(a.calls.isEmpty())
            c.volume(stream, VolumeChange.Up(2))
            assertEquals(listOf("set $type 3 $show"), a.calls)
            assertTrue(a.calls.none { it.contains("adjust") })
        }
    }

    @Test fun ringAndAlarmCannotBeMuted() {
        // the parser never writes it; a seam call made some other way still does nothing
        val (c, a, _) = controls()
        assertFalse(c.volume(AudioStream.RING, VolumeChange.Mute).ok)
        assertFalse(c.volume(AudioStream.ALARM, VolumeChange.Unmute).ok)
        assertTrue(a.calls.isEmpty())
    }

    @Test fun aFixedVolumeIsAnsweredAndNothingIsCalled() {
        val (c, a, _) = controls()
        a.fixed = true
        val r = c.volume(AudioStream.MUSIC, VolumeChange.Up(1))
        assertFalse(r.ok)
        assertEquals("this device has a fixed volume", r.text)
        assertTrue(a.calls.isEmpty())
    }

    @Test fun aSecurityExceptionIsAPlainAnswer() {
        val (c, a, t) = controls()
        a.denied = true
        val r = c.volume(AudioStream.MUSIC, VolumeChange.Up(1))
        assertFalse(r.ok)
        assertEquals("Android did not allow that", r.text)
        t.denied = true
        assertEquals("Android did not allow that", c.torch(true).text)
    }

    @Test fun everyMediaKeyIsADownAndAnUpOfItsOwnKeyCode() {
        val codes = mapOf(
            MediaKey.PLAY to KeyEvent.KEYCODE_MEDIA_PLAY, MediaKey.PAUSE to KeyEvent.KEYCODE_MEDIA_PAUSE, MediaKey.TOGGLE to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            MediaKey.NEXT to KeyEvent.KEYCODE_MEDIA_NEXT, MediaKey.PREVIOUS to KeyEvent.KEYCODE_MEDIA_PREVIOUS, MediaKey.STOP to KeyEvent.KEYCODE_MEDIA_STOP,
        )
        assertEquals(MediaKey.entries.toSet(), codes.keys)
        for ((k, code) in codes) {
            val (c, a, _) = controls()
            assertTrue(c.mediaKey(k).ok)
            assertEquals(k.name, listOf(KeyEvent.ACTION_DOWN to code, KeyEvent.ACTION_UP to code), a.keys)
        }
    }

    @Test fun theTorchIsSetTorchModeOnTheFirstBackCameraWithAFlash() {
        val (c, _, t) = controls()
        assertTrue(c.torch(true).ok)
        assertTrue(c.torch(false).ok)
        assertEquals(listOf("torch 0 true", "torch 0 false"), t.calls)
    }

    @Test fun aPhoneWithoutAFlashAndACameraInUseAreAnsweredInPlainWords() {
        val none = controls(t = FakeTorch(id = null))
        assertEquals("this phone has no flashlight", none.first.torch(true).text)
        assertTrue(none.third.calls.isEmpty())
        val busy = controls(t = FakeTorch(busy = true))
        val r = busy.first.torch(true)
        assertFalse(r.ok)
        assertEquals("the camera is in use", r.text)
    }

    @Test fun theCallStateIsTheAudioModeAndNothingElse() {
        val (c, a, _) = controls()
        assertEquals(CallState.NONE, c.callState())
        a.mode = AudioManager.MODE_RINGTONE
        assertEquals(CallState.RINGING, c.callState())
        for (m in listOf(AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)) { a.mode = m; assertEquals(CallState.IN_CALL, c.callState()) }
        a.mode = AudioManager.MODE_CALL_SCREENING
        assertEquals(CallState.NONE, c.callState())
    }

    @Test fun theSystemServicesBehindItWorkOnTheRealManagersToo() {
        val c = AndroidDeviceControls(ApplicationProvider.getApplicationContext<android.app.Application>())
        assertTrue(c.volume(AudioStream.MUSIC, VolumeChange.Set(50)).ok)
        assertTrue(c.mediaKey(MediaKey.PAUSE).ok)
        assertEquals(CallState.NONE, c.callState())
    }
}
