package dev.updraft.android.service

import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.FakeAppScanner
import dev.updraft.android.MemoryTextStore
import dev.updraft.android.UpdraftAccessibilityService
import dev.updraft.android.UpdraftApplication
import dev.updraft.core.policy.DevicePolicy
import dev.updraft.core.policy.DeviceStateCodec
import dev.updraft.core.policy.Permissions
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 37])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WorldFeedAndServiceTest {
    // ---------- the feed ----------

    @Test fun publishingMakesAWorldAndTellsTheListeners() {
        val f = ServiceFx.feed(null)
        assertNull(f.world)
        var calls = 0
        f.onChange { calls++ }
        val w = ServiceFx.world()
        f.publish(w.registry, w.permissions)
        assertEquals(1, calls)
        assertTrue(f.world!!.permitted("com.example.chat"))
        assertTrue(f.world!!.isLauncher(ServiceFx.LAUNCHER))
    }

    /** Security review of A6 and A7 (spec 7.7): switched on in the system settings without the disclosure, the service has no world. */
    @Test fun thereIsNoWorldUntilTheDisclosureWasAgreedTo() {
        var agreed = false
        val f = WorldFeed(ServiceFx.OWN, dev.updraft.core.policy.SensitiveRules.load(), { setOf(ServiceFx.LAUNCHER) }, consented = { agreed })
        val w = ServiceFx.world()
        f.publish(w.registry, w.permissions)
        assertNull(f.world)
        assertNull(runBlocking { f.load(FakeAppScanner(ServiceFx.apps), stored(listOf("com.example.chat"))) })
        val core = ServiceCore(ServiceFx.OWN, f, {}, dev.updraft.core.screen.ScreenReader(dev.updraft.core.screen.FakeUiWindows(emptyList()), { f.world }))
        core.setState(ServiceState.RUNNING)
        assertEquals("no events are asked for", 0, core.lastPlan!!.eventTypes)
        assertFalse(core.onEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.example.chat"))
        agreed = true
        f.publish(w.registry, w.permissions)
        assertTrue(f.world!!.permitted("com.example.chat"))
        assertTrue(core.onEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.example.chat"))
    }

    @Test fun aRemovedListenerIsNotCalled() {
        val f = ServiceFx.feed(null)
        var calls = 0
        val l = { calls++; Unit }
        f.onChange(l)
        f.removeListener(l)
        val w = ServiceFx.world()
        f.publish(w.registry, w.permissions)
        assertEquals(0, calls)
    }

    private fun stored(enabled: List<String>): MemoryTextStore {
        val w = ServiceFx.world(enabled)
        return MemoryTextStore(DeviceStateCodec.encode(w.permissions, emptySet()))
    }

    @Test fun theServiceCanBuildItsWorldFromTheStoredFileAndAScan() {
        val f = ServiceFx.feed(null)
        val w = runBlocking { f.load(FakeAppScanner(ServiceFx.apps), stored(listOf("com.example.chat"))) }!!
        assertTrue(w.permitted("com.example.chat"))
        assertFalse(w.permitted("com.example.mail"))
        assertFalse(w.permitted(ServiceFx.OWN))
    }

    @Test fun anUnreadableOrMissingFileGivesNoPermissionAtAll() {
        for (text in listOf(null, "", "not json", "{\"permissions\": 7}", "[1,2]")) {
            val f = ServiceFx.feed(null)
            val w = runBlocking { f.load(FakeAppScanner(ServiceFx.apps), MemoryTextStore(text)) }!!
            assertTrue("[$text]", ServiceFx.apps.none { w.permitted(it.pkg) })
            assertEquals(setOf(ServiceFx.LAUNCHER), w.eventPackages())
        }
    }

    @Test fun aStoredGrantForAnAppThatIsNoLongerInstalledOrIsProtectedIsDropped() {
        val reg = ServiceFx.world().registry
        val p = DevicePolicy(reg).reconcile(Permissions(), 1L)
        val text = DeviceStateCodec.encode(
            p.copy(apps = p.apps + ("com.gone.app" to dev.updraft.core.policy.AppGrant(true, mapOf("read" to true, "act" to true)))), emptySet(),
        )
        val w = runBlocking { ServiceFx.feed(null).load(FakeAppScanner(ServiceFx.apps), MemoryTextStore(text)) }!!
        assertFalse(w.permitted("com.gone.app"))
    }

    @Test fun aScannerThatFailsGivesAnEmptyWorldNotACrash() {
        val bad = object : dev.updraft.android.data.AppScanner {
            override suspend fun scan(): List<dev.updraft.core.policy.InstalledApp> = throw IllegalStateException("no package manager")
        }
        val w = runBlocking { ServiceFx.feed(null).load(bad, stored(listOf("com.example.chat"))) }!!
        assertTrue(w.registry.ids.isEmpty())
    }

    @Test fun theStoredUserSensitiveMarkIsKept() {
        val w0 = ServiceFx.world(listOf("com.example.chat"))
        val text = DeviceStateCodec.encode(w0.permissions, setOf("com.example.chat"))
        val w = runBlocking { ServiceFx.feed(null).load(FakeAppScanner(ServiceFx.apps), MemoryTextStore(text)) }!!
        assertEquals(dev.updraft.core.policy.AppCategory.SENSITIVE, w.registry.category("com.example.chat"))
    }

    // ---------- the service ----------

    private val container get() = (ApplicationProvider.getApplicationContext<android.app.Application>() as UpdraftApplication).container

    @Test fun theServiceConnectsDormantWithTheDormantPlan() {
        val controller = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        val service = controller.get()
        assertNull(UpdraftAccessibilityService.current)
        service.onServiceConnected()
        val core = UpdraftAccessibilityService.current
        assertNotNull(core)
        assertEquals(ServiceState.DORMANT, core!!.state)
        assertEquals(0, core.lastPlan!!.eventTypes)
        assertEquals(listOf("dev.updraft.android"), core.lastPlan!!.packages)
        controller.destroy()
        assertNull(UpdraftAccessibilityService.current)
    }

    @Test fun eventsFromAnyPackageAreDroppedWhileDormantAndNothingIsRead() {
        val controller = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        val service = controller.get()
        service.onServiceConnected()
        val core = UpdraftAccessibilityService.current!!
        val e = AccessibilityEvent()
        e.eventType = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        e.packageName = "com.example.chat"
        service.onAccessibilityEvent(e)
        service.onAccessibilityEvent(null)
        assertEquals(1, core.dropped)
        assertEquals(0, core.admitted)
        controller.destroy()
    }

    private fun settingsFile() = java.io.File(ApplicationProvider.getApplicationContext<UpdraftApplication>().filesDir, "settings.json")

    @Test fun theRealServiceHasNoWorldWhileTheStoredSettingsHoldNoConsent() {
        settingsFile().delete()
        val controller = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        controller.get().onServiceConnected()
        val w = ServiceFx.world()
        container.worldFeed.publish(w.registry, w.permissions)
        assertNull(container.worldFeed.world)
        // An older text of the disclosure is not consent to this one.
        settingsFile().writeText("{\"schema\":\"native 1\",\"disclosureVersion\":${dev.updraft.android.model.DISCLOSURE_VERSION + 1}}")
        container.worldFeed.publish(w.registry, w.permissions)
        assertNull(container.worldFeed.world)
        controller.destroy()
    }

    @Test fun whileRunningOnlyPermittedPackagesAreAdmittedAndTextChangesNever() {
        val agreed = dev.updraft.core.settings.Settings().copy(disclosureVersion = dev.updraft.android.model.DISCLOSURE_VERSION)
        settingsFile().writeText(dev.updraft.core.settings.SettingsSanitizer.encode(agreed, null)!!)
        val controller = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        val service = controller.get()
        service.onServiceConnected()
        val core = UpdraftAccessibilityService.current!!
        // The service loads its world from the stored file on its own thread; wait for that, then publish what the panel would.
        val until = System.nanoTime() + 5_000_000_000L
        while (container.worldFeed.world == null && System.nanoTime() < until) Thread.sleep(5)
        assertNotNull("the service loaded its world", container.worldFeed.world)
        val w = ServiceFx.world()
        container.worldFeed.publish(w.registry, w.permissions)
        core.setState(ServiceState.RUNNING)
        fun send(type: Int, pkg: String) = service.onAccessibilityEvent(AccessibilityEvent().also { it.eventType = type; it.packageName = pkg })
        send(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "com.example.chat")
        send(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "com.example.thing")
        send(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, "com.example.chat")
        send(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, ServiceFx.OWN)
        assertEquals(1, core.admitted)
        assertEquals(3, core.dropped)
        controller.destroy()
    }

    @Test fun thePanelPublishesToTheFeedOnEveryChange() = kotlinx.coroutines.test.runTest(kotlinx.coroutines.test.UnconfinedTestDispatcher()) {
        val rig = dev.updraft.android.Rig(scope = this)
        val c = rig.controller
        assertEquals(0, rig.published.size)
        c.scan(silent = true)
        val afterScan = rig.published.size
        assertTrue(afterScan >= 1)
        c.allowRecommended()
        assertTrue(rig.published.size > afterScan)
        val (reg, perms) = rig.published.last()
        assertTrue(perms.appEnabled("com.example.music"))
        val feed = ServiceFx.feed(null)
        feed.publish(reg, perms)
        assertTrue(feed.world!!.permitted("com.example.music"))
        c.revokeTap()
        c.revokeTap()
        assertFalse(rig.published.last().second.appEnabled("com.example.music"))
    }

    @Test fun aLoadThatBeganBeforeThePanelPublishedDoesNotPutTheOldStateBack() = runBlocking {
        // The service connects and starts reading the stored state while the person changes a permission in the panel: the panel's snapshot is newer.
        val feed = ServiceFx.feed(null)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = object : dev.updraft.android.data.AppScanner {
            override suspend fun scan(): List<dev.updraft.core.policy.InstalledApp> { gate.await(); return ServiceFx.apps }
        }
        kotlinx.coroutines.coroutineScope {
            val load = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { feed.load(slow, MemoryTextStore(null)) } // runs up to the scan
            val newer = ServiceFx.world(listOf(ServiceFx.chat.pkg))
            feed.publish(newer.registry, newer.permissions)
            gate.complete(Unit)
            load.await()
        }
        assertTrue("the person's change is still there", feed.world!!.permitted(ServiceFx.chat.pkg))
        assertFalse(feed.world!!.permitted(ServiceFx.mail.pkg))
    }
}
