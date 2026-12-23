package dev.updraft.android.account

import dev.updraft.android.MemoryTextStore
import dev.updraft.android.MemoryVault
import dev.updraft.android.Rig
import dev.updraft.android.data.AccountVault
import dev.updraft.android.data.FileTextStore
import dev.updraft.android.data.KeyVault
import dev.updraft.android.model.AccountController
import dev.updraft.android.model.AcctScreen
import dev.updraft.android.tempDir
import dev.updraft.core.account.AccountSession
import dev.updraft.core.account.AccountStatus
import dev.updraft.core.account.AttemptLimiter
import dev.updraft.core.account.AuthApi
import dev.updraft.core.account.AuthLatch
import dev.updraft.core.account.StoredSession
import dev.updraft.core.account.TokenStoreException
import java.io.File
import java.security.ProviderException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Security review of the Android account shell (docs/ACCOUNTS-SPEC.md AC3, AC9, 4.2).
 *
 * 1. AC9: a re-authentication counts "in the same foreground session". Before the fix only leaving the Account screen forgot it: a phone put down (or another
 *    app opened) with that screen still composed kept the next five minutes of "delete, change password, link, unlink without asking" for whoever came back.
 * 2. AC3: the account vault is read when the app's screen starts. A device keystore that fails in a way of its own (a `ProviderException`, not one of the
 *    vault's own errors) went straight through the storage, the session and the screen model, and ended the process that also holds Stop and Revoke all, at
 *    every start. It is now "not readable for now": signed out for this start, nothing wiped.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecurityReviewAccountAppTest {
    private fun signedUp(): AccountRig {
        val r = AccountRig()
        runBlocking { r.controller.load() }
        r.controller.enter(AcctScreen.SIGN_UP)
        r.controller.signUp("person@example.com", FX_PW); r.settle()
        assertTrue("signing up is a fresh sign-in", r.session.hasRecentAuth())
        return r
    }

    @Test fun aReauthenticationDoesNotOutliveTheForegroundSessionItWasMadeIn() {
        val r = signedUp()
        r.controller.onBackground()
        assertFalse("the app left the screen with the Account screen still open: the next sensitive step asks again", r.session.hasRecentAuth())
        assertTrue("the screen itself is still open and still holds the latch", r.latch.held())
        assertEquals(dev.updraft.core.account.Code.REAUTH, runBlocking { r.session.deleteAccount() }.code)
        assertEquals(AccountStatus.PENDING, r.session.state.value.status)
        r.controller.leave()
    }

    @Test fun theGoogleSheetCoveringTheAppIsNotTheAppGoingAway() {
        val r = signedUp()
        // What `AccountSession.google` holds while the sheet is up.
        val sheet = r.latch.acquire("credential")
        r.controller.onBackground()
        assertTrue("the sheet is this flow's own step: linking after a fresh sign-in must still work", r.session.hasRecentAuth())
        sheet.release()
        r.controller.onBackground()
        assertFalse(r.session.hasRecentAuth())
        r.controller.leave()
        val core = File("../core/src/main/kotlin/dev/updraft/core/account/AccountSession.kt")
        assertTrue("the session's handle for the sheet has the reason the screen model looks for", core.readText().contains("latch.acquire(\"credential\")"))
    }

    @Test fun theActivityTellsTheScreenModelWhenItIsNoLongerVisible() {
        val a = signedUp()
        val shell = Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true}"""), account = a.controller)
        shell.controller.onStop()
        assertFalse(a.session.hasRecentAuth())
        a.controller.leave()
        val activity = File("src/main/kotlin/dev/updraft/android/MainActivity.kt").readText()
        assertTrue(Regex("""override fun onStop\(\) \{\s*controller\.onStop\(\)\s*super\.onStop\(\)\s*\}""").containsMatchIn(activity))
        // A build with no accounts has nothing to forget and nothing to call.
        Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore("{}")).controller.onStop()
    }

    // ----- a keystore that fails in its own way -----

    private val dir = tempDir()
    private fun vaultOver(sealed: KeyVault) = AccountVault(sealed, FileTextStore(File(dir, "m")), FileTextStore(File(dir, "s")), FileTextStore(File(dir, "c")))

    private val brokenKeystore = object : KeyVault by MemoryVault() {
        override fun exists() = true
        override fun load(): Map<String, String> = throw ProviderException("Keystore operation failed")
        override fun save(secrets: Map<String, String>) = throw ProviderException("Keystore operation failed")
        override fun wipe() = throw IllegalStateException("the keystore is not there")
    }

    @Test fun aKeystoreThatFailsInItsOwnWayIsNotReadableForNowAndNeverAnExceptionOfItsOwn() {
        val v = vaultOver(brokenKeystore)
        try { v.readSession(); fail("a session was read") } catch (e: TokenStoreException) { assertFalse("nothing is wiped for a fault of the keystore", e.corrupt) }
        try { v.writeSession(StoredSession("rt-1", "uid-1")); fail("a session was written") } catch (e: TokenStoreException) { assertFalse(e.corrupt) }
        try { v.wipeSession(); fail("the wipe said it worked") } catch (e: TokenStoreException) { assertFalse(e.corrupt) }
    }

    @Test fun theScreenModelStillLoadsOverSuchAKeystoreSoTheAppAndItsStopControlsStart() {
        val clock = FxClock()
        val latch = AuthLatch()
        val http = okhttp3.OkHttpClient.Builder().addInterceptor(FxService(clock).interceptor).build()
        val config = dev.updraft.core.account.AccountConfig.fromFields(FX_PROJECT, FX_KEY, "", true, "off")!!
        val session = AccountSession(config, AuthApi(FX_KEY, http = http), vaultOver(brokenKeystore), latch, AttemptLimiter(clock), clock, io = Dispatchers.Unconfined, sleep = {})
        val controller = AccountController(config, session, latch, CoroutineScope(Dispatchers.Unconfined), stopEverything = {}, googleOffered = false)
        runBlocking { controller.load() } // threw the keystore's exception before the fix: in the app that is an uncaught exception on the main thread
        assertTrue(controller.loaded)
        assertEquals(AccountStatus.SIGNED_OUT, controller.state.status)
        assertTrue("with a required sign-in the wall is up, it does not stay open because the state could not be read", controller.wallActive)
        assertTrue("signing out over the same keystore is not a crash either", runBlocking { session.signOut() }.ok)
    }
}
