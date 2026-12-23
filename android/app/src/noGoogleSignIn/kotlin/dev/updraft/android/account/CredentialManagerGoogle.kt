package dev.updraft.android.account

import android.app.Activity
import dev.updraft.core.account.GoogleCredentialPort
import dev.updraft.core.account.GoogleCredentialResult

/**
 * The credential step of Google sign-in, in the build that has none (docs/ACCOUNTS-SPEC.md 10.4): same class name and constructor as the one of the
 * `googleSignIn` source set, and nothing from Play services. It answers `Unavailable`, so the screens say "Google sign-in is not available on this phone.
 * Use email instead." and nothing else happens. Exactly one of the two files is compiled (`app/build.gradle.kts`).
 */
@Suppress("UNUSED_PARAMETER")
class CredentialManagerGoogle(activity: () -> Activity?, serverClientId: String) : GoogleCredentialPort {
    override suspend fun request(nonce: String): GoogleCredentialResult = GoogleCredentialResult.Unavailable

    override suspend fun clear() = Unit

    companion object {
        /** True only in the build that compiled the real one. */
        const val AVAILABLE: Boolean = false
    }
}
