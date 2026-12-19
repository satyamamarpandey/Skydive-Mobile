package dev.updraft.android.data

import dev.updraft.android.JvmKeyProvider
import dev.updraft.android.tempDir
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The key vault of spec 7.4: round trip, tamper, wrong key, wrong additional data, lock. The Keystore is replaced by a JVM AES key. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 37])
class SealedVaultTest {
    private val secrets = mapOf("openai" to "sk-test-AAAAAAAAAAAAAAAAAAAA", "anthropic" to "sk-ant-BBBBBBBBBBBBBBBBBB")

    private fun vault(dir: File = tempDir(), keys: JvmKeyProvider = JvmKeyProvider()) = SealedVault(File(dir, "keys.vault"), keys) to keys

    @Test fun aRoundTripGivesBackExactlyWhatWasSealed() {
        val (v, _) = vault()
        assertFalse(v.exists())
        v.save(secrets)
        assertTrue(v.exists())
        assertEquals(secrets, v.load())
    }

    @Test fun theBlobHoldsNoPlaintextAndStartsWithVersionAndIvLength() {
        val dir = tempDir()
        val (v, _) = vault(dir)
        v.save(secrets)
        val bytes = File(dir, "keys.vault").readBytes()
        val text = String(bytes, Charsets.ISO_8859_1)
        for (s in secrets.values) assertFalse(text.contains(s))
        assertFalse(text.contains("openai"))
        assertEquals(1, bytes[0].toInt())
        assertEquals(12, bytes[1].toInt())
    }

    @Test fun everySealUsesAFreshTwelveByteIv() {
        val dir = tempDir()
        val (v, _) = vault(dir)
        val ivs = HashSet<List<Byte>>()
        repeat(20) {
            v.save(secrets)
            ivs.add(File(dir, "keys.vault").readBytes().copyOfRange(2, 14).toList())
        }
        assertEquals(20, ivs.size)
    }

    @Test fun changingAnySingleByteOfTheFileMakesItUnreadable() {
        val dir = tempDir()
        val (v, _) = vault(dir)
        v.save(secrets)
        val f = File(dir, "keys.vault")
        val original = f.readBytes()
        for (i in original.indices) {
            val copy = original.copyOf()
            copy[i] = (copy[i].toInt() xor 0x01).toByte()
            f.writeBytes(copy)
            try {
                v.load()
                fail("byte $i changed and the vault still opened")
            } catch (_: VaultException) {
                // expected
            }
        }
        f.writeBytes(original)
        assertEquals(secrets, v.load())
    }

    @Test fun aTruncatedOrExtendedOrEmptyFileIsRefused() {
        val dir = tempDir()
        val (v, _) = vault(dir)
        v.save(secrets)
        val f = File(dir, "keys.vault")
        val original = f.readBytes()
        for (bad in listOf(original.copyOf(original.size - 1), original + byteArrayOf(0), original.copyOf(5), byteArrayOf(1, 12), "not a vault".toByteArray())) {
            f.writeBytes(bad)
            try {
                v.load()
                fail("opened a damaged file of ${bad.size} bytes")
            } catch (_: VaultException) {
                // expected
            }
        }
    }

    @Test fun aBlobSealedWithOtherAdditionalDataDoesNotOpen() {
        val dir = tempDir()
        val keys = JvmKeyProvider()
        SealedVault(File(dir, "keys.vault"), keys, "some.other.purpose".toByteArray()).save(secrets)
        try {
            SealedVault(File(dir, "keys.vault"), keys).load()
            fail("opened with the wrong additional data")
        } catch (_: VaultException) {
            // expected
        }
        assertEquals("updraft.keys.android.v1", AAD_TEXT)
    }

    @Test fun aDifferentKeyCannotOpenIt() {
        val dir = tempDir()
        SealedVault(File(dir, "keys.vault"), JvmKeyProvider()).save(secrets)
        try {
            SealedVault(File(dir, "keys.vault"), JvmKeyProvider()).load()
            fail("opened with another key")
        } catch (_: VaultException) {
            // expected
        }
    }

    @Test fun theFileIsReallyAesGcmWithTheAdditionalDataOfTheSpec() {
        val dir = tempDir()
        val raw = JvmKeyProvider.newKey()
        val keys = JvmKeyProvider(raw)
        SealedVault(File(dir, "keys.vault"), keys).save(mapOf("a" to "b"))
        val blob = File(dir, "keys.vault").readBytes()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, raw, GCMParameterSpec(128, blob.copyOfRange(2, 14)))
        c.updateAAD("updraft.keys.android.v1".toByteArray())
        assertEquals("""{"a":"b"}""", String(c.doFinal(blob, 14, blob.size - 14)))
    }

    @Test fun wipeRemovesTheFileAndTheKeyAndLoadIsThenEmpty() {
        val dir = tempDir()
        val (v, keys) = vault(dir)
        v.save(secrets)
        v.wipe()
        assertFalse(File(dir, "keys.vault").exists())
        assertEquals(1, keys.destroyed)
        assertEquals(emptyMap<String, String>(), v.load())
    }

    @Test fun savingNothingWipes() {
        val dir = tempDir()
        val (v, _) = vault(dir)
        v.save(secrets)
        v.save(emptyMap())
        assertFalse(v.exists())
    }

    @Test fun aLockedKeyAsksForTheUnlockAndOpensAfterwards() {
        val dir = tempDir()
        val (v, keys) = vault(dir)
        v.save(secrets)
        keys.locked = true
        try {
            v.load()
            fail("opened while locked")
        } catch (_: VaultLockedException) {
            // expected
        }
        keys.locked = false
        assertEquals(secrets, v.load())
    }

    @Test fun noExceptionMessageHoldsAKeyOrTheBlob() {
        val dir = tempDir()
        val (v, _) = vault(dir)
        v.save(secrets)
        val f = File(dir, "keys.vault")
        f.writeBytes(f.readBytes().also { it[20] = (it[20].toInt() xor 1).toByte() })
        val e = try { v.load(); null } catch (e: VaultException) { e }!!
        assertEquals(null, e.cause)
        for (s in secrets.values + secrets.keys) assertFalse(e.message!!.contains(s))
        assertEquals(0, e.suppressed.size)
    }

    @Test fun theSavedBlobIsReplacedAtomicallyWithNoTemporaryFileLeftBehind() {
        val dir = tempDir()
        val (v, _) = vault(dir)
        v.save(secrets)
        v.save(mapOf("x" to "y"))
        assertEquals(setOf("keys.vault"), dir.list()!!.toSet())
        assertEquals(mapOf("x" to "y"), v.load())
    }

    @Test fun twoVaultsWithOtherFilesAndKeysDoNotMixUp() {
        val dir = tempDir()
        val a = SealedVault(File(dir, "a.vault"), JvmKeyProvider())
        val b = SealedVault(File(dir, "b.vault"), JvmKeyProvider())
        a.save(mapOf("k" to "1"))
        b.save(mapOf("k" to "2"))
        assertEquals("1", a.load().getValue("k"))
        assertEquals("2", b.load().getValue("k"))
        assertNotEquals(File(dir, "a.vault").readBytes().toList(), File(dir, "b.vault").readBytes().toList())
        assertArrayEquals(byteArrayOf(1, 12), File(dir, "a.vault").readBytes().copyOf(2))
    }
}
