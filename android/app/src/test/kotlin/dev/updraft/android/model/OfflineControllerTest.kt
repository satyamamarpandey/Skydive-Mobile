package dev.updraft.android.model

import dev.updraft.android.MemoryTextStore
import dev.updraft.android.Rig
import dev.updraft.android.offline.FakeOfflinePort
import dev.updraft.android.offline.lock
import dev.updraft.core.offline.DownloadRequest
import dev.updraft.core.offline.InstallRefusal
import dev.updraft.core.offline.InstallResult
import dev.updraft.core.offline.OfflineRole
import dev.updraft.core.offline.PackManifest
import dev.updraft.core.offline.PackStatus
import dev.updraft.core.provider.ModelStream
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A15 in the controller of the screens: the pack, the evaluation, the switch, and a model source that never falls back to a hosted provider by accident. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineControllerTest {
    private val pack = PackManifest.parse(lock("m.litertlm" to ByteArray(3_000_000) { 1 })).packs.single()
    private fun port(role: OfflineRole = OfflineRole.NONE, status: PackStatus = PackStatus.NotInstalled) = FakeOfflinePort().also {
        it.views = listOf(PackView(pack, status, null)); it.currentRole = role
    }
    private val on = """{"schema":1,"onboarded":true,"useOffline":true,"provider":"openai","consented":{"openai":"api.openai.com"}}"""

    private fun rig(scope: kotlinx.coroutines.CoroutineScope, p: FakeOfflinePort?, settings: String = """{"schema":1,"onboarded":true}""") =
        Rig(scope = scope, offline = p, settingsStore = MemoryTextStore(settings))

    @Test fun withoutAnOfflinePortOrWithAHiddenOneThereIsNothingToShowOrDo() = runTest(UnconfinedTestDispatcher()) {
        val none = rig(this, null)
        assertFalse(none.controller.offlineVisible)
        val hidden = port().also { it.visible = false }
        val r = rig(this, hidden)
        assertFalse(r.controller.offlineVisible)
        r.controller.downloadPack(DownloadRequest.fromTouch("gemma-test"))
        r.controller.evaluateOffline()
        r.controller.setUseOffline(true)
        assertTrue(hidden.downloads.isEmpty())
        assertEquals(0, hidden.evaluations)
        assertFalse(r.controller.settings.useOffline)
    }

    @Test fun aTapOnDownloadMakesTheRequestAndTheScreenLearnsTheResult() = runTest(UnconfinedTestDispatcher()) {
        val p = port()
        val r = rig(this, p)
        r.controller.downloadPack(DownloadRequest.fromTouch("gemma-test"))
        assertEquals(listOf("gemma-test"), p.downloads)
        assertEquals("", r.controller.offlineBusy)
        assertTrue(r.controller.offlineNote.contains("pinned hashes"))
        assertEquals(1, r.controller.offlinePacks.size)
    }

    @Test fun aRefusedHashIsSaidPlainly() = runTest(UnconfinedTestDispatcher()) {
        val p = port().also { it.result = InstallResult.Refused(InstallRefusal.HASH_MISMATCH, "m.litertlm") }
        val r = rig(this, p)
        r.controller.downloadPack(DownloadRequest.fromTouch("gemma-test"))
        assertTrue(r.controller.offlineNote, r.controller.offlineNote.contains("does not match its pinned hash"))
        assertTrue(r.controller.offlineNote.contains("Nothing was kept"))
    }

    @Test fun everyRefusalHasItsOwnLine() = runTest(UnconfinedTestDispatcher()) {
        for (why in InstallRefusal.entries) {
            val p = port().also { it.result = InstallResult.Refused(why) }
            val r = rig(this, p)
            r.controller.downloadPack(DownloadRequest.fromTouch("gemma-test"))
            assertFalse("$why", r.controller.offlineNote.startsWith("n.offline"))
            assertTrue("$why", r.controller.offlineNote.isNotBlank())
        }
    }

    @Test fun theEvaluationSaysWhetherTheGateWasPassed() = runTest(UnconfinedTestDispatcher()) {
        val p = port(OfflineRole.HELPER, PackStatus.Verified)
        val r = rig(this, p)
        r.controller.evaluateOffline()
        assertEquals(1, p.evaluations)
        assertTrue(r.controller.offlineNote, r.controller.offlineNote.contains("Passed 35 of 40") && r.controller.offlineNote.contains("may plan"))
        p.summary = EvalSummary(20, 40, false, 3000)
        r.controller.evaluateOffline()
        assertTrue(r.controller.offlineNote, r.controller.offlineNote.contains("not enough"))
        p.summary = null
        r.controller.evaluateOffline()
        assertTrue(r.controller.offlineNote.contains("could not run"))
    }

    @Test fun theSwitchNeedsAModelInSomeRoleAndIsStoredWhenItIsOn() = runTest(UnconfinedTestDispatcher()) {
        val p = port(OfflineRole.NONE)
        val r = rig(this, p)
        r.controller.setUseOffline(true)
        assertFalse(r.controller.settings.useOffline)
        p.currentRole = OfflineRole.HELPER
        r.controller.setUseOffline(true)
        assertTrue(r.controller.settings.useOffline)
        r.controller.setUseOffline(false)
        assertFalse(r.controller.settings.useOffline)
    }

    @Test fun deletingTheModelTurnsTheSwitchOffSoNothingFallsBackToAProvider() = runTest(UnconfinedTestDispatcher()) {
        val p = port(OfflineRole.HELPER, PackStatus.Verified)
        val r = rig(this, p, on)
        assertTrue(r.controller.settings.useOffline)
        p.currentRole = OfflineRole.NONE
        r.controller.deletePack("gemma-test")
        assertEquals(listOf("gemma-test"), p.deletes)
        assertFalse(r.controller.settings.useOffline)
    }

    @Test fun withTheSwitchOnAndNoModelThereIsNoModelAtAllNeverAHostedOne() = runTest(UnconfinedTestDispatcher()) {
        val p = port(OfflineRole.NONE)
        val r = rig(this, p, on)
        r.controller.setKey(dev.updraft.core.provider.ProviderId.OPENAI, "sk-test-0123456789")
        assertNull("the hosted provider is configured, consented and has a key, and still is not used", r.modelSources.last()())
    }

    @Test fun withTheSwitchOnTheOnDeviceStreamIsTheOneUsed() = runTest(UnconfinedTestDispatcher()) {
        val s = ModelStream { kotlinx.coroutines.flow.emptyFlow() }
        val p = port(OfflineRole.PLANNER, PackStatus.Verified).also { it.stream = s }
        val r = rig(this, p, on)
        assertSame(s, r.modelSources.last()())
    }

    @Test fun withTheSwitchOffTheProviderIsUsedAsBefore() = runTest(UnconfinedTestDispatcher()) {
        val p = port(OfflineRole.PLANNER, PackStatus.Verified).also { it.stream = ModelStream { kotlinx.coroutines.flow.emptyFlow() } }
        val r = rig(this, p, """{"schema":1,"onboarded":true,"provider":"openai","consented":{"openai":"api.openai.com"}}""")
        r.controller.setKey(dev.updraft.core.provider.ProviderId.OPENAI, "sk-test-0123456789")
        assertNotNull(r.modelSources.last()())
    }

    @Test fun theSwitchIsOffByDefaultAndOffAfterAnUnknownValue() = runTest(UnconfinedTestDispatcher()) {
        assertFalse(rig(this, port()).controller.settings.useOffline)
        assertFalse(rig(this, port(), """{"schema":1,"useOffline":"yes"}""").controller.settings.useOffline)
    }
}
