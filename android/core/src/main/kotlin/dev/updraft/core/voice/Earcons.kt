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

    /** A clause was taken before the end of the sentence (at most 40 ms; off by default, the haptic is the default cue). */
    TICK,
}

fun interface EarconPlayer {
    fun play(e: Earcon)
}
