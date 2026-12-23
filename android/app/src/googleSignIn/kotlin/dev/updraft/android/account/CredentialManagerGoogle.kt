package dev.updraft.android.account

import android.app.Activity
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import dev.updraft.core.account.GoogleCredentialPort
import dev.updraft.core.account.GoogleCredentialResult

/**
 * Google sign-in through Credential Manager (docs/ACCOUNTS-SPEC.md 10.4, K7): **the only file of the app that imports `androidx.credentials` or
 * `com.google.android.libraries.identity.googleid`**, compiled only into a build whose configuration asks for Google sign-in (the other build compiles the
 * no-op twin of the same name). Nothing of these libraries runs until the person taps *Continue with Google*; the container makes this object lazily.
 *
 *  - The **button** option only: no bottom sheet at start-up, no `setAutoSelectEnabled`, no automatic sign-in, ever. A sign-in is something the person did.
 *  - The request carries our nonce; the answer is a `GoogleIdTokenCredential`, from which only the ID token is read. The account's name and picture are not asked for.
 *  - Cancelled, no credential, a provider configuration error and no Play services are answers, not crashes; the text the person reads is the screen's, never the library's.
 */
class CredentialManagerGoogle(private val activity: () -> Activity?, private val serverClientId: String) : GoogleCredentialPort {
    override suspend fun request(nonce: String): GoogleCredentialResult {
        val a = activity() ?: return GoogleCredentialResult.Unavailable
        val option = GetSignInWithGoogleOption.Builder(serverClientId).setNonce(nonce).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        return try {
            val credential = CredentialManager.create(a).getCredential(a, request).credential
            if (credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                GoogleCredentialResult.Token(GoogleIdTokenCredential.createFrom(credential.data).idToken)
            } else {
                GoogleCredentialResult.Failed
            }
        } catch (_: GetCredentialCancellationException) {
            GoogleCredentialResult.Cancelled
        } catch (_: NoCredentialException) {
            GoogleCredentialResult.Unavailable
        } catch (_: GetCredentialException) {
            GoogleCredentialResult.Unavailable // a provider configuration error, no Play services, an interrupted request: "not available on this phone"
        } catch (_: GoogleIdTokenParsingException) {
            GoogleCredentialResult.Failed
        }
    }

    /** `clearCredentialState` (3.7): forgets Google's sign-in state on this phone. Local; the caller does not wait on it for long and ignores a failure. */
    override suspend fun clear() {
        val a = activity() ?: return
        CredentialManager.create(a).clearCredentialState(ClearCredentialStateRequest())
    }

    companion object {
        /** True only in the build that compiled this class. */
        const val AVAILABLE: Boolean = true
    }
}
