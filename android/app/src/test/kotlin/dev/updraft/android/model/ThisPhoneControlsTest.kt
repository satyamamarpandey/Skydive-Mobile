package dev.updraft.android.model

import dev.updraft.android.Rig
import dev.updraft.core.policy.DeviceCap
import dev.updraft.core.policy.DeviceStateCodec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The "This phone" card (docs/PHONE-COVERAGE-SPEC.md 5.2, phase C3): every switch off, changed by touch, saved, and cleared by Revoke all. */
@OptIn(ExperimentalCoroutinesApi::class)
class ThisPhoneControlsTest {
    @Test fun everySwitchIsOffAfterInstallAndAfterTheFirstScan() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        for (cap in DeviceCap.entries) assertFalse(cap.id, c.permissions.controls.has(cap))
        c.scan(silent = true)
        for (cap in DeviceCap.entries) assertFalse(cap.id, c.permissions.controls.has(cap))
    }

    @Test fun aTouchSwitchesAGroupOnAndSavesItWithANewRevision() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        val before = c.permissions.rev
        c.toggleControl(DeviceCap.SOUND, true)
        assertTrue(c.permissions.controls.has(DeviceCap.SOUND))
        assertFalse(c.permissions.controls.has(DeviceCap.LIGHT))
        assertTrue(c.permissions.rev > before)
        val saved = DeviceStateCodec.decode(rig.deviceStore.text).permissions.toString()
        assertTrue(saved, saved.contains("\"sound\":true"))
        assertTrue(c.announcement, c.announcement.contains("Sound"))
        val rev = c.permissions.rev
        c.toggleControl(DeviceCap.SOUND, true)
        assertEquals("a switch that does not change keeps the revision", rev, c.permissions.rev)
        c.toggleControl(DeviceCap.SOUND, false)
        assertFalse(c.permissions.controls.has(DeviceCap.SOUND))
        assertTrue(c.permissions.rev > rev)
    }

    @Test fun theSwitchesSurviveARestart() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        rig.controller.toggleControl(DeviceCap.LIGHT, true)
        val again = Rig(scope = this, deviceStore = rig.deviceStore)
        assertTrue(again.controller.permissions.controls.has(DeviceCap.LIGHT))
        assertFalse(again.controller.permissions.controls.has(DeviceCap.SOUND))
    }

    @Test fun revokeAllSwitchesEveryGroupOff() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        c.scan(silent = true)
        for (cap in DeviceCap.entries) c.toggleControl(cap, true)
        c.revokeTap(); c.revokeTap()
        for (cap in DeviceCap.entries) assertFalse(cap.id, c.permissions.controls.has(cap))
        assertFalse(DeviceStateCodec.decode(rig.deviceStore.text).permissions.toString().contains("controls"))
    }

    @Test fun theDisclosureNamesTheControls() {
        val i = dev.updraft.core.i18n.NativeStrings.create()
        val use = i.t("n.disclosure.use").lowercase()
        assertTrue(use, use.contains("this phone") && use.contains("volume") && use.contains("torch"))
        assertEquals(2, DISCLOSURE_VERSION)
    }

    @Test fun theCardHasWordsForEveryGroup() {
        val i = dev.updraft.core.i18n.NativeStrings.create()
        assertEquals("This phone", i.t("n.controls.title"))
        for (cap in DeviceCap.entries) {
            assertTrue(cap.id, i.t("n.controls.${cap.id}.label").isNotBlank() && !i.t("n.controls.${cap.id}.label").startsWith("n."))
            assertTrue(cap.id, i.t("n.controls.${cap.id}.desc").isNotBlank() && !i.t("n.controls.${cap.id}.desc").startsWith("n."))
        }
        assertEquals("Which one?", i.t("n.label.which"))
    }
}
