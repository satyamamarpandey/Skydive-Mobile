package dev.updraft.android.data

import android.content.Context
import dev.updraft.core.account.StoredSession
import dev.updraft.core.account.TokenStore
import dev.updraft.core.account.TokenStoreException
import java.io.File
import java.io.IOException

/**
 * The account's storage (docs/ACCOUNTS-SPEC.md 4.2): a second [SealedVault], separate from the one of the API keys so that "Revoke all" and the key lock
 * stay untouched. File `account.vault` in `noBackupFilesDir`, Keystore alias [ALIAS], additional data [AAD_TEXT], StrongBox when the phone has it, usable
 * only while the device is unlocked, no user-authentication requirement. It holds `{"rt": <refresh token>, "uid": <localId>}` and nothing else.
 *
 * The address and the verified flag (display data), the salted hashes of the ids this install has held, and the onboarding choice sit beside it in plain
 * files of the same folder, never in the settings blob, so that settings export, diagnostics and the audit log cannot carry them.
 *
 * Sealing protects copied files and backups, not a compromised OS: the limit of the key vault, stated again here.
 */
class AccountVault(
    private val sealed: KeyVault,
    private val meta: TextStore,
    private val seen: TextStore,
    private val choice: TextStore,
) : TokenStore {
    override fun readSession(): StoredSession? {
        if (!sealed.exists()) return null
        val m = try {
            sealed.load()
        } catch (_: VaultLockedException) {
            throw TokenStoreException(corrupt = false) // cannot happen for a key with no user authentication; if it does, nothing is wiped
        } catch (e: VaultException) {
            throw TokenStoreException(corrupt = isCorrupt(e))
        } catch (_: RuntimeException) {
            // A keystore that fails in a way of its own (a ProviderException of the device's keystore, for one) is "not readable for now": the session stays
            // signed out for this start and nothing is wiped. It must never end the process: Stop, Revoke all and the settings live in it (AC3).
            throw TokenStoreException(corrupt = false)
        }
        val rt = m[RT]
        val uid = m[UID]
        if (rt.isNullOrEmpty() || uid.isNullOrEmpty()) throw TokenStoreException(corrupt = true)
        return StoredSession(rt, uid)
    }

    override fun writeSession(s: StoredSession) {
        try { sealed.save(mapOf(RT to s.refreshToken, UID to s.uid)) } catch (_: VaultException) { throw TokenStoreException(corrupt = false) } catch (_: RuntimeException) { throw TokenStoreException(corrupt = false) }
    }

    override fun readMeta(): String? = meta.read()
    override fun writeMeta(json: String) { try { meta.write(json) } catch (_: IOException) { throw TokenStoreException(corrupt = false) } }
    override fun readSeen(): String? = seen.read()
    override fun writeSeen(json: String) { try { seen.write(json) } catch (_: IOException) { throw TokenStoreException(corrupt = false) } }
    override fun readChoiceSkip(): Boolean = choice.read() == SKIP
    override fun writeChoiceSkip(skip: Boolean) { try { if (skip) choice.write(SKIP) else choice.delete() } catch (_: IOException) { throw TokenStoreException(corrupt = false) } }

    /** The sealed file and its key (so that a copied file is useless from now on) and the display data. */
    override fun wipeSession() {
        try { sealed.wipe() } catch (_: RuntimeException) { throw TokenStoreException(corrupt = false) } finally { meta.delete() }
    }

    companion object {
        const val FILE_NAME = "account.vault"
        const val ALIAS = "updraft.account.v1"
        const val AAD_TEXT = "updraft.account.android.v1"
        private const val RT = "rt"
        private const val UID = "uid"
        private const val SKIP = "skip"

        /**
         * A blob that will not open (tampered, another additional data, a key that was removed or invalidated) is corrupt and is wiped. A keystore that is not
         * available right now is not: the session is kept for the next start. The messages are the ones of [SealedVault]; a test pins them.
         */
        fun isCorrupt(e: VaultException): Boolean = e.message in CORRUPT_MESSAGES

        private val CORRUPT_MESSAGES = setOf(
            "the vault could not be opened", "the vault file is not valid", "the vault content is not valid", "the keystore key is gone",
        )

        fun create(context: Context): AccountVault {
            val dir = context.noBackupFilesDir
            return AccountVault(
                SealedVault(File(dir, FILE_NAME), AndroidKeyProvider(context, ALIAS, userAuthenticated = false), AAD_TEXT.toByteArray(Charsets.UTF_8)),
                FileTextStore(File(dir, "account.meta.json")), FileTextStore(File(dir, "account.seen.json")), FileTextStore(File(dir, "account.choice")),
            )
        }
    }
}

/** The limiter's counts (3.12) in one small file of `noBackupFilesDir`: outside the vault, holding no account data. */
class FileLimiterStorage(private val store: TextStore) : dev.updraft.core.account.LimiterStorage {
    override fun read(): String? = store.read()
    override fun write(text: String) { try { store.write(text) } catch (_: IOException) { /* the limiter is a courtesy */ } }
    override fun clear() = store.delete()
}
