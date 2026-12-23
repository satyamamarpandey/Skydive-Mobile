package dev.updraft.android.account

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.JvmKeyProvider
import dev.updraft.android.data.AccountIdentity
import dev.updraft.android.data.AccountVault
import dev.updraft.android.data.FileLimiterStorage
import dev.updraft.android.data.FileTextStore
import dev.updraft.android.data.KeyVault
import dev.updraft.android.data.SealedVault
import dev.updraft.android.data.VaultException
import dev.updraft.android.data.VaultLockedException
import dev.updraft.android.tempDir
import dev.updraft.core.account.StoredSession
import dev.updraft.core.account.TokenStoreException
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The account's second vault (docs/ACCOUNTS-SPEC.md 4.2, T-TOKEN): the Keystore is replaced by a JVM AES key, the rest is the real code. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountVaultTest {
    private val dir = tempDir()
    private val keys = JvmKeyProvider()
    private val aad = AccountVault.AAD_TEXT.toByteArray()
    private fun vault(k: JvmKeyProvider = keys, a: ByteArray = aad) = AccountVault(
        SealedVault(File(dir, AccountVault.FILE_NAME), k, a), FileTextStore(File(dir, "account.meta.json")), FileTextStore(File(dir, "account.seen.json")), FileTextStore(File(dir, "account.choice")),
    )

    private val session = StoredSession("1//0gRefreshTokenValue-AAAAAAAAAAAAAAAA", "uid-ABCDEFGHIJ")

    @Test fun aRoundTripGivesBackExactlyWhatWasSealedAndTheBlobHoldsNoPlaintext() {
        val v = vault()
        assertNull(v.readSession())
        v.writeSession(session)
        val back = v.readSession()!!
        assertEquals(session.refreshToken, back.refreshToken)
        assertEquals(session.uid, back.uid)
        val raw = String(File(dir, AccountVault.FILE_NAME).readBytes(), Charsets.ISO_8859_1)
        assertFalse(raw.contains(session.refreshToken) || raw.contains(session.uid) || raw.contains("refresh") || raw.contains("uid-"))
    }

    @Test fun aTamperedBlobIsCorruptAndSoIsAnotherAdditionalData() {
        vault().writeSession(session)
        val f = File(dir, AccountVault.FILE_NAME)
        val bytes = f.readBytes()
        bytes[bytes.size - 3] = (bytes[bytes.size - 3].toInt() xor 1).toByte()
        f.writeBytes(bytes)
        val e = try { vault().readSession(); null } catch (e: TokenStoreException) { e }
        assertTrue("a tampered blob is wiped by the session", e!!.corrupt)
        vault().writeSession(session)
        val other = try { vault(a = SealedVault.run { "updraft.keys.android.v1".toByteArray() }).readSession(); null } catch (e: TokenStoreException) { e }
        assertTrue("the key vault's additional data does not open the account vault", other!!.corrupt)
        File(dir, AccountVault.FILE_NAME).writeBytes(byteArrayOf(1, 12, 0, 0))
        assertTrue((try { vault().readSession(); null } catch (e: TokenStoreException) { e })!!.corrupt)
    }

    @Test fun aLockedKeystoreOrOneThatIsNotAvailableIsNotCorruptAndNothingIsWiped() {
        vault().writeSession(session)
        keys.locked = true
        val e = try { vault().readSession(); null } catch (e: TokenStoreException) { e }
        assertFalse(e!!.corrupt)
        assertTrue(File(dir, AccountVault.FILE_NAME).isFile)
        assertFalse(AccountVault.isCorrupt(VaultException("the keystore is not available")))
        assertFalse(AccountVault.isCorrupt(VaultException("the vault file could not be read")))
        for (m in listOf("the vault could not be opened", "the vault file is not valid", "the vault content is not valid", "the keystore key is gone")) assertTrue(m, AccountVault.isCorrupt(VaultException(m)))
    }

    @Test fun theMessagesTheClassifierReliesOnAreTheOnesOfTheRealVault() {
        val src = File("src/main/kotlin/dev/updraft/android/data/Vault.kt").readText()
        for (m in listOf("the vault could not be opened", "the vault file is not valid", "the vault content is not valid", "the keystore key is gone")) assertTrue(m, src.contains("\"$m\""))
    }

    @Test fun aVaultThatCannotBeWrittenIsAFailureNotACrash() {
        val broken = object : KeyVault by dev.updraft.android.MemoryVault() { override fun save(secrets: Map<String, String>) = throw VaultException("no") }
        val v = AccountVault(broken, FileTextStore(File(dir, "m")), FileTextStore(File(dir, "s")), FileTextStore(File(dir, "c")))
        try { v.writeSession(session); fail() } catch (e: TokenStoreException) { assertFalse(e.corrupt) }
        val locked = object : KeyVault by dev.updraft.android.MemoryVault() { override fun exists() = true; override fun load(): Map<String, String> = throw VaultLockedException() }
        try { AccountVault(locked, FileTextStore(File(dir, "m")), FileTextStore(File(dir, "s")), FileTextStore(File(dir, "c"))).readSession(); fail() } catch (e: TokenStoreException) { assertFalse(e.corrupt) }
    }

    @Test fun anEmptyOrIncompleteBlobIsCorrupt() {
        val partial = dev.updraft.android.MemoryVault().also { it.data = mapOf("rt" to "x") }
        try { AccountVault(partial, FileTextStore(File(dir, "m")), FileTextStore(File(dir, "s")), FileTextStore(File(dir, "c"))).readSession(); fail() } catch (e: TokenStoreException) { assertTrue(e.corrupt) }
    }

    @Test fun signingOutWipesTheFileTheKeyAndTheDisplayDataButKeepsWhatTheInstallRemembers() {
        val v = vault()
        v.writeSession(session)
        v.writeMeta("""{"email":"person@example.com"}""")
        v.writeSeen("""{"salt":"s","hashes":["h"]}""")
        v.writeChoiceSkip(true)
        v.wipeSession()
        assertFalse(File(dir, AccountVault.FILE_NAME).exists())
        assertEquals("the key is destroyed, so a copy of the file is useless", 1, keys.destroyed)
        assertNull(v.readMeta())
        assertEquals("""{"salt":"s","hashes":["h"]}""", v.readSeen())
        assertTrue(v.readChoiceSkip())
        v.writeChoiceSkip(false)
        assertFalse(v.readChoiceSkip())
    }

    @Test fun theAddressSitsBesideTheVaultNeverInsideItAndNeverInTheSettings() {
        val v = vault()
        v.writeSession(session)
        v.writeMeta("""{"email":"person@example.com"}""")
        assertFalse(File(dir, AccountVault.FILE_NAME).readText(Charsets.ISO_8859_1).contains("person@example.com"))
        assertTrue(File(dir, "account.meta.json").readText().contains("person@example.com"))
        assertFalse("not in the settings file", File(dir, "settings.json").exists())
    }

    @Test fun theAccountVaultIsAnotherFileAnotherKeyAndAnotherAdditionalDataThanTheKeyVault() {
        assertNotEquals(SealedVault.FILE_NAME, AccountVault.FILE_NAME)
        assertNotEquals(SealedVault.ALIAS, AccountVault.ALIAS)
        assertNotEquals(SealedVault.ALIAS_LOCKED, AccountVault.ALIAS)
        assertNotEquals(dev.updraft.android.data.AAD_TEXT, AccountVault.AAD_TEXT)
        assertEquals("updraft.account.v1", AccountVault.ALIAS)
        assertEquals("updraft.account.android.v1", AccountVault.AAD_TEXT)
        assertEquals("account.vault", AccountVault.FILE_NAME)
    }

    @Test fun theProductionVaultLivesInNoBackupFilesDirAndTheKeyNeedsAnUnlockedDeviceButNoUserAuthentication() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val plan = dev.updraft.android.data.KeySpecPlan(AccountVault.ALIAS, strongBox = false, userAuthenticated = false)
        val spec = dev.updraft.android.data.AndroidKeyProvider.buildSpec(plan)
        assertTrue(spec.isUnlockedDeviceRequired)
        assertFalse(spec.isUserAuthenticationRequired)
        assertEquals(AccountVault.ALIAS, spec.keystoreAlias)
        assertEquals(256, spec.keySize)
        val src = File("src/main/kotlin/dev/updraft/android/data/AccountVault.kt").readText()
        assertTrue(src.contains("noBackupFilesDir") && !src.contains("filesDir)") && !src.contains("getSharedPreferences"))
        assertTrue(app.noBackupFilesDir.isDirectory)
    }

    @Test fun theLimiterFileHoldsWhatTheCoreWritesAndNothingElse() {
        val s = FileLimiterStorage(FileTextStore(File(dir, "account.limiter.json")))
        assertNull(s.read())
        s.write("""{"f":1}""")
        assertEquals("""{"f":1}""", s.read())
        s.clear()
        assertNull(s.read())
    }

    // ----- the headers of the key restriction -----

    @Test fun theCertificateIsAnUpperCaseSha1WithoutColons() {
        assertEquals("A9993E364706816ABA3E25717850C26C9CD0D89D", AccountIdentity.sha1Hex("abc".toByteArray()))
        val id = AccountIdentity("dev.updraft.android") { listOf("abc".toByteArray()) }
        assertEquals(mapOf("X-Android-Package" to "dev.updraft.android", "X-Android-Cert" to "A9993E364706816ABA3E25717850C26C9CD0D89D"), id.headers())
    }

    @Test fun withoutACertificateOnlyThePackageIsSentAndAFailureIsNotACrash() {
        assertEquals(mapOf("X-Android-Package" to "p"), AccountIdentity("p") { emptyList() }.headers())
        assertEquals(mapOf("X-Android-Package" to "p"), AccountIdentity("p") { throw IllegalStateException("no package info") }.headers())
        val real = AccountIdentity.of(ApplicationProvider.getApplicationContext<Application>()).headers()
        assertEquals("dev.updraft.android", real["X-Android-Package"])
    }
}
