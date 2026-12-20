package dev.updraft.android.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dev.updraft.core.voice.TtsEngine
import dev.updraft.core.voice.TtsListener
import dev.updraft.core.voice.VoiceInfo

/**
 * Platform `TextToSpeech` behind the [TtsEngine] interface (spec 4.8). The audio uses the voice-communication usage so that the microphone
 * source of the same name can cancel the echo of Updraft's own voice. Text is spoken from the platform's own engine; nothing is saved.
 */
class AndroidTts(context: Context) : TtsEngine {
    @Volatile private var ready = false
    @Volatile private var listener: TtsListener? = null
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        if (ready) tts.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
    }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { id(utteranceId)?.let { listener?.onStart(it) } }
            override fun onDone(utteranceId: String?) { id(utteranceId)?.let { listener?.onDone(it, true) } }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { id(utteranceId)?.let { listener?.onDone(it, false) } }
            override fun onError(utteranceId: String?, errorCode: Int) { id(utteranceId)?.let { listener?.onDone(it, false) } }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { id(utteranceId)?.let { listener?.onDone(it, false) } }
        })
    }

    private fun id(s: String?): Long? = s?.toLongOrNull()

    override fun voices(): List<VoiceInfo> {
        if (!ready) return emptyList()
        return try { tts.voices?.map { VoiceInfo(it.name, it.locale.toLanguageTag(), !it.isNetworkConnectionRequired) } ?: emptyList() } catch (_: Exception) { emptyList() }
    }

    override fun speak(chunk: String, voice: VoiceInfo?, lang: String, rate: Double, token: Long) {
        if (!ready) { listener?.onDone(token, false); return }
        val v = voice?.let { want -> tts.voices?.firstOrNull { it.name == want.name } }
        if (v != null) tts.voice = v else tts.language = java.util.Locale.forLanguageTag(lang)
        tts.setSpeechRate(rate.toFloat())
        tts.speak(chunk, TextToSpeech.QUEUE_ADD, Bundle(), token.toString())
    }

    override fun stop() { if (ready) tts.stop() }

    override fun setListener(listener: TtsListener) { this.listener = listener }

    fun shutdown() { tts.shutdown() }
}
