package dev.updraft.core.device

import dev.updraft.core.policy.DeviceCap
import java.util.Locale

/** The audio streams a device action can change. The wire word is the one in the `device` line. */
enum class AudioStream(val word: String) {
    MUSIC("volume"), RING("ring"), ALARM("alarmvolume"),
    ;

    /** Ring and alarm never reach zero: at zero the phone switches to silent or vibrate, which needs a special access (spec 5.3 notes). */
    val neverSilent: Boolean get() = this != MUSIC

    companion object {
        fun of(word: String): AudioStream? = entries.firstOrNull { it.word == word }
    }
}

/** What a volume action does. [Up] and [Down] are in steps of the system volume; [Set] is a percentage of the stream's range. */
sealed interface VolumeChange {
    data class Up(val steps: Int = 1) : VolumeChange
    data class Down(val steps: Int = 1) : VolumeChange
    data class Set(val percent: Int) : VolumeChange
    data object Mute : VolumeChange
    data object Unmute : VolumeChange
}

/** The media keys of the catalogue (spec 5.3). The key code itself lives in the Android class that sends it. */
enum class MediaKey(val word: String) {
    PLAY("play"), PAUSE("pause"), TOGGLE("toggle"), NEXT("next"), PREVIOUS("previous"), STOP("stop"),
    ;

    companion object {
        fun of(word: String): MediaKey? = entries.firstOrNull { it.word == word }
    }
}

/**
 * One member of the closed catalogue of device actions (docs/PHONE-COVERAGE-SPEC.md 5.3, invariant C-1). It has no free text, no intent, no
 * package, no key code and no setting name: only the typed fields below, each validated when the line is parsed. The one place that turns it
 * into a call on the OS is `AndroidDeviceControls` in the app.
 */
sealed interface DeviceCall {
    /** The group that must be switched on. */
    val cap: DeviceCap

    /** The canonical line: what [parse] accepts, written one way. */
    val line: String

    /** What the pill and the step say. For a hand-off it holds the person's own words (the number, the place), so it is never written to the audit log: [audit] is. */
    val plain: String

    /** What the audit log says: fixed words and numbers only, never a word the person said (spec 5.3 rule 4: the action id, never the text). */
    val audit: String get() = plain

    /** What Updraft says aloud when the action ran (hand-offs and clock actions are announced: G9), or null for an action that is its own feedback. */
    val announce: String? get() = null

    data class Volume(val stream: AudioStream, val change: VolumeChange) : DeviceCall {
        override val cap: DeviceCap get() = DeviceCap.SOUND
        override val line: String
            get() = "device ${stream.word} " + when (change) {
                is VolumeChange.Up -> "up" + if (change.steps != 1) " ${change.steps}" else ""
                is VolumeChange.Down -> "down" + if (change.steps != 1) " ${change.steps}" else ""
                is VolumeChange.Set -> "set ${change.percent}"
                VolumeChange.Mute -> "mute"
                VolumeChange.Unmute -> "unmute"
            }
        override val plain: String
            get() {
                val what = when (stream) { AudioStream.MUSIC -> "the volume"; AudioStream.RING -> "the ringer volume"; AudioStream.ALARM -> "the alarm volume" }
                return when (change) {
                    is VolumeChange.Up -> "Turn $what up" + if (change.steps != 1) " ${change.steps} steps" else ""
                    is VolumeChange.Down -> "Turn $what down" + if (change.steps != 1) " ${change.steps} steps" else ""
                    is VolumeChange.Set -> "Set $what to ${change.percent} percent"
                    VolumeChange.Mute -> "Mute the sound"
                    VolumeChange.Unmute -> "Unmute the sound"
                }
            }
    }

    data class Media(val key: MediaKey) : DeviceCall {
        override val cap: DeviceCap get() = DeviceCap.SOUND
        override val line: String get() = "device media ${key.word}"
        override val plain: String
            get() = when (key) {
                MediaKey.PLAY -> "Play"
                MediaKey.PAUSE -> "Pause"
                MediaKey.TOGGLE -> "Play or pause"
                MediaKey.NEXT -> "Next track"
                MediaKey.PREVIOUS -> "Previous track"
                MediaKey.STOP -> "Stop playback"
            }
    }

    data class Torch(val on: Boolean) : DeviceCall {
        override val cap: DeviceCap get() = DeviceCap.LIGHT
        override val line: String get() = "device torch ${if (on) "on" else "off"}"
        override val plain: String get() = if (on) "Turn the torch on" else "Turn the torch off"
    }

    companion object {
        const val MAX_QUOTED = 3
        const val MAX_STEPS = 15
        const val MAX_PERCENT = 100

        /** The result of reading the words after `device`: a call, or why it is not one. */
        sealed interface Parsed {
            data class Ok(val call: DeviceCall) : Parsed
            data class Bad(val why: String) : Parsed
        }

        /**
         * Reads the words that follow `device`: [tokens] are the unquoted words ([quoted] the quoted strings, in order, for the rows that take text). The
         * action and the word come from the closed enums; a number must be a whole number inside its range; every text is checked by [Slots]; anything
         * left over is an error. Nothing is guessed: an unknown action or word is a [Parsed.Bad].
         */
        fun parse(tokens: List<String>, quoted: List<String> = emptyList()): Parsed {
            val t = tokens.map { it.lowercase(Locale.ROOT) }
            val action = t.firstOrNull() ?: return Parsed.Bad("device needs an action")
            if (quoted.size > MAX_QUOTED) return Parsed.Bad("device: too many texts")
            HandOff.parse(action, t.drop(1), quoted)?.let { return it }
            ClockCall.parse(action, t.drop(1), quoted)?.let { return it }
            SystemCall.parse(action, t.drop(1), quoted)?.let { return it }
            if (quoted.isNotEmpty()) return Parsed.Bad("device $action takes no quoted text")
            fun count(s: String?, lo: Int, hi: Int): Int? {
                if (s == null || s.isEmpty() || s.length > 3 || !s.all { it in '0'..'9' }) return null
                return s.toInt().takeIf { it in lo..hi }
            }
            val stream = AudioStream.of(action)
            if (stream != null) {
                val word = t.getOrNull(1) ?: return Parsed.Bad("device $action needs up, down or set")
                val arg = t.getOrNull(2)
                val extra = t.size > (if (arg != null) 3 else 2)
                if (extra) return Parsed.Bad("device $action $word: too many words")
                return when (word) {
                    "up", "down" -> {
                        val steps = if (arg == null) 1 else count(arg, 1, MAX_STEPS) ?: return Parsed.Bad("device $action $word needs 1 to $MAX_STEPS steps")
                        Parsed.Ok(Volume(stream, if (word == "up") VolumeChange.Up(steps) else VolumeChange.Down(steps)))
                    }
                    "set" -> {
                        val p = count(arg, 0, MAX_PERCENT) ?: return Parsed.Bad("device $action set needs 0 to $MAX_PERCENT")
                        Parsed.Ok(Volume(stream, VolumeChange.Set(p)))
                    }
                    "mute", "unmute" -> {
                        if (stream != AudioStream.MUSIC || arg != null) return Parsed.Bad("device $action $word is not an action")
                        Parsed.Ok(Volume(stream, if (word == "mute") VolumeChange.Mute else VolumeChange.Unmute))
                    }
                    else -> Parsed.Bad("device $action: unknown word $word")
                }
            }
            return when (action) {
                "media" -> {
                    if (t.size != 2) return Parsed.Bad("device media needs one key")
                    val key = MediaKey.of(t[1]) ?: return Parsed.Bad("device media: unknown key ${t[1].take(20)}")
                    Parsed.Ok(Media(key))
                }
                "torch" -> {
                    if (t.size != 2 || (t[1] != "on" && t[1] != "off")) return Parsed.Bad("device torch needs on or off")
                    Parsed.Ok(Torch(t[1] == "on"))
                }
                else -> Parsed.Bad("device: unknown action ${action.take(20)}")
            }
        }
    }
}

/** What the phone's own state is, as far as a call goes (the audio mode, never the call log or a number: C-10). */
enum class CallState { NONE, RINGING, IN_CALL }

/**
 * Where a volume change lands, worked out from the stream's current index and range, so that the rule "ring and alarm never reach zero" is one
 * function with a test and not a habit of the Android code. [Adjust] is the documented `adjustStreamVolume` call (music only); every change of
 * ring and alarm is a [SetIndex] of at least 1.
 */
sealed interface VolumePlan {
    data class Adjust(val dir: Dir, val times: Int) : VolumePlan {
        enum class Dir { RAISE, LOWER, MUTE, UNMUTE }
    }
    data class SetIndex(val index: Int) : VolumePlan

    /** Nothing to do, with the plain answer. */
    data class Nothing(val say: String) : VolumePlan

    companion object {
        fun of(stream: AudioStream, change: VolumeChange, current: Int, max: Int): VolumePlan {
            if (max <= 0) return Nothing("this stream has no volume range")
            val floor = if (stream.neverSilent) 1 else 0
            fun clamp(i: Int) = i.coerceIn(floor, max)
            return when (change) {
                VolumeChange.Mute, VolumeChange.Unmute ->
                    if (stream.neverSilent) Nothing("only the media volume can be muted") else Adjust(if (change == VolumeChange.Mute) Adjust.Dir.MUTE else Adjust.Dir.UNMUTE, 1)
                is VolumeChange.Set -> SetIndex(clamp(Math.round(change.percent.coerceIn(0, 100) / 100.0 * max).toInt()))
                is VolumeChange.Up ->
                    if (!stream.neverSilent) Adjust(Adjust.Dir.RAISE, change.steps)
                    else if (current >= max) Nothing("already at the highest")
                    else SetIndex(clamp(current + change.steps))
                is VolumeChange.Down ->
                    if (!stream.neverSilent) Adjust(Adjust.Dir.LOWER, change.steps)
                    else if (current <= floor) Nothing("already at the lowest")
                    else SetIndex(clamp(current - change.steps))
            }
        }
    }
}
