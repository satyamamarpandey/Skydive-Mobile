package dev.updraft.core.confirm

import dev.updraft.core.act.DeviceReasons
import dev.updraft.core.gate.Verdict

/**
 * Who may answer a confirmation, and what a hands-free session may answer by itself (docs/NATIVE-APPS-SPEC.md 6.3 and 6.4).
 *
 * Pure functions of the verdict. They only ever make a verdict *harder* to answer than the pill's default or answer it earlier for the
 * short list the spec names; nothing here can change what the gate decided.
 */
object ConfirmPolicy {
    /** A voice may answer a confirmation unless it is touch only: pay, credentials, sensitive apps, credential screens, cross-app text, a secure field (6.4 rule 5). */
    fun voiceAllowed(v: Verdict): Boolean = v is Verdict.Confirm && !DeviceReasons.touchOnly(v)

    /** The capabilities whose confirmation a hands-free session answers itself, announced and logged (6.3, I3a). */
    val HANDS_FREE_CAPS: Set<String> = setOf("send", "call", "delete", "camera", "microphone")

    /**
     * The reason codes a hands-free session may answer: the structural or word risk of those capabilities, Enter and a line break in a
     * field with an enter risk, and the plain *Every action* ask. Anything else, including a code this list has never heard of, asks.
     */
    private fun loosenable(code: String): Boolean = when {
        code == DeviceReasons.ASK_EVERY -> true
        code == "linebreak" -> true
        code.startsWith("label:") -> code.substringAfter(':') in HANDS_FREE_CAPS
        code.startsWith("word:") -> code.substringAfter(':') in HANDS_FREE_CAPS
        code.startsWith("enter:") -> code.substringAfter(':') in HANDS_FREE_CAPS
        else -> false
    }

    /**
     * True when a hands-free session answers this confirmation itself: it is a confirmation, it is not touch only, its capability (if any)
     * is one of [HANDS_FREE_CAPS], and every reason it carries is [loosenable]. A confirmation with no reason at all asks (nothing says why
     * it is safe). Note what is missing on purpose: a nameless control, a hidden target, mixed script, an unlabelled control, a low
     * fidelity, an app Updraft is unsure about and cross-app text always ask, whoever chose the control.
     */
    fun handsFreeMayAnswer(v: Verdict): Boolean {
        if (v !is Verdict.Confirm) return false
        if (DeviceReasons.touchOnly(v)) return false
        val cap = v.meta.cap
        if (cap != null && cap !in HANDS_FREE_CAPS) return false
        val reasons = v.meta.reasons
        if (reasons.isEmpty()) return false
        if (!reasons.all { loosenable(it.code) }) return false
        // A bare line break or Enter that names no capability is not an "enter risk": it asks.
        if (reasons.any { it.code == "linebreak" } && cap == null) return false
        return true
    }
}
