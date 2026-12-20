package dev.updraft.core.voice

/** The short sounds of voice (spec 4.7). Fixed tones: no recording, no text-to-speech, nothing derived from the screen. */
enum class Earcon {
    /** The recogniser is listening. */
    LISTENING,

    /** A command was heard and taken. */
    HEARD,

    /** Listening ended without a command. */
    CLOSED,

    /** Something was refused or went wrong. */
    FAILED,
}

fun interface EarconPlayer {
    fun play(e: Earcon)
}
