package dev.updraft.core.realtime

import dev.updraft.core.provider.HostRules
import dev.updraft.core.provider.ProviderException

/** The two realtime providers (spec 4.9). Their ids are the text providers' ids, but consent is kept apart (see [RealtimeConsent]). */
enum class RealtimeProviderId(val id: String) {
    OPENAI("openai"), GEMINI("gemini"),
    ;

    companion object {
        fun of(id: String?): RealtimeProviderId? = entries.firstOrNull { it.id == id }
    }
}

/** How the key travels in the WebSocket handshake. Never in a message after it, never in a log. */
enum class KeyPlacement { AUTHORIZATION_BEARER, GOOGLE_API_KEY_HEADER }

/**
 * One realtime provider's fixed facts. [host] is what consent is bound to; [urlBase] has no query. Input audio is 16-bit little-endian mono PCM
 * at [inputRate] Hz, output at [outputRate] Hz. [userAgentless]: nothing identifying is sent besides the key.
 */
class RealtimeSpec(
    val id: RealtimeProviderId,
    val label: String,
    val host: String,
    val urlBase: String,
    val defaultModel: String,
    val inputRate: Int,
    val outputRate: Int,
    val key: KeyPlacement,
    val keyUrl: String,
)

/**
 * Endpoints, event names and model ids change often; these were read from the providers' documentation on [PINNED_ON] and the owner re-picks the
 * defaults (checklist step 6). What the fetched pages confirmed and what was not on them is in the notes below.
 *
 *  - OpenAI: developers.openai.com/api/docs/guides/realtime-websocket: `wss://api.openai.com/v1/realtime?model=gpt-realtime-2.1`, header
 *    `Authorization: Bearer`. realtime-conversations: `session.update` with `session.type = "realtime"`, `audio.input.format = {type: audio/pcm,
 *    rate: 24000}`, tools of `type: function`, events `response.output_audio.delta`, `response.output_audio_transcript.delta`,
 *    `input_audio_buffer.speech_started`, `response.function_call_arguments.done`, `response.done`, `conversation.item.create` with a
 *    `function_call_output` item then `response.create`, `input_image` content as a data URL. NOT on the fetched pages (taken from the API reference
 *    as remembered, to be checked on a device): `audio.input.transcription` and `conversation.item.input_audio_transcription.completed`.
 *  - Gemini: aistudio.google.com/docs/live-api/get-started-websocket: `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent`,
 *    model `models/gemini-live-1`, setup message first, wait for `setupComplete`, `realtimeInput.audio` as `audio/pcm;rate=16000`, `realtimeInput.video`
 *    for single frames, output 24 kHz PCM, `toolCall.functionCalls[]` answered by `toolResponse.functionResponses[]`. The page shows the key in the
 *    query string; the spec wants it in a header, so [KeyPlacement.GOOGLE_API_KEY_HEADER] (`x-goog-api-key`) is used: **(device)** confirm the
 *    handshake accepts it. NOT on the fetched pages: `inputAudioTranscription`, `serverContent.interrupted`, `goAway` fields, session length limit.
 */
object RealtimeCatalog {
    const val PINNED_ON = "2026-12-20"

    val all: List<RealtimeSpec> = listOf(
        RealtimeSpec(
            RealtimeProviderId.OPENAI, "OpenAI Realtime", "api.openai.com", "wss://api.openai.com/v1/realtime", "gpt-realtime-2.1",
            24_000, 24_000, KeyPlacement.AUTHORIZATION_BEARER, "https://platform.openai.com/api-keys",
        ),
        RealtimeSpec(
            RealtimeProviderId.GEMINI, "Gemini Live", "generativelanguage.googleapis.com",
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
            "gemini-live-1", 16_000, 24_000, KeyPlacement.GOOGLE_API_KEY_HEADER, "https://aistudio.google.com/apikey",
        ),
    )

    private val byId = all.associateBy { it.id }
    fun spec(id: RealtimeProviderId): RealtimeSpec = byId.getValue(id)
}

/** What a realtime session needs. The key is in memory only; [toString] names the provider alone. */
class RealtimeConfig(val provider: RealtimeProviderId, val model: String = "", val key: String = "") {
    val effectiveModel: String get() = model.ifEmpty { RealtimeCatalog.spec(provider).defaultModel }
    override fun toString(): String = "RealtimeConfig(${provider.id})"
}

/**
 * Consent for realtime audio (I7, A10), bound to the resolved host and kept apart from the text provider's consent: agreeing to send screen text
 * to `openai` over HTTPS is not agreeing to stream the microphone to it. The map is the same shape as the text consent map; the key is
 * `realtime:<provider>`.
 */
object RealtimeConsent {
    fun key(p: RealtimeProviderId): String = "realtime:${p.id}"

    fun hostOf(p: RealtimeProviderId): String = RealtimeCatalog.spec(p).host

    fun isGiven(consented: Map<String, String>, p: RealtimeProviderId): Boolean = consented[key(p)] == hostOf(p)

    /** The words of the consent sheet: the host, and that both audio and screen text stream there. */
    fun copy(p: RealtimeProviderId): String {
        val host = hostOf(p)
        return "Realtime voice streams your microphone audio and the text of what is on your screen, live, to $host. " +
            "When the assistant asks to look, one picture of the app in front is sent there too, if you allow screen pictures. " +
            "Anything you say or that is on screen while it is on can be heard and read there. Updraft stores no audio. You can stop at any time."
    }
}

/** Where a session connects: the only place the address is decided. */
class RealtimeEndpoint(val url: String, val host: String, val model: String)

object RealtimeEndpoints {
    fun resolve(cfg: RealtimeConfig): RealtimeEndpoint {
        val spec = RealtimeCatalog.spec(cfg.provider)
        if (cfg.key.length < HostRules.MIN_KEY_CHARS) throw ProviderException("The key is too short to be an API key.")
        val model = cfg.effectiveModel
        if (!HostRules.validModel(dev.updraft.core.provider.ProviderId.OPENAI, model)) throw ProviderException("That model name is not valid.")
        val url = when (cfg.provider) {
            RealtimeProviderId.OPENAI -> "${spec.urlBase}?model=$model"
            RealtimeProviderId.GEMINI -> spec.urlBase
        }
        return RealtimeEndpoint(url, spec.host, model)
    }
}
