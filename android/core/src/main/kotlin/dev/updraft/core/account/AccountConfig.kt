package dev.updraft.core.account

/**
 * What a build knows about its sign-in service (docs/ACCOUNTS-SPEC.md 6, 10.1): the public project id, the public API key of the Android key, the
 * web client id that is the audience of a Google ID token, and two flags. All of it is public configuration; a secret has no place here (AC11).
 *
 * A build with no configuration has no [AccountConfig] at all ([fromFields] answers null), and no account code path is reachable (AC4).
 */
class AccountConfig private constructor(
    val projectId: String,
    val apiKey: String,
    /** The configured **web** client id (`serverClientId`); empty: email + password only. */
    val googleServerClientId: String,
    val requireSignIn: Boolean,
    /** "off" or "totp"; no client of this version supports "totp" (a second factor is refused politely). */
    val secondFactor: String,
) {
    val googleEnabled: Boolean get() = googleServerClientId.isNotEmpty()

    // Never print the key or the ids by accident.
    override fun toString(): String = "AccountConfig(configured)"

    companion object {
        private fun lowerAlnum(c: Char) = c in 'a'..'z' || c in '0'..'9'
        private fun keyChar(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-'

        /** `[a-z][a-z0-9-]{4,28}[a-z0-9]`: 6 to 30 characters, no regular expression (the validator of the build says the same, 6.2). */
        internal fun validProjectId(s: String): Boolean =
            s.length in 6..30 && s.first() in 'a'..'z' && s.last().let { lowerAlnum(it) } && s.all { lowerAlnum(it) || it == '-' }

        /** `AIza` and 35 characters of `[0-9A-Za-z_-]`. */
        internal fun validApiKey(s: String): Boolean = s.length == 39 && s.startsWith("AIza") && s.drop(4).all { keyChar(it) }

        /** `<6 to 20 digits>-<6 to 40 of [0-9a-z]>.apps.googleusercontent.com`. */
        internal fun validClientId(s: String): Boolean {
            val tail = ".apps.googleusercontent.com"
            if (!s.endsWith(tail)) return false
            val head = s.removeSuffix(tail)
            val dash = head.indexOf('-')
            if (dash < 0) return false
            val digits = head.substring(0, dash)
            val id = head.substring(dash + 1)
            return digits.length in 6..20 && digits.all { it in '0'..'9' } && id.length in 6..40 && id.all { lowerAlnum(it) }
        }

        /**
         * The fields as the build wrote them (`BuildConfig.ACCOUNT_*`). Null when the project id or the key is empty or shaped wrongly, and when a
         * client id is present but shaped wrongly: a build whose configuration cannot be trusted has no accounts, it does not guess (T14).
         */
        fun fromFields(projectId: String, apiKey: String, googleServerClientId: String, requireSignIn: Boolean, secondFactor: String): AccountConfig? {
            if (!validProjectId(projectId) || !validApiKey(apiKey)) return null
            if (googleServerClientId.isNotEmpty() && !validClientId(googleServerClientId)) return null
            return AccountConfig(projectId, apiKey, googleServerClientId, requireSignIn, if (secondFactor == "totp") "totp" else "off")
        }
    }
}

/**
 * The hosts of section 2.1 that Android uses. Compile-time constants (AC5): no setting, no config value and no server response can change them. The
 * Google sign-in itself adds no host (Credential Manager talks to Play services over IPC).
 */
object AuthEndpoints {
    const val TOOLKIT_HOST: String = "identitytoolkit.googleapis.com"
    const val TOKEN_HOST: String = "securetoken.googleapis.com"

    val PRODUCTION: Set<String> = setOf(TOOLKIT_HOST, TOKEN_HOST)
}
