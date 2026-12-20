package dev.updraft.android.service

import dev.updraft.core.kill.GestureClock
import dev.updraft.core.kill.KillSwitch
import dev.updraft.core.kill.StopControl
import dev.updraft.core.kill.TouchPause
import dev.updraft.core.kill.VolumeKeyDetector

/**
 * Everything that can stop or pause the agent, held together for the service (docs/NATIVE-APPS-SPEC.md 4.6). It is a [StopControl]: the tile, the
 * notification actions, the volume keys and the touch sentinel all go through these three verbs, and the type has no way to start a run or carry
 * text (A14). Nothing here needs the network or a model.
 */
class ServiceControls(
    val kill: KillSwitch,
    val keys: VolumeKeyDetector,
    val touch: TouchPause,
    val gestures: GestureClock,
    /** Whether the service is in the Running state: the key filter flag is on, and a volume press counts. */
    val running: () -> Boolean,
    /** Whether the agent is switched on at all (not Dormant): the tile's state. */
    val awake: () -> Boolean,
) : StopControl by kill

/** The two fixed actions a notification can send to the tile service. Both only end something; neither carries data (A14). */
object KillActions {
    const val STOP = "dev.updraft.android.action.STOP"
    const val END_HANDS_FREE = "dev.updraft.android.action.END_HANDS_FREE"
}
