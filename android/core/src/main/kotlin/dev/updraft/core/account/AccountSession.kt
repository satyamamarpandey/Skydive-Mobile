package dev.updraft.core.account

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * The account state machine (docs/ACCOUNTS-SPEC.md 3, 4, 5): sealed persistence, single-flight refresh, and the flows of 3.1 to 3.7 and 3.12. Pure JVM
 * over injected parts, so every flow runs against the recorded fixtures of the fake identity service with no phone.
 *
 * What an account is: identity only (K2). Nothing here touches settings, permissions, the gate or a run (AC1); the only outward effects are the calls
 * of [AuthApi] and the sealed record of the [TokenStore]. Android's Google credential step is [GoogleCredentialPort].
 *
 * States: SIGNED_OUT, PENDING (a password account whose address is not verified), SIGNED_IN. A network failure never changes the state. A second factor
 * (phase AA5) is refused politely (3.8).
 *
 * Every public suspend method returns an [AccountResult] and never throws other than for cancellation. Codes come from a fixed vocabulary; no server text
 * is passed on (AC6, T4). Only one of the operations that change the account runs at a time (BUSY otherwise); every operation that sends a credential or
 * a result needs the [AuthLatch] to be held by the screen that asked (AC7, AC8).
 */
class AccountSession(
    private val config: AccountConfig,
    private val api: AuthApi,
    private val store: TokenStore,
    private val latch: AuthLatch,
    private val limiter: AttemptLimiter,
    private val clock: Clock = Clock.SYSTEM,
    private val google: GoogleCredentialPort = GoogleCredentialPort.UNAVAILABLE,
    private val randomBytes: (Int) -> ByteArray = SecureBytes::next,
    /** Skips the daily check while a run is active (3.7). */
    private val isRunActive: () -> Boolean = { false },
    /** Called with [AccountEvents] names only, never an identifier. */
    private val onEvent: (String) -> Unit = {},
    /**
     * Called first in every local sign-out of a signed-in account (also a definitive refresh failure), while the state still says signed in: the app puts the
     * whole agent through the normal Stop path here, so that no listening and no hands-free session survives into the walled state (7.1).
     */
    private val onSigningOut: () -> Unit = {},
    /** Called after every local sign-out. */
    private val onSignedOut: () -> Unit = {},
    private val io: CoroutineContext = Dispatchers.IO,
    /** The wait between the attempts of a refresh (3.12); a test passes one that does not wait. */
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val flow = MutableStateFlow(AccountState())

    /** What the screens show. Never holds a token. */
    val state: StateFlow<AccountState> = flow.asStateFlow()

    // ---------- memory (the ID token lives here and nowhere else, 4.1) ----------
    @Volatile private var status = AccountStatus.SIGNED_OUT
    @Volatile private var rt: String? = null
    @Volatile private var uid: String? = null
    @Volatile private var idToken: String? = null
    @Volatile private var idExp = 0L
    @Volatile private var email = ""
    @Volatile private var emailVerified = false
    @Volatile private var providers: List<String> = emptyList()
    @Volatile private var createdAt: Long? = null
    @Volatile private var lastCheck = 0L
    @Volatile private var recentAuthAt = -1L
    @Volatile private var recentAuthUid: String? = null
    @Volatile private var existing: ExistingNotice? = null
    @Volatile private var policyMin = 0
    private val busy = AtomicBoolean(false)
    private val persistLock = Mutex()
    private val refreshLock = Mutex()
    @Volatile private var refreshGen = 0L
    @Volatile private var lastRefresh: AccountResult = AccountResult.OK
    private val initLock = Mutex()
    @Volatile private var initialised = false

    /**
     * Counts the times this session was emptied (a sign-out, a deletion, a definitive failure). An answer of the service that was asked for before the count
     * moved belongs to a session that is gone: it is dropped, it never signs the person back in and it never signs a newer session out.
     */
    @Volatile private var epoch = 0L

    private fun snapshot() = AccountState(
        status = status, email = email, emailVerified = emailVerified, providers = providers, createdAt = createdAt, busy = busy.get(),
        passwordMin = AccountRules.effectiveMinLength(policyMin), existing = existing,
    )

    private fun publish() { flow.value = snapshot() }

    private fun event(name: String) { try { onEvent(name) } catch (_: RuntimeException) { /* the log is best effort */ } }

    private suspend fun <T> disk(block: () -> T): T = withContext(io) { block() }

    // ---------- sealed persistence (4.2) ----------
    private fun metaJson(): String = buildJsonObject {
        put("v", 1)
        put("email", email)
        put("emailVerified", emailVerified)
        put("providers", buildJsonArray { providers.forEach { add(JsonPrimitive(it)) } })
        createdAt?.let { put("createdAt", it) }
        put("lastCheck", lastCheck)
        existing?.let { ex ->
            put("existing", buildJsonObject {
                ex.createdAt?.let { put("createdAt", it) }
                put("used", buildJsonArray { ex.used.forEach { add(JsonPrimitive(it)) } })
            })
        }
    }.toString()

    private suspend fun persist() = persistLock.withLock {
        val r = rt
        val u = uid
        if (r == null || u == null) return@withLock
        val meta = metaJson()
        disk { store.writeSession(StoredSession(r, u)); store.writeMeta(meta) }
    }

    /** Storage trouble must not break a flow that already worked. */
    private suspend fun persistQuiet() { try { persist() } catch (_: TokenStoreException) { /* the next change tries again */ } }

    private fun dropMemory() {
        rt = null; uid = null; idToken = null; idExp = 0; email = ""; emailVerified = false; providers = emptyList(); createdAt = null
        lastCheck = 0; recentAuthAt = -1; recentAuthUid = null; existing = null; status = AccountStatus.SIGNED_OUT
        epoch++
    }

    /** Local sign-out: works offline and never waits for the network (AC3). Also clears Google's own state on this phone (3.7). */
    private suspend fun localSignOut(name: String = AccountEvents.SIGN_OUT) {
        val was = status != AccountStatus.SIGNED_OUT
        if (was) try { onSigningOut() } catch (_: RuntimeException) { /* the Stop paths are separate */ }
        dropMemory()
        publish()
        withContext(NonCancellable) {
            // behind any write already on its way (the lock is fair), so that a late one cannot put the session back
            try { persistLock.withLock { disk { store.wipeSession() } } } catch (_: TokenStoreException) { /* nothing to wipe */ }
            try { withTimeoutOrNull(CLEAR_TIMEOUT_MS) { google.clear() } } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Play services may be gone */ }
        }
        if (was) event(name)
        try { onSignedOut() } catch (_: RuntimeException) { /* Stop paths are separate */ }
    }

    // ---------- tokens ----------
    private fun tokenOk(s: String?): Boolean = s != null && s.isNotEmpty() && s.length <= MAX_TOKEN_CHARS

    /** Validates a token response (4.3) and takes it into memory. */
    private fun adopt(localId: String?, idTokenValue: String?, refreshToken: String?): Code? {
        if (localId == null || !tokenOk(idTokenValue) || !tokenOk(refreshToken)) return Code.BAD_TOKEN
        val c = Jwt.checkFirebaseIdToken(idTokenValue!!, config.projectId, localId, clock.now())
        if (c !is Jwt.Check.Ok) return Code.BAD_TOKEN
        val current = uid
        if (current != null && current != localId) return Code.MISMATCH
        uid = localId
        rt = refreshToken
        idToken = idTokenValue
        idExp = ((c.claims["exp"] as? JsonPrimitive)?.longOrNull ?: 0L) * 1000
        (c.claims["email"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.let { email = it.content }
        (c.claims["email_verified"] as? JsonPrimitive)?.booleanOrNull?.let { emailVerified = it }
        return null
    }

    private fun setStatusFromFacts() { status = if (rt != null) (if (emailVerified) AccountStatus.SIGNED_IN else AccountStatus.PENDING) else AccountStatus.SIGNED_OUT }

    private fun mapFailure(r: ApiResult.Fail, password: Boolean = false): AccountResult = when {
        r.kind == ApiResult.Kind.NETWORK || r.kind == ApiResult.Kind.SERVER -> AccountResult.fail(Code.NETWORK)
        r.kind == ApiResult.Kind.BAD -> AccountResult.fail(Code.GENERIC)
        r.code == "TOO_MANY_ATTEMPTS_TRY_LATER" -> {
            if (password) limiter.recordTooMany()
            AccountResult.fail(if (r.quota) Code.QUOTA else Code.TOO_MANY, waitMs = if (password) limiter.passwordWaitMs() else AttemptLimiter.TOO_MANY_PAUSE_MS)
        }
        r.code == "EMAIL_EXISTS" -> AccountResult.fail(Code.EXISTS)
        r.code in CREDENTIAL_CODES -> AccountResult.fail(Code.CREDENTIALS)
        r.code in WEAK_CODES -> AccountResult.fail(Code.WEAK)
        r.code == "CREDENTIAL_TOO_OLD_LOGIN_AGAIN" -> AccountResult.fail(Code.REAUTH)
        r.code == "FEDERATED_USER_ID_ALREADY_LINKED" -> AccountResult.fail(Code.LINKED_ELSEWHERE)
        r.code in GOOGLE_CODES -> AccountResult.fail(Code.GOOGLE)
        else -> AccountResult.fail(Code.GENERIC)
    }

    // ---------- the install's memory of which accounts it has held (3.4 step 4) ----------
    private class Seen(val salt: String, val hashes: List<String>)

    private suspend fun loadSeen(): Seen {
        try {
            val raw = disk { store.readSeen() }
            if (raw != null) {
                val o = Json.parseToJsonElement(raw).jsonObject
                val salt = (o["salt"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                val hashes = (o["hashes"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                if (!salt.isNullOrEmpty() && hashes != null) return Seen(salt, hashes.takeLast(SEEN_MAX))
            }
        } catch (_: RuntimeException) {
            // unreadable: a fresh salt
        } catch (_: TokenStoreException) {
            // unreadable: a fresh salt
        }
        return Seen(b64u(randomBytes(16)), emptyList())
    }

    private fun hashId(salt: String, localId: String): String =
        MessageDigest.getInstance("SHA-256").digest("$salt|$localId".toByteArray(Charsets.UTF_8)).let { Hex.encode(it) }

    private suspend fun hasSeen(localId: String): Boolean { val s = loadSeen(); return hashId(s.salt, localId) in s.hashes }

    private suspend fun rememberSeen(localId: String) {
        try {
            val s = loadSeen()
            val h = hashId(s.salt, localId)
            val list = (s.hashes.filter { it != h } + h).takeLast(SEEN_MAX)
            val json = buildJsonObject { put("v", 1); put("salt", s.salt); put("hashes", buildJsonArray { list.forEach { add(JsonPrimitive(it)) } }) }.toString()
            disk { store.writeSeen(json) }
        } catch (_: RuntimeException) {
            // the notice is a safety net: losing the list only means one more notice
        } catch (_: TokenStoreException) {
            // the same
        }
    }

    // ---------- gates every operation passes ----------
    private suspend fun exclusive(fn: suspend () -> AccountResult): AccountResult {
        if (!busy.compareAndSet(false, true)) return AccountResult.fail(Code.BUSY)
        publish()
        try {
            return fn()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return AccountResult.fail(Code.GENERIC)
        } finally {
            busy.set(false)
            publish()
        }
    }

    /** The answer for a request whose session ended while it was on its way (see [epoch]). Nothing of that answer is kept. */
    private fun gone(): AccountResult = AccountResult.fail(if (rt != null) Code.GENERIC else Code.SIGNED_OUT)

    /** Ends the old session before a new one is taken in; false when somebody signed out while that was on its way: then nothing new is taken in. */
    private suspend fun replaceSession(): Boolean {
        val expected = epoch + 1 // the move this sign-out makes itself
        localSignOut()
        return epoch == expected
    }

    private fun needLatch(): AccountResult? = if (latch.held()) null else AccountResult.fail(Code.LATCH)

    private fun waitPassword(): AccountResult? {
        val w = limiter.passwordWaitMs()
        return if (w > 0) AccountResult.fail(Code.WAIT, waitMs = w) else null
    }

    // ---------- refresh (single flight, 4.1) ----------
    private suspend fun doRefresh(): AccountResult {
        val token = rt ?: return AccountResult.fail(Code.SIGNED_OUT)
        val at = epoch
        var last = AccountResult.fail(Code.NETWORK)
        for (attempt in 1..REFRESH_ATTEMPTS) {
            if (epoch != at) return gone() // the old token is not sent again
            val r = api.refresh(token)
            if (epoch != at) return gone() // signed out (or another account signed in) while the refresh was on its way: its answer is nobody's
            when (r) {
                is ApiResult.Ok -> {
                    val d = r.data
                    val bad = adopt(d.str("user_id"), d.str("id_token"), d.str("refresh_token"))
                    if (bad != null) { localSignOut(); return AccountResult.fail(Code.SIGNED_OUT) }
                    setStatusFromFacts()
                    persistQuiet()
                    if (epoch != at) return gone()
                    publish()
                    return AccountResult.OK
                }
                is ApiResult.Fail -> {
                    if (r.kind == ApiResult.Kind.REJECTED && r.code in DEFINITIVE_REFRESH) { localSignOut(); return AccountResult.fail(Code.SIGNED_OUT) }
                    last = mapFailure(r)
                    if (r.kind == ApiResult.Kind.REJECTED) return last // a 4xx that is not definitive: not worth repeating
                    if (attempt < REFRESH_ATTEMPTS) sleep(attempt * (300L + (randomBytes(1)[0].toInt() and 0xff) * 700L / 255L))
                }
            }
        }
        return last
    }

    /** Single flight: callers that arrive while a refresh runs get that refresh's answer instead of making another. */
    private suspend fun refreshNow(): AccountResult {
        val gen = refreshGen
        return refreshLock.withLock {
            if (refreshGen != gen) lastRefresh else doRefresh().also { lastRefresh = it; refreshGen++ }
        }
    }

    /** A valid ID token, renewed when under 5 minutes remain; null when signed out or the service cannot be reached. */
    private suspend fun freshIdToken(): String? {
        if (rt == null) return null
        val t = idToken
        if (t != null && idExp - clock.now() > RENEW_BEFORE_MS) return t
        return if (refreshNow().ok) idToken else null
    }

    /** `accounts:lookup`: facts about the account. Updates the verified flag and the provider list. */
    private suspend fun lookup(): AccountResult {
        val tok = freshIdToken() ?: return AccountResult.fail(if (rt != null) Code.NETWORK else Code.SIGNED_OUT)
        val at = epoch
        val r = api.lookup(tok)
        if (epoch != at) return gone()
        when (r) {
            is ApiResult.Fail -> {
                if (r.kind == ApiResult.Kind.REJECTED && r.code == "USER_NOT_FOUND") { localSignOut(); return AccountResult.fail(Code.SIGNED_OUT) }
                return mapFailure(r)
            }
            is ApiResult.Ok -> {
                val u = ((r.data["users"] as? JsonArray)?.firstOrNull() as? JsonObject)
                if (u == null || u.str("localId") != uid) return AccountResult.fail(Code.GENERIC)
                if ((u["disabled"] as? JsonPrimitive)?.booleanOrNull == true) { localSignOut(); return AccountResult.fail(Code.SIGNED_OUT) }
                emailVerified = (u["emailVerified"] as? JsonPrimitive)?.booleanOrNull == true
                u.str("email")?.takeIf { it.isNotEmpty() }?.let { email = it }
                (u["providerUserInfo"] as? JsonArray)?.let { arr -> providers = arr.mapNotNull { (it as? JsonObject)?.str("providerId") }.distinct() }
                u.str("createdAt")?.toLongOrNull()?.takeIf { it > 0 }?.let { createdAt = it }
                setStatusFromFacts()
                persistQuiet()
                if (epoch != at) return gone()
                publish()
                return AccountResult.OK
            }
        }
    }

    // ---------- public API ----------

    /** Loads the sealed session. A blob that will not open (tampered, key gone) signs out and wipes (T-TOKEN). Never throws. */
    suspend fun init(): AccountState = initLock.withLock {
        if (initialised) return@withLock snapshot()
        initialised = true
        val at = epoch // a sign-out while the record is being read is final: nothing of it is taken in
        val sealed = try {
            disk { store.readSession() }
        } catch (e: TokenStoreException) {
            if (e.corrupt) withContext(NonCancellable) { try { disk { store.wipeSession() } } catch (_: TokenStoreException) { /* nothing to wipe */ } }
            return@withLock snapshot() // unreadable for now: stay signed out and wipe nothing
        } ?: return@withLock snapshot()
        if (!tokenOk(sealed.refreshToken) || sealed.uid.isEmpty()) {
            withContext(NonCancellable) { try { disk { store.wipeSession() } } catch (_: TokenStoreException) { /* nothing to wipe */ } }
            return@withLock snapshot()
        }
        val rawMeta = try { disk { store.readMeta() } } catch (_: TokenStoreException) { null }
        if (epoch != at) return@withLock snapshot()
        rt = sealed.refreshToken
        uid = sealed.uid
        try {
            val meta = rawMeta?.let { Json.parseToJsonElement(it).jsonObject }
            if (meta != null) {
                email = meta.str("email") ?: ""
                emailVerified = (meta["emailVerified"] as? JsonPrimitive)?.booleanOrNull == true
                providers = (meta["providers"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content } ?: emptyList()
                createdAt = (meta["createdAt"] as? JsonPrimitive)?.longOrNull
                lastCheck = (meta["lastCheck"] as? JsonPrimitive)?.longOrNull ?: 0L
                (meta["existing"] as? JsonObject)?.let { ex ->
                    existing = ExistingNotice((ex["createdAt"] as? JsonPrimitive)?.longOrNull, (ex["used"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }?.take(8) ?: emptyList())
                }
            }
        } catch (_: RuntimeException) {
            // meta is display data: a bad one is dropped, the session stays
        }
        setStatusFromFacts()
        publish()
        snapshot()
    }

    /** Reads the service's password policy; it can raise the floor of 12, never lower it (3.10). Failure keeps the floor. */
    suspend fun loadPasswordPolicy(): Int {
        val r = api.passwordPolicy()
        val min = if (r is ApiResult.Ok) (((r.data["customStrengthOptions"] as? JsonObject)?.get("minPasswordLength")) as? JsonPrimitive)?.longOrNull else null
        policyMin = if (min != null && min > 0 && min <= Int.MAX_VALUE) min.toInt() else 0
        publish()
        return AccountRules.effectiveMinLength(policyMin)
    }

    private fun ruleFailure(r: RuleResult): AccountResult = AccountResult.fail(
        when (r.failure) { RuleFailure.EMAIL_SHAPE -> Code.EMAIL_SHAPE; RuleFailure.SHORT -> Code.SHORT; RuleFailure.LONG -> Code.LONG; RuleFailure.DERIVED -> Code.DERIVED; else -> Code.COMMON },
        min = r.min,
    )

    /** 3.1: sign up, seal the refresh token, state PENDING, send the verification link once. */
    suspend fun signUp(rawEmail: String, password: String): AccountResult = exclusive {
        (needLatch() ?: waitPassword())?.let { return@exclusive it }
        val addr = rawEmail.trim()
        val e = AccountRules.checkEmail(addr)
        if (!e.ok) return@exclusive ruleFailure(e)
        val p = AccountRules.checkPassword(password, addr, policyMin)
        if (!p.ok) return@exclusive ruleFailure(p)
        var at = epoch
        val r = api.signUp(addr, password)
        if (!latch.held()) return@exclusive AccountResult.fail(Code.LATCH) // AC7: a result is accepted only while the screen is open
        if (r is ApiResult.Fail) {
            val m = mapFailure(r, password = true)
            if (m.code == Code.WEAK) limiter.recordPasswordFailure()
            return@exclusive m
        }
        val d = (r as ApiResult.Ok).data
        limiter.recordPasswordSuccess()
        if (epoch != at) return@exclusive gone() // signed out while the answer was on its way: it is dropped
        if (rt != null) { // a new account replaces the old session; the screens only offer sign-up when signed out
            if (!replaceSession()) return@exclusive gone()
            at = epoch
        }
        val localId = d.str("localId")
        if (localId == null || adopt(localId, d.str("idToken"), d.str("refreshToken")) != null) { dropMemory(); publish(); return@exclusive AccountResult.fail(Code.GENERIC) }
        if (email.isEmpty()) email = addr
        emailVerified = false
        providers = listOf("password")
        createdAt = clock.now()
        status = AccountStatus.PENDING
        markRecentAuth()
        try { persist() } catch (_: TokenStoreException) { localSignOut(); return@exclusive AccountResult.fail(Code.GENERIC) }
        rememberSeen(localId)
        if (epoch != at) return@exclusive gone()
        event(AccountEvents.SIGN_IN)
        publish()
        val mail = sendVerificationInner()
        if (epoch != at) return@exclusive gone()
        AccountResult(mailSent = mail.ok)
    }

    /** 3.2: sign in. Every credential failure is one code (AC10). */
    suspend fun signIn(rawEmail: String, password: String): AccountResult = exclusive {
        (needLatch() ?: waitPassword())?.let { return@exclusive it }
        val addr = rawEmail.trim()
        val e = AccountRules.checkEmail(addr)
        if (!e.ok || password.isEmpty()) return@exclusive if (e.ok) AccountResult.fail(Code.CREDENTIALS) else ruleFailure(e)
        var at = epoch
        val r = api.signInWithPassword(addr, password)
        if (!latch.held()) return@exclusive AccountResult.fail(Code.LATCH)
        if (r is ApiResult.Fail) {
            val m = mapFailure(r, password = true)
            if (m.code == Code.CREDENTIALS) limiter.recordPasswordFailure()
            return@exclusive m
        }
        val d = (r as ApiResult.Ok).data
        if (d["mfaPendingCredential"] is JsonPrimitive) return@exclusive AccountResult.fail(Code.MFA) // 3.8: refused politely, nothing kept
        limiter.recordPasswordSuccess()
        if (epoch != at) return@exclusive gone() // signed out while the answer was on its way: it is dropped
        val localId = d.str("localId")
        if (rt != null && localId != uid) { // another account on top of this one: the old session ends first
            if (!replaceSession()) return@exclusive gone()
            at = epoch
        }
        uid = null
        if (localId == null || adopt(localId, d.str("idToken"), d.str("refreshToken")) != null) { dropMemory(); publish(); return@exclusive AccountResult.fail(Code.GENERIC) }
        providers = listOf("password")
        setStatusFromFacts()
        markRecentAuth()
        try { persist() } catch (_: TokenStoreException) { localSignOut(); return@exclusive AccountResult.fail(Code.GENERIC) }
        rememberSeen(localId)
        if (epoch != at) return@exclusive gone()
        event(AccountEvents.SIGN_IN)
        publish()
        lookup() // best effort: providers, creation date, a verified flag newer than the token's
        if (epoch != at) return@exclusive gone()
        AccountResult(verified = emailVerified)
    }

    /** 3.7: this device only. Offline safe, no latch needed (AC3). */
    suspend fun signOut(): AccountResult { localSignOut(AccountEvents.SIGN_OUT); return AccountResult.OK }

    /** "I have verified" (3.1 step 5): refresh, then lookup. */
    suspend fun checkVerified(): AccountResult = exclusive {
        needLatch()?.let { return@exclusive it }
        if (rt == null) return@exclusive AccountResult.fail(Code.SIGNED_OUT)
        val ref = refreshNow()
        if (!ref.ok) return@exclusive ref
        val l = lookup()
        if (!l.ok) return@exclusive l
        AccountResult(verified = emailVerified)
    }

    /** "Send again": one per 60 s, five per day (3.12). */
    suspend fun resendVerification(): AccountResult = exclusive {
        needLatch()?.let { return@exclusive it }
        if (rt == null) return@exclusive AccountResult.fail(Code.SIGNED_OUT)
        sendVerificationInner()
    }

    /** 3.3: whatever the service answers, the person sees one sentence. Only a network failure or a rate limit is different. */
    suspend fun sendReset(rawEmail: String): AccountResult = exclusive {
        needLatch()?.let { return@exclusive it }
        sendResetInner(rawEmail.trim())
    }

    /** 3.6 rows A2 and G: "Send me a reset link" to the account's own address. */
    suspend fun sendResetToOwnAddress(): AccountResult = exclusive {
        needLatch()?.let { return@exclusive it }
        if (rt == null || email.isEmpty()) return@exclusive AccountResult.fail(Code.SIGNED_OUT)
        sendResetInner(email)
    }

    private suspend fun sendResetInner(addr: String): AccountResult {
        val e = AccountRules.checkEmail(addr)
        if (!e.ok) return ruleFailure(e)
        val w = limiter.emailWait(MailKind.RESET)
        if (w.dayLimit) return AccountResult.fail(Code.DAY_LIMIT, waitMs = w.waitMs)
        if (w.waitMs > 0) return AccountResult.fail(Code.WAIT, waitMs = w.waitMs)
        val r = api.sendPasswordReset(addr)
        if (r is ApiResult.Fail && (r.kind == ApiResult.Kind.NETWORK || r.kind == ApiResult.Kind.SERVER)) return AccountResult.fail(Code.NETWORK)
        limiter.recordEmail(MailKind.RESET)
        if (r is ApiResult.Fail && r.code == "TOO_MANY_ATTEMPTS_TRY_LATER") return AccountResult.fail(if (r.quota) Code.QUOTA else Code.TOO_MANY)
        return AccountResult.OK
    }

    private suspend fun sendVerificationInner(): AccountResult {
        val w = limiter.emailWait(MailKind.VERIFY)
        if (w.dayLimit) return AccountResult.fail(Code.DAY_LIMIT, waitMs = w.waitMs)
        if (w.waitMs > 0) return AccountResult.fail(Code.WAIT, waitMs = w.waitMs)
        val tok = freshIdToken() ?: return AccountResult.fail(if (rt != null) Code.NETWORK else Code.SIGNED_OUT)
        val at = epoch
        val r = api.sendVerifyEmail(tok)
        if (r is ApiResult.Fail) {
            if (r.kind == ApiResult.Kind.NETWORK || r.kind == ApiResult.Kind.SERVER) return AccountResult.fail(Code.NETWORK)
            limiter.recordEmail(MailKind.VERIFY)
            if (r.code == "TOO_MANY_ATTEMPTS_TRY_LATER") return AccountResult.fail(if (r.quota) Code.QUOTA else Code.TOO_MANY)
            return if (epoch != at) gone() else AccountResult.fail(Code.GENERIC)
        }
        limiter.recordEmail(MailKind.VERIFY) // the mail went out, whoever is signed in by now
        return if (epoch != at) gone() else AccountResult.OK
    }

    private fun markRecentAuth() { recentAuthAt = clock.now(); recentAuthUid = uid }

    /** Re-authentication with the password (AC9). The new response must be the same account (localId equal). */
    suspend fun reauthenticate(password: String): AccountResult = exclusive {
        (needLatch() ?: waitPassword())?.let { return@exclusive it }
        if (rt == null) return@exclusive AccountResult.fail(Code.SIGNED_OUT)
        if ("password" !in providers) return@exclusive AccountResult.fail(Code.NO_PASSWORD)
        if (password.isEmpty()) return@exclusive AccountResult.fail(Code.CREDENTIALS)
        val at = epoch
        val r = api.signInWithPassword(email, password)
        if (!latch.held()) return@exclusive AccountResult.fail(Code.LATCH)
        if (r is ApiResult.Fail) {
            val m = mapFailure(r, password = true)
            if (m.code == Code.CREDENTIALS) limiter.recordPasswordFailure()
            return@exclusive m
        }
        val d = (r as ApiResult.Ok).data
        if (epoch != at) return@exclusive gone()
        if (d["mfaPendingCredential"] is JsonPrimitive) return@exclusive AccountResult.fail(Code.MFA)
        if (d.str("localId") != uid) return@exclusive AccountResult.fail(Code.MISMATCH) // another account: nothing is taken from it
        limiter.recordPasswordSuccess()
        if (adopt(d.str("localId"), d.str("idToken"), d.str("refreshToken")) != null) return@exclusive AccountResult.fail(Code.GENERIC)
        markRecentAuth()
        persistQuiet()
        if (epoch != at) return@exclusive gone()
        publish()
        AccountResult.OK
    }

    /** True while a re-authentication made in this foreground session, at most 5 minutes ago, by this account, still counts (AC9). */
    fun hasRecentAuth(): Boolean {
        val u = uid ?: return false
        val at = recentAuthAt
        val t = clock.now()
        return recentAuthUid == u && at >= 0 && t - at <= REAUTH_WINDOW_MS && t >= at
    }

    /** The screen closed or the app went to the background: the next sensitive step asks again. */
    fun forgetRecentAuth() { recentAuthAt = -1; recentAuthUid = null }

    /** 3.7: change the password and sign other devices out. Needs a recent re-authentication (AC9). */
    suspend fun changePassword(newPassword: String): AccountResult = exclusive {
        (needLatch() ?: waitPassword())?.let { return@exclusive it }
        if (rt == null) return@exclusive AccountResult.fail(Code.SIGNED_OUT)
        if ("password" !in providers) return@exclusive AccountResult.fail(Code.NO_PASSWORD)
        if (!hasRecentAuth()) return@exclusive AccountResult.fail(Code.REAUTH)
        val p = AccountRules.checkPassword(newPassword, email, policyMin)
        if (!p.ok) return@exclusive ruleFailure(p)
        val tok = freshIdToken() ?: return@exclusive AccountResult.fail(if (rt != null) Code.NETWORK else Code.SIGNED_OUT)
        val at = epoch
        val r = api.changePassword(tok, newPassword)
        if (epoch != at) return@exclusive gone()
        if (r is ApiResult.Fail) return@exclusive mapFailure(r, password = true)
        val d = (r as ApiResult.Ok).data
        if (adopt(d.str("localId"), d.str("idToken"), d.str("refreshToken")) != null) { localSignOut(); return@exclusive AccountResult.fail(Code.GENERIC) } // the old pair is dead (R15)
        limiter.recordPasswordSuccess()
        markRecentAuth()
        persistQuiet()
        if (epoch != at) return@exclusive gone()
        publish()
        AccountResult.OK
    }

    /** 3.7: delete the account record, then sign out locally. Needs a recent re-authentication (AC9). */
    suspend fun deleteAccount(): AccountResult = exclusive {
        needLatch()?.let { return@exclusive it }
        if (rt == null) return@exclusive AccountResult.fail(Code.SIGNED_OUT)
        if (!hasRecentAuth()) return@exclusive AccountResult.fail(Code.REAUTH)
        val tok = freshIdToken() ?: return@exclusive AccountResult.fail(if (rt != null) Code.OFFLINE else Code.SIGNED_OUT)
        val at = epoch
        val r = api.deleteAccount(tok) // the person asked for it: a sign-out meanwhile does not call it off
        if (r is ApiResult.Fail) {
            if (r.kind == ApiResult.Kind.NETWORK || r.kind == ApiResult.Kind.SERVER) return@exclusive AccountResult.fail(Code.OFFLINE)
            if (r.code == "CREDENTIAL_TOO_OLD_LOGIN_AGAIN") { forgetRecentAuth(); return@exclusive AccountResult.fail(Code.REAUTH) }
            if (r.code != "USER_NOT_FOUND") return@exclusive mapFailure(r)
        }
        // The account is gone at the service either way. When the session ended meanwhile there is nothing left to end here, only the fact to record.
        if (epoch == at) localSignOut(AccountEvents.DELETED) else event(AccountEvents.DELETED)
        AccountResult.OK
    }

    // ---------- Google (10.4), linking (3.5) and the existing-account notice (3.4, 3.6) ----------

    /**
     * Google on Android: one credential request from a touch (the screen holds the latch), the checks of 4.3, then `signInWithIdp`. [intent]: SIGN_IN
     * (signed out), LINK (signed in, with a recent re-authentication) or REAUTH (signed in; the account that answers must be this one).
     *
     * The request is made while this method holds a latch handle of its own, and for [AuthLatch.GRACE_MS] after it returns. The answer counts only if the
     * screen that asked is still open (AC7); it is bound to this request by the nonce, and used once.
     */
    suspend fun google(intent: GoogleIntent): AccountResult = exclusive {
        needLatch()?.let { return@exclusive it }
        if (!config.googleEnabled) return@exclusive AccountResult.fail(Code.GOOGLE)
        when (intent) {
            GoogleIntent.SIGN_IN -> if (rt != null) return@exclusive AccountResult.fail(Code.GENERIC) // the screens only offer it signed out
            GoogleIntent.LINK -> {
                if (rt == null || uid == null) return@exclusive AccountResult.fail(Code.SIGNED_OUT)
                if (!hasRecentAuth()) return@exclusive AccountResult.fail(Code.REAUTH) // AC9
            }
            GoogleIntent.REAUTH -> if (rt == null || uid == null) return@exclusive AccountResult.fail(Code.SIGNED_OUT)
        }
        val startedAt = clock.now()
        val startUid = uid
        var at = epoch
        val nonce = b64u(randomBytes(32))
        val own = latch.acquire("credential")
        val cred = try {
            google.request(nonce)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            GoogleCredentialResult.Failed
        } finally {
            own.release(AuthLatch.GRACE_MS)
        }
        if (!latch.hasLiveOther(own)) return@exclusive AccountResult.fail(Code.LATCH) // AC7: the screen that asked is gone
        val age = clock.now() - startedAt
        if (age > FLOW_MAX_AGE_MS || age < -60_000) return@exclusive AccountResult.fail(Code.GOOGLE)
        if (uid != startUid || epoch != at) return@exclusive AccountResult.fail(Code.GOOGLE) // signed out, or another account signed in, meanwhile
        val googleToken = when (cred) {
            GoogleCredentialResult.Cancelled -> return@exclusive AccountResult.fail(Code.CANCELLED)
            GoogleCredentialResult.Unavailable, GoogleCredentialResult.Failed -> return@exclusive AccountResult.fail(Code.GOOGLE)
            is GoogleCredentialResult.Token -> cred.idToken
        }
        if (Jwt.checkGoogleIdToken(googleToken, config.googleServerClientId, nonce, nowMs = clock.now()) !is Jwt.Check.Ok) return@exclusive AccountResult.fail(Code.GOOGLE)
        if (intent == GoogleIntent.LINK && !hasRecentAuth()) return@exclusive AccountResult.fail(Code.REAUTH)
        val link = if (intent == GoogleIntent.LINK) (freshIdToken() ?: return@exclusive AccountResult.fail(if (rt != null) Code.NETWORK else Code.SIGNED_OUT)) else null
        val r = api.signInWithGoogle(googleToken, link)
        if (!latch.hasLiveOther(null)) return@exclusive AccountResult.fail(Code.LATCH) // AC7
        if (epoch != at) return@exclusive AccountResult.fail(Code.GOOGLE) // a sign-out while the answer was on its way: the answer is dropped
        if (r is ApiResult.Fail) {
            if (r.code == "EMAIL_EXISTS") return@exclusive AccountResult.fail(if (intent == GoogleIntent.LINK) Code.LINKED_ELSEWHERE else Code.NEED_CONFIRMATION)
            return@exclusive mapFailure(r)
        }
        val d = (r as ApiResult.Ok).data
        if ((d["needConfirmation"] as? JsonPrimitive)?.booleanOrNull == true) return@exclusive AccountResult.fail(Code.NEED_CONFIRMATION) // 3.4 step 1: never link automatically; the response is discarded
        if (d["mfaPendingCredential"] is JsonPrimitive) return@exclusive AccountResult.fail(Code.MFA) // 3.8
        if (intent == GoogleIntent.SIGN_IN && rt != null && d.str("localId") != uid) {
            if (!replaceSession()) return@exclusive AccountResult.fail(Code.GOOGLE)
            at = epoch
        }
        if (intent == GoogleIntent.SIGN_IN) uid = null
        val bad = adopt(d.str("localId"), d.str("idToken"), d.str("refreshToken"))
        if (bad != null) {
            if (intent == GoogleIntent.SIGN_IN) { dropMemory(); publish() }
            return@exclusive AccountResult.fail(if (bad == Code.MISMATCH) Code.MISMATCH else Code.GENERIC)
        }
        // oauthAccessToken, oauthIdToken, rawUserInfo, names and photo are never read; the profile fields are removed at the service (12.9)
        val id = uid!!
        val seenBefore = hasSeen(id)
        if (epoch != at) return@exclusive gone()
        val isNew = (d["isNewUser"] as? JsonPrimitive)?.booleanOrNull == true
        if ("google.com" !in providers) providers = providers + "google.com"
        setStatusFromFacts()
        markRecentAuth()
        // 3.4 step 4: the notice is part of the first sealed record of this sign-in, so that a process that ends before the lookup below answers
        // (a slow network, the app swiped away) cannot lose it: the id is remembered as seen from here on and the notice would never be shown again.
        val notice = intent == GoogleIntent.SIGN_IN && !isNew && !seenBefore
        if (intent == GoogleIntent.SIGN_IN) existing = if (notice) ExistingNotice(null, listOf("google.com")) else null
        try { persist() } catch (_: TokenStoreException) { localSignOut(); return@exclusive AccountResult.fail(Code.GENERIC) }
        if (epoch != at) return@exclusive gone() // before the id counts as seen: the next sign-in still shows the notice
        rememberSeen(id)
        if (epoch != at) return@exclusive gone()
        event(if (intent == GoogleIntent.SIGN_IN) AccountEvents.SIGN_IN else AccountEvents.LINK)
        publish()
        idToken?.let { api.dropProfile(it) } // best effort: the result is not needed
        if (epoch != at) return@exclusive gone()
        val l = lookup() // providers, creation date, a verified flag newer than the token's
        if (epoch != at) return@exclusive gone()
        if (notice && existing != null) { // null when the person answered it while the lookup was on its way
            existing = ExistingNotice(if (l.ok) createdAt else null, listOf("google.com"))
            persistQuiet()
            if (epoch != at) return@exclusive gone()
            publish()
        }
        AccountResult(isNew = isNew, existing = existing != null)
    }

    /** "It is mine" (3.4 step 4): the banner goes away. */
    suspend fun acknowledgeExisting(): AccountResult {
        if (existing == null) return AccountResult.OK
        existing = null
        persistQuiet()
        publish()
        return AccountResult.OK
    }

    /** The onboarding choice "Continue without an account" is remembered (7); nothing nags afterwards. */
    suspend fun choiceSkipped(): Boolean = try { disk { store.readChoiceSkip() } } catch (_: TokenStoreException) { false }

    suspend fun setChoiceSkipped(skip: Boolean) { try { disk { store.writeChoiceSkip(skip) } } catch (_: TokenStoreException) { /* a courtesy */ } }

    /** 3.5 "Remove a method": refused when it is the last one; needs a recent re-authentication (AC9). */
    suspend fun unlinkProvider(providerId: String): AccountResult = exclusive {
        needLatch()?.let { return@exclusive it }
        if (rt == null) return@exclusive AccountResult.fail(Code.SIGNED_OUT)
        if (providerId != "password" && providerId != "google.com") return@exclusive AccountResult.fail(Code.GENERIC)
        if (providerId !in providers) return@exclusive AccountResult.fail(Code.GENERIC)
        if (providers.size <= 1) return@exclusive AccountResult.fail(Code.LAST_METHOD)
        if (!hasRecentAuth()) return@exclusive AccountResult.fail(Code.REAUTH)
        val tok = freshIdToken() ?: return@exclusive AccountResult.fail(if (rt != null) Code.NETWORK else Code.SIGNED_OUT)
        val at = epoch
        val r = api.unlink(tok, listOf(providerId))
        if (epoch != at) return@exclusive gone()
        if (r is ApiResult.Fail) return@exclusive mapFailure(r)
        event(AccountEvents.LINK)
        lookup()
    }

    /** 3.5 "Add a password": only for a verified address, with a recent re-authentication (AC9). */
    suspend fun addPassword(password: String): AccountResult = exclusive {
        (needLatch() ?: waitPassword())?.let { return@exclusive it }
        if (rt == null) return@exclusive AccountResult.fail(Code.SIGNED_OUT)
        if ("password" in providers) return@exclusive AccountResult.fail(Code.GENERIC)
        if (!emailVerified) return@exclusive AccountResult.fail(Code.UNVERIFIED)
        if (!hasRecentAuth()) return@exclusive AccountResult.fail(Code.REAUTH)
        val p = AccountRules.checkPassword(password, email, policyMin)
        if (!p.ok) return@exclusive ruleFailure(p)
        val tok = freshIdToken() ?: return@exclusive AccountResult.fail(if (rt != null) Code.NETWORK else Code.SIGNED_OUT)
        val at = epoch
        val r = api.addPassword(tok, email, password)
        if (epoch != at) return@exclusive gone()
        if (r is ApiResult.Fail) return@exclusive mapFailure(r, password = true)
        val d = (r as ApiResult.Ok).data
        if (adopt(d.str("localId"), d.str("idToken"), d.str("refreshToken")) != null) { localSignOut(); return@exclusive AccountResult.fail(Code.GENERIC) }
        limiter.recordPasswordSuccess()
        markRecentAuth()
        event(AccountEvents.LINK)
        lookup() // best effort: the provider list
        if (epoch != at) return@exclusive gone()
        AccountResult.OK
    }

    /** 3.7: at most once per 24 h on app start or foreground, never while a run is active, never in the way of the UI. */
    suspend fun dailyCheck(force: Boolean = false): AccountResult {
        if (rt == null) return AccountResult.OK
        if (isRunActive()) return AccountResult.OK
        val t = clock.now()
        if (!force && t - lastCheck < DAILY_CHECK_MS && t >= lastCheck) return AccountResult.OK
        val ref = refreshNow()
        if (!ref.ok) return ref
        val l = lookup()
        if (!l.ok) return l
        lastCheck = clock.now()
        persistQuiet()
        return AccountResult.OK
    }

    /** The ID token for a future feature that talks to a service of its own. Today nothing calls it (K2). */
    suspend fun idToken(): String? = freshIdToken()

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun b64u(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    companion object {
        const val REAUTH_WINDOW_MS: Long = 5 * 60 * 1000 // AC9
        const val RENEW_BEFORE_MS: Long = 5 * 60 * 1000 // 4.1: renewed when under 5 minutes remain
        const val DAILY_CHECK_MS: Long = 24 * 60 * 60 * 1000 // 3.7
        const val FLOW_MAX_AGE_MS: Long = 10 * 60 * 1000 // AC7
        const val REFRESH_ATTEMPTS: Int = 3 // 3.12
        const val SEEN_MAX: Int = 8
        private const val MAX_TOKEN_CHARS = 4096
        private const val CLEAR_TIMEOUT_MS = 2000L

        private val DEFINITIVE_REFRESH = setOf("TOKEN_EXPIRED", "USER_DISABLED", "USER_NOT_FOUND", "INVALID_REFRESH_TOKEN")
        private val CREDENTIAL_CODES = setOf("INVALID_LOGIN_CREDENTIALS", "EMAIL_NOT_FOUND", "INVALID_PASSWORD", "USER_DISABLED", "INVALID_EMAIL", "MISSING_PASSWORD", "MISSING_EMAIL")
        private val WEAK_CODES = setOf("WEAK_PASSWORD", "PASSWORD_DOES_NOT_MEET_REQUIREMENTS")
        private val GOOGLE_CODES = setOf("INVALID_IDP_RESPONSE", "INVALID_SESSION_ID", "MISSING_SESSION_ID", "INVALID_CONTINUE_URI", "INVALID_PROVIDER_ID", "OPERATION_NOT_ALLOWED", "INVALID_REQUEST_URI", "KEY_RESTRICTED")
    }
}

/** The one source of random bytes of the account code. */
object SecureBytes {
    private val rng = SecureRandom()
    fun next(n: Int): ByteArray = ByteArray(n).also { synchronized(rng) { rng.nextBytes(it) } }
}
