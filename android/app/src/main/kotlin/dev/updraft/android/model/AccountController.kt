package dev.updraft.android.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.updraft.core.account.AccountConfig
import dev.updraft.core.account.AccountResult
import dev.updraft.core.account.AccountSession
import dev.updraft.core.account.AccountState
import dev.updraft.core.account.AccountStatus
import dev.updraft.core.account.AuthLatch
import dev.updraft.core.account.Code
import dev.updraft.core.account.GoogleIntent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** A line the screens show: a catalogue key and its parameters. The controller never holds translated text, and never a server's words (AC6). */
class AcctMsg(val key: String, val params: Map<String, Any?> = emptyMap())

/** The screens of the account flow (docs/ACCOUNTS-SPEC.md 3, 10.3). */
enum class AcctScreen { CHOICE, SIGN_IN, SIGN_UP, RESET, PENDING, ACCOUNT, REAUTH, DELETE, CHANGE_PASSWORD, ADD_PASSWORD }

/** What a re-authentication was asked for; the screen resumes there when it succeeds (AC9). */
enum class AcctNext { DELETE, FRESH_START, ANOTHER_ADDRESS, CHANGE_PASSWORD, ADD_PASSWORD, ADD_GOOGLE, REMOVE_PASSWORD, REMOVE_GOOGLE }

/**
 * The state of the account screens (docs/ACCOUNTS-SPEC.md 10.1): what Compose reads, and the one door of every action on it. It holds the [AuthLatch] while a
 * screen is composed; a screen asks for it with [enter] and gives it back with [leave].
 *
 * It is created only in a build with a configuration (AC4), and nothing outside the screens and the shell reaches it (AC1: no gate, no policy, no Actor, no
 * driver, no workflow, no service, no voice code imports it). It never reads or writes a setting, a permission, an ask level or the hands-free session.
 *
 * [stopEverything] is the normal Stop path of the whole agent (the run, a confirmation, speech, the microphone, a hands-free session, a live conversation):
 * it runs before the latch is granted (section 5, rule 1) and before a sign-out takes effect (7.1). [googleOffered] is false in a build without the Google
 * credential step, so that no button leads to a sheet that cannot open.
 */
class AccountController(
    val config: AccountConfig,
    val session: AccountSession,
    private val latch: AuthLatch,
    private val scope: CoroutineScope,
    private val stopEverything: () -> Unit,
    val googleOffered: Boolean,
) {
    var state: AccountState by mutableStateOf(session.state.value)
        private set
    var screen: AcctScreen by mutableStateOf(AcctScreen.CHOICE)
        private set
    var message: AcctMsg? by mutableStateOf(null)
        private set
    var info: AcctMsg? by mutableStateOf(null)
        private set
    var reauthNext: AcctNext? by mutableStateOf(null)
        private set

    /** The stored state was read (this reads only the phone's own files: never the network, 7.1). */
    var loaded: Boolean by mutableStateOf(false)
        private set
    var choiceSkipped: Boolean by mutableStateOf(false)
        private set

    private var handle: AuthLatch.Handle? = null

    val requireSignIn: Boolean get() = config.requireSignIn

    /** The wall of 7.1: a screen shown instead of the task input, never a check in a run path. A pending (unverified) account does not count as signed in. */
    val wallActive: Boolean get() = config.requireSignIn && loaded && state.status != AccountStatus.SIGNED_IN

    /** Whether onboarding should still offer the three choices. */
    val choiceOffered: Boolean get() = loaded && !choiceSkipped && state.status == AccountStatus.SIGNED_OUT

    val busy: Boolean get() = state.busy

    // ----- lifecycle -----

    /** Reads the sealed session and the onboarding choice, once, then follows the session's state. Called by the container. */
    fun start() {
        scope.launch { session.state.collect { state = it } }
        scope.launch { load() }
    }

    suspend fun load() {
        session.init()
        choiceSkipped = session.choiceSkipped()
        state = session.state.value
        loaded = true
    }

    /** The app came to the front: at most one refresh and lookup per 24 h, never during a run, never in the way of the UI (3.7). */
    fun onForeground() {
        if (!loaded || state.status == AccountStatus.SIGNED_OUT) return
        scope.launch { session.dailyCheck() }
    }

    /**
     * The app left the screen (AC9): a re-authentication counts only in the foreground session it was made in, so a phone that was put down with the Account
     * screen open asks again before a deletion, a password change, a link or an unlink. Not while the Google sheet is up: that sheet is this flow's own step
     * and may cover the app for as long as the person needs.
     */
    fun onBackground() {
        if (CREDENTIAL_REQUEST in latch.reasons()) return
        session.forgetRecentAuth()
    }

    /** A screen of the account flow is composed: the whole agent stops, then the latch is held until [leave]. */
    fun enter(start: AcctScreen? = null) {
        if (handle == null) {
            stopEverything() // first: a run in progress ends through the normal Stop path before the latch is granted
            handle = latch.acquire("account-screen")
        }
        message = null
        info = null
        screen = start ?: when (state.status) {
            AccountStatus.SIGNED_IN -> AcctScreen.ACCOUNT
            AccountStatus.PENDING -> AcctScreen.PENDING
            AccountStatus.SIGNED_OUT -> if (choiceOffered || config.requireSignIn) AcctScreen.CHOICE else AcctScreen.SIGN_IN
        }
    }

    /** The flow left the composition: the latch is given back and the next sensitive step asks again (AC9). */
    fun leave() {
        handle?.release()
        handle = null
        session.forgetRecentAuth()
        message = null
        info = null
        reauthNext = null
    }

    val latchHeld: Boolean get() = handle != null

    fun show(to: AcctScreen) { message = null; info = null; screen = to }

    // ----- messages -----

    private fun minutes(ms: Long): Int = maxOf(1, ((ms + 59_999) / 60_000).toInt())

    /** The catalogue line for a failure. A code from a fixed vocabulary only: never a server's text. */
    fun messageFor(r: AccountResult, resend: Boolean = false): AcctMsg = when (r.code) {
        Code.EMAIL_SHAPE -> AcctMsg("account.err.emailShape")
        Code.SHORT -> AcctMsg("account.minLength", mapOf("count" to r.min))
        Code.LONG -> AcctMsg("n.account.err.long")
        Code.DERIVED -> AcctMsg("account.err.derived")
        Code.COMMON -> AcctMsg("account.err.common")
        Code.WEAK -> AcctMsg("account.advice")
        Code.CREDENTIALS -> AcctMsg("account.err.credentials")
        Code.TOO_MANY -> AcctMsg("account.err.tooMany", mapOf("count" to minutes(r.waitMs)))
        Code.QUOTA -> AcctMsg("account.err.quota")
        Code.WAIT -> if (resend) AcctMsg("account.pending.wait", mapOf("count" to maxOf(1L, (r.waitMs + 999) / 1000))) else AcctMsg("account.err.tooMany", mapOf("count" to minutes(r.waitMs)))
        Code.DAY_LIMIT -> AcctMsg("account.pending.limit")
        Code.EXISTS -> AcctMsg("account.err.exists")
        Code.NETWORK -> AcctMsg("account.err.network")
        Code.OFFLINE -> AcctMsg("account.delete.offline")
        Code.MFA -> AcctMsg("account.err.mfa")
        Code.CANCELLED -> AcctMsg("account.err.cancelled")
        Code.NEED_CONFIRMATION -> AcctMsg("account.err.needConfirmation")
        Code.LINKED_ELSEWHERE -> AcctMsg("account.err.linkedElsewhere")
        Code.GOOGLE -> AcctMsg("account.err.google")
        Code.LAST_METHOD -> AcctMsg("account.err.lastMethod")
        else -> AcctMsg("account.err.generic")
    }

    private fun fail(r: AccountResult, resend: Boolean = false) { info = null; message = messageFor(r, resend) }

    private fun go(block: suspend () -> Unit) { scope.launch { block() } }

    // ----- sign-up, sign-in, reset (3.1 to 3.3) -----

    fun signUp(email: String, password: String) = go {
        message = null; info = null
        val r = session.signUp(email, password)
        if (!r.ok) { fail(r); return@go }
        screen = AcctScreen.PENDING
        info = if (r.mailSent) null else AcctMsg("account.err.generic")
    }

    fun signIn(email: String, password: String) = go {
        message = null; info = null
        val r = session.signIn(email, password)
        if (!r.ok) { fail(r); return@go }
        screen = if (state.status == AccountStatus.SIGNED_IN) AcctScreen.ACCOUNT else AcctScreen.PENDING
    }

    /** Whatever the service answers, one sentence (3.3); only a network failure or a limit is different. */
    fun sendReset(email: String) = go {
        message = null; info = null
        val r = session.sendReset(email)
        if (r.ok) info = AcctMsg("account.reset.sent") else fail(r, resend = true)
    }

    fun google(kind: GoogleIntent = GoogleIntent.SIGN_IN) = go {
        message = null; info = null
        val r = session.google(kind)
        if (!r.ok) { fail(r); return@go }
        when (kind) {
            GoogleIntent.SIGN_IN -> screen = AcctScreen.ACCOUNT
            GoogleIntent.LINK -> { screen = AcctScreen.ACCOUNT; info = AcctMsg("account.googleAdded") }
            GoogleIntent.REAUTH -> afterReauth()
        }
    }

    suspend fun loadPolicy() { session.loadPasswordPolicy() }

    // ----- the Pending screen (3.1 step 5) -----

    fun iHaveVerified() = go {
        message = null; info = null
        val r = session.checkVerified()
        if (!r.ok) { fail(r); return@go }
        if (r.verified) screen = AcctScreen.ACCOUNT else message = AcctMsg("account.pending.notYet")
    }

    fun resend() = go {
        message = null; info = null
        val r = session.resendVerification()
        if (r.ok) info = AcctMsg("account.pending.sent") else fail(r, resend = true)
    }

    // ----- sign-out and the onboarding choice -----

    /** Sign out on this device. Works offline; the whole agent goes through the Stop path first (7.1: the session's own hook). */
    fun signOut() = go {
        session.signOut()
        info = AcctMsg("account.signedOut")
        screen = if (config.requireSignIn) AcctScreen.CHOICE else AcctScreen.SIGN_IN
    }

    /** "Continue without an account" (7): remembered, nothing nags afterwards. Not offered with `requireSignIn`. */
    fun skip() {
        if (config.requireSignIn) return
        choiceSkipped = true
        scope.launch { session.setChoiceSkipped(true) }
    }

    // ----- re-authentication (AC9) and the actions behind it -----

    /** Asks for a fresh sign-in before [next]; when one is still good (at most 5 minutes old, this account) nothing is asked. */
    fun requireFresh(next: AcctNext) {
        message = null; info = null
        reauthNext = next
        if (session.hasRecentAuth()) afterReauth() else screen = AcctScreen.REAUTH
    }

    fun reauthPassword(password: String) = go {
        message = null
        val r = session.reauthenticate(password)
        if (!r.ok) { fail(r); return@go }
        afterReauth()
    }

    private fun afterReauth() {
        val next = reauthNext
        if (next == null) { screen = AcctScreen.ACCOUNT; return }
        when (next) {
            AcctNext.DELETE -> screen = AcctScreen.DELETE
            AcctNext.CHANGE_PASSWORD -> screen = AcctScreen.CHANGE_PASSWORD
            AcctNext.ADD_PASSWORD -> screen = AcctScreen.ADD_PASSWORD
            AcctNext.ADD_GOOGLE -> { reauthNext = null; screen = AcctScreen.ACCOUNT; google(GoogleIntent.LINK) }
            AcctNext.REMOVE_PASSWORD -> { reauthNext = null; screen = AcctScreen.ACCOUNT; unlink("password") }
            AcctNext.REMOVE_GOOGLE -> { reauthNext = null; screen = AcctScreen.ACCOUNT; unlink("google.com") }
            AcctNext.FRESH_START -> deleteAnd(AcctScreen.SIGN_IN, "n.account.freshDone")
            AcctNext.ANOTHER_ADDRESS -> deleteAnd(AcctScreen.SIGN_UP, null)
        }
    }

    /** Delete account, from the Delete screen (after its explanation). */
    fun confirmDelete() = deleteAnd(if (config.requireSignIn) AcctScreen.CHOICE else AcctScreen.SIGN_IN, "account.delete.done")

    private fun deleteAnd(then: AcctScreen, done: String?) = go {
        message = null; info = null
        var r = session.deleteAccount()
        if (r.code == Code.REAUTH) { // the service said the sign-in is too old: ask once more
            reauthNext = when (then) { AcctScreen.SIGN_UP -> AcctNext.ANOTHER_ADDRESS; else -> if (done == "n.account.freshDone") AcctNext.FRESH_START else AcctNext.DELETE }
            screen = AcctScreen.REAUTH
            return@go
        }
        if (!r.ok) { fail(r); screen = AcctScreen.ACCOUNT.takeIf { state.status == AccountStatus.SIGNED_IN } ?: screen; return@go }
        reauthNext = null
        screen = then
        info = done?.let { AcctMsg(it) }
    }

    fun changePassword(newPassword: String) = go {
        message = null; info = null
        val r = session.changePassword(newPassword)
        if (r.code == Code.REAUTH) { reauthNext = AcctNext.CHANGE_PASSWORD; screen = AcctScreen.REAUTH; return@go }
        if (!r.ok) { fail(r); return@go }
        reauthNext = null
        screen = AcctScreen.ACCOUNT
        info = AcctMsg("account.passwordChanged")
    }

    fun addPassword(password: String) = go {
        message = null; info = null
        val r = session.addPassword(password)
        if (r.code == Code.REAUTH) { reauthNext = AcctNext.ADD_PASSWORD; screen = AcctScreen.REAUTH; return@go }
        if (!r.ok) { fail(r); return@go }
        reauthNext = null
        screen = AcctScreen.ACCOUNT
    }

    private fun unlink(providerId: String) = go {
        message = null; info = null
        val r = session.unlinkProvider(providerId)
        if (r.code == Code.REAUTH) { reauthNext = if (providerId == "password") AcctNext.REMOVE_PASSWORD else AcctNext.REMOVE_GOOGLE; screen = AcctScreen.REAUTH; return@go }
        if (!r.ok) fail(r)
    }

    /** "Remove" on a sign-in method (3.5): refused when it is the last one; needs a fresh sign-in. */
    fun remove(providerId: String) {
        if (state.providers.size <= 1) { message = AcctMsg("account.err.lastMethod"); return }
        requireFresh(if (providerId == "password") AcctNext.REMOVE_PASSWORD else AcctNext.REMOVE_GOOGLE)
    }

    // ----- the existing-account notice (3.4 step 4, 3.6) -----

    fun itIsMine() { scope.launch { session.acknowledgeExisting() } }

    /** "Send me a reset link" to the account's own address (rows A2 and G). */
    fun sendResetToOwnAddress() = go {
        message = null; info = null
        val r = session.sendResetToOwnAddress()
        if (r.ok) info = AcctMsg("account.reset.sent") else fail(r, resend = true)
    }

    /** "Use another address" of the Pending screen: the pending account is deleted after the password is typed again, then sign-up opens. */
    fun useAnotherAddress() { requireFresh(AcctNext.ANOTHER_ADDRESS) }

    private companion object {
        /** The reason of the latch handle the session holds while the Google sheet is up (`AccountSession.google`). */
        const val CREDENTIAL_REQUEST = "credential"
    }
}
