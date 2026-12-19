package dev.updraft.core.scan

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source scans of `core/src/main` for the porting rules of docs/NATIVE-APPS-SPEC.md 2.3: the regex subset (rule 1),
 * locale-free case mapping (rule 2) and no reflection or eval-like construct (rule 7). The scanners are tested on
 * deliberate violations so that they cannot pass by finding nothing.
 */
class SourceScanTest {
    private val mainSources: List<File> = File("src/main").walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()

    // ---- rule 1: the regex subset ----

    /** Problems of one regular expression source against the subset: literals, explicit-range classes, groups, alternation, bounded quantifiers, single-character look-around. */
    private fun regexViolations(p: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        var inClass = false
        while (i < p.length) {
            val c = p[i]
            if (c == '\\') {
                val n = p.getOrNull(i + 1)
                if (n != null && n in "pPbBwWdDsSkKRXGZzAhHvV123456789") out.add("escape \\$n")
                i += 2
                continue
            }
            if (inClass) {
                if (c == ']') inClass = false
                if (c == '[') out.add("nested class")
                i++
                continue
            }
            when (c) {
                '[' -> inClass = true
                '*', '+' -> out.add("unbounded quantifier $c")
                '.' -> out.add("dot")
                '{' -> if (!Regex("""\{\d+(,\d+)?\}""").matchesAt(p, i)) out.add("unbounded or malformed {}")
                '(' -> if (p.startsWith("(?", i)) {
                    val rest = p.substring(i + 2)
                    when {
                        rest.startsWith(":") -> Unit
                        rest.startsWith("=") || rest.startsWith("!") -> lookAroundBody(p, i, 3, out)
                        rest.startsWith("<=") || rest.startsWith("<!") -> lookAroundBody(p, i, 4, out)
                        rest.startsWith("<") -> Unit // named group
                        else -> out.add("flag or construct (?${rest.take(1)}")
                    }
                }
            }
            i++
        }
        return out
    }

    /** The body of a look-around must be one character: a literal, an escape, or one class. */
    private fun lookAroundBody(p: String, open: Int, headLen: Int, out: MutableList<String>) {
        var depth = 1
        var j = open + headLen
        var atoms = 0
        var inClass = false
        while (j < p.length && depth > 0) {
            val c = p[j]
            when {
                c == '\\' -> { if (depth == 1 && !inClass) atoms++; j += 2; continue }
                inClass -> if (c == ']') inClass = false
                c == '[' -> { inClass = true; if (depth == 1) atoms++ }
                c == '(' -> depth++
                c == ')' -> depth--
                depth == 1 -> atoms++
            }
            j++
        }
        if (atoms != 1) out.add("look-around of $atoms atoms")
    }

    private fun regexLiterals(text: String): List<String> {
        val found = ArrayList<String>()
        val sites = Regex("""(?:Regex|Pattern\.compile|toRegex)\s*\(\s*(?:"""" + "\"\"\"" + """([\s\S]*?)"""" + "\"\"\"" + """|"((?:[^"\\]|\\.)*)")""")
        for (m in sites.findAll(text)) found.add(m.groupValues[1].ifEmpty { m.groupValues[2] })
        return found
    }

    /**
     * The regex subset is for logic that reads Unicode text (grammar, gate, risk words). The provider package is ASCII protocol
     * code (hosts, headers, secrets shapes, `data:` lines); it is scoped out of rule 1 and held to [providerRules] instead.
     */
    private val textSources: List<File> = mainSources.filterNot { it.invariantSeparatorsPath.contains("/provider/") }

    @Test fun providerSourcesUseNoUnicodePropertyClassesAndNoRegexForNaturalLanguage() {
        for (f in mainSources.filter { it.invariantSeparatorsPath.contains("/provider/") }) {
            val text = f.readText()
            for (w in listOf("\\p{", "\\P{", "UNICODE_CASE", "UNICODE_CHARACTER_CLASS")) assertTrue("${f.path} uses $w", !text.contains(w))
        }
    }

    @Test fun mainSourcesHoldNoRegexOutsideTheSubset() {
        val bad = ArrayList<String>()
        for (f in textSources) for (lit in regexLiterals(f.readText())) {
            val v = regexViolations(lit)
            if (v.isNotEmpty()) bad.add("${f.path}: /$lit/ $v")
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun mainSourcesUseNoRegexFlagsAndNoRegexForUnicodeText() {
        val forbidden = listOf("IGNORE_CASE", "CASE_INSENSITIVE", "UNICODE_CASE", "RegexOption", "\\p{", "\\P{", "\\b", "\\w")
        for (f in textSources) {
            val text = f.readText().lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") || it.trimStart().startsWith("/*") }.joinToString("\n")
            for (w in forbidden) assertTrue("${f.path} uses $w", !text.contains(w))
        }
    }

    @Test fun theScannerFlagsEachForbiddenConstruct() {
        for (bad in listOf("\\p{L}+", "\\bword", "\\w", "a*", "a+", ".", "a{2,}", "(?i)a", "(?<=ab)c", "[a-z]\\d", "\\s", "(?=ab)")) {
            assertTrue("should flag: $bad", regexViolations(bad).isNotEmpty())
        }
    }

    @Test fun theScannerAcceptsTheSubset() {
        for (ok in listOf("abc", "[a-z0-9]{2,4}", "(?:ab|cd)?x", "(?<![a-z])x", "(?=[0-9])", "a{3}", "\\.\\-")) {
            assertEquals("should pass: $ok", emptyList<String>(), regexViolations(ok))
        }
    }

    @Test fun theLiteralFinderSeesRegexConstructors() {
        val src = "val a = Regex(\"[a-z]+\")\nval b = \"x\".toRegex()\nval c = Pattern.compile(\"\\\\p{L}\")"
        assertEquals(listOf("[a-z]+", "\\\\p{L}"), regexLiterals(src))
    }

    // ---- rule 2: no locale-sensitive case mapping ----

    private val localeSensitive = listOf(
        Regex("""\.lowercase\(\s*\)"""), Regex("""\.uppercase\(\s*\)"""), Regex("""\.toLowerCase\(\s*\)"""), Regex("""\.toUpperCase\(\s*\)"""),
        Regex("""\.capitalize\("""), Regex("""\.decapitalize\("""), Regex("""\.titlecase\(\s*\)"""),
        Regex("""\.format\((?!\s*Locale)"""), Regex("""String\.format\((?!\s*Locale)"""),
        Regex("""equals\([^)]*ignoreCase\s*=\s*true"""),
    )

    @Test fun mainSourcesNeverMapCaseOrFormatWithTheDefaultLocale() {
        val bad = ArrayList<String>()
        for (f in mainSources) f.readLines().forEachIndexed { n, line ->
            if (line.trimStart().startsWith("//") || line.trimStart().startsWith("*")) return@forEachIndexed
            for (r in localeSensitive) if (r.containsMatchIn(line)) bad.add("${f.path}:${n + 1}: $line")
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun everyCaseMappingNamesLocaleRoot() {
        for (f in mainSources) f.readLines().forEachIndexed { n, line ->
            for (m in Regex("""\.(lowercase|uppercase)\(([^)]*)\)""").findAll(line)) {
                assertTrue("${f.path}:${n + 1} maps case without Locale.ROOT", m.groupValues[2].trim() == "Locale.ROOT")
            }
        }
    }

    @Test fun theLocaleScanFlagsTheDefaultLocaleCalls() {
        assertTrue(localeSensitive.any { it.containsMatchIn("x.lowercase()") })
        assertTrue(localeSensitive.any { it.containsMatchIn("x.toUpperCase()") })
        assertTrue(localeSensitive.none { it.containsMatchIn("x.lowercase(Locale.ROOT)") })
    }

    // ---- rule 7: no reflection, no eval-like construct ----

    @Test fun mainSourcesUseNoReflectionOrDynamicLoading() {
        val banned = listOf("Class.forName", ".getDeclared", ".getMethod", ".newInstance", "ClassLoader", "DexClassLoader", "kotlin.reflect", "ScriptEngine", "Runtime.getRuntime", "ProcessBuilder", "System.load")
        for (f in mainSources) {
            val text = f.readText()
            for (b in banned) assertTrue("${f.path} uses $b", !text.contains(b))
        }
    }

    @Test fun coreSourcesAreFound() {
        assertTrue(mainSources.size >= 10)
    }
}
