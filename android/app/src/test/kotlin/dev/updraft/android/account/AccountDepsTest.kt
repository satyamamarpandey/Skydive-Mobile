package dev.updraft.android.account

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/ACCOUNTS-SPEC.md 10.4: the three artifacts, their pinned versions, and what they pull in: a second allowlist beside the first, every coordinate with a checksum. */
class AccountDepsTest {
    private val gradle = File("../gradle")
    private fun sections(f: File): Map<String, List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        var cur: MutableList<String>? = null
        for (line in f.readText().lines()) {
            if (line.startsWith("# ")) cur = out.getOrPut(line.removePrefix("# ").trim()) { ArrayList() } else if (line.isNotBlank()) cur?.add(line.trim())
        }
        return out
    }

    private val base = sections(File(gradle, "allowed-deps.txt"))
    private val extra = sections(File(gradle, "allowed-deps-accounts.txt"))
    private val metadata = File(gradle, "verification-metadata.xml").readText()

    @Test fun theBaseListHoldsNoPlayServicesAndNoCredentialsArtifactSoTheDefaultBuildStillProvesN17() {
        for ((_, mods) in base) for (m in mods) assertTrue(m, !m.startsWith("androidx.credentials") && !m.startsWith("com.google.android.gms") && !m.startsWith("com.google.android.libraries.identity"))
    }

    @Test fun theAccountsListHoldsExactlyTheThreeArtifactsAtThePinnedVersionsAndTheirTransitives() {
        assertEquals(base.keys, extra.keys)
        for ((name, mods) in extra) {
            assertEquals("$name is sorted", mods.sorted(), mods)
            assertTrue(name, "androidx.credentials:credentials:1.6.0" in mods)
            assertTrue(name, "androidx.credentials:credentials-play-services-auth:1.6.0" in mods)
            assertTrue(name, "com.google.android.libraries.identity.googleid:googleid:1.2.1" in mods)
            // the four declared transitives of the spec (the alpha among them) and the Play services base it needs
            for (m in listOf("com.google.android.gms:play-services-auth:21.1.1", "com.google.android.gms:play-services-fido:21.0.0", "com.google.android.gms:play-services-auth-blockstore:16.4.0", "com.google.android.gms:play-services-identity-credentials:16.0.0-alpha08")) assertTrue("$name $m", m in mods)
            assertTrue("no overlap with the base list: it holds only what is added", mods.none { it in (base[name] ?: emptyList()) })
        }
    }

    @Test fun theNewestStableReleaseIsPinnedNotTheAlpha() {
        val toml = File(gradle, "libs.versions.toml").readText()
        assertTrue(toml.contains("credentials = \"1.6.0\"") && toml.contains("googleid = \"1.2.1\""))
        assertFalse(toml.contains("1.7.0-alpha"))
        // the dependency is declared only behind the flag
        val g = File("build.gradle.kts").readText()
        val block = g.substringAfter("if (accountsGoogle) {").substringBefore("}")
        assertTrue(block.contains("libs.androidx.credentials") && block.contains("libs.googleid") && block.contains("libs.androidx.credentials.play.services.auth"))
        assertEquals("nowhere else", 1, Regex("""implementation\(libs\.googleid\)""").findAll(g).count())
    }

    @Test fun everyAddedCoordinateHasAChecksumInTheVerificationMetadata() {
        for ((_, mods) in extra) for (m in mods) {
            val (group, name, version) = m.split(':')
            val comp = Regex("""<component group="${Regex.escape(group)}" name="${Regex.escape(name)}" version="${Regex.escape(version)}">([\s\S]*?)</component>""").find(metadata)
            assertNotNull("$m has no entry in verification-metadata.xml", comp)
            assertTrue("$m has no sha256", Regex("""<sha256 value="[0-9a-f]{64}"""").containsMatchIn(comp!!.groupValues[1]))
        }
        assertTrue(metadata.contains("<verify-metadata>true</verify-metadata>"))
    }

    @Test fun theVerifyTaskKnowsBothLists() {
        val g = File("build.gradle.kts").readText()
        assertTrue(g.contains("allowed-deps-accounts.txt") && g.contains("withAccounts"))
        assertTrue(g.contains("writeAllowedDeps"))
    }
}
