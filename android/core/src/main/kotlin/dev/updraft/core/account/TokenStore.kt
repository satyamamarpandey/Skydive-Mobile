package dev.updraft.core.account

/** What is sealed: the refresh token and the id of its account (4.2). The ID token is never stored. [toString] hides both (AC6). */
class StoredSession(val refreshToken: String, val uid: String) {
    override fun toString(): String = "StoredSession(redacted)"
}

/**
 * Storage that cannot be read. [corrupt]: the sealed data is there but will not open (tampered, key gone): the session signs out and wipes (T-TOKEN). Not
 * corrupt: the storage was unreadable for now (an I/O error): the session stays signed out and wipes nothing. The message never holds data.
 */
class TokenStoreException(val corrupt: Boolean) : Exception("the account storage could not be read", null)

/**
 * The account's storage (docs/ACCOUNTS-SPEC.md 4.2). The refresh token and the account id are sealed in a second vault of their own; the rest (the address
 * and the verified flag for display, the salted hashes of ids this install has held, the onboarding choice) sit beside it in plain files in
 * `noBackupFilesDir`, never in the settings blob, so that settings export, diagnostics and the audit log cannot carry them.
 *
 * Methods block (Keystore, files): the session calls them off the main thread.
 */
interface TokenStore {
    /** Null when nothing is stored. Throws [TokenStoreException]. */
    fun readSession(): StoredSession?
    fun writeSession(s: StoredSession)
    fun readMeta(): String?
    fun writeMeta(json: String)
    fun readSeen(): String?
    fun writeSeen(json: String)
    fun readChoiceSkip(): Boolean
    fun writeChoiceSkip(skip: Boolean)

    /** The sealed session and its meta, and the vault key. The seen list and the choice stay (3.4 step 4, 7). */
    fun wipeSession()
}

/** A store that forgets at the end of the process: tests, and nothing else. */
class MemoryTokenStore : TokenStore {
    @Volatile var session: StoredSession? = null
    @Volatile var meta: String? = null
    @Volatile var seen: String? = null
    @Volatile var skip: Boolean = false
    @Volatile var failReads: TokenStoreException? = null
    @Volatile var failWrites: Boolean = false

    override fun readSession(): StoredSession? { failReads?.let { throw it }; return session }
    override fun writeSession(s: StoredSession) { if (failWrites) throw TokenStoreException(false); session = s }
    override fun readMeta(): String? = meta
    override fun writeMeta(json: String) { if (failWrites) throw TokenStoreException(false); meta = json }
    override fun readSeen(): String? = seen
    override fun writeSeen(json: String) { seen = json }
    override fun readChoiceSkip(): Boolean = skip
    override fun writeChoiceSkip(skip: Boolean) { this.skip = skip }
    override fun wipeSession() { session = null; meta = null }
}
