package dev.updraft.android.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.updraft.core.voice.Availability
import dev.updraft.core.voice.EngineId
import dev.updraft.core.voice.FRAME_SAMPLES
import dev.updraft.core.voice.FrameSink
import dev.updraft.core.voice.SAMPLE_RATE
import dev.updraft.core.voice.SinkKind
import dev.updraft.core.voice.SpeechEngine
import dev.updraft.core.voice.SpeechError
import dev.updraft.core.voice.SpeechListener
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * `PlatformOnDevice` and `PlatformNetwork` (docs/NATIVE-APPS-SPEC.md 4.7): the system recogniser. The on-device one is
 * `SpeechRecognizer.createOnDeviceSpeechRecognizer` (API 33 and later; below that it reports no support and nothing is recorded by it). The
 * network one is the system recogniser that may use the vendor's servers, and exists only behind its own switch.
 *
 * Language support comes from `checkRecognitionSupport` and is cached by [prefetch]; Updraft never calls `triggerModelDownload`. On API 33
 * and later the hub's audio is handed over with `EXTRA_AUDIO_SOURCE`, through an in-memory pipe (never a file); when the recogniser refuses
 * it, the engine reports [SpeechError.AUDIO_SOURCE] and records for itself from then on.
 *
 * All calls come on the main thread, as `SpeechRecognizer` requires.
 */
class PlatformSpeechEngine(private val context: Context, private val onDevice: Boolean) : SpeechEngine {
    override val id: EngineId = if (onDevice) EngineId.PLATFORM_ON_DEVICE else EngineId.PLATFORM_NETWORK
    override val usesNetwork: Boolean = !onDevice

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private val support = ConcurrentHashMap<String, Availability>()
    private var hubAudioWorks: Boolean = onDevice && Build.VERSION.SDK_INT >= 33
    private var pipe: PipeSink? = null

    private val canHandOver: Boolean get() = onDevice && hubAudioWorks && Build.VERSION.SDK_INT >= 33

    override fun frameSink(): FrameSink? {
        if (!canHandOver) return null
        return pipe ?: PipeSink().also { pipe = it }
    }

    override fun availability(tag: String): Availability {
        if (!onDevice) return if (SpeechRecognizer.isRecognitionAvailable(context)) Availability.AVAILABLE else Availability.UNSUPPORTED
        if (Build.VERSION.SDK_INT < 33 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return Availability.UNSUPPORTED
        return support[tag] ?: Availability.UNKNOWN
    }

    /** Asks the platform which languages are installed (API 33 and later), for [availability]. Starts no download. */
    fun prefetch(tag: String) {
        if (!onDevice || Build.VERSION.SDK_INT < 33 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        val exec = Executor { main.post(it) }
        r.checkRecognitionSupport(
            baseIntent(tag),
            exec,
            object : RecognitionSupportCallback {
                override fun onSupportResult(s: RecognitionSupport) {
                    support[tag] = when {
                        s.installedOnDeviceLanguages.any { same(it, tag) } -> Availability.AVAILABLE
                        (s.supportedOnDeviceLanguages + s.pendingOnDeviceLanguages).any { same(it, tag) } -> Availability.NEEDS_DOWNLOAD
                        else -> Availability.UNSUPPORTED
                    }
                    r.destroy()
                }

                override fun onError(error: Int) { r.destroy() }
            },
        )
    }

    private fun same(a: String, b: String): Boolean = a.equals(b, ignoreCase = true) || Locale.forLanguageTag(a).language == Locale.forLanguageTag(b).language

    private fun baseIntent(tag: String): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, onDevice)
        .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)

    override fun start(tag: String, listener: SpeechListener) {
        destroy()
        val r = if (onDevice) {
            if (Build.VERSION.SDK_INT < 33) { listener.onError(SpeechError.UNAVAILABLE); return }
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = listener.onReady()
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onError(error: Int) = listener.onError(map(error))
            override fun onResults(results: Bundle?) = listener.onFinal(first(results))
            override fun onPartialResults(partialResults: Bundle?) { first(partialResults).takeIf { it.isNotEmpty() }?.let(listener::onPartial) }
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val req = baseIntent(tag)
        if (canHandOver) {
            val p = pipe ?: PipeSink().also { pipe = it }
            val read = p.open()
            req.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        }
        r.startListening(req)
    }

    private fun first(b: Bundle?): String = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    private fun map(code: Int): SpeechError = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH -> SpeechError.NO_MATCH
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> SpeechError.TIMEOUT
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SpeechError.DENIED
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> SpeechError.BUSY
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> SpeechError.NETWORK
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> SpeechError.UNAVAILABLE
        SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_CLIENT -> if (canHandOver) { hubAudioWorks = false; SpeechError.AUDIO_SOURCE } else SpeechError.OTHER
        else -> SpeechError.OTHER
    }

    override fun finish() { recognizer?.stopListening() }

    override fun cancel() { destroy() }

    private fun destroy() {
        recognizer?.let { r -> try { r.cancel(); r.destroy() } catch (_: Exception) { /* already gone */ } }
        recognizer = null
        pipe?.close()
    }

    /**
     * The recogniser's end of the hub: frames are queued and written to the pipe by a thread of their own, so a recogniser that stops reading
     * can never block the microphone thread. A full queue drops the oldest frame. The pipe is the kernel's, not a file; nothing is kept.
     */
    private class PipeSink : FrameSink {
        override val kind: SinkKind = SinkKind.RECOGNISER
        private val queue = LinkedBlockingQueue<ByteArray>(QUEUE)
        @Volatile private var out: OutputStream? = null
        private var writer: Thread? = null

        @Synchronized
        fun open(): ParcelFileDescriptor {
            close()
            val pair = ParcelFileDescriptor.createPipe()
            out = ParcelFileDescriptor.AutoCloseOutputStream(pair[1])
            queue.clear()
            val o = out
            writer = Thread {
                try {
                    while (out === o) {
                        val b = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                        o?.write(b)
                    }
                } catch (_: Exception) {
                    // the recogniser closed its end
                }
            }.also { it.name = "updraft-pipe"; it.isDaemon = true; it.start() }
            return pair[0]
        }

        override fun onFrame(frame: ShortArray, atMs: Long) {
            if (out == null) return
            val bytes = ByteArray(FRAME_SAMPLES * 2)
            for (i in 0 until FRAME_SAMPLES) { bytes[2 * i] = (frame[i].toInt() and 0xff).toByte(); bytes[2 * i + 1] = (frame[i].toInt() shr 8).toByte() }
            if (!queue.offer(bytes)) { queue.poll(); queue.offer(bytes) }
        }

        @Synchronized
        fun close() {
            val o = out
            out = null
            queue.clear()
            try { o?.close() } catch (_: Exception) { /* already closed */ }
        }

        private companion object {
            const val QUEUE = 64
        }
    }
}
