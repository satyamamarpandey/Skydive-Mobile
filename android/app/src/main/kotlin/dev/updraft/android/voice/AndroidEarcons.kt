package dev.updraft.android.voice

import android.media.AudioManager
import android.media.ToneGenerator
import dev.updraft.core.voice.Earcon
import dev.updraft.core.voice.EarconPlayer

/** The short tones of voice: the system's own tone generator, so there is no sound file and nothing to record or store. */
class AndroidEarcons : EarconPlayer {
    private var gen: ToneGenerator? = null

    @Synchronized
    override fun play(e: Earcon) {
        val g = gen ?: try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, VOLUME).also { gen = it } } catch (_: RuntimeException) { return }
        val (tone, ms) = when (e) {
            Earcon.LISTENING -> ToneGenerator.TONE_PROP_BEEP to 70
            Earcon.HEARD -> ToneGenerator.TONE_PROP_ACK to 90
            Earcon.CLOSED -> ToneGenerator.TONE_PROP_PROMPT to 60
            Earcon.FAILED -> ToneGenerator.TONE_PROP_NACK to 140
            Earcon.TICK -> ToneGenerator.TONE_PROP_BEEP to 40
        }
        g.startTone(tone, ms)
    }

    @Synchronized
    fun release() {
        gen?.release()
        gen = null
    }

    private companion object {
        const val VOLUME = 55
    }
}
