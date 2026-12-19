package dev.updraft.core.commands

import dev.updraft.core.text.fold

/** The outcome of resolving the visible name in `tap "Name"` against the live rows. */
sealed interface NameMatch {
    data class Found(val element: Element) : NameMatch

    /** No row has that name. The batch ends and a new turn starts (docs/NATIVE-APPS-SPEC.md 4.13). */
    data object None : NameMatch

    /** More than one row fits. The batch ends and a new turn starts: the core never guesses between two controls. */
    data class Ambiguous(val count: Int) : NameMatch
}

object NameResolver {
    /**
     * The folded name must equal the folded text; failing that, it must uniquely contain it. [rows] are the actionable rows of
     * the live observation (the caller filters). An empty folded text matches nothing.
     */
    fun resolve(text: String, rows: List<Element>): NameMatch {
        val want = fold(text)
        if (want.isEmpty()) return NameMatch.None
        val folded = rows.map { it to fold(it.name) }
        val equal = folded.filter { it.second == want }
        if (equal.size == 1) return NameMatch.Found(equal[0].first)
        if (equal.size > 1) return NameMatch.Ambiguous(equal.size)
        val contain = folded.filter { it.second.contains(want) }
        return when (contain.size) {
            0 -> NameMatch.None
            1 -> NameMatch.Found(contain[0].first)
            else -> NameMatch.Ambiguous(contain.size)
        }
    }

    /** `waitfor` and `expect`: is there a row whose folded name contains the folded text? */
    fun isOnScreen(text: String, rows: List<Element>): Boolean {
        val want = fold(text)
        if (want.isEmpty()) return false
        return rows.any { fold(it.name).contains(want) }
    }
}
