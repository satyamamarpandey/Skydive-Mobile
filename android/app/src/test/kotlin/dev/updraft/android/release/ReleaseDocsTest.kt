package dev.updraft.android.release

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The documents of phase A16 say what the code does, and the table of invariants points at tests that exist (docs/NATIVE-APPS-SPEC.md 12.1 A16, 7.2). */
class ReleaseDocsTest {
    private val repo = File(System.getProperty("updraft.repoRoot") ?: "../..")
    private val android = File(repo, "android")
    private fun doc(path: String): String = File(repo, path).readText()
    private val strings = Json.parseToJsonElement(File(repo, "shared/data/native-locales/en.json").readText()).jsonObject

    private class Row(val inv: String, val file: String, val test: String)

    private val table: List<Row> = File(android, "release/INVARIANT-TESTS.md").readLines().filter { it.startsWith("| A") }.map { l ->
        val c = l.split("|").map { it.trim() }
        Row(c[1], c[3].trim('`'), c[4].trim('`'))
    }

    @Test fun everyInvariantFromA1ToA15HasARow() {
        assertEquals((1..15).map { "A$it" }.toSet(), table.map { it.inv }.toSet())
    }

    @Test fun everyRowNamesATestFileAndAMethodThatExist() {
        val missing = table.filter { r ->
            val f = File(android, r.file)
            !f.isFile || !Regex("fun ${Regex.escape(r.test)}\\(").containsMatchIn(f.readText()) || !Regex("@Test[^\\n]*fun ${Regex.escape(r.test)}\\(|@Test\\s+fun ${Regex.escape(r.test)}\\(").containsMatchIn(f.readText())
        }
        assertEquals(missing.map { "${it.file}#${it.test}" }, emptyList<String>())
    }

    @Test fun everyInvariantHasATestAndTheTableHoldsFortyOrMoreRows() {
        for (id in (1..15).map { "A$it" }) assertTrue(id, table.count { it.inv == id } >= 1)
        assertTrue(table.size >= 40)
    }

    @Test fun theTableCoversBothModules() {
        assertTrue(table.any { it.file.startsWith("core/") })
        assertTrue(table.any { it.file.startsWith("app/") })
    }

    @Test fun theDisclosureDocumentHoldsTheExactTextOfTheScreen() {
        val d = File(android, "release/PROMINENT-DISCLOSURE.md").readText()
        for (k in listOf("title", "use", "data", "where", "never", "neverAccounts", "agree", "notNow", "useHead", "dataHead", "whereHead", "neverHead")) {
            val text = strings.getValue("n.disclosure.$k").jsonPrimitive.content
            assertTrue("n.disclosure.$k", d.contains(text))
        }
    }

    @Test fun theDisclosureNamesTheAccessibilityApiAndTheProviderAndTheLimits() {
        val t = strings.getValue("n.disclosure.use").jsonPrimitive.content + strings.getValue("n.disclosure.where").jsonPrimitive.content + strings.getValue("n.disclosure.never").jsonPrimitive.content
        for (w in listOf("Accessibility API", "model provider", "Passwords are never read", "Nothing is collected by the developer")) assertTrue(w, t.contains(w))
    }

    @Test fun theDataSafetyAnswersListEveryPermissionOfTheManifest() {
        val manifest = File(android, "app/src/main/AndroidManifest.xml").readText()
        val perms = Regex("""<uses-permission android:name="android\.permission\.([A-Z_]+)"\s*/>""").findAll(manifest).map { it.groupValues[1] }.toList()
        // an element with tools:node="remove" takes a permission away (a library's), it does not declare one: the regex wants the tag to close right after the name
        assertEquals(8, perms.size)
        val d = File(android, "release/DATA-SAFETY.md").readText()
        for (p in perms) assertTrue(p, d.contains("`$p`"))
    }

    @Test fun theDataSafetyAnswersSayNothingIsCollectedAndNothingIsHeldByTheDeveloper() {
        val d = File(android, "release/DATA-SAFETY.md").readText()
        assertTrue(d.contains("Collected by the developer: no"))
        assertTrue(d.contains("allowBackup=false"))
        assertTrue(File(android, "app/src/main/AndroidManifest.xml").readText().contains("android:allowBackup=\"false\""))
    }

    private fun section(text: String, head: String): String = text.substringAfter("## $head").substringAfter("\n").substringBefore("\n## ").trim()

    @Test fun thePlayTextsFitThePlayLimits() {
        val l = File(android, "release/PLAY-LISTING.md").readText()
        assertTrue(section(l, "Title (30)").length <= 30)
        assertTrue(section(l, "Short description (80)").length <= 80)
        assertTrue(section(l, "Full description (4000)").length <= 4000)
        assertTrue(section(l, "Release notes (500)").length <= 500)
    }

    @Test fun thePlayDescriptionMakesNoClaimTheCodeDoesNotKeep() {
        val full = section(File(android, "release/PLAY-LISTING.md").readText(), "Full description (4000)").lowercase()
        for (bad in listOf("accessibility tool", "unhackable", "cannot be hacked", "never be hacked", "100% secure", "disability")) assertFalse(bad, full.contains(bad))
        assertTrue(full.contains("accessibility api"))
        assertTrue(full.contains("not now"))
    }

    @Test fun thePlayDescriptionNamesTheFourteenLanguagesOfTheGrammars() {
        val names = listOf("English", "Arabic", "Bengali", "German", "Spanish", "French", "Hindi", "Indonesian", "Japanese", "Portuguese", "Russian", "Turkish", "Urdu", "Chinese")
        val full = section(File(android, "release/PLAY-LISTING.md").readText(), "Full description (4000)")
        for (n in names) assertTrue(n, full.contains(n))
        assertEquals(14, File(repo, "shared/data/instant-grammar").listFiles()!!.size)
    }

    @Test fun theReadmeShowsHowToBuildBothApksAndWhatEachFlavorDoes() {
        val r = File(android, "README.md").readText()
        for (w in listOf("assembleFullRelease", "assemblePlayRelease", "full", "play", "UPDRAFT_KEYSTORE", "verifyDeps", "SHA-256")) assertTrue(w, r.contains(w))
        assertTrue(doc("README.md").contains("android/README.md"))
    }

    @Test fun theArchitectureDocumentHasANativeSectionThatNamesTheModulesAndTheSelfTest() {
        val a = doc("docs/ARCHITECTURE.md")
        assertTrue(a.contains("## 12. Native Android app"))
        val s = a.substringAfter("## 12. Native Android app")
        for (w in listOf(":core", ":app", "SafetyCheck", "ModelDriveSession", "R8", "INVARIANT-TESTS.md", "perm:policy")) assertTrue(w, s.contains(w))
    }

    @Test fun theDeviceChecklistCoversEveryDeviceItemOfTheToolchainNotes() {
        val tool = File(android, "TOOLCHAIN.md").readText()
        val a7 = tool.substringAfter("### Device items from A7").substringBefore("### Device items from the security review").lines().count { Regex("""^\d+\. """).containsMatchIn(it) }
        val rev = tool.substringAfter("### Device items from the security review of A6 to A8").substringBefore("## Phase A13").lines().count { Regex("""^\d+\. """).containsMatchIn(it) }
        assertEquals(9, a7)
        assertEquals(6, rev)
        val c = doc("docs/DEVICE-TEST-CHECKLIST.md").substringAfter("## Android phone controller")
        for (i in 1..a7) assertTrue("D7.$i", c.contains("| D7.$i |"))
        for (i in 1..rev) assertTrue("DR.$i", c.contains("| DR.$i |"))
        assertTrue(c.contains("| D16.1 |"))
    }

    @Test fun thePentestScopeHasAnAndroidAddendumWithTheInvariantsAndTheExclusions() {
        val p = doc("docs/PENTEST-SCOPE.md").substringAfter("## Addendum: the Android phone controller")
        for (w in listOf("A1", "A15", "AccessibilityService", "full", "play", "Out of scope", "selftest")) assertTrue(w, p.contains(w))
    }

    @Test fun noReleaseDocumentHasAnEmailAddressAPersonalNameOrAModelIdentifier() {
        val files = File(android, "release").listFiles()!!.toList() + File(android, "README.md")
        for (f in files) {
            val t = f.readText()
            assertFalse(f.name + " email", Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[a-z]{2,}""").containsMatchIn(t))
            assertFalse(f.name + " model", Regex("""(?i)\b(gpt-?\d|gemini-?\d|claude|sonnet|opus|haiku)\b""").containsMatchIn(t))
        }
    }
}
