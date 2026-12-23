package dev.updraft.android.account

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.BuildConfig
import dev.updraft.android.UpdraftApplication
import dev.updraft.core.act.ActionHold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * T-ABSENT and its twin for Android (docs/ACCOUNTS-SPEC.md AC4, 6.3): the same tests run in the default build, where nothing of accounts exists, and in a build
 * made with a configuration (`UPDRAFT_ACCOUNTS_CONFIG=<file> ./gradlew ...`), where the account stack is built from it. Each half skips itself in the other build.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountBuildTest {
    private val container get() = (ApplicationProvider.getApplicationContext<Application>() as UpdraftApplication).container
    private val configured = BuildConfig.ACCOUNT_PROJECT_ID.isNotEmpty()

    @Test fun withoutAConfigurationEveryFieldIsEmptyAndNothingOfAccountsExists() {
        assumeFalse(configured)
        assertEquals("", BuildConfig.ACCOUNT_API_KEY)
        assertEquals("", BuildConfig.ACCOUNT_GOOGLE_SERVER_CLIENT_ID)
        assertFalse(BuildConfig.ACCOUNT_REQUIRE_SIGN_IN)
        assertEquals("off", BuildConfig.ACCOUNT_SECOND_FACTOR)
        assertNull(AccountBuild.config())
        assertNull(container.accountConfig)
        assertNull(container.account)
        assertNull(container.env().account)
        assertSame(ActionHold.NONE, container.actionHold)
        assertFalse("no latch was ever made", (AppContainerLazy.isInitialised(container, "authLatch")))
        assertFalse(dev.updraft.android.account.CredentialManagerGoogle.AVAILABLE)
    }

    @Test fun aBuildThatIsMissingAnyPartOfItsConfigurationHasNoAccountsEither() {
        assertNull(dev.updraft.core.account.AccountConfig.fromFields("", "", "", false, "off"))
        assertNull(dev.updraft.core.account.AccountConfig.fromFields("updraft-sample-9", "", "", true, "off"))
        assertNull(dev.updraft.core.account.AccountConfig.fromFields("", "AIzaSyD4mYk3vQ8nLw2RtUo0Pe6HxJcBa1Zs9Fg", "", false, "off"))
        assertNull("a malformed key is no key", dev.updraft.core.account.AccountConfig.fromFields("updraft-sample-9", "AIza-short", "", false, "off"))
        assertNull("a malformed client id is no client id", dev.updraft.core.account.AccountConfig.fromFields("updraft-sample-9", "AIzaSyD4mYk3vQ8nLw2RtUo0Pe6HxJcBa1Zs9Fg", "not-a-client-id", false, "off"))
        assertNull(dev.updraft.core.account.AccountConfig.fromFields("UPPER-case-id", "AIzaSyD4mYk3vQ8nLw2RtUo0Pe6HxJcBa1Zs9Fg", "", false, "off"))
        val ok = dev.updraft.core.account.AccountConfig.fromFields("updraft-sample-9", "AIzaSyD4mYk3vQ8nLw2RtUo0Pe6HxJcBa1Zs9Fg", "123456789012-samplewebclient1.apps.googleusercontent.com", false, "totp")!!
        assertTrue(ok.googleEnabled)
        assertEquals("totp", ok.secondFactor)
        assertFalse("a config prints as a word, never as its key", ok.toString().contains("AIza") || ok.toString().contains("123456789012"))
    }

    @Test fun withAConfigurationTheStackIsBuiltFromItAndTheGoogleFlagFollowsTheSourceSet() {
        assumeTrue(configured)
        val cfg = AccountBuild.config()
        assertNotNull(cfg)
        assertEquals(BuildConfig.ACCOUNT_REQUIRE_SIGN_IN, cfg!!.requireSignIn)
        assertEquals(BuildConfig.ACCOUNT_GOOGLE_SERVER_CLIENT_ID.isNotEmpty(), cfg.googleEnabled)
        assertNotNull(container.account)
        assertSame(container.authLatch, container.actionHold)
        assertNotNull(container.env().account)
        // a client id in the configuration alone does not make the sheet appear: the libraries must be in the build too
        assertEquals(cfg.googleEnabled, dev.updraft.android.account.CredentialManagerGoogle.AVAILABLE)
        assertEquals(cfg.googleEnabled, container.account!!.googleOffered)
    }

    /** Reads whether a `by lazy` property of the container was ever evaluated, without evaluating it. */
    private object AppContainerLazy {
        fun isInitialised(container: Any, name: String): Boolean {
            val f = container.javaClass.getDeclaredField("$name\$delegate").also { it.isAccessible = true }
            return (f.get(container) as Lazy<*>).isInitialized()
        }
    }
}
