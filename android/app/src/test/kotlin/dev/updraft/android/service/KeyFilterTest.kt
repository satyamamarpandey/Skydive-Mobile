package dev.updraft.android.service

import android.accessibilityservice.AccessibilityServiceInfo
import android.view.KeyEvent
import dev.updraft.core.kill.VolumeKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Spec 4.6 rule 2: the key-filter flag is on only while Running, and the service looks only at the two volume keys. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyFilterTest {
    private val own = ServiceFx.OWN

    @Test fun onlyTheRunningPlanFiltersKeys() {
        assertTrue(ServicePlans.of(ServiceState.RUNNING, ServiceFx.world(), own).filterKeys)
        assertFalse(ServicePlans.of(ServiceState.LISTENING, ServiceFx.world(), own).filterKeys)
        assertFalse(ServicePlans.of(ServiceState.DORMANT, ServiceFx.world(), own).filterKeys)
    }

    @Test fun runningWithNoWorldStillFiltersKeysSoTheKillSwitchWorks() {
        val p = ServicePlans.of(ServiceState.RUNNING, null, own)
        assertTrue(p.filterKeys)
        assertEquals(0, p.eventTypes)
    }

    @Test fun theFlagIsAddedWhileRunningAndRemovedAfter() {
        val info = AccessibilityServiceInfo()
        info.flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        ServiceInfoApplier.apply(info, ServicePlans.of(ServiceState.RUNNING, ServiceFx.world(), own))
        assertTrue(info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS != 0)
        ServiceInfoApplier.apply(info, ServicePlans.of(ServiceState.LISTENING, ServiceFx.world(), own))
        assertEquals(0, info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS)
        assertEquals(AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS, info.flags)
    }

    @Test fun dormantAlsoClearsTheFlag() {
        val info = AccessibilityServiceInfo()
        ServiceInfoApplier.apply(info, ServicePlans.of(ServiceState.RUNNING, ServiceFx.world(), own))
        ServiceInfoApplier.apply(info, ServicePlans.of(ServiceState.DORMANT, ServiceFx.world(), own))
        assertEquals(0, info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS)
    }

    @Test fun theCoreUsesTheSameKeyCodesAsTheSdk() {
        assertEquals(KeyEvent.KEYCODE_VOLUME_DOWN, VolumeKeys.DOWN)
        assertEquals(KeyEvent.KEYCODE_VOLUME_UP, VolumeKeys.UP)
    }

    @Test fun serviceCoreAppliesTheFlagWhenTheStateChanges() {
        val plans = ArrayList<ServicePlan>()
        val core = ServiceCore(own, ServiceFx.feed(), { plans.add(it) }, dev.updraft.core.screen.ScreenReader(dev.updraft.core.screen.FakeUiWindows(emptyList()), { null }))
        core.setState(ServiceState.RUNNING)
        core.setState(ServiceState.DORMANT)
        assertEquals(listOf(false, true, false), plans.map { it.filterKeys })
    }

    @Test fun aKeyEventWhileTheServiceHasNoControlsIsNotConsumed() {
        val s = org.robolectric.Robolectric.buildService(dev.updraft.android.UpdraftAccessibilityService::class.java).create().get()
        val m = s.javaClass.getDeclaredMethod("onKeyEvent", KeyEvent::class.java).also { it.isAccessible = true }
        assertFalse(m.invoke(s, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)) as Boolean)
        assertFalse(m.invoke(s, null as KeyEvent?) as Boolean)
    }

    @Test fun theServiceFileHandsEveryKeyToTheDetectorAndRecordsNothingItself() {
        val src = java.io.File("src/main/kotlin/dev/updraft/android/UpdraftAccessibilityService.kt").readText()
        val body = src.substringAfter("override fun onKeyEvent").substringBefore("override fun onAccessibilityEvent")
        assertTrue(body.contains("c.keys.onKey("))
        assertFalse(body.contains("Log.") || body.contains("println") || body.contains("keyCode ==") )
    }
}
