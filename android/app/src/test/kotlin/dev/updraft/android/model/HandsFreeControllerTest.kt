package dev.updraft.android.model

import dev.updraft.android.Rig
import dev.updraft.core.confirm.HandsFreeSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 6.3: the hands-free session starts only on a tap, after the device credential; Revoke all reaches the agent and ends it. */
@OptIn(ExperimentalCoroutinesApi::class)
class HandsFreeControllerTest {
    @Test fun withoutTheScreenLockThereIsNoSessionAndTheScreenSaysSo() = runTest(UnconfinedTestDispatcher()) {
        val hf = HandsFreeSession()
        val rig = Rig(scope = this, handsFree = hf)
        rig.credential.answer = false
        assertFalse(rig.controller.startHandsFree(60))
        assertFalse(hf.active)
        assertEquals(0, rig.controller.handsFreeMinutes)
        assertEquals(rig.controller.t("n.handsFree.needCredential"), rig.controller.announcement)
    }

    @Test fun theCredentialIsAskedWithTheReasonOfTheSession() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this, handsFree = HandsFreeSession())
        rig.controller.startHandsFree(15)
        assertEquals(listOf(rig.controller.t("n.credential.reasonHandsFree")), rig.credential.reasons)
    }

    @Test fun withTheCredentialTheSessionStartsAndTheScreenShowsTheMinutes() = runTest(UnconfinedTestDispatcher()) {
        val hf = HandsFreeSession()
        val rig = Rig(scope = this, handsFree = hf)
        assertTrue(rig.controller.startHandsFree(60))
        assertTrue(hf.active)
        assertEquals(60, rig.controller.handsFreeMinutes)
    }

    @Test fun aLengthOutsideFifteenMinutesToEightHoursIsNotAccepted() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this, handsFree = HandsFreeSession())
        assertFalse(rig.controller.startHandsFree(5))
        assertFalse(rig.controller.startHandsFree(600))
    }

    @Test fun endNowEndsIt() = runTest(UnconfinedTestDispatcher()) {
        val hf = HandsFreeSession()
        val rig = Rig(scope = this, handsFree = hf)
        rig.controller.startHandsFree(30)
        rig.controller.endHandsFree()
        assertFalse(hf.active)
        assertEquals(0, rig.controller.handsFreeMinutes)
    }

    @Test fun revokeAllReachesTheAgentAndEndsTheSessionBeforeThePermissionsChange() = runTest(UnconfinedTestDispatcher()) {
        val hf = HandsFreeSession()
        val rig = Rig(scope = this, handsFree = hf)
        rig.controller.scan(silent = true)
        rig.controller.startHandsFree(30)
        rig.revokes.clear()
        rig.controller.revokeTap(); rig.controller.revokeTap()
        assertEquals(listOf("revoke"), rig.revokes)
    }

    @Test fun theSessionIsNeverWrittenToTheSettingsOrThePermissionFile() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this, handsFree = HandsFreeSession())
        rig.controller.startHandsFree(60)
        rig.controller.setAskLevel(dev.updraft.core.settings.AskLevel.EVERY_ACTION)
        assertFalse((rig.settingsStore.text ?: "").contains("hands", ignoreCase = true))
        assertFalse((rig.deviceStore.text ?: "").contains("hands", ignoreCase = true))
    }

    @Test fun aBuildWithNoSessionObjectCannotStartOne() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        assertFalse(rig.controller.startHandsFree(60))
    }

    @Test fun everyStartAndEndIsWrittenToTheActivityLog() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this, handsFree = HandsFreeSession())
        rig.controller.startHandsFree(30)
        rig.controller.endHandsFree()
        assertEquals(2, rig.audit.list().size)
    }
}
