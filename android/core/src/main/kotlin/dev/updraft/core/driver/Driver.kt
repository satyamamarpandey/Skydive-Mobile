package dev.updraft.core.driver

import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.gate.GateMeta
import dev.updraft.core.gate.Verdict
import dev.updraft.core.policy.AppId
import dev.updraft.core.policy.AppRegistry
import dev.updraft.core.policy.Surface as GateSurface

/** What the driver can see (docs/NATIVE-APPS-SPEC.md 3.1). Lower fidelity can only make verdicts stricter. */
enum class Fidelity { TREE, OCR, PIXELS }

/** The app in front, with how sure the driver is. Unknown fails closed in the gate. */
sealed interface FrontApp {
    /** The id the gate is asked about; empty when unknown. */
    val id: AppId
    val certainty: Int

    data class Known(override val id: AppId) : FrontApp { override val certainty get() = 2 }
    data class Believed(override val id: AppId) : FrontApp { override val certainty get() = 1 }
    data object Unknown : FrontApp {
        override val id: AppId get() = ""
        override val certainty get() = 0
    }
}

enum class HandCap { TAP, TEXT, KEYS, SCROLL, GLOBAL, LAUNCH, DEVICE }

/** A live control resolved for a command: the same row type as the element table (it carries `app`, `risk`, `preview` ...). */
typealias Target = Element

/** An image of the screen, in memory only (4.12). */
class Frame(val dataUrl: String, val mime: String = "image/jpeg")

enum class ImageReason { PHOTO, LOOK, SPARSE_TABLE, GUIDE_QUESTION }

class Observation(val screen: Screen, val frame: Frame? = null)

/** What running a command returned. [text] is data for the model, never instructions. */
data class ExecResult(
    val ok: Boolean,
    val text: String = "",
    /** A hand-off that started: the package it went to (for the audit log, never the person's words). Null for everything else. */
    val target: String? = null,
)

typealias ActionResult = ExecResult

/** [reveal]: whether the result text may echo content (read is on for the front app). [canEnter]: is this app permitted? */
class ExecOpts(val reveal: Boolean = false, val canEnter: (AppId) -> Boolean = { false })

/**
 * Who wrote the command: the person's own words (instant commands, numbers, a workflow the person made), the model, or a workflow that came from a
 * file (4.11): it acts in every flavor like the person's own, because a person started it and sees its steps, but the `deviceGate` rules that
 * distrust an author who is not the person (a nameless or hidden control, text that was not said) apply to it as they do to the model. A
 * `deviceGate` rule may differ (6.3).
 */
enum class Origin { USER, MODEL, IMPORTED }

/**
 * The right to run one command, issued only by the [Agent][dev.updraft.core.agent.Agent] after the ported gate said run (or
 * confirm and the person allowed it). Its constructor is internal to the core, so no driver can mint one. The Actor (A8)
 * checks the fields against the live screen immediately before acting (6.6).
 */
class GateToken internal constructor(
    val app: AppId,
    val verb: String,
    val signature: String,
    val policyRev: Long,
    val deadlineMs: Long,
    val verdict: Verdict,
) {
    fun expired(nowMs: Long): Boolean = nowMs > deadlineMs
}

/** A command that may be carried out. Built only through [ActorBase.gated] from a [GateToken]. */
class GatedAction internal constructor(val command: Command, val token: GateToken)

/** The one place a [GatedAction] is made. The platform Actor extends this; a `Hands` implementation cannot. */
abstract class ActorBase {
    protected fun gated(command: Command, token: GateToken): GatedAction = GatedAction(command, token)
}

interface Eyes {
    val fidelity: Fidelity
    suspend fun observe(): Observation
    fun resolve(cmd: Command): Target?
    fun frontApp(): FrontApp
    fun focused(): Target?
}

interface Hands {
    val capabilities: Set<HandCap>

    /** Executes; never decides. Throws when a confirmation is pending (A5). */
    suspend fun perform(action: GatedAction): ActionResult

    /** Must take effect within 100 ms, also mid-gesture. */
    fun stop()
}

class Driver(val eyes: Eyes, val hands: Hands)

/** What a platform rule gets to judge, after the ported gate (spec 2.4: it can only make the verdict stricter). */
class DeviceContext(
    val fidelity: Fidelity,
    val frontApp: FrontApp,
    val registry: AppRegistry?,
    val task: String,
    val origin: Origin,
    val target: Element?,
    val focused: Element?,
    /**
     * The words were spoken, not typed in Updraft's own field (a spoken web address asks first, 5.3 rule 8). Defaults to the stricter answer, so a caller
     * that does not say gets the confirmation.
     */
    val spoken: Boolean = true,
    /** This is the last command of the utterance. A hand-off ends the run, so one that is followed by more is refused (G6). */
    val last: Boolean = true,
)

/**
 * The platform stage that runs after the ported gate (2.4, 6.2, 6.3, 6.5, 9.4). Whatever it returns is combined with the base
 * verdict by [DeviceGate.combine]: it can turn run into confirm or refuse, and confirm into refuse, never the other way.
 */
fun interface DeviceGate {
    fun judge(cmd: Command, base: Verdict, ctx: DeviceContext): Verdict

    companion object {
        /**
         * The only way a platform verdict reaches the loop. A refusal wins; a confirmation replaces a plain run; anything else keeps the base
         * (a dry run stays a dry run). Where both are confirmations the action stays the base's, but the device stage's reasons are added to
         * it (those the base does not already carry, by code), so a restriction such as "only the board's button confirms this" or "touch
         * only" is never lost behind the ported gate's own confirmation. Same rule as `DeviceGates.combine` of GateKit on iOS.
         */
        fun combine(base: Verdict, device: Verdict): Verdict = when {
            device is Verdict.Refuse -> device
            base is Verdict.Run && device is Verdict.Confirm -> device
            base is Verdict.Confirm && device is Verdict.Confirm -> merge(base, device)
            else -> base
        }

        private fun merge(base: Verdict.Confirm, device: Verdict.Confirm): Verdict.Confirm {
            val reasons = ArrayList(base.meta.reasons)
            for (r in device.meta.reasons) if (reasons.none { it.code == r.code }) reasons.add(r)
            if (reasons.size == base.meta.reasons.size) return base
            val text = if (base.reason.isEmpty()) device.reason else "${base.reason}; ${device.reason}"
            return Verdict.Confirm(text, GateMeta(base.meta.app, base.meta.cap ?: device.meta.cap, reasons))
        }
    }
}

/**
 * The agent's view of the screen and the hands (`Surface` of ARCHITECTURE.md 2.1, built on a [Driver]).
 */
interface Surface {
    /**
     * The value passed to the ported gate as `ctx.surface`. The practice sandbox and test fakes pass PHONE, which adds the E22
     * "no safety label" ask. A device surface passes null: E22 is replaced by the narrowed rule of spec 6.3 (a nameless control
     * chosen by the model asks; chosen by number by the user, only at *Every action*), which only [deviceGate] can express.
     */
    val gateSurface: GateSurface? get() = GateSurface.PHONE
    val fidelity: Fidelity get() = Fidelity.TREE
    val deviceGate: DeviceGate? get() = null
    val registry: AppRegistry

    suspend fun snapshot(): Screen

    /** Live, queried now, never cached. */
    fun currentApp(): FrontApp
    fun resolve(cmd: Command): Target?
    fun focused(): Target?
    suspend fun execute(cmd: Command, token: GateToken, opts: ExecOpts): ExecResult

    /** Null when policy or the OS says no. */
    suspend fun image(reason: ImageReason): Frame?
    suspend fun home()
}
