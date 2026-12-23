package dev.updraft.android.release

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Invariant A15 (docs/NATIVE-APPS-SPEC.md 7.2): release builds log nothing derived from screen content, speech or model output. Two layers: no logging call
 * exists in any release source (this scan; it covers `:core` and the `main`, `full` and `play` source sets of `:app`), and R8 removes `android.util.Log`,
 * `println` and `print` from the release build whatever a library or a later change does (`app/proguard-rules.pro`, checked here).
 */
class LoggingBanTest {
    private val roots = listOf("src/main/kotlin", "src/full/kotlin", "src/play/kotlin", "../core/src/main/kotlin").map { File(it) }

    private val sources: List<File> = roots.flatMap { r -> r.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }

    /** The text without comments and without the contents of string literals (a rule is about calls, and a prompt may say "println"). */
    private fun code(text: String): String {
        val noBlock = Regex("/\\*[\\s\\S]*?\\*/").replace(text, "")
        val noLine = noBlock.lines().joinToString("\n") { l -> stripStrings(l).substringBefore("//") }
        return noLine
    }

    private fun stripStrings(line: String): String {
        val sb = StringBuilder()
        var inStr = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (inStr) {
                if (ch == '\\') i++ else if (ch == '"') { inStr = false; sb.append('"') }
            } else {
                if (ch == '"') { inStr = true; sb.append('"') } else sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }

    private val banned: List<Pair<String, Regex>> = listOf(
        "android.util.Log" to Regex("""android\.util\.Log\b"""),
        "Log call" to Regex("""(?<![A-Za-z0-9_.])Log\s*\.\s*(v|d|i|w|e|wtf|println|isLoggable|getStackTraceString)\s*\("""),
        "println" to Regex("""(?<![A-Za-z0-9_.])println\s*\("""),
        "print" to Regex("""(?<![A-Za-z0-9_.])print\s*\("""),
        "printStackTrace" to Regex("""printStackTrace"""),
        "System.out/err" to Regex("""System\s*\.\s*(out|err)\b"""),
        "Timber" to Regex("""\bTimber\b"""),
        "java.util.logging" to Regex("""java\.util\.logging|\bLogger\.getLogger"""),
        "slf4j" to Regex("""org\.slf4j"""),
        "Firebase/Crashlytics/Sentry" to Regex("""Crashlytics|FirebaseAnalytics|io\.sentry|Sentry\.|Bugsnag|ACRA"""),
    )

    private fun violations(files: List<File>, read: (File) -> String = { it.readText() }): List<String> =
        files.flatMap { f -> val c = code(read(f)); banned.filter { (_, re) -> re.containsMatchIn(c) }.map { (name, _) -> "${f.path}: $name" } }

    @Test fun thereAreSourcesToScan() {
        assertTrue("scanned ${sources.size} files", sources.size > 150)
        assertTrue(sources.any { it.path.contains("src/full") } && sources.any { it.path.contains("src/play") } && sources.any { it.path.contains("core/src/main") })
    }

    @Test fun noReleaseSourceLogsAnything() {
        assertEquals(emptyList<String>(), violations(sources))
    }

    @Test fun theScannerFindsDeliberateViolations() {
        val samples = listOf(
            "import android.util.Log", "Log.d(\"t\", x)", "  Log . e (tag, msg)", "println(x)", "print(x)", "e.printStackTrace()", "System.out.println(x)",
            "System.err.print(x)", "Timber.d(x)", "java.util.logging.Logger.getLogger(\"x\")", "Logger.getLogger(\"x\").info(y)", "FirebaseAnalytics.getInstance(c)",
        )
        for (s in samples) {
            val f = File("sample.kt")
            assertTrue(s, violations(listOf(f)) { s }.isNotEmpty())
        }
    }

    @Test fun theScannerLeavesCommentsStringsAndNamesAlone() {
        val ok = listOf(
            "// println(x) is banned", "/* Log.d(x) */", "val s = \"println(x)\"", "val catalog = Catalog.load()", "fun blog() = Blog.d(1)", "val x = footprint(2)",
            "val text = \"Timber \\\" Log.d(\"",
        )
        for (s in ok) assertEquals(s, emptyList<String>(), violations(listOf(File("sample.kt"))) { s })
    }

    @Test fun r8RemovesLogPrintlnAndPrintFromTheReleaseBuild() {
        val rules = File("proguard-rules.pro").readText().lines().filter { !it.trim().startsWith("#") }.joinToString("\n")
        for (needle in listOf("assumenosideeffects class android.util.Log", "int v(...)", "int d(...)", "int i(...)", "int w(...)", "int e(...)", "int wtf(...)", "int println(...)", "assumenosideeffects class java.io.PrintStream", "assumenosideeffects class kotlin.io.ConsoleKt")) {
            assertTrue(needle, rules.contains(needle))
        }
    }

    @Test fun theReleaseBuildTypeUsesTheRulesFile() {
        val g = File("build.gradle.kts").readText()
        assertTrue(g.contains("proguardFiles(getDefaultProguardFile(\"proguard-android-optimize.txt\"), \"proguard-rules.pro\")"))
        assertTrue(g.contains("isMinifyEnabled = true"))
        assertTrue(g.contains("isShrinkResources = true"))
    }

    @Test fun theRulesFileDoesNotUseTheNoOptimizeSwitchThatWouldKeepTheLogCalls() {
        val rules = File("proguard-rules.pro").readText().lines().filter { !it.trim().startsWith("#") }.joinToString("\n")
        // -assumenosideeffects needs optimization; the default file is the optimizing one and nothing here may turn that off
        assertFalse(rules.contains("-dontoptimize"))
        assertFalse(File("build.gradle.kts").readText().contains("proguard-android.txt"))
    }

    @Test fun noBuildFileTurnsOnAnAnalyticsOrCrashSdk() {
        val all = listOf("build.gradle.kts", "../core/build.gradle.kts", "../gradle/libs.versions.toml", "../gradle/allowed-deps.txt").joinToString("\n") { File(it).readText().lowercase() }
        for (w in listOf("firebase", "crashlytics", "sentry", "bugsnag", "acra", "timber", "analytics", "appcenter", "datadog")) assertFalse(w, all.contains(w))
    }
}
