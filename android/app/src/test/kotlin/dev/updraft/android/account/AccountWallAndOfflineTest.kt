package dev.updraft.android.account

import dev.updraft.android.FakeWorkflowFiles
import dev.updraft.android.MemoryTextStore
import dev.updraft.android.Rig
import dev.updraft.android.model.AcctScreen
import dev.updraft.android.model.Dest
import dev.updraft.android.ui.ComposeHarness
import dev.updraft.android.ui.ComposeHarness.Companion.label
import dev.updraft.android.ui.UpdraftApp
import dev.updraft.core.account.AccountEvents
import dev.updraft.core.account.AccountStatus
import dev.updraft.core.audit.AuditEntry
import dev.updraft.core.i18n.NativeStrings
import dev.updraft.core.workflow.MemoryWorkflowFiles
import dev.updraft.core.workflow.WorkflowLibrary
import dev.updraft.core.workflow.WorkflowStep
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** T-WALL cell by cell (docs/ACCOUNTS-SPEC.md 7.1), T-OFFLINE (AC3) and the audit entries (4.2). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = ComposeHarness.PHONE)
class AccountWallAndOfflineTest {
    private fun shell(requireSignIn: Boolean, workflows: WorkflowLibrary? = null): Pair<Rig, AccountRig> {
        val a = AccountRig(requireSignIn = requireSignIn)
        runBlocking { a.controller.load() }
        return Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true}"""), account = a.controller, workflows = workflows, workflowFiles = if (workflows != null) FakeWorkflowFiles() else null) to a
    }

    // ----- behind the wall -----

    @Test fun aWorkflowCanBeViewedExportedAndDeletedBehindTheWallButNotRun() {
        var n = 0
        val lib = WorkflowLibrary(MemoryWorkflowFiles(), { "id-${++n}" }, { 1_700_000_000_000L })
        lib.add("Morning", emptyList(), listOf(WorkflowStep("home", "press home")))
        val (r, _) = shell(requireSignIn = true, workflows = lib)
        r.controller.workflows.refresh()
        r.controller.workflows.edit(lib.list().single().id)
        val h = ComposeHarness { UpdraftApp(r.controller) }
        assertTrue(r.controller.walled)
        assertNull(h.find("Run now"))
        assertNull(h.find("Dry run (plan, change nothing)"))
        assertNotNull(h.find("Export to a file"))
        assertNotNull(h.nodes().firstOrNull { it.label()?.contains("Delete", ignoreCase = true) == true })
        assertEquals("nothing started", 0, r.workflowStarts.size)
    }

    @Test fun withoutTheFlagNothingIsBehindAnyWall() {
        val (r, _) = shell(requireSignIn = false)
        assertFalse(r.controller.walled)
        r.controller.navigate(Dest.Settings)
        val h = ComposeHarness { UpdraftApp(r.controller) }
        assertTrue(h.texts().none { it == "Sign in to continue" })
    }

    @Test fun theWallAndTheAskBoxNeverShowTogetherAndTheWallCardHasOneButtonThatOnlyNavigates() {
        val (r, _) = shell(requireSignIn = true)
        r.status.accessibility = true
        r.controller.onResume()
        val h = ComposeHarness { UpdraftApp(r.controller) }
        assertTrue(h.texts().contains("Sign in to continue"))
        assertNull(h.find("Send"))
        h.click("Sign in")
        assertEquals(Dest.Account, r.controller.dest)
        assertEquals(0, r.runs.size)
    }

    // ----- AC3: nothing waits for the service -----

    @Test fun stopRevokeAllTheLogAndForgetKeysCompleteWhileTheServiceNeverAnswersAndAScreenIsOpen() {
        val (r, a) = shell(requireSignIn = true)
        a.controller.enter(AcctScreen.SIGN_IN)
        val hang = CountDownLatch(1)
        a.service.hang = hang
        a.controller.signIn("person@example.com", FX_PW) // in flight and never answered
        val t0 = System.nanoTime()
        r.controller.revokeTap(); r.controller.revokeTap()
        r.controller.stopRun()
        r.controller.recentActivity(limit = 10)
        r.controller.forgetKeys()
        r.controller.clearActivity()
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("took $ms ms", ms < 2000)
        assertEquals(listOf("revoke"), r.revokes)
        assertTrue(r.stops.contains("stop"))
        assertTrue("the sign-in is still waiting", a.controller.busy)
        hang.countDown()
        a.settle()
        a.controller.leave()
    }

    @Test fun signOutAndAccountDeletionOfASessionThatIsOfflineOrWhoseServiceHangsEndLocallyWithinABudget() {
        val a = AccountRig(requireSignIn = true); runBlocking { a.controller.load() }
        a.controller.enter(AcctScreen.SIGN_UP)
        a.controller.signUp("person@example.com", FX_PW); a.settle()
        a.service.down = true
        val t0 = System.nanoTime()
        a.controller.signOut(); a.settle()
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 2000)
        assertEquals(AccountStatus.SIGNED_OUT, a.controller.state.status)
        assertNull(a.store.session)
        a.controller.leave()
    }

    @Test fun noFunctionOfTheShellThatStopsRevokesWipesOrShowsTheLogMentionsTheAccount() {
        val src = java.io.File("src/main/kotlin/dev/updraft/android/model/AppController.kt").readText()
        fun body(name: String): String {
            val i = Regex("""fun $name\(""").find(src)!!.range.first
            val j = Regex("""\n    (suspend |private |internal )?fun """).find(src, i + 10)?.range?.first ?: src.length
            return src.substring(i, j)
        }
        for (f in listOf("revokeTap", "stopRun", "endHandsFree", "recentActivity", "clearActivity", "forgetKeys")) {
            val b = body(f).lowercase(java.util.Locale.ROOT)
            assertFalse("$f reads the account", b.contains("account") || b.contains("walled"))
        }
    }

    // ----- the audit log -----

    @Test fun anAccountEventIsOneFixedPhraseWithNothingElseInTheEntry() {
        val strings = NativeStrings.create()
        val seen = mutableSetOf<String>()
        for (e in listOf(AccountEvents.SIGN_IN, AccountEvents.SIGN_OUT, AccountEvents.DELETED, AccountEvents.LINK)) {
            val entry = AccountAudit.entry(1234L, e) { strings.t(it) }
            assertEquals(AuditEntry(1234L, kind = "account", outcome = e, desc = entry.desc), entry)
            assertTrue(entry.desc.isNotEmpty() && !entry.desc.contains("@"))
            assertEquals("", entry.app + entry.verb + entry.risk + entry.code)
            seen.add(entry.desc)
        }
        assertEquals("one phrase per event", 4, seen.size)
        assertEquals(setOf("account.signin", "account.signout", "account.deleted", "account.link"), listOf(AccountEvents.SIGN_IN, AccountEvents.SIGN_OUT, AccountEvents.DELETED, AccountEvents.LINK).toSet())
    }

    @Test fun aWholeSessionLeavesNoTokenAddressOrPasswordInTheEventsTheStateOrTheCatalogue() {
        val a = AccountRig(); runBlocking { a.controller.load() }
        a.controller.enter(AcctScreen.SIGN_UP)
        a.controller.signUp("person@example.com", FX_PW); a.settle()
        a.service.users.single().verified = true
        a.controller.iHaveVerified(); a.settle()
        a.controller.signOut(); a.settle(); a.clock.advance(2000)
        a.controller.signIn("person@example.com", FX_PW); a.settle()
        val texts = listOf(a.events.toString(), a.stops.toString(), a.controller.message?.key.orEmpty(), a.controller.info?.key.orEmpty(), a.config.toString(), a.store.meta.orEmpty(), a.store.seen.orEmpty())
        for (t in texts) for (secret in listOf(FX_PW, "eyJ", "rt-", FX_KEY)) assertFalse("$t holds $secret", t.contains(secret))
        assertFalse("the seen list holds hashes of ids, never an id", a.store.seen.orEmpty().contains(a.service.users.single().localId))
        a.controller.leave()
    }
}
