package dev.updraft.android.release

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The release build: signing from the environment only, R8 rules that keep the build honest, nothing secret in the tree (docs/NATIVE-APPS-SPEC.md 12.1 A16). */
class ReleaseConfigTest {
    private val gradle = File("build.gradle.kts").readText()
    private val androidRoot = File("..")
    private val rules = File("proguard-rules.pro").readText().lines().filter { !it.trim().startsWith("#") }.joinToString("\n")

    /** The `signingConfigs` block of the app's build file, comments removed. */
    private val signing: String = gradle.substringAfter("signingConfigs {").substringBefore("buildTypes {").lines().filter { !it.trim().startsWith("//") }.joinToString("\n")

    @Test fun theKeystoreAndItsThreeSecretsAreReadFromTheEnvironmentOnly() {
        for (name in listOf("UPDRAFT_KEYSTORE", "UPDRAFT_KEYSTORE_PASSWORD", "UPDRAFT_KEY_ALIAS", "UPDRAFT_KEY_PASSWORD")) assertTrue(name, signing.contains("\"$name\""))
        assertTrue(signing.contains("providers.environmentVariable"))
    }

    @Test fun noPasswordAliasOrPathIsALiteralInTheBuildFile() {
        val assigns = Regex("""(storePassword|keyPassword|keyAlias|storeFile)\s*=\s*(.+)""").findAll(signing).map { it.groupValues[1] to it.groupValues[2].trim() }.toList()
        assertEquals(setOf("storePassword", "keyPassword", "keyAlias", "storeFile"), assigns.map { it.first }.toSet())
        for ((k, v) in assigns) {
            assertFalse("$k is a string literal", v.startsWith("\""))
            assertTrue("$k: $v", v.contains("need(") || v.contains("file(keystore)"))
        }
    }

    @Test fun aKeystoreWithoutItsPasswordsFailsTheBuildInsteadOfFallingBack() {
        assertTrue(signing.contains("throw GradleException"))
        assertTrue(signing.contains("UPDRAFT_KEYSTORE is set, so"))
    }

    @Test fun theReleaseBuildIsUnsignedWithoutAKeystoreAndDebugSignedOnlyOnRequest() {
        val release = gradle.substringAfter("buildTypes {").substringBefore("buildFeatures")
        assertTrue(release.contains("signingConfigs.findByName(\"release\")"))
        assertTrue(release.contains("UPDRAFT_DEBUG_SIGN_RELEASE"))
        assertTrue(release.contains("== \"1\""))
        assertTrue(release.contains("else null"))
    }

    @Test fun theReleaseBuildIsNotDebuggableAndShrinksCodeAndResources() {
        val release = gradle.substringAfter("buildTypes {").substringBefore("buildFeatures")
        assertFalse(release.contains("isDebuggable = true"))
        assertTrue(release.contains("isMinifyEnabled = true"))
        assertTrue(release.contains("isShrinkResources = true"))
    }

    @Test fun noKeystoreOrKeyFileIsInTheTree() {
        val bad = androidRoot.walkTopDown().onEnter { it.name != "build" && it.name != ".gradle" && it.name != ".kotlin" }
            .filter { it.isFile && (it.extension in setOf("jks", "keystore", "p12", "pfx", "pem", "key") || it.name == "keystore.properties") }
            // the throw-away localhost identity of the MockWebServer tests (docs: android/TOOLCHAIN.md, phase A5) is the one allowed file
            .filter { it.name != "test-tls.p12" }.map { it.path }.toList()
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun noBuildFileOrDocumentCarriesACredentialLiteral() {
        val files = listOf("build.gradle.kts", "../core/build.gradle.kts", "../build.gradle.kts", "../settings.gradle.kts", "../gradle.properties") + File("../release").listFiles()!!.map { it.path }
        for (f in files) {
            val t = File(f).readText()
            assertFalse(f, Regex("""(?i)(password|passwd|secret)\s*[=:]\s*["'][^"'$]{4,}["']""").containsMatchIn(t.lines().filter { !it.trim().startsWith("#") && !it.trim().startsWith("//") }.joinToString("\n")))
            assertFalse(f, t.contains("BEGIN PRIVATE KEY") || t.contains("BEGIN RSA PRIVATE KEY"))
        }
    }

    @Test fun theGitignoreKeepsKeystoresOutOfTheRepository() {
        val ignore = File("../../.gitignore").readText()
        assertTrue(ignore.contains("*.keystore") && ignore.contains("*.jks"))
    }

    @Test fun theRulesFileKeepsNothingBroadAndDoesNotTurnOffShrinkingOrObfuscation() {
        for (bad in listOf("-dontobfuscate", "-dontshrink", "-dontoptimize", "-keep class **", "-keep class dev.updraft.** {", "-keepattributes SourceFile", "-printmapping /", "-ignorewarnings")) assertFalse(bad, rules.contains(bad))
        assertFalse("a rule that keeps all of a package", Regex("""-keep\w*\s+class\s+\S*\*\*\s*\{\s*\*;?\s*\}""").containsMatchIn(rules))
    }

    @Test fun aStackTraceOfTheReleaseBuildNamesNoSourceFile() {
        assertTrue(rules.contains("-renamesourcefileattribute \"\""))
    }

    @Test fun theSigningDocumentNamesTheSameFourVariablesAsTheBuild() {
        val doc = File("../release/SIGNING.md").readText()
        for (name in listOf("UPDRAFT_KEYSTORE", "UPDRAFT_KEYSTORE_PASSWORD", "UPDRAFT_KEY_ALIAS", "UPDRAFT_KEY_PASSWORD", "UPDRAFT_DEBUG_SIGN_RELEASE")) {
            assertTrue(name, doc.contains(name))
            assertTrue(name, gradle.contains(name))
        }
        assertTrue(doc.contains("unsigned"))
    }

    @Test fun theTwoFlavorsAreTheOnlyDifferenceInWhatTheModelMayDo() {
        val full = File("src/full/kotlin/dev/updraft/android/Flavor.kt").readText()
        val play = File("src/play/kotlin/dev/updraft/android/Flavor.kt").readText()
        assertTrue(full.contains("MODEL_PLANNED_DRIVE: Boolean = true"))
        assertTrue(play.contains("MODEL_PLANNED_DRIVE: Boolean = false"))
        assertTrue(File("src/full/kotlin/dev/updraft/android/service/ModelDriveSession.kt").isFile)
        assertFalse(File("src/play/kotlin/dev/updraft/android/service/ModelDriveSession.kt").exists())
        assertNotEquals(full, play)
    }

    @Test fun theVersionIsSetInOnePlaceAndTheSelfTestKeyReadsIt() {
        assertTrue(gradle.contains("versionName = \""))
        val adapters = File("src/main/kotlin/dev/updraft/android/data/SafetyAdapters.kt").readText()
        assertTrue(adapters.contains("BuildConfig.VERSION_NAME") && adapters.contains("BuildConfig.VERSION_CODE") && adapters.contains("BuildConfig.FLAVOR"))
    }
}
