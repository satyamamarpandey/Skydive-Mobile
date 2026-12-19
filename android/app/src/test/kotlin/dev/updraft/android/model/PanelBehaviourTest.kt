package dev.updraft.android.model

import dev.updraft.android.FakeAppScanner
import dev.updraft.android.Rig
import dev.updraft.android.TestApps
import dev.updraft.core.audit.AuditEntry
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.DeviceStateCodec
import dev.updraft.core.policy.InstalledApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The panel of docs/ARCHITECTURE.md 6.2 and D1 to D4 on the controller that the screens call: scan lines, the New badge, switches,
 * the device credential for sensitive apps (faked), Revoke all with its 4 second window, Stop while a task runs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PanelBehaviourTest {
    private fun scanned(rig: Rig): AppController = rig.controller.also { it.scan(silent = true) }

    @Test fun d1_everythingIsOffAfterTheFirstScanAndNoProtectedAppIsListed() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = scanned(rig)
        assertEquals(emptyList<String>(), c.policy.enabledIds(c.permissions))
        val listed = c.registry.apps.map { it.pkg }
        assertEquals(setOf("com.example.music", "com.example.maps", "com.example.chat", "com.google.android.deskclock", "com.bigbank.mobile", "com.android.settings"), listed.toSet())
        assertFalse(TestApps.installer.pkg in listed || TestApps.OWN in listed)
        assertEquals(6, c.permissions.apps.size)
    }

    @Test fun theFirstScanSaysFoundNAppsAndALaterOneSaysNothingNewOrNamesTheNewApp() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        c.scan()
        assertEquals(ScanState.Done("Found 6 apps."), c.scanState)
        c.scan()
        assertEquals(ScanState.Done("Found 6 apps. Nothing new."), c.scanState)
        rig.scanner.apps = TestApps.all + InstalledApp("com.example.fresh", "Fresh")
        c.scan()
        val msg = (c.scanState as ScanState.Done).message
        assertTrue(msg, msg.startsWith("Found 1 new app: ") && msg.contains("Fresh") && msg.endsWith(" It is off until you turn it on."))
        assertEquals(msg, c.announcement)
        assertTrue(c.permissions.apps.getValue("com.example.fresh").isNew)
        assertFalse(c.permissions.appEnabled("com.example.fresh"))
    }

    @Test fun theScanShowsScanningWhileItRuns() = runTest(UnconfinedTestDispatcher()) {
        val gate = CompletableDeferred<Unit>()
        val rig = Rig(scope = this, scanner = object : FakeAppScanner(TestApps.all) {
            override suspend fun scan(): List<InstalledApp> { gate.await(); return super.scan() }
        })
        val c = rig.controller
        c.scan()
        assertEquals(ScanState.Scanning, c.scanState)
        gate.complete(Unit)
        runCurrent()
        assertTrue(c.scanState is ScanState.Done)
    }

    @Test fun aSilentScanChangesNoStatusLine() = runTest(UnconfinedTestDispatcher()) {
        val c = scanned(Rig(scope = this))
        assertEquals(ScanState.Idle, c.scanState)
        assertEquals("", c.announcement)
    }

    @Test fun d2_aSwitchGrantsReadAndActAndSaysSo() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = scanned(rig)
        assertTrue(c.setApp("com.example.music", true))
        assertTrue(c.permissions.can(c.registry, "com.example.music", Cap.READ) && c.permissions.can(c.registry, "com.example.music", Cap.ACT))
        assertFalse(c.permissions.can(c.registry, "com.example.music", Cap.SEND))
        assertEquals("\u2068Music\u2069 turned on. Only its everyday permissions are on.", c.announcement)
        assertEquals(0, rig.credential.reasons.size)
    }

    @Test fun d3_switchingOffClearsEveryCapability() = runTest(UnconfinedTestDispatcher()) {
        val c = scanned(Rig(scope = this))
        c.setApp("com.example.music", true)
        c.setCap("com.example.music", Cap.PAY, true)
        c.setApp("com.example.music", false)
        assertTrue(c.permissions.apps.getValue("com.example.music").caps.values.none { it })
        assertTrue(c.announcement.contains("Its permissions were cleared."))
        c.setApp("com.example.music", true)
        assertFalse(c.permissions.can(c.registry, "com.example.music", Cap.PAY))
    }

    @Test fun d4_aHighRiskSwitchSaysUpdraftStillAsksEveryTime() = runTest(UnconfinedTestDispatcher()) {
        val c = scanned(Rig(scope = this))
        c.setApp("com.example.chat", true)
        c.setCap("com.example.chat", Cap.SEND, true)
        assertTrue(c.announcement, c.announcement.endsWith("Updraft will still ask before every send."))
        c.setCap("com.example.chat", Cap.ACT, false)
        assertFalse(c.announcement.contains("still ask"))
    }

    @Test fun aCapabilityCannotBeSwitchedOnWhileTheAppIsOff() = runTest(UnconfinedTestDispatcher()) {
        val c = scanned(Rig(scope = this))
        assertFalse(c.setCap("com.example.music", Cap.READ, true))
        assertFalse(c.permissions.appEnabled("com.example.music"))
    }

    @Test fun theNewBadgeGoesAwayWhenTheAppIsTouched() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = scanned(rig)
        rig.scanner.apps = TestApps.all + InstalledApp("com.example.fresh", "Fresh")
        c.scan(silent = true)
        assertTrue(c.permissions.apps.getValue("com.example.fresh").isNew)
        c.setApp("com.example.fresh", true)
        assertFalse(c.permissions.apps.getValue("com.example.fresh").isNew)
    }

    @Test fun everyChangeIsWrittenToTheActivityLogWithoutAnyContent() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = scanned(rig)
        c.setApp("com.example.music", true)
        c.setCap("com.example.music", Cap.SEND, true)
        val log = c.recentActivity()
        assertEquals(2, log.size)
        assertTrue(log.all { it.kind == "perm" && it.outcome == "granted" && it.app == "com.example.music" })
        assertEquals("Music: Send messages and replies turned on", log[0].desc)
        assertEquals("Music turned on", log[1].desc)
    }

    @Test fun theStateIsSavedAtOnceAndAnotherControllerReadsItBack() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = scanned(rig)
        c.setApp("com.example.music", true)
        val text = rig.deviceStore.text!!
        assertTrue(DeviceStateCodec.decode(text).permissions != null)
        val again = Rig(scope = this, deviceStore = rig.deviceStore, settingsStore = rig.settingsStore).controller
        assertTrue(again.permissions.appEnabled("com.example.music"))
        again.scan(silent = true)
        assertTrue(again.permissions.appEnabled("com.example.music"))
    }

    @Test fun anAppThatWasUninstalledLosesItsGrantAtTheNextScan() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = scanned(rig)
        c.setApp("com.example.music", true)
        rig.scanner.apps = TestApps.all - TestApps.music
        c.scan(silent = true)
        assertNull(c.permissions.apps["com.example.music"])
    }

    @Test fun allowRecommendedTurnsOnMusicMapsAndClockButNotBankOrSettings() = runTest(UnconfinedTestDispatcher()) {
        val c = scanned(Rig(scope = this))
        c.allowRecommended()
        assertEquals(setOf("com.example.music", "com.example.maps", "com.google.android.deskclock"), c.policy.enabledIds(c.permissions).toSet())
        assertTrue(c.announcement.contains("still off"))
    }

    // ---------- the device credential for sensitive apps (faked) ----------

    @Test fun aSensitiveAppAsksForTheCredentialAndStaysOffWhenItIsRefused() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = scanned(rig)
        rig.credential.answer = false
        assertFalse(c.setApp("com.bigbank.mobile", true))
        assertFalse(c.permissions.appEnabled("com.bigbank.mobile"))
        assertEquals(1, rig.credential.reasons.size)
        assertEquals("Your screen lock was not confirmed, so nothing changed.", c.announcement)
        assertEquals(emptyList<AuditEntry>(), c.recentActivity())
    }

    @Test fun aSensitiveAppTurnsOnWithActOnlyAfterTheCredential() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = scanned(rig)
        assertTrue(c.setApp("com.bigbank.mobile", true))
        assertEquals(1, rig.credential.reasons.size)
        assertTrue(c.permissions.can(c.registry, "com.bigbank.mobile", Cap.ACT))
        assertFalse(c.permissions.can(c.registry, "com.bigbank.mobile", Cap.READ))
    }

    @Test fun readInASensitiveAppAsksAgainAndSettingsIsSensitiveToo() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = scanned(rig)
        c.setApp("com.android.settings", true)
        rig.credential.reasons.clear()
        assertTrue(c.setCap("com.android.settings", Cap.READ, true))
        assertEquals(1, rig.credential.reasons.size)
        rig.credential.reasons.clear()
        assertTrue(c.setCap("com.android.settings", Cap.READ, false))
        assertEquals("turning a capability off never asks", 0, rig.credential.reasons.size)
    }

    @Test fun markingAnAppSensitiveTurnsItOffAndUnmarkingAsksForTheCredential() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = scanned(rig)
        c.setApp("com.example.chat", true)
        c.markSensitive("com.example.chat", true)
        assertFalse(c.permissions.appEnabled("com.example.chat"))
        assertTrue("com.example.chat" in c.userSensitive)
        assertEquals(dev.updraft.core.policy.AppCategory.SENSITIVE, c.appCategory("com.example.chat"))
        assertTrue(DeviceStateCodec.decode(rig.deviceStore.text).userSensitive.contains("com.example.chat"))
        rig.credential.answer = false
        c.markSensitive("com.example.chat", false)
        assertTrue("com.example.chat" in c.userSensitive)
        rig.credential.answer = true
        c.markSensitive("com.example.chat", false)
        assertFalse("com.example.chat" in c.userSensitive)
    }

    // ---------- Revoke all and Stop ----------

    @Test fun revokeAllNeedsASecondTapInsideFourSeconds() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = scanned(rig)
        c.setApp("com.example.music", true)
        c.revokeTap()
        assertTrue(c.revokeArmed)
        assertTrue(c.permissions.appEnabled("com.example.music"))
        advanceTimeBy(AppController.REVOKE_WINDOW_MS + 1)
        assertFalse(c.revokeArmed)
        c.revokeTap()
        advanceTimeBy(1000)
        c.revokeTap()
        assertFalse(c.revokeArmed)
        assertFalse(c.permissions.appEnabled("com.example.music"))
        assertEquals("All permissions revoked.", c.announcement)
        assertEquals("revoked", c.recentActivity().first().outcome)
    }

    @Test fun revokeAllStopsARunningTaskAndSwitchesTheDeviceSwitchesOff() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = scanned(rig)
        c.toggleDevice("screenCapture", true)
        c.markRunning(true)
        c.revokeTap()
        c.revokeTap()
        assertEquals(listOf("stop"), rig.stops)
        assertFalse(c.running)
        assertFalse(c.permissions.device.screenCapture || c.permissions.device.microphone)
    }

    @Test fun theStopButtonOfThePanelStopsTheRun() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        c.markRunning(true)
        assertTrue(c.running)
        c.stopRun()
        assertFalse(c.running)
        assertEquals(listOf("stop"), rig.stops)
    }

    @Test fun deviceSwitchesAreSavedAndAnnounced() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        c.toggleDevice("microphone", false)
        assertFalse(c.permissions.device.microphone)
        assertTrue(c.announcement.startsWith("Voice input (microphone) turned off"))
        assertNotNull(rig.deviceStore.text)
        val unknown = c.permissions.rev
        c.toggleDevice("liveCamera", true)
        assertEquals(unknown, c.permissions.rev)
    }

    @Test fun clearActivityEmptiesTheLog() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = scanned(rig)
        c.setApp("com.example.music", true)
        c.clearActivity()
        assertEquals(emptyList<AuditEntry>(), c.recentActivity())
        assertEquals("Nothing yet.", c.announcement)
    }

    @Test fun aLabelFromAnotherAppIsIsolatedInsideTheSentence() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this, apps = TestApps.all + InstalledApp("com.example.evil", "Evil\u202E"))
        val c = scanned(rig)
        c.setApp("com.example.evil", true)
        assertTrue(c.announcement.startsWith("\u2068Evil\u2069 turned on"))
        assertFalse(c.announcement.contains('\u202E'))
    }

    @Test fun theTestScopeHelperIsUsableForBackgroundWork() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val rig = Rig(scope = scope)
        rig.controller.scan(silent = true)
        assertEquals(6, rig.controller.registry.apps.size)
    }
}
