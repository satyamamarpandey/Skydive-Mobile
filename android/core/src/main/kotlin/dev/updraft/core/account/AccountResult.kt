package dev.updraft.core.account

/**
 * The fixed vocabulary of an account operation's failure. The screens map each code to a catalogue string; no server text is ever passed on (AC6, T4).
 * A failing sign-in is one code for a wrong password, an unknown address and a disabled user (CREDENTIALS, AC10).
 */
enum class Code {
    LATCH, BUSY, NETWORK, GENERIC, CREDENTIALS, TOO_MANY, QUOTA, EXISTS, WEAK, REAUTH, LINKED_ELSEWHERE, GOOGLE, NEED_CONFIRMATION, MFA, MISMATCH,
    SIGNED_OUT, NO_PASSWORD, UNVERIFIED, LAST_METHOD, WAIT, DAY_LIMIT, OFFLINE, BAD_TOKEN, CANCELLED,
    EMAIL_SHAPE, SHORT, LONG, DERIVED, COMMON,
}

/** The answer of an operation: [code] null is success. */
data class AccountResult(
    val code: Code? = null,
    /** WAIT, DAY_LIMIT and TOO_MANY: how long until it may be tried again. */
    val waitMs: Long = 0,
    /** SHORT: how long the password must be. */
    val min: Int = 0,
    /** Sign-up: the verification mail went out. */
    val mailSent: Boolean = false,
    /** Sign-in and "I have verified": the address is verified. */
    val verified: Boolean = false,
    /** Google: the account was created now. */
    val isNew: Boolean = false,
    /** Google sign-in: the existing-account notice is up (3.4 step 4). */
    val existing: Boolean = false,
) {
    val ok: Boolean get() = code == null

    companion object {
        val OK = AccountResult()
        fun fail(code: Code, waitMs: Long = 0, min: Int = 0) = AccountResult(code, waitMs = waitMs, min = min)
    }
}

enum class AccountStatus { SIGNED_OUT, PENDING, SIGNED_IN }

/** The notice of 3.4 step 4: the account already existed. [used] lists the methods this device just used. It stays until answered. */
data class ExistingNotice(val createdAt: Long?, val used: List<String>)

/** What the screens may know. No token is ever part of it. */
data class AccountState(
    val status: AccountStatus = AccountStatus.SIGNED_OUT,
    val email: String = "",
    val emailVerified: Boolean = false,
    val providers: List<String> = emptyList(),
    val createdAt: Long? = null,
    val busy: Boolean = false,
    val passwordMin: Int = AccountRules.MIN_PASSWORD,
    val existing: ExistingNotice? = null,
) {
    val hasPassword: Boolean get() = "password" in providers
}

enum class GoogleIntent { SIGN_IN, LINK, REAUTH }

/** The names the audit log gets (4.2): no identifier, ever. */
object AccountEvents {
    const val SIGN_IN = "account.signin"
    const val SIGN_OUT = "account.signout"
    const val DELETED = "account.deleted"
    const val LINK = "account.link"
}
