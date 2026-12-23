package dev.updraft.core.account

/**
 * The credential step of Google sign-in on Android (docs/ACCOUNTS-SPEC.md 10.1, 10.4). The one implementation that touches Credential Manager lives
 * in the `googleSignIn` source set of the app; a build without Google sign-in gets the one that answers [GoogleCredentialResult.Unavailable].
 */
interface GoogleCredentialPort {
    /** Shows the Google account sheet for a **button** tap (never automatic) with [nonce] and returns what the person did. */
    suspend fun request(nonce: String): GoogleCredentialResult

    /** `clearCredentialState` (3.7): forgets the Google sign-in state on this phone. Local; best effort. */
    suspend fun clear()

    companion object {
        /** No Google sign-in in this build. */
        val UNAVAILABLE: GoogleCredentialPort = object : GoogleCredentialPort {
            override suspend fun request(nonce: String): GoogleCredentialResult = GoogleCredentialResult.Unavailable
            override suspend fun clear() = Unit
        }
    }
}

sealed interface GoogleCredentialResult {
    /** A Google ID token. It never appears in a string: [toString] hides it (AC6). */
    class Token(val idToken: String) : GoogleCredentialResult {
        override fun toString(): String = "Token(redacted)"
    }

    /** The person closed the sheet. */
    data object Cancelled : GoogleCredentialResult

    /** No credential, no Play services, or a provider configuration error: "Google sign-in is not available on this phone". */
    data object Unavailable : GoogleCredentialResult

    data object Failed : GoogleCredentialResult
}
