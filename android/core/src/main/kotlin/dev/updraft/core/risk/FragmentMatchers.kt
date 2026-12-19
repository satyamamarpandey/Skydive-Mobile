package dev.updraft.core.risk

import dev.updraft.core.text.isJsSpaceInternal

/**
 * Matches a regex fragment of risk-words.json by hand at one position and returns every end index the fragment can reach
 * (a regex engine would backtrack through them when the boundary after the match fails). No regular expression is used.
 */
fun interface FragmentMatcher {
    fun matchEnds(s: String, at: Int): List<Int>
}

/**
 * The English risk fragments that cannot be written as a finite word list because of an unbounded gap
 * (docs/NATIVE-APPS-SPEC.md 2.3 rule 6). Each is registered by its exact source text from risk-words.json; a source that is
 * not registered makes [forSource] throw, which fails the lexicon load in every test that touches it.
 *
 *   `sign(?:s|ing)?[\s-]*in`   sign in, signs in, signing in, sign-in, sign - in, signin
 *   `log(?:s|ging)?[\s-]*in`   log in, logs in, logging in, log-in, login
 */
object FragmentMatchers {
    private val registry: Map<String, FragmentMatcher> = mapOf(
        """sign(?:s|ing)?[\s-]*in""" to stem("sign", listOf("s", "ing")),
        """log(?:s|ging)?[\s-]*in""" to stem("log", listOf("s", "ging")),
    )

    val sources: Set<String> get() = registry.keys

    fun forSource(source: String): FragmentMatcher =
        registry[source] ?: error("risk fragment not covered by a hand matcher (add one and a test): $source")

    private fun isGap(c: Char): Boolean = c == '-' || isJsSpaceInternal(c.code)

    /** stem, one optional suffix from [suffixes], any run of white space and hyphens, then "in". */
    private fun stem(stem: String, suffixes: List<String>): FragmentMatcher = FragmentMatcher { s, at ->
        if (!s.regionMatches(at, stem, 0, stem.length)) return@FragmentMatcher emptyList()
        val afterStem = at + stem.length
        val starts = suffixes.filter { s.regionMatches(afterStem, it, 0, it.length) }.map { afterStem + it.length } + afterStem
        val ends = ArrayList<Int>(2)
        for (start in starts) {
            var i = start
            while (i < s.length && isGap(s[i])) i++
            if (s.regionMatches(i, "in", 0, 2)) ends.add(i + 2)
        }
        ends
    }
}
