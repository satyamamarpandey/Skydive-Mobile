package dev.updraft.android.service

import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityEvent
import dev.updraft.core.screen.FakeUiWindows
import dev.updraft.core.screen.ReaderBudget
import dev.updraft.core.screen.ScreenReader
import dev.updraft.core.screen.ScreenState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The three states of docs/NATIVE-APPS-SPEC.md 4.1 (dormant, listening, running): masks, packages, the second filter and the state machine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 37])
class ServiceStatesTest {
    private val own = ServiceFx.OWN

    // ---------- masks ----------

    @Test fun dormantAsksForNoEventsAndOnlyForTheOwnPackage() {
        val p = ServicePlans.of(ServiceState.DORMANT, ServiceFx.world(), own)
        assertEquals(0, p.eventTypes)
        assertEquals(listOf(own), p.packages)
    }

    @Test fun listeningAsksForWindowStateAndWindowsChangedOnly() {
        val p = ServicePlans.of(ServiceState.LISTENING, ServiceFx.world(), own)
        assertEquals(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED, p.eventTypes)
    }

    @Test fun runningAddsContentChangeScrollAndFocus() {
        val p = ServicePlans.of(ServiceState.RUNNING, ServiceFx.world(), own)
        val expected = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED or AccessibilityEvent.TYPE_VIEW_FOCUSED
        assertEquals(expected, p.eventTypes)
    }

    @Test fun theMasksAreNestedDormantInListeningInRunning() {
        val d = ServicePlans.eventTypes(ServiceState.DORMANT)
        val l = ServicePlans.eventTypes(ServiceState.LISTENING)
        val r = ServicePlans.eventTypes(ServiceState.RUNNING)
        assertEquals(0, d)
        assertEquals(l, l and r)
        assertNotEquals(l, r)
    }

    @Suppress("DEPRECATION")
    @Test fun textChangedSelectionNotificationAnnouncementAndClicksAreNeverRequested() {
        val never = listOf(
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED,
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED, AccessibilityEvent.TYPE_ANNOUNCEMENT, AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED, AccessibilityEvent.TYPE_ASSIST_READING_CONTEXT,
        )
        for (s in ServiceState.entries) for (t in never) assertEquals("$s $t", 0, ServicePlans.eventTypes(s) and t)
        assertEquals(0, ServicePlans.RUNNING_MASK and ServicePlans.NEVER_MASK)
    }

    @Test fun everyStateMaskIsAKnownSetOfBits() {
        assertEquals(0x400020, ServicePlans.LISTENING_MASK) // WINDOW_STATE_CHANGED 0x20 | WINDOWS_CHANGED 0x400000
        assertEquals(0x400020 or 0x800 or 0x1000 or 0x8, ServicePlans.RUNNING_MASK)
    }

    // ---------- packages ----------

    @Test fun listeningAndRunningNameOnlyPermittedPackagesTheLauncherAndTheOwnPackage() {
        for (s in listOf(ServiceState.LISTENING, ServiceState.RUNNING)) {
            val p = ServicePlans.of(s, ServiceFx.world(), own)
            assertEquals(setOf("com.example.chat", "com.example.mail", ServiceFx.LAUNCHER, own), p.packages.toSet())
            assertEquals("the own package is last", own, p.packages.last())
        }
    }

    @Test fun anAppThatIsOffASensitiveAppNotSwitchedOnAndAProtectedPackageAreNeverNamed() {
        val p = ServicePlans.of(ServiceState.RUNNING, ServiceFx.world(listOf(ServiceFx.chat.pkg)), own)
        for (bad in listOf("com.example.thing", "com.example.mail", "com.bigbank.mobile", "com.google.android.permissioncontroller")) assertFalse(bad, bad in p.packages)
    }

    @Test fun aSensitiveAppSwitchedOnIsNamed() {
        val p = ServicePlans.of(ServiceState.LISTENING, ServiceFx.world(listOf("com.bigbank.mobile")), own)
        assertTrue("com.bigbank.mobile" in p.packages)
    }

    @Test fun theProtectedPackagesCannotBeEnabledSoTheyAreNeverInTheFilter() {
        val w = ServiceFx.world(listOf(ServiceFx.perm.pkg, ServiceFx.OWN))
        assertFalse(ServiceFx.perm.pkg in ServicePlans.of(ServiceState.RUNNING, w, own).packages)
    }

    @Test fun thePackageFilterIsNeverEmptyBecauseEmptyMeansEveryApp() {
        for (s in ServiceState.entries) {
            assertTrue("$s no world", ServicePlans.of(s, null, own).packages.isNotEmpty())
            assertTrue("$s nothing on", ServicePlans.of(s, ServiceFx.world(emptyList(), emptySet()), own).packages.isNotEmpty())
        }
    }

    @Test fun withoutAWorldNoEventIsRequestedInAnyState() {
        for (s in ServiceState.entries) assertEquals(0, ServicePlans.of(s, null, own).eventTypes)
    }

    // ---------- the second filter ----------

    private val gate = EventGate(own) { ServiceFx.world() }
    private val type = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED

    @Test fun nothingIsAdmittedWhileDormant() {
        for (t in listOf(type, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)) assertFalse(gate.admit(ServiceState.DORMANT, t, "com.example.chat"))
    }

    @Test fun anEventOfAPermittedPackageOrTheLauncherIsAdmitted() {
        assertTrue(gate.admit(ServiceState.LISTENING, type, "com.example.chat"))
        assertTrue(gate.admit(ServiceState.RUNNING, type, ServiceFx.LAUNCHER))
    }

    @Test fun anEventOfAnotherPackageIsDropped() {
        for (p in listOf("com.example.thing", "com.bigbank.mobile", "com.unknown.stranger", "com.google.android.permissioncontroller", "")) {
            assertFalse(p, gate.admit(ServiceState.RUNNING, type, p))
        }
        assertFalse(gate.admit(ServiceState.RUNNING, type, null))
    }

    @Test fun anEventOfTheAppItselfIsDropped() {
        assertFalse(gate.admit(ServiceState.RUNNING, type, own))
    }

    @Test fun anEventOfATypeTheStateDidNotAskForIsDropped() {
        assertFalse(gate.admit(ServiceState.LISTENING, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "com.example.chat"))
        assertTrue(gate.admit(ServiceState.RUNNING, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "com.example.chat"))
        assertFalse(gate.admit(ServiceState.RUNNING, AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, "com.example.chat"))
        @Suppress("DEPRECATION") assertFalse(gate.admit(ServiceState.RUNNING, AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED, "com.example.chat"))
    }

    @Test fun withoutAWorldEverythingIsDropped() {
        assertFalse(EventGate(own) { null }.admit(ServiceState.RUNNING, type, "com.example.chat"))
    }

    // ---------- the state machine ----------

    private class Rig(world: dev.updraft.core.policy.DeviceWorld? = ServiceFx.world()) {
        val windows = FakeUiWindows(emptyList())
        val applied = ArrayList<ServicePlan>()
        val feed = ServiceFx.feed(world)
        val reader = ScreenReader(windows, { feed.world }, ScreenState.Awake, budget = ReaderBudget(cacheMillis = 60_000))
        val core = ServiceCore(ServiceFx.OWN, feed, { applied.add(it) }, reader)
    }

    @Test fun theCoreStartsDormantAndAppliesTheDormantPlan() {
        val r = Rig()
        assertEquals(ServiceState.DORMANT, r.core.state)
        assertEquals(listOf(ServicePlans.of(ServiceState.DORMANT, r.feed.world, ServiceFx.OWN)), r.applied)
    }

    @Test fun eachStateChangeAppliesItsOwnPlanAndAnUnchangedStateDoesNot() {
        val r = Rig()
        r.core.setState(ServiceState.LISTENING)
        r.core.setState(ServiceState.LISTENING)
        r.core.setState(ServiceState.RUNNING)
        r.core.setState(ServiceState.DORMANT)
        assertEquals(listOf(ServiceState.DORMANT, ServiceState.LISTENING, ServiceState.RUNNING, ServiceState.DORMANT), r.applied.map { it.state })
        assertEquals(0, r.applied.last().eventTypes)
    }

    @Test fun aChangeOfPermissionsReplansAtOnce() {
        val r = Rig(ServiceFx.world(listOf("com.example.chat")))
        r.core.setState(ServiceState.RUNNING)
        assertFalse("com.example.mail" in r.applied.last().packages)
        val w2 = ServiceFx.world(listOf("com.example.chat", "com.example.mail"))
        r.feed.publish(w2.registry, w2.permissions)
        assertTrue("com.example.mail" in r.applied.last().packages)
        val w3 = ServiceFx.world(emptyList())
        r.feed.publish(w3.registry, w3.permissions)
        assertEquals(setOf(ServiceFx.LAUNCHER, ServiceFx.OWN), r.applied.last().packages.toSet())
    }

    @Test fun anAdmittedEventClearsTheReadersCacheAndADroppedOneDoesNotEvenTouchTheScreen() {
        val r = Rig()
        r.core.setState(ServiceState.RUNNING)
        val first = r.reader.read()
        assertSame(first, r.reader.last)
        val reads = r.windows.activeReads + r.windows.windowReads
        assertFalse(r.core.onEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "com.example.thing"))
        assertSame("a dropped event leaves the cache", first, r.reader.last)
        assertEquals("nothing was read for it", reads, r.windows.activeReads + r.windows.windowReads)
        assertTrue(r.core.onEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "com.example.chat"))
        assertNull("an admitted event invalidates", r.reader.last)
        assertEquals(1, r.core.admitted)
        assertEquals(1, r.core.dropped)
    }

    @Test fun eventsWhileDormantAreAllDropped() {
        val r = Rig()
        for (p in listOf("com.example.chat", ServiceFx.LAUNCHER, "x.y")) assertFalse(r.core.onEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, p))
        assertEquals(3, r.core.dropped)
    }

    @Test fun stopReturnsToDormantAndStopsListeningForWorldChanges() {
        val r = Rig()
        r.core.setState(ServiceState.RUNNING)
        r.core.stop()
        val n = r.applied.size
        assertEquals(ServiceState.DORMANT, r.core.state)
        val w = ServiceFx.world(listOf("com.example.mail"))
        r.feed.publish(w.registry, w.permissions)
        assertEquals(n, r.applied.size)
    }

    // ---------- applying a plan ----------

    @Test fun applyingAPlanChangesOnlyEventTypesPackageNamesAndTheKeyFilterFlag() {
        val info = AccessibilityServiceInfo()
        info.flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        info.notificationTimeout = 50
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        val out = ServiceInfoApplier.apply(info, ServicePlans.of(ServiceState.RUNNING, ServiceFx.world(), own))
        assertSame(info, out)
        assertEquals(ServicePlans.RUNNING_MASK, out.eventTypes)
        assertTrue(own in out.packageNames)
        assertEquals(AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS, out.flags)
        assertEquals(50L, out.notificationTimeout)
        ServiceInfoApplier.apply(info, ServicePlans.of(ServiceState.DORMANT, ServiceFx.world(), own))
        assertEquals(0, info.eventTypes)
        assertEquals(listOf(own), info.packageNames.toList())
        assertNotNull(info)
    }
}
