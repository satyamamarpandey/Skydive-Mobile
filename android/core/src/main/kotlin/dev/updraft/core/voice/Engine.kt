package dev.updraft.core.voice

enum class EngineId(val id: String) { PLATFORM_ON_DEVICE("platform-on-device"), PLATFORM_NETWORK("platform-network") }

/** Whether a language can be recognised without a download (`checkRecognitionSupport`). Updraft never starts a language download by itself. */
enum class Availability { AVAILABLE, NEEDS_DOWNLOAD, UNSUPPORTED, UNKNOWN }

enum class SpeechError {
    NO_MATCH, TIMEOUT, DENIED, UNAVAILABLE, BUSY, NETWORK, OTHER,

    /** The recogniser did not take the hub's audio (`EXTRA_AUDIO_SOURCE` ignored or refused): the hub lets go of the microphone and the recogniser opens it. */
    AUDIO_SOURCE,
}

interface SpeechListener {
    /** The recogniser is listening: the earcon plays and the pill shows it. */
    fun onReady()

    /** The text so far (final text plus interim text). */
    fun onPartial(text: String)

    /** The recogniser's own end of speech. */
    fun onFinal(text: String)

    fun onError(error: SpeechError)
}

/**
 * Speech to text (spec 4.7). The engine owns the recogniser only; the microphone belongs to the [AudioHub] unless [frameSink] is null, in
 * which case the recogniser opens it itself and the hub must be released first (the slower path of the budget table).
 */
interface SpeechEngine {
    val id: EngineId

    /** Whether the engine sends audio to a server of the platform vendor. Only the network engine does, and only behind its own switch. */
    val usesNetwork: Boolean

    /** The sink that carries the hub's frames (pre-roll first) to the recogniser, or null when the recogniser records for itself. */
    fun frameSink(): FrameSink?

    fun availability(tag: String): Availability

    /** Starts one recognition. Results come on [listener]; there is at most one recognition at a time. */
    fun start(tag: String, listener: SpeechListener)

    /** Ends the input and asks for a final result. */
    fun finish()

    /** Drops the recognition without a result. */
    fun cancel()
}

/** What the controller will do for a language: which engine, or why none. */
sealed interface EngineChoice {
    data class Use(val engine: SpeechEngine) : EngineChoice

    /** The language is not installed for on-device recognition and the network recogniser is off: say so, download nothing. */
    data class Unavailable(val tag: String, val availability: Availability) : EngineChoice
}

object EngineChooser {
    /**
     * The on-device recogniser when it has the language (or when it cannot tell, and the attempt reports an error); the network recogniser only
     * when its switch is on and the on-device one cannot. Without the switch there is no fallback: no download and no server.
     */
    fun choose(onDevice: SpeechEngine, network: SpeechEngine?, tag: String, networkOn: Boolean): EngineChoice {
        val a = onDevice.availability(tag)
        if (a == Availability.AVAILABLE || a == Availability.UNKNOWN) return EngineChoice.Use(onDevice)
        if (networkOn && network != null && network.availability(tag) != Availability.UNSUPPORTED) return EngineChoice.Use(network)
        return EngineChoice.Unavailable(tag, a)
    }
}
