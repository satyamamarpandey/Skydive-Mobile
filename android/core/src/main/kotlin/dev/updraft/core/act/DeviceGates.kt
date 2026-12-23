package dev.updraft.core.act

import dev.updraft.core.agent.containedIn
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.MUTATING
import dev.updraft.core.commands.Verb
import dev.updraft.core.driver.DeviceContext
import dev.updraft.core.driver.DeviceGate
import dev.updraft.core.driver.Fidelity
import dev.updraft.core.driver.Origin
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

    /** Confirmations that only a touch can answer (6.4 rule 5): never by voice. Base reasons (pay, credentials, secure field) are in the set too. */
    val TOUCH_ONLY: Set<String> = setOf(SENSITIVE_APP, CREDENTIAL_SCREEN, CROSS_APP_TEXT, "credentials", "label:pay", "word:pay", "secure-field", "enter:pay", "enter:credentials", "label:credentials", "word:credentials")

    fun touchOnly(v: Verdict): Boolean = v is Verdict.Confirm && (v.meta.cap == "pay" || v.meta.reasons.any { it.code in TOUCH_ONLY })
}

/** What the platform stage may learn about the screen it judges (read live by the surface, never from the model). */
fun interface ScreenFacts {
    fun credential(): Boolean

    /** The window in front is a protected surface (6.2): also a system prompt inside a package that is itself only sensitive. */
    fun protectedSurface(): Boolean = false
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
) : DeviceGate {
    override fun judge(cmd: Command, base: Verdict, ctx: DeviceContext): Verdict {
        if (cmd.verb !in MUTATING || base is Verdict.Refuse) return base
        if (!safetyOk()) return refuse(SAFETY_FAILED, "perm:policy")
        val reg = ctx.registry ?: return refuse("The apps on this phone are not known, so nothing runs.", "perm:policy")
        val a = cmd.args
        val verb = cmd.verb
        val front = ctx.frontApp.id
        val target = ctx.target
        val homeKey = verb == Verb.PRESS && a.key == "home"
        val credential = facts.credential()

        if (ctx.origin == Origin.MODEL && !modelMayAct && base !is Verdict.Simulate) {
            return refuse("Updraft in this build does not act on what a model plans.", DeviceReasons.REFUSE_MODEL_DRIVE)
        }

        val opens = target?.json?.get("opens")?.takeIf { it.isTruthy() }?.jsString()
        val openedByName = if (verb == Verb.OPEN) (reg.resolveApp(a.name ?: "") as? AppRef.App)?.id else null
        val frontCat = if (front.isEmpty() || front == HOME) AppCategory.NORMAL else reg.category(front)
        if (!homeKey && (frontCat == AppCategory.PROTECTED || facts.protectedSurface())) {
            return refuse("${reg.label(front)} is a protected screen. Updraft never acts there.", DeviceReasons.REFUSE_PROTECTED, front)
        }
        for (id in listOfNotNull(opens, openedByName)) {
            if (reg.category(id) == AppCategory.PROTECTED) return refuse("${reg.label(id)} is protected. Updraft never opens it.", DeviceReasons.REFUSE_PROTECTED, id)
        }
        if (verb == Verb.TYPE) {
            val field = if (a.element != null) target else ctx.focused ?: target
            if (credential || field.isSecure()) return refuse("This screen asks for a password or is secure, so Updraft does not type here.", DeviceReasons.REFUSE_SECURE, front)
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
