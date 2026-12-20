package dev.updraft.android.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import dev.updraft.core.voice.AudioSource
import dev.updraft.core.voice.MicSource
import dev.updraft.core.voice.SAMPLE_RATE

/**
 * The one `AudioRecord` of the app (docs/NATIVE-APPS-SPEC.md 4.7): 16 kHz, mono, PCM 16. `VOICE_RECOGNITION` normally, `VOICE_COMMUNICATION`
 * while Updraft speaks. Samples go to the caller's buffer and nowhere else; this class has no file, no socket and no encoder.
 */
class AndroidAudioSource(private val context: Context) : AudioSource {
    private var record: AudioRecord? = null

    override fun open(source: MicSource): Boolean {
        close()
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val src = if (source == MicSource.VOICE_COMMUNICATION) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val r = try {
            AudioRecord.Builder()
                .setAudioSource(src)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(min * 2)
                .build()
        } catch (_: Exception) {
            return false
        }
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }
        return try {
            r.startRecording()
            record = r
            true
        } catch (_: IllegalStateException) {
            r.release()
            false
        }
    }

    override fun read(buf: ShortArray): Int {
        val r = record ?: return -1
        val n = r.read(buf, 0, buf.size)
        return if (n < 0) -1 else n
    }

    override fun close() {
        val r = record ?: return
        record = null
        try { r.stop() } catch (_: IllegalStateException) { /* never started */ }
        r.release()
    }
}
