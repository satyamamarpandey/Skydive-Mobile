package dev.updraft.core.i18n

/**
 * The cardinal plural categories of the shipped languages (CLDR), for the counts the interface shows. The JVM has no
 * `Intl.PluralRules`, and the platform's own rules differ between OS versions, so the rules are written out here
 * (spec 2.3: nothing that depends on the platform's Unicode data). Operands: `i` is the integer part, `v` is true when the
 * number has a fraction.
 */
object Plural {
    fun select(tag: String, n: Double): String {
        val abs = Math.abs(n)
        if (!abs.isFinite()) return "other"
        val i = Math.floor(abs)
        val frac = abs != i
        val lang = tag.substringBefore('-')
        return when (lang) {
            "ja", "zh", "id" -> "other"
            "tr" -> if (abs == 1.0) "one" else "other"
            "en", "de", "ur" -> if (i == 1.0 && !frac) "one" else "other"
            "es" -> if (i == 1.0 && !frac) "one" else if (!frac && i != 0.0 && i % 1_000_000 == 0.0) "many" else "other"
            "pt" -> if (i == 0.0 || i == 1.0) "one" else if (!frac && i != 0.0 && i % 1_000_000 == 0.0) "many" else "other"
            "fr" -> if (i == 0.0 || i == 1.0) "one" else if (!frac && i != 0.0 && i % 1_000_000 == 0.0) "many" else "other"
            "hi", "bn" -> if (i == 0.0 || abs == 1.0) "one" else "other"
            "ar" -> when {
                frac -> "other"
                i == 0.0 -> "zero"
                i == 1.0 -> "one"
                i == 2.0 -> "two"
                i % 100 in 3.0..10.0 -> "few"
                i % 100 in 11.0..99.0 -> "many"
                else -> "other"
            }
            "ru" -> when {
                frac -> "other"
                i % 10 == 1.0 && i % 100 != 11.0 -> "one"
                i % 10 in 2.0..4.0 && i % 100 !in 12.0..14.0 -> "few"
                else -> "many"
            }
            else -> if (i == 1.0 && !frac) "one" else "other"
        }
    }
}
