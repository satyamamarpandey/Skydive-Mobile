package dev.updraft.core.wake

/** Why the wake word is, or is not, listening right now. Only [ACTIVE] has the wake-word sink on the hub. */
enum class WakeState {
    /** No model (or no engine) in this build: the setting is not shown at all. */
    ABSENT,

    /** The setting is off. */
    OFF,

    /** The microphone service (voice ready) is not on: the wake word never starts it (A14). */
    PAUSED_VOICE_NOT_READY,

    /** Battery saver is on: always paused (4.7). */
    PAUSED_BATTERY_SAVER,

    /** The display is off or the phone is locked, and the person has not allowed listening then (default). */
    PAUSED_SCREEN,

    /** The recogniser already has the microphone. */
    PAUSED_LISTENING,

    ACTIVE,
}

data class WakeInputs(
    val modelReady: Boolean,
    val engineAvailable: Boolean,
    val enabled: Boolean,
    val voiceReady: Boolean,
    val screenOn: Boolean,
    val locked: Boolean,
    val batterySaver: Boolean,
    val whileScreenOff: Boolean,
    val listening: Boolean,
)

/** The phone's state the policy reads. Queried each time, never cached. */
interface WakeEnv {
    fun screenOn(): Boolean
    fun locked(): Boolean
    fun batterySaver(): Boolean
}

object WakePolicy {
    /** The setting exists in the UI only with a verified model set and an engine to run it (spec 4.7: absent, not a disabled switch). */
    fun settingVisible(status: WakeModelStatus, engineAvailable: Boolean): Boolean = status is WakeModelStatus.Ready && engineAvailable

    fun state(i: WakeInputs): WakeState = when {
        !i.modelReady || !i.engineAvailable -> WakeState.ABSENT
        !i.enabled -> WakeState.OFF
        !i.voiceReady -> WakeState.PAUSED_VOICE_NOT_READY
        i.batterySaver -> WakeState.PAUSED_BATTERY_SAVER
        (!i.screenOn || i.locked) && !i.whileScreenOff -> WakeState.PAUSED_SCREEN
        i.listening -> WakeState.PAUSED_LISTENING
        else -> WakeState.ACTIVE
    }
}
