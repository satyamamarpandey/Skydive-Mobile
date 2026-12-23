package dev.updraft.core.act

import dev.updraft.core.agent.containedIn
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.MUTATING
import dev.updraft.core.commands.SCREEN_VERBS
import dev.updraft.core.commands.Verb
import dev.updraft.core.driver.DeviceContext
import dev.updraft.core.driver.DeviceGate
import dev.updraft.core.driver.Fidelity
import dev.updraft.core.device.CallAction
import dev.updraft.core.device.CallOp
import dev.updraft.core.device.CallState
import dev.updraft.core.device.HandOff
import dev.updraft.core.device.LaunchCall
import dev.updraft.core.device.SystemCall
import dev.updraft.core.driver.Origin
import dev.updraft.core.policy.DeviceCap
import dev.updraft.core.gate.GateMeta
import dev.updraft.core.gate.Reason
import dev.updraft.core.gate.Verdict
import dev.updraft.core.policy.AppCategory
import dev.updraft.core.policy.AppRef
import dev.updraft.core.policy.HOME
import dev.updraft.core.settings.AskLevel
import dev.updraft.core.text.isTruthy
import dev.updraft.core.text.jsString
import java.util.Locale

/** The codes of the reasons and refusals that the platform stage adds. The confirmation pill (A9) reads them to decide who may answer. */
object DeviceReasons {
    const val SENSITIVE_APP = "sensitive-app"
    const val CREDENTIAL_SCREEN = "credential-screen"
    const val CROSS_APP_TEXT = "cross-app-text"
    const val NAMELESS = "nameless-control"

    /** The model chose a control whose name it may not read (`read` is off, or the screen is a credential screen): it acts blind, so the person decides. */
    const val HIDDEN_TARGET = "hidden-target"
    const val ASK_EVERY = "ask-level"
    const val LOW_FIDELITY = "low-fidelity"
    const val UNCERTAIN_APP = "uncertain-app"

    const val REFUSE_PROTECTED = "perm:protected"
    const val REFUSE_SECURE = "perm:secure-screen"
    const val REFUSE_MODEL_DRIVE = "mode:no-model-drive"

    /** A `device` line from the model or from a file (G1, G2): device actions run for the person's own words only. */
    const val REFUSE_DEVICE_USER_ONLY = "mode:device-user-only"

    /** The switch of the group is off in "This phone" (G3). A permission refusal: it ends the run. */
    const val REFUSE_DEVICE_OFF = "perm:device-off"
    const val REFUSE_BAD_SLOT = "device:bad-slot"

    /** `read` (5.9) is the person's verb only: a model already has `say`, and the loudspeaker must not become a way to carry one app's text to a listener. */
    const val REFUSE_READ_USER_ONLY = "mode:read-user-only"

    /** A model or a file chose a copy or cut button: the app moves the clipboard, so the person decides (5.7). */
    const val CLIPBOARD_BUTTON = "clipboard-button"

    /** As [CLIPBOARD_BUTTON] for Paste, which moves whatever the clipboard holds into the field: touch only. */
    const val CLIPBOARD_PASTE = "clipboard-paste"

    /** No app on the phone can do the hand-off (resolve found nothing). Not terminal: the run goes on, nothing started. */
    const val REFUSE_NO_HANDLER = "device:no-handler"

    /** A spoken web address asks first (5.3 rule 8). Not touch only (the number may be said), and no hands-free session answers it. */
    const val SPOKEN_ADDRESS = "spoken-address"

    /** The keys of `press` that show a system surface. Said by the person they need the `system` switch and, when the surface is not an app Updraft may use, they hand the screen over (C-3). */
    val SURFACE_KEYS: Set<String> = setOf("notifications", "quicksettings", "recents")

    /** A call is ringing or in progress (G11): a hands-free session answers nothing for the person. Not in [TOUCH_ONLY]: a voice may still say the number. */
    const val IN_CALL = "in-call"

    /** Confirmations that only a touch can answer (6.4 rule 5): never by voice. Base reasons (pay, credentials, secure field) are in the set too. */
    val TOUCH_ONLY: Set<String> = setOf(SENSITIVE_APP, CREDENTIAL_SCREEN, CROSS_APP_TEXT, CLIPBOARD_PASTE, "credentials", "label:pay", "word:pay", "secure-field", "enter:pay", "enter:credentials", "label:credentials", "word:credentials")

    fun touchOnly(v: Verdict): Boolean = v is Verdict.Confirm && (v.meta.cap == "pay" || v.meta.reasons.any { it.code in TOUCH_ONLY })
}

/** What the platform stage may learn about the screen it judges (read live by the surface, never from the model). */
fun interface ScreenFacts {
    fun credential(): Boolean

    /** The window in front is a protected surface (6.2): also a system prompt inside a package that is itself only sensitive. */
    fun protectedSurface(): Boolean = false

    /** The window in front could not be read at all (asleep, no window, no world): G5 treats it like a protected surface. An app that is merely not switched on is not this. */
    fun unreadable(): Boolean = false
}

/**
 * The platform stage of the Android driver (docs/NATIVE-APPS-SPEC.md 6.2, 6.3, 6.5 and `shared/spec/driver.md` 4.1). It runs after the ported gate
 * and [DeviceGate.combine] lets it only make the verdict stricter.
 *
 *  - Protected surfaces and credential fields: refused (`perm:protected`, `perm:secure-screen`, terminal). Never confirmable.
 *  - `type` on a credential screen, or into a secure field: refused (A4).
 *  - Sensitive apps, credential screens, a fidelity below TREE, a front app that is only believed: every acting command asks.
 *  - E22 narrowed (the ported gate's `surface` is null on a device): a nameless actionable control (no name and no id) chosen by the
 *    model asks; chosen by the person ("click 2") it asks only at *Every action*. A tap at a point with no row under it is nameless.
 *  - A control whose name the model may not read (`read` is off for the app and the row is `sens`), chosen by the model by `#N` or by a
 *    point, asks: the model cannot know what it is, so the person, who is shown the real name, decides. Chosen by the person it follows
 *    the ask level like any named control.
 *  - With `read` off, a row the labeller marked `credentials` asks (touch only): the dialog title it was marked for is withheld from the
 *    table there, so the ported gate cannot find the words itself.
 *  - Cross-app text (6.5): typed text the person did not say, after something sensitive was read in another app, or text that is a URL,
 *    asks. Touch only.
 *  - *Every action*: any acting command in a normal app asks.
 *  - The `play` flavor: [modelMayAct] is false and a command the model wrote is refused unless the base verdict is a dry run, so a model can
 *    explain and plan but cannot reach the executor (7.7). Only `ModelDriveSession` of the `full` flavor builds a gate with it true.
 *
 * The hands-free session loosens only what the person confirms by voice in A9; this stage never loosens anything.
 */
class NativeDeviceGate(
    private val ask: () -> AskLevel,
    private val readFrom: () -> Set<String>,
    private val facts: ScreenFacts,
    private val modelMayAct: Boolean,
    /** Whether `read` is on for an app (live). When it is off a `sens` row has no name in the model view. */
    private val canRead: (String) -> Boolean = { true },
    /**
     * A13: whether the on-device safety self-test passed on this app and OS build (spec 2.5). The default is for the unit tests of this class; the one
     * production construction (`DeviceSurface`, built by `ServiceHost`) is given the real answer, and `SafetyCheckScansTest` fails if it is not.
     */
    private val safetyOk: () -> Boolean = { true },
    /** Whether the group of device actions is switched on, read live from the world of now. The default refuses: a gate nobody wired runs no device action. */
    private val deviceOn: (DeviceCap) -> Boolean = { false },
    /** The audio mode of the phone (G11). Read right now, for every judgement. */
    private val callState: () -> CallState = { CallState.NONE },
    /** Who would handle a hand-off or a clock action now (`PackageManager.resolveActivity`); read live, for every judgement. The default finds nobody. */
    private val handOffTarget: (LaunchCall) -> HandOffTarget? = { null },
) : DeviceGate {
    override fun judge(cmd: Command, base: Verdict, ctx: DeviceContext): Verdict {
        if (cmd.verb == Verb.READ) return judgeRead(base, ctx)
        if (cmd.verb !in MUTATING || base is Verdict.Refuse) return base
        if (!safetyOk()) return refuse(SAFETY_FAILED, "perm:policy")
        val reg = ctx.registry ?: return refuse("The apps on this phone are not known, so nothing runs.", "perm:policy")
        if (cmd.verb == Verb.DEVICE) return inCall(base, judgeDevice(cmd, base, ctx))
        return inCall(base, judgeScreen(cmd, base, ctx, reg))
    }

    /**
     * G11: while a call is ringing or in progress, a confirmation that a hands-free session would answer by itself (send, call, delete, camera,
     * microphone, enter risks) gets one more reason that no hands-free session may answer. The caller's voice can be in the room (speakerphone) and
     * must not be able to use a session that runs risky steps unasked. A plain run stays a run: nothing is made to ask that did not ask before.
     */
    private fun inCall(base: Verdict, mine: Verdict): Verdict {
        if (mine is Verdict.Refuse || callState() == CallState.NONE) return mine
        if (base !is Verdict.Confirm && mine !is Verdict.Confirm) return mine
        val reason = Reason(DeviceReasons.IN_CALL, "a call is on, so every risky step asks")
        val prior = (mine as? Verdict.Confirm)?.meta?.reasons ?: emptyList()
        if (prior.any { it.code == DeviceReasons.IN_CALL }) return mine
        val text = (mine as? Verdict.Confirm)?.reason?.takeIf { it.isNotEmpty() }?.let { "$it; ${reason.text}" } ?: reason.text
        val app = (mine as? Verdict.Confirm)?.meta?.app ?: (base as Verdict.Confirm).meta.app
        return Verdict.Confirm(text, GateMeta(app, (mine as? Verdict.Confirm)?.meta?.cap, prior + reason))
    }

    /**
     * The rules for a `device` line (docs/PHONE-COVERAGE-SPEC.md 5.4): G1 and G2 (only the person's own words), G3 (the group's switch), G5 (a
     * hand-off, a system action or "answer" is not started from a protected surface, a credential screen or a screen that could not be read), G6
     * (a hand-off is the last command), G7 (answering confirms), G8 (the ask level) and G9 (otherwise run). A device action that touches nothing on
     * the screen in front (sound, light, a clock action, lock, hang up) does not care which app is in front. A hand-off also needs a handler that
     * is not a protected package (5.3 rule 2), and a spoken web address asks first (rule 8).
     */
    private fun judgeDevice(cmd: Command, base: Verdict, ctx: DeviceContext): Verdict {
        // G1, G2: the model and a file never run a device action, in any flavor and in any mode (a dry run refuses too: it would only show a lie).
        if (ctx.origin != Origin.USER) return refuse("Device actions run only for what you say or type yourself.", DeviceReasons.REFUSE_DEVICE_USER_ONLY)
        val call = cmd.args.device ?: return refuse("That device action is not complete.", DeviceReasons.REFUSE_BAD_SLOT)
        if (!deviceOn(call.cap)) {
            return Verdict.Refuse("The \"${groupWord(call.cap)}\" switch is off. Turn it on in This phone.", DeviceReasons.REFUSE_DEVICE_OFF, null, null)
        }
        val reg = ctx.registry
        // G6: a hand-off ends the run, so it is the last command of what was said.
        if (call is HandOff && !ctx.last) return refuse("A hand-off has to be the last thing you say, so nothing is opened.", DeviceReasons.REFUSE_BAD_SLOT)
        // G5: starting something from a screen nobody read, or from one that must not be acted on.
        if (startsFromScreen(call)) {
            val front = ctx.frontApp.id
            if (facts.protectedSurface() || (reg != null && front.isNotEmpty() && front != HOME && reg.category(front) == AppCategory.PROTECTED)) {
                return refuse("This is a protected screen. Updraft opens nothing from here.", DeviceReasons.REFUSE_PROTECTED, front.ifEmpty { null })
            }
            if (facts.credential()) return refuse("This screen asks for a password or is secure, so Updraft opens nothing from here.", DeviceReasons.REFUSE_SECURE, front.ifEmpty { null })
            if (facts.unreadable()) return refuse("Updraft cannot read this screen, so it opens nothing from here.", DeviceReasons.REFUSE_PROTECTED)
        }
        // Rule 2 of 5.3: the handler is looked up first; none, or a protected package, and nothing starts.
        if (call is LaunchCall) {
            val t = handOffTarget(call) ?: return refuse("No app on this phone can do that.", DeviceReasons.REFUSE_NO_HANDLER)
            if (!t.chooser && reg != null && reg.category(t.pkg) == AppCategory.PROTECTED) {
                return refuse("${reg.label(t.pkg)} is protected. Updraft never opens it.", DeviceReasons.REFUSE_PROTECTED, t.pkg)
            }
        }
        if (base is Verdict.Simulate) return base
        val reasons = ArrayList<Reason>()
        var cap: String? = null
        if (call is HandOff && call.spokenConfirms && ctx.spoken) reasons.add(Reason(DeviceReasons.SPOKEN_ADDRESS, "a web address that was spoken asks first"))
        if (call is CallAction && call.op == CallOp.ANSWER) {
            cap = "call"
            reasons.add(Reason("label:call", "answering a call"))
        }
        if (ask() == AskLevel.EVERY_ACTION) reasons.add(Reason(DeviceReasons.ASK_EVERY, "your ask level is Every action"))
        if (reasons.isEmpty()) return Verdict.Run()
        return Verdict.Confirm(reasons.joinToString("; ") { it.text }, GateMeta(ctx.frontApp.id, cap, reasons))
    }

    /** G5's list: a hand-off, a system action (not `lock`, which touches nothing on the screen) and answering. */
    private fun startsFromScreen(call: dev.updraft.core.device.DeviceCall): Boolean =
        call is HandOff || (call is SystemCall && call != SystemCall.Lock) || (call is CallAction && call.op == CallOp.ANSWER)

    private fun groupWord(cap: DeviceCap): String = when (cap) {
        DeviceCap.SOUND -> "Sound"
        DeviceCap.LIGHT -> "Torch"
        DeviceCap.HANDOFF -> "Open other apps"
        DeviceCap.CLOCK -> "Alarms and timers"
        DeviceCap.SYSTEM -> "System screens"
        DeviceCap.CALLS -> "Answer and hang up"
    }

    /**
     * `read` (5.9, G10): the person's verb only; it speaks the text of the screen in front, so it needs a screen that may be read: not a protected
     * surface, not a credential screen, and the `read` capability of the app in front (a sensitive app has it off unless the person turned it on with the
     * device credential). Nothing here asks: the person said it, and what it speaks is what the screen already shows them.
     */
    private fun judgeRead(base: Verdict, ctx: DeviceContext): Verdict {
        if (base is Verdict.Refuse) return base
        if (ctx.origin != Origin.USER) return refuse("Reading the screen aloud runs only for what you say or type yourself.", DeviceReasons.REFUSE_READ_USER_ONLY)
        if (!safetyOk()) return refuse(SAFETY_FAILED, "perm:policy")
        val reg = ctx.registry ?: return refuse("The apps on this phone are not known, so nothing runs.", "perm:policy")
        val front = ctx.frontApp.id
        if (facts.protectedSurface() || (front.isNotEmpty() && front != HOME && reg.category(front) == AppCategory.PROTECTED)) {
            return refuse("This is a protected screen. Updraft reads nothing from here.", DeviceReasons.REFUSE_PROTECTED, front.ifEmpty { null })
        }
        if (facts.credential()) return refuse("This screen asks for a password or is secure, so Updraft reads nothing from here.", DeviceReasons.REFUSE_SECURE, front.ifEmpty { null })
        if (facts.unreadable() || front.isEmpty()) return refuse("Updraft cannot read this screen.", DeviceReasons.REFUSE_PROTECTED)
        if (front != HOME && !canRead(front)) return Verdict.Refuse("${reg.label(front)} does not have \"read\" permission. Turn it on in Apps & permissions.", "perm:read", front, "read")
        return base
    }

    private fun judgeScreen(cmd: Command, base: Verdict, ctx: DeviceContext, reg: dev.updraft.core.policy.AppRegistry): Verdict {
        val a = cmd.args
        val verb = cmd.verb
        val front = ctx.frontApp.id
        val target = ctx.target
        val homeKey = verb == Verb.PRESS && a.key == "home"
        val credential = facts.credential()

        if (ctx.origin == Origin.MODEL && !modelMayAct && base !is Verdict.Simulate) {
            return refuse("Updraft in this build does not act on what a model plans.", DeviceReasons.REFUSE_MODEL_DRIVE)
        }

        // edit, zoom, scrollto and set run for the person's own words only (the stricter reading of G10: no prompt offers them to a model, and a file cannot hold one).
        if (verb in SCREEN_VERBS && ctx.origin != Origin.USER && base !is Verdict.Simulate) {
            return refuse("That runs only for what you say or type yourself.", DeviceReasons.REFUSE_DEVICE_USER_ONLY)
        }
        val opens = target?.json?.get("opens")?.takeIf { it.isTruthy() }?.jsString()
        val openedByName = if (verb == Verb.OPEN) (reg.resolveApp(a.name ?: "") as? AppRef.App)?.id else null
        val frontCat = if (front.isEmpty() || front == HOME) AppCategory.NORMAL else reg.category(front)
        if (!homeKey && (frontCat == AppCategory.PROTECTED || facts.protectedSurface())) {
            return refuse("${reg.label(front)} is a protected screen. Updraft never acts there.", DeviceReasons.REFUSE_PROTECTED, front)
        }
        // Said by the person, `press notifications|quicksettings|recents` is a `system` action (5.3): off, it does not run. A model's line is unchanged.
        if (verb == Verb.PRESS && a.element == null && a.key in DeviceReasons.SURFACE_KEYS && ctx.origin == Origin.USER && !deviceOn(DeviceCap.SYSTEM)) {
            return Verdict.Refuse("The \"${groupWord(DeviceCap.SYSTEM)}\" switch is off. Turn it on in This phone.", DeviceReasons.REFUSE_DEVICE_OFF, null, null)
        }
        for (id in listOfNotNull(opens, openedByName)) {
            if (reg.category(id) == AppCategory.PROTECTED) return refuse("${reg.label(id)} is protected. Updraft never opens it.", DeviceReasons.REFUSE_PROTECTED, id)
        }
        if (verb == Verb.TYPE) {
            val field = if (a.element != null) target else ctx.focused ?: target
            if (credential || field.isSecure()) return refuse("This screen asks for a password or is secure, so Updraft does not type here.", DeviceReasons.REFUSE_SECURE, front)
        }
        // Editing text is typing by another road (5.7): never on a credential screen and never in a secure field. Passwords are the person's own.
        if (verb == Verb.EDIT && (credential || ctx.focused.isSecure())) {
            return refuse("This screen asks for a password or is secure, so Updraft does not edit text here.", DeviceReasons.REFUSE_SECURE, front)
        }

        if (verb == Verb.PRESS && credential && (a.key == "space" || a.key == "backspace")) {
            return refuse("This screen asks for a password or is secure, so Updraft does not edit text here.", DeviceReasons.REFUSE_SECURE, front)
        }

        val reasons = ArrayList<Reason>()
        fun add(code: String, text: String) { if (reasons.none { it.code == code }) reasons.add(Reason(code, text)) }

        val sensitive = frontCat == AppCategory.SENSITIVE || listOfNotNull(opens, openedByName).any { reg.category(it) == AppCategory.SENSITIVE }
        if (sensitive) add(DeviceReasons.SENSITIVE_APP, "this is a sensitive app: every action asks")
        if (credential && !homeKey && verb != Verb.TYPE) add(DeviceReasons.CREDENTIAL_SCREEN, "this screen asks for a password or is secure")
        if (ctx.fidelity != Fidelity.TREE) add(DeviceReasons.LOW_FIDELITY, "the screen is read from pixels, so every action asks")
        if (ctx.frontApp.certainty < 2 && !homeKey) add(DeviceReasons.UNCERTAIN_APP, "Updraft is not sure which app is in front")

        if (nameless(cmd, target) && (ctx.origin != Origin.USER || ask() == AskLevel.EVERY_ACTION)) {
            add(DeviceReasons.NAMELESS, "this control has no name, so Updraft cannot tell what it does")
        }
        if (ctx.origin != Origin.USER && pointing(cmd) && blind(target, front)) {
            add(DeviceReasons.HIDDEN_TARGET, "the model cannot read what this control is, so you decide")
        }
        // With `read` off the reader withholds the dialog title, which is where the ported gate would have found these words.
        if (pointing(cmd) && front != HOME && !canRead(front) && target?.json?.get("risk").jsString() == "credentials") {
            add("credentials", "this control involves a password or sign-in")
        }
        if (ask() == AskLevel.EVERY_ACTION && !homeKey) add(DeviceReasons.ASK_EVERY, "your ask level is Every action")
        // 5.7: the app's own Paste, Copy and Cut buttons move the clipboard, which Updraft never touches. A model or a file that taps one asks first, and Paste (it
        // moves whatever the clipboard holds, perhaps a password or a code, into a field the model chose) only a touch can allow. The person's own "tap Paste" follows the ask level.
        if (ctx.origin != Origin.USER && pointing(cmd)) {
            when (ClipboardWords.kind(target?.name)) {
                ClipboardWords.Kind.PASTE -> add(DeviceReasons.CLIPBOARD_PASTE, "this control pastes whatever is on the clipboard")
                ClipboardWords.Kind.COPY -> add(DeviceReasons.CLIPBOARD_BUTTON, "this control moves the clipboard")
                null -> Unit
            }
        }

        if (verb == Verb.TYPE) {
            val text = a.text ?: ""
            val said = containedIn(text, ctx.task)
            if (!said) {
                val seen = readFrom()
                if (seen.isNotEmpty() && seen != setOf(front)) add(DeviceReasons.CROSS_APP_TEXT, "text the model wrote is going to a different app than the one it read from")
                if (looksLikeUrl(text)) add(DeviceReasons.CROSS_APP_TEXT, "text the model wrote is a web address")
            }
        }

        if (reasons.isEmpty()) return Verdict.Run()
        return Verdict.Confirm(reasons.joinToString("; ") { it.text }, GateMeta(front, null, reasons))
    }

    private fun refuse(reason: String, code: String, app: String? = null) = Verdict.Refuse(reason, code, app, null)

    private fun Element?.isSecure(): Boolean = this != null && (json["secure"].isTruthy() || role == "password")

    private fun pointing(cmd: Command): Boolean =
        cmd.verb == Verb.TAP || cmd.verb == Verb.DOUBLE || cmd.verb == Verb.LONG || cmd.verb == Verb.FOCUS || (cmd.verb == Verb.PRESS && cmd.args.element != null)

    /** The live row has no name in the model view: it is hidden on a credential screen, or it is `sens` and `read` is off for the app in front. */
    private fun blind(target: Element?, front: String): Boolean {
        if (target == null) return false
        if (target.json["hidden"].isTruthy()) return true
        return front != HOME && target.json["sens"].isTruthy() && !canRead(front)
    }

    /** A control the person could not name: a click-like command on a row with no name and no id, or on a point with no row. */
    private fun nameless(cmd: Command, target: Element?): Boolean {
        val a = cmd.args
        if (!pointing(cmd)) return false
        if (target == null) return a.x != null || a.element != null || a.target != null
        val named = target.name.isNotBlank() || !target.json["idName"].jsString().isNullOrBlank()
        return !named
    }

    companion object {
        /** True when [text] reads as a web address: contains `://`, starts with `www.`, or is one word that is a dotted host with a letters-only ending. */
        fun looksLikeUrl(text: String): Boolean {
            val t = text.trim().lowercase(Locale.ROOT)
            if (t.isEmpty()) return false
            if (t.contains("://") || t.startsWith("www.")) return true
            if (t.any { it.isWhitespace() }) return false
            val host = t.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@').substringBefore(':')
            val parts = host.split('.')
            if (parts.size < 2 || parts.any { it.isEmpty() }) return false
            if (!parts.all { p -> p.all { it.isLetterOrDigit() || it == '-' } && !p.startsWith('-') && !p.endsWith('-') }) return false
            val tld = parts.last()
            return tld.length >= 2 && tld.all { it.isLetter() }
        }
    }
}

/** What the person reads when the on-device self-test failed (spec 2.5). The code is `perm:policy`. */
const val SAFETY_FAILED: String = "Updraft's safety check failed on this device, so nothing runs."
