package dev.updraft.android.data

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.security.keystore.UserNotAuthenticatedException
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The key vault (docs/NATIVE-APPS-SPEC.md 7.4). API keys are sealed with AES-256-GCM under an Android Keystore key, with the
 * additional data [AAD] and a fresh 12-byte IV for every seal; the blob is one file in `noBackupFilesDir`. This protects the key if
 * the files are copied or backed up. It does not protect against a compromised OS, and the interface never calls it "secure
 * storage" without saying so.
 */
const val AAD_TEXT: String = "updraft.keys.android.v1"
private val AAD: ByteArray = AAD_TEXT.toByteArray(Charsets.UTF_8)

/** Where a key lives. [SOFTWARE] is only ever seen in tests and on devices whose keystore reports it. */
enum class Backing(val id: String) { STRONGBOX("strongbox"), TEE("tee"), SOFTWARE("software"), NONE("none") }

/** Anything wrong with the vault. The message never holds a key or the blob; there is never a cause attached. */
open class VaultException(message: String) : Exception(message, null)

/** The unlock (device credential) is needed before the vault can open: ask the person, then try once more. */
class VaultLockedException : VaultException("the vault is locked")

/** The AES key behind a vault: the Android Keystore, or a plain JVM key in tests. */
interface KeyProvider {
    val backing: Backing

    /** A cipher ready to encrypt (the provider makes the IV). */
    fun encryptCipher(): Cipher

    /** A cipher ready to decrypt with [iv]. Throws [VaultLockedException] when the key needs the person to unlock first. */
    fun decryptCipher(iv: ByteArray): Cipher

    /** Forgets the key itself. Anything sealed under it is unreadable from then on. */
    fun destroy()
}

/** What the app needs from a vault. */
interface KeyVault {
    val backing: Backing
    fun exists(): Boolean
    fun load(): Map<String, String>
    fun save(secrets: Map<String, String>)
    fun wipe()
}

/**
 * The sealed file. Layout: one version byte (1), one IV-length byte, the IV, then ciphertext and tag. Any change to any byte makes
 * [load] throw [VaultException] (GCM authenticates the whole blob and the version/IV header is part of it through the file read).
 */
class SealedVault(private val file: File, private val keys: KeyProvider, private val aad: ByteArray = AAD) : KeyVault {
    override val backing: Backing get() = keys.backing

    override fun exists(): Boolean = file.isFile && file.length() > 0

    override fun save(secrets: Map<String, String>) {
        if (secrets.isEmpty()) {
            wipe()
            return
        }
        val plain = JsonObject(secrets.mapValues { JsonPrimitive(it.value) }).toString().toByteArray(Charsets.UTF_8)
        try {
            val cipher = keys.encryptCipher()
            cipher.updateAAD(aad)
            val iv = cipher.iv
            if (iv == null || iv.size != IV_BYTES) throw VaultException("the keystore did not make a 12-byte IV")
            val sealed = cipher.doFinal(plain)
            val out = ByteArray(2 + iv.size + sealed.size)
            out[0] = VERSION.toByte()
            out[1] = iv.size.toByte()
            System.arraycopy(iv, 0, out, 2, iv.size)
            System.arraycopy(sealed, 0, out, 2 + iv.size, sealed.size)
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeBytes(out)
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) throw VaultException("the vault file could not be written")
            }
        } catch (e: VaultException) {
            throw e
        } catch (_: GeneralSecurityException) {
            throw VaultException("the keystore refused to seal")
        } catch (_: IOException) {
            throw VaultException("the vault file could not be written")
        } finally {
            plain.fill(0)
        }
    }

    override fun load(): Map<String, String> {
        if (!exists()) return emptyMap()
        val blob = try { file.readBytes() } catch (_: IOException) { throw VaultException("the vault file could not be read") }
        if (blob.size < 2 + IV_BYTES + TAG_BYTES || blob[0].toInt() != VERSION || blob[1].toInt() != IV_BYTES) throw VaultException("the vault file is not valid")
        val iv = blob.copyOfRange(2, 2 + IV_BYTES)
        val plain: ByteArray = try {
            val cipher = keys.decryptCipher(iv)
            cipher.updateAAD(aad)
            cipher.doFinal(blob, 2 + IV_BYTES, blob.size - 2 - IV_BYTES)
        } catch (e: VaultException) {
            throw e
        } catch (_: UserNotAuthenticatedException) {
            throw VaultLockedException()
        } catch (_: GeneralSecurityException) {
            // A wrong tag (tampering, another AAD), a key that was removed or invalidated: one answer for all.
            throw VaultException("the vault could not be opened")
        }
        try {
            val o = Json.parseToJsonElement(plain.toString(Charsets.UTF_8)) as? JsonObject ?: throw VaultException("the vault content is not valid")
            val out = LinkedHashMap<String, String>()
            for ((k, v) in o) (v as? JsonPrimitive)?.takeIf { it.isString }?.let { out[k] = it.content }
            return out
        } catch (_: kotlinx.serialization.SerializationException) {
            throw VaultException("the vault content is not valid")
        } finally {
            plain.fill(0)
        }
    }

    override fun wipe() {
        file.delete()
        File(file.parentFile, file.name + ".tmp").delete()
        keys.destroy()
    }

    companion object {
        const val VERSION = 1
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
        const val FILE_NAME = "keys.vault"
        const val ALIAS = "updraft.keys.v1"
        const val ALIAS_LOCKED = "updraft.keys.locked.v1"
    }
}

/** How the Keystore key is asked for; kept as plain values so a test can read what a build would have requested. */
data class KeySpecPlan(val alias: String, val strongBox: Boolean, val userAuthenticated: Boolean)

/** The Android Keystore key provider (7.4). StrongBox when the device has it, else the TEE; the key is never exportable. */
class AndroidKeyProvider(
    private val context: Context,
    private val alias: String,
    private val userAuthenticated: Boolean,
    private val hasStrongBox: Boolean = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE),
) : KeyProvider {
    override val backing: Backing
        get() {
            try {
                val key = existingKey() ?: return Backing.NONE
                val info = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE).getKeySpec(key, KeyInfo::class.java) as KeyInfo
                return when (info.securityLevel) {
                    KeyProperties.SECURITY_LEVEL_STRONGBOX -> Backing.STRONGBOX
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> Backing.TEE
                    else -> Backing.SOFTWARE
                }
            } catch (_: GeneralSecurityException) {
                return Backing.NONE
            }
        }

    private fun store(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun existingKey(): SecretKey? = store().getKey(alias, null) as? SecretKey

    private fun key(): SecretKey {
        existingKey()?.let { return it }
        // A key that needs the person (fingerprint, face or screen lock) cannot exist on a phone with no screen lock.
        if (userAuthenticated && !context.getSystemService(KeyguardManager::class.java).isDeviceSecure) throw VaultException("no screen lock is set")
        if (hasStrongBox) {
            try {
                return generate(plan(strongBox = true))
            } catch (_: StrongBoxUnavailableException) {
                // fall through to the TEE
            }
        }
        return generate(plan(strongBox = false))
    }

    private fun plan(strongBox: Boolean) = KeySpecPlan(alias, strongBox, userAuthenticated)

    private fun generate(plan: KeySpecPlan): SecretKey {
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        g.init(buildSpec(plan))
        return g.generateKey()
    }

    override fun encryptCipher(): Cipher = try {
        Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
    } catch (_: UserNotAuthenticatedException) {
        throw VaultLockedException()
    } catch (_: GeneralSecurityException) {
        throw VaultException("the keystore refused the key")
    } catch (_: ProviderException) {
        throw VaultException("the keystore is not available")
    } catch (_: IllegalStateException) {
        throw VaultException("the keystore is not available")
    }

    override fun decryptCipher(iv: ByteArray): Cipher = try {
        val k = existingKey() ?: throw VaultException("the keystore key is gone")
        Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, iv)) }
    } catch (_: UserNotAuthenticatedException) {
        throw VaultLockedException()
    } catch (_: GeneralSecurityException) {
        throw VaultException("the keystore refused the key")
    } catch (_: ProviderException) {
        throw VaultException("the keystore is not available")
    } catch (_: IllegalStateException) {
        throw VaultException("the keystore is not available")
    }

    override fun destroy() {
        try {
            store().deleteEntry(alias)
        } catch (_: GeneralSecurityException) {
            // already gone
        }
    }

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORM = "AES/GCM/NoPadding"

        /** Authentication stays valid for 8 hours after the device credential (spec 7.4). */
        const val AUTH_VALID_SECONDS = 8 * 60 * 60

        /** The Keystore request of spec 7.4: AES-256-GCM, randomised IV, only while the device is unlocked, optional user authentication. */
        fun buildSpec(plan: KeySpecPlan): KeyGenParameterSpec {
            val b = KeyGenParameterSpec.Builder(plan.alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .setUnlockedDeviceRequired(true)
                .setIsStrongBoxBacked(plan.strongBox)
            if (plan.userAuthenticated) {
                b.setUserAuthenticationRequired(true)
                b.setUserAuthenticationParameters(AUTH_VALID_SECONDS, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
            }
            return b.build()
        }
    }
}
