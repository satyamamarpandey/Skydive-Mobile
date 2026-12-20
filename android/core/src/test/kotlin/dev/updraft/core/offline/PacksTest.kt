package dev.updraft.core.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pinned manifest (`models.lock.json`): what is offered, and what is dropped before anything can be downloaded. */
class PacksTest {
    private val a = "model bytes".toByteArray()

    @Test fun theLockFileThatShipsPinsNothingSoNothingIsOffered() {
        val shipped = java.io.File(System.getProperty("updraft.repoRoot") ?: "..", "android/app/models.lock.json").readText()
        val m = PackManifest.parse(shipped)
        assertTrue(m.packs.isEmpty())
        assertTrue(m.problems.isEmpty())
        assertFalse(OfflineRoles.settingVisible(runtimeAvailable = true, manifest = m))
    }

    @Test fun aWellFormedPackIsReadWithItsLicenceAndSize() {
        val p = PackManifest.parse(lockFor("m.litertlm" to a)).packs.single()
        assertEquals("gemma-test", p.id)
        assertEquals(PackKind.LLM, p.kind)
        assertEquals("Apache-2.0", p.license)
        assertEquals(a.size.toLong(), p.totalBytes)
        assertEquals(listOf("models.example.com"), p.hosts)
        assertEquals(sha(a), p.files.single().sha256)
    }

    @Test fun theThreeKindsHaveTheirOwnKeys() {
        assertEquals(PackKind.WHISPER, PackManifest.parse(lockFor("w.onnx" to a, kind = "whisper")).packs.single().kind)
        assertEquals(PackKind.VAD, PackManifest.parse(lockFor("v.onnx" to a, kind = "vad")).packs.single().kind)
    }

    @Test fun aPackWithoutALicenceIsNotOffered() {
        val m = PackManifest.parse(lockFor("m.bin" to a, license = ""))
        assertTrue(m.packs.isEmpty())
        assertTrue(m.problems.single().contains("licence"))
    }

    @Test fun onlyHttpsAddressesWithAHostNameAreAccepted() {
        for (u in listOf("http://models.example.com/m", "ftp://models.example.com/m", "https://user:pw@models.example.com/m", "https://127.0.0.1/m", "https://localhost/m", "https://models.example.com:8443/m", "https://models.example.com/m#x", "file:///m", "//models.example.com/m", "https://exa mple.com/m", "https://[::1]/m", "")) {
            assertFalse(u, PackManifest.httpsUrl(u))
        }
        assertTrue(PackManifest.httpsUrl("https://huggingface.co/org/model/resolve/main/m.litertlm"))
        val bad = lockFor("m.bin" to a).replace("https://models.example.com/m.bin", "http://models.example.com/m.bin")
        assertTrue(PackManifest.parse(bad).packs.isEmpty())
    }

    @Test fun fileNamesCannotLeaveTheirFolder() {
        for (n in listOf("../m.bin", "/etc/passwd", "a//b", "a/./b", ".", "", "m bin", "m\u0000")) {
            val text = lockFor("m.bin" to a).replace("\"file\":\"m.bin\"", "\"file\":\"${n.replace("\u0000", "\\u0000")}\"")
            assertTrue(n, PackManifest.parse(text).packs.isEmpty())
        }
    }

    @Test fun aHashThatIsNotSixtyFourLowercaseHexDigitsIsRefused() {
        for (h in listOf("", "abc", sha(a).uppercase(), sha(a) + "0", "g".repeat(64))) {
            assertTrue(h, PackManifest.parse(lockFor("m.bin" to a).replace(sha(a), h)).packs.isEmpty())
        }
    }

    @Test fun sizesMustBePositiveWholeAndBelowTheCap() {
        for (n in listOf("0", "-5", "1.5", "99999999999999")) {
            assertTrue(n, PackManifest.parse(lockFor("m.bin" to a).replace("\"bytes\":${a.size}", "\"bytes\":$n")).packs.isEmpty())
        }
    }

    @Test fun duplicateIdsAndDuplicateFilesAreDropped() {
        val dupFile = lockFor("m.bin" to a, "m.bin" to a)
        assertTrue(PackManifest.parse(dupFile).packs.isEmpty())
        val two = """{"schema":1,"models":{"offline":[{"id":"x","label":"A","license":"MIT","files":[{"file":"a","url":"https://m.example.com/a","bytes":1,"sha256":"${sha(a)}"}]},{"id":"x","label":"B","license":"MIT","files":[{"file":"b","url":"https://m.example.com/b","bytes":1,"sha256":"${sha(a)}"}]}]}}"""
        assertTrue(PackManifest.parse(two).packs.isEmpty())
    }

    @Test fun garbageAndOtherSchemasOfferNothing() {
        for (t in listOf(null, "", "not json", "[]", """{"schema":2,"models":{}}""", """{"schema":1}""")) assertTrue(PackManifest.parse(t).packs.isEmpty())
        assertNull(PackManifest.EMPTY.find("x"))
    }

    @Test fun theFingerprintChangesWithAnyPinnedByte() {
        val p = PackManifest.parse(lockFor("m.bin" to a)).packs.single()
        val q = PackManifest.parse(lockFor("m.bin" to (a + 1))).packs.single()
        assertNotEquals(p.fingerprint, q.fingerprint)
        assertEquals(p.fingerprint, PackManifest.parse(lockFor("m.bin" to a)).packs.single().fingerprint)
        assertNotNull(p.fingerprint)
    }
}
