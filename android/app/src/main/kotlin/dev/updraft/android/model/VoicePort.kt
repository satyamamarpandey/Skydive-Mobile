package dev.updraft.android.model

import dev.updraft.core.voice.VoiceUi

enum class MicOutcome { STARTED, STOPPED, NEEDS_PERMISSION, SERVICE_REFUSED, LANGUAGE_UNAVAILABLE, NO_MICROPHONE, LIVE_BUSY }

/** What the screens may ask of voice. Both calls are made by a tap of the person in Updraft's own screen; neither carries text. */
interface VoicePort {
    fun setListener(l: VoiceUi?)
    fun microphoneGranted(): Boolean
    val listening: Boolean

    /** The microphone button of the ask box: starts listening, or ends it and takes what was heard. */
    fun toggleAskMic(): MicOutcome

    /** The switch: voice ready (the microphone service on, the microphone itself closed) or off. False when it could not be turned on. */
    fun setReady(on: Boolean): Boolean
    val isReady: Boolean

    /** Whether the wake-word setting exists in this build: a verified model set and an engine to run it (A11). False in every build until the owner supplies a model. */
    val wakeAvailable: Boolean get() = false
    val wakePhrase: String get() = ""

    /** The wake-word settings changed: look at the policy again now. */
    fun wakeChanged() {}
}
