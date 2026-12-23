package dev.updraft.android.account

import dev.updraft.core.account.GoogleCredentialResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Credential Manager adapter (docs/ACCOUNTS-SPEC.md 10.4), in the one build that has it and in the one that has its no-op twin. The sheet itself needs Play
 * services and a phone: that is a device check of the owner's (13.3). What runs here is the contract both builds share.
 */
class CredentialManagerGoogleTest {
    @Test fun withNoActivityOnScreenThereIsNoSheetAndNothingIsRequested() = runBlocking {
        val g = CredentialManagerGoogle({ null }, "123456789012-samplewebclient1.apps.googleusercontent.com")
        assertEquals(GoogleCredentialResult.Unavailable, g.request("nonce"))
        g.clear() // nothing to clear, nothing thrown
    }

    @Test fun theNoOpTwinIsTheOneOfABuildWithoutGoogleSignIn() {
        // AVAILABLE is true exactly when the libraries are in the build (the container offers the button only then)
        assertEquals(dev.updraft.android.BuildConfig.ACCOUNT_GOOGLE_SERVER_CLIENT_ID.isNotEmpty(), CredentialManagerGoogle.AVAILABLE)
        if (!CredentialManagerGoogle.AVAILABLE) {
            val g = CredentialManagerGoogle({ null }, "x")
            assertTrue(runBlocking { g.request("n") } === GoogleCredentialResult.Unavailable)
        }
    }

    @Test fun aTokenNeverPrintsItself() {
        assertEquals("Token(redacted)", GoogleCredentialResult.Token("eyJ.secret.value").toString())
    }
}
