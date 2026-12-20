package dev.updraft.android.model

import dev.updraft.core.realtime.EndReason
import dev.updraft.core.settings.Settings

/** Why "Talk live" did not start (or is still starting). Shown as a short line; nothing here carries text from a model. */
enum class TalkOutcome {
    STARTED, STARTING, NO_PROVIDER, NEEDS_CONSENT, NEEDS_KEY, NEEDS_PERMISSION, SERVICE_REFUSED, VOICE_BUSY, NO_MICROPHONE, ALREADY_RUNNING, FAILED,
}

/** What the screens hear of a live conversation. Every call may come from any thread. */
interface LiveUi {
    fun live(on: Boolean)
    fun ended(reason: EndReason, message: String)
    fun failed(outcome: TalkOutcome)
}

/**
 * What the screens may ask of the realtime conversation (A14, spec 4.9). [talk] is called by the "Talk live" button of Updraft's own screen: a person's
 * touch with the app in front, and nothing else calls it. Everything else only ends the conversation or tells it that something changed.
 */
interface RealtimePort {
    fun setListener(l: LiveUi?)
    val active: Boolean

    /** The button. Starts only with a chosen provider, the person's consent for its host, a key and the microphone permission. */
    fun talk(): TalkOutcome

    /** The End button: the person's own end. */
    fun end()

    /** Whether the model may operate the phone in this build (the `full` flavor); the `play` flavor converses only. */
    val canAct: Boolean

    /** Settings changed (the provider, the consent): a conversation whose provider or consent is gone ends. */
    fun settingsChanged(s: Settings)

    /** Where the key of a realtime provider comes from: the keys the person typed or unlocked, in memory. */
    fun setKeySource(source: ((dev.updraft.core.realtime.RealtimeProviderId) -> String)?)
}
