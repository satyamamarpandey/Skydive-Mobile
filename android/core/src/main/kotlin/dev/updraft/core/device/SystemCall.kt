package dev.updraft.core.device

import dev.updraft.core.policy.DeviceCap

/**
 * The system surfaces and the call actions of docs/PHONE-COVERAGE-SPEC.md 5.3 (phase C5). Each is one global action of the accessibility service
 * (or, for [Previous], the registry's launch of an app that was in front before) and nothing else. [Lock] and the headset-hook key of the call
 * actions are reachable only from here, which only the person's own words can write (G1, G2): no `press` key, alias or model line names them.
 */
sealed interface SystemCall : DeviceCall {
    override val cap: DeviceCap get() = DeviceCap.SYSTEM

    /** `GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE` (API 31). */
    data object ShadeClose : SystemCall {
        override val line get() = "device shade close"
        override val plain get() = "Closing the notifications"
    }

    /** `GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS` (API 31). */
    data object AllApps : SystemCall {
        override val line get() = "device allapps"
        override val plain get() = "Showing all apps"
    }

    /** The last permitted app that was in front before this one, in this listening session. */
    data object Previous : SystemCall {
        override val line get() = "device previous"
        override val plain get() = "Going back to the previous app"
    }

    /** `GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN` (API 24). */
    data object Split : SystemCall {
        override val line get() = "device split"
        override val plain get() = "Toggling split screen"
    }

    /** `GLOBAL_ACTION_LOCK_SCREEN` (API 28). Only the person can unlock; it ends the run and A7 stops everything. */
    data object Lock : SystemCall {
        override val line get() = "device lock"
        override val plain get() = "Locking the phone"
    }

    companion object {
        fun parse(action: String, rest: List<String>, quoted: List<String>): DeviceCall.Companion.Parsed? {
            fun bad(why: String) = DeviceCall.Companion.Parsed.Bad(why)
            fun ok(c: DeviceCall) = DeviceCall.Companion.Parsed.Ok(c)
            if (quoted.isNotEmpty()) return if (action in setOf("shade", "allapps", "previous", "split", "lock", "call")) bad("device $action takes no quoted text") else null
            return when (action) {
                "shade" -> if (rest == listOf("close")) ok(ShadeClose) else bad("device shade needs close")
                "allapps" -> if (rest.isEmpty()) ok(AllApps) else bad("device allapps takes nothing")
                "previous" -> if (rest.isEmpty()) ok(Previous) else bad("device previous takes nothing")
                "split" -> if (rest.isEmpty()) ok(Split) else bad("device split takes nothing")
                "lock" -> if (rest.isEmpty()) ok(Lock) else bad("device lock takes nothing")
                "call" -> when (rest) {
                    listOf("answer") -> ok(CallAction(CallOp.ANSWER))
                    listOf("hangup") -> ok(CallAction(CallOp.HANGUP))
                    else -> bad("device call needs answer or hangup")
                }
                else -> null
            }
        }
    }
}

/** What a call action does. */
enum class CallOp(val word: String) { ANSWER("answer"), HANGUP("hangup") }

/**
 * Answer or end a call: the headset-hook key (`GLOBAL_ACTION_KEYCODE_HEADSETHOOK`, API 31) sent only while the audio mode says the phone is
 * ringing (answer) or in a call (hang up). `ANSWER_PHONE_CALLS` is not requested. Group `calls`, the one high-tier group: answering confirms.
 */
data class CallAction(val op: CallOp) : DeviceCall {
    override val cap: DeviceCap get() = DeviceCap.CALLS
    override val line get() = "device call ${op.word}"
    override val plain get() = if (op == CallOp.ANSWER) "Answering the call" else "Ending the call"
}
