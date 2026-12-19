package dev.updraft.core.gate

import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.GUIDE_VERBS
import dev.updraft.core.commands.MUTATING
import dev.updraft.core.commands.OBSERVE_VERBS
import dev.updraft.core.commands.ParseError
import dev.updraft.core.commands.ParsedLine
import dev.updraft.core.commands.Verb
import dev.updraft.core.policy.AppId
import dev.updraft.core.policy.AppRef
import dev.updraft.core.policy.AppRegistry
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.Caps
import dev.updraft.core.policy.HOME
import dev.updraft.core.policy.Surface
import dev.updraft.core.risk.RiskLexicon
import dev.updraft.core.text.displayText
import dev.updraft.core.text.fold
import dev.updraft.core.text.isTruthy
import dev.updraft.core.text.jsString
import dev.updraft.core.text.mixedScript
import dev.updraft.core.text.stringOrNull

/** The category of risk a text names, in any shipped language, or null (`classify` of js/safety.js). */
fun classify(text: String?, lexicon: RiskLexicon = RiskLexicon.default): String? = lexicon.classify(text)?.id

fun isRisky(text: String?, lexicon: RiskLexicon = RiskLexicon.default): Boolean = lexicon.isRisky(text)

/**
 * The safety gate: every command passes here before it runs, and this is the only place that decides whether it runs
 * (js/safety.js, docs/NATIVE-APPS-SPEC.md 2.4). The algorithm is the PWA's, ported unchanged; [registry] answers the questions
 * about apps. The platform rules of spec 6 are a second stage (`deviceGate`) that runs after this one and can only make a
 * verdict stricter.
 *
 *  1. Mode. Guide shows and never acts: every verb outside `GUIDE_VERBS` is refused in code.
 *  2. Permissions (fail closed): the front app and the app a tap would open must be enabled, and the capability the target
 *     needs must be on. A refusal is terminal for the run (`perm:` codes).
 *  3. Risk: structural labels first, then a word fallback on the normalised name and dialog text, in every shipped language.
 *     Risky steps need a confirmation every time, even with the capability on.
 *  4. Dry-run plans every action and runs none of them.
 *
 * Verbs the native grammar added: the observe-only ones (`waitfor`, `expect`, `look`: [OBSERVE_VERBS]) are neither acting nor
 * Guide verbs. Decision (spec 4.13 and 4.14): they change nothing, so they need no capability and no confirmation and run in
 * Drive and Dry-run; Guide refuses them with the rule of step 1 (Guide questions always get their frame, 4.12, so `look` is
 * not needed there, and `waitfor` or `expect` only make sense in a plan that acts); they are refused on a screenshot; and
 * because they read the screen they fail closed like acting verbs when the policy cannot be read. What they may compare
 * against is the model view only (the policy-filtered table), never the raw tree: that is the driver's duty (A7, A8) and is
 * stated here because the gate cannot see the text.
 */
class SafetyGate(val registry: AppRegistry, private val lexicon: RiskLexicon = RiskLexicon.default) {

    fun gate(cmd: ParsedLine?, ctx: GateContext = GateContext()): Verdict {
        if (cmd == null) return refuse("empty", "parse")
        if (cmd is ParseError) return refuse(cmd.error, "parse")
        cmd as Command
        val verb = cmd.verb
        if (ctx.mode == Mode.GUIDE && verb !in GUIDE_VERBS) return refuse("Guide mode shows and never acts", "mode:guide")
        if (verb in OBSERVE_VERBS) return observe(ctx)
        if (verb !in MUTATING) return Verdict.Run()
        if (ctx.surface == Surface.PHOTO) return refuse("A screenshot cannot be tapped", "mode:photo")

        // ---------- permission stage (fail closed) ----------
        val p = ctx.policy ?: return refuse("Permissions could not be read, so nothing runs.", "perm:policy")
        val a = cmd.args
        var target: Element? = when (val t = ctx.target) {
            is TargetRef.Given -> t.element
            TargetRef.Derive -> a.element ?: a.x?.let { x -> ctx.elementAt?.invoke(x, a.y ?: Double.NaN) }
        }
        // `tap "Name"` carries a name until the Actor resolves it to a live control. A name that was not resolved has no
        // target to judge, so it never runs (native grammar, 4.13).
        if (target == null && a.target != null && (verb == Verb.TAP || verb == Verb.LONG || verb == Verb.FOCUS)) {
            return refuse("The name was not matched to a control on the screen, so nothing runs.", "unresolved")
        }
        val focused = ctx.focused
        val front = ctx.app

        var skipToRisk = false
        if (verb == Verb.PRESS && a.key == "home") {
            skipToRisk = true
        } else if (target != null && target.str("system") == "home") {
            skipToRisk = true
        } else if (verb == Verb.OPEN) {
            when (val resolved = registry.resolveApp(a.name ?: "")) {
                AppRef.Home, null -> skipToRisk = true
                is AppRef.App -> {
                    if (!p.appEnabled(resolved.id)) return notPermitted(resolved.id)
                    skipToRisk = true
                }
            }
        }

        var risk = Risk(null, emptyList())
        if (!skipToRisk) {
            if (front.isEmpty()) return refuse("Permissions could not be read, so nothing runs.", "perm:policy")
            if (front != HOME && !p.appEnabled(front)) return notPermitted(front)
            val opens = target?.json?.get("opens")
            if (opens.isTruthy()) {
                val id = opens.jsString() ?: ""
                if (!p.appEnabled(id)) return notPermitted(id)
            }
            if (front != HOME) {
                if (!p.can(registry, front, Cap.ACT)) return lacks(Cap.ACT, front)
                risk = riskOf(cmd, target, focused, ctx.surface)
                val c = Cap.of(risk.cap)
                if (c != null && registry.offers(front, c) && !p.can(registry, front, c)) return lacks(c, front)
            } else {
                // Nothing risky is reachable from the home screen itself.
                risk = riskOf(cmd, target, focused, ctx.surface).copy(cap = null)
            }
        }

        val reasonText = risk.reasons.joinToString("; ") { it.text }
        val meta = GateMeta(front, risk.cap, risk.reasons)
        if (ctx.mode == Mode.DRY_RUN) {
            return Verdict.Simulate(if (risk.confirm) "would ask first: $reasonText" else "dry run", meta)
        }
        if (risk.confirm) return Verdict.Confirm(reasonText, meta)
        return Verdict.Run(meta)
    }

    private fun observe(ctx: GateContext): Verdict {
        if (ctx.surface == Surface.PHOTO) return refuse("A screenshot cannot be observed live", "mode:photo")
        if (ctx.policy == null) return refuse("Permissions could not be read, so nothing runs.", "perm:policy")
        return Verdict.Run()
    }

    private fun refuse(reason: String, code: String, app: AppId? = null, cap: Cap? = null) = Verdict.Refuse(reason, code, app, cap?.id)

    private fun labelOf(id: AppId): String = if (id == HOME) "Home screen" else registry.label(id)

    private fun notPermitted(id: AppId) = refuse("${labelOf(id)} is not permitted. Turn it on in Apps & permissions.", "perm:app", id)

    private fun lacks(cap: Cap, id: AppId) = refuse("${labelOf(id)} does not have \"${Caps.label(cap)}\" permission.", "perm:${cap.id}", id, cap)

    /** What a command lands on and what it needs. [cap] is a wire id: a risk label the gate does not know stays a string. */
    internal data class Risk(val cap: String?, val reasons: List<Reason>) {
        val confirm: Boolean get() = reasons.isNotEmpty()
    }

    /**
     * What a command lands on and what it needs. Each reason is a stable code for the interface and English text for the
     * model and the log. On the phone surface an actionable target without a structural risk label never runs without a
     * confirmation (I12, E22): labelled controls are always gated, unlabelled controls always ask.
     */
    internal fun riskOf(cmd: Command, target: Element?, focused: Element?, surface: Surface?): Risk {
        val a = cmd.args
        val verb = cmd.verb
        val reasons = ArrayList<Reason>()
        var cap: String? = null
        val clicks = verb == Verb.TAP || verb == Verb.DOUBLE || verb == Verb.LONG || (verb == Verb.PRESS && a.element != null)

        if (verb == Verb.TYPE) {
            val field = if (a.element != null) target else focused ?: target
            if ('\n' in (a.text ?: "")) {
                reasons.add(Reason("linebreak", "the text has a line break, which presses Enter"))
                enterRiskOf(field)?.let { cap = it }
            }
            if (field != null && (field.truthy("secure") || field.str("role") == "password")) {
                reasons.add(Reason("secure-field", "this types into a password field"))
            }
        }
        if (verb == Verb.PRESS && a.key == "enter") {
            val er = enterRiskOf(focused)
            if (er != null && focused != null) {
                cap = er
                val nm = displayText(focused.text("name"))
                reasons.add(Reason("enter:$er", "Enter in ${nm.ifEmpty { "this field" }} ${PHRASE[er] ?: "sends it"}", mapOf("name" to nm)))
            }
        }
        if (clicks && target != null) {
            val name = displayText(target.text("name"))
            val label = target.str("risk")
            when {
                label == "none" -> Unit // labelled as harmless: the word fallback is not applied
                label == "settings" -> cap = "settings"
                label != null && label in STRUCTURAL -> {
                    cap = label
                    reasons.add(Reason("label:$label", "\"$name\" ${PHRASE.getValue(label)}", mapOf("name" to name)))
                }
                else -> {
                    // No (known) label: judge the words, in every shipped language.
                    var c = classify(name, lexicon)
                    var via = name
                    val dialog = target.str("dialog")
                    if (c == null && !dialog.isNullOrEmpty()) {
                        c = classify(dialog, lexicon)
                        via = "dialog: ${displayText(dialog)}"
                    }
                    if (backsOut(name)) c = null // removes the capability need, not the confirmation
                    if (c == "credentials") {
                        reasons.add(Reason("credentials", "\"$name\" involves a password or sign-in", mapOf("name" to name)))
                    } else if (c != null) {
                        cap = c
                        reasons.add(Reason("word:$c", "\"$name\" can $c ($via)", mapOf("category" to c, "name" to name)))
                    }
                    if (mixedScript(name)) reasons.add(Reason("mixed-script", "\"$name\" mixes alphabets, which can hide what it does", mapOf("name" to name)))
                    if (surface == Surface.PHONE) reasons.add(Reason("unlabelled", "this control has no safety label"))
                }
            }
        }
        return Risk(cap, reasons)
    }

    /** `backsOut` of js/safety.js: a control named "Cancel" or "Not now" removes the capability need (never the confirmation). */
    private fun backsOut(rawName: String): Boolean {
        val t = displayText(rawName)
        if (t.isEmpty() || mixedScript(t)) return false
        if (matchesBacksOut(t) && classify(t.substring(leadingBackLength(t)), lexicon) == null) return true
        return fold(t) in lexicon.allBackWords && classify(t, lexicon) == null
    }

    private fun enterRiskOf(el: Element?): String? {
        if (el == null) return null
        val er = el.json["enterRisk"]
        if (er.isTruthy()) return er.jsString() ?: "true"
        if (el.truthy("sends")) return "send"
        return null
    }

    private companion object {
        val STRUCTURAL = setOf("send", "call", "delete", "pay", "camera", "microphone")
        val PHRASE = mapOf(
            "send" to "sends a message",
            "call" to "places a call",
            "delete" to "deletes something",
            "pay" to "places an order",
            "camera" to "attaches a photo",
            "microphone" to "records a voice message",
            "credentials" to "involves a password or sign-in",
        )
    }
}

// ---------- the two English back-out patterns of js/safety.js, by hand (no regular expression, spec 2.3 rule 1) ----------

private fun isWord(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'

/** `\b` after the match of length [end] in [s]: the last character was a word character, so the next must not be one. */
private fun boundaryAfter(s: String, end: Int): Boolean = end >= s.length || !isWord(s[end])

private fun asciiLower(s: String): String {
    val sb = StringBuilder(s.length)
    for (c in s) sb.append(if (c in 'A'..'Z') c + 32 else c)
    return sb.toString()
}

/**
 * `/^(cancel|no|not now|don['’]?t\b.*|keep\b.*|close|back|dismiss|never mind)$/i`. The `i` flag without `u` folds ASCII only.
 * [t] has no line breaks (it went through `displayText`), so `.*` reaches the end.
 */
private fun matchesBacksOut(t: String): Boolean {
    val s = asciiLower(t)
    if (s in setOf("cancel", "no", "not now", "close", "back", "dismiss", "never mind")) return true
    for (head in listOf("don't", "don\u2019t", "dont")) if (s.startsWith(head) && boundaryAfter(s, head.length)) return true
    return s.startsWith("keep") && boundaryAfter(s, 4)
}

/** The length of `LEADING_BACK` (`/^(cancel|not now|never mind|don['’]?t|dismiss|close|keep|back|no)\b/i`) at the start of [t], or 0. */
private fun leadingBackLength(t: String): Int {
    val s = asciiLower(t)
    for (head in listOf("cancel", "not now", "never mind", "don't", "don\u2019t", "dont", "dismiss", "close", "keep", "back", "no")) {
        if (s.startsWith(head) && boundaryAfter(s, head.length)) return head.length
    }
    return 0
}

// Element rows are JSON objects: these read a field the way the gate does, without trusting its type.
internal fun Element.str(key: String): String? = json[key].stringOrNull()

internal fun Element.truthy(key: String): Boolean = json[key].isTruthy()

/** `displayText`'s input for a field: a string, or what `String()` makes of a number; missing is empty. */
internal fun Element.text(key: String): String? = json[key].jsString()
