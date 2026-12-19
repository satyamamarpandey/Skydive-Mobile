package dev.updraft.android

import android.content.ComponentName
import android.content.pm.PackageManager
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** T4 in the smallest form: the components start, and Robolectric's view of the manifest agrees with the merged file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 37])
class RobolectricSmokeTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test
    fun accessibilityServiceStartsAndIgnoresEvents() {
        val controller = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        val service = controller.get()
        service.onAccessibilityEvent(null)
        service.onAccessibilityEvent(AccessibilityEvent())
        service.onInterrupt()
        controller.destroy()
    }

    @Test
    fun theTileServiceIsRegisteredForTheQuickSettingsAction() {
        val intent = android.content.Intent("android.service.quicksettings.action.QS_TILE").setPackage(context.packageName)
        val found = context.packageManager.queryIntentServices(intent, 0)
        assertEquals(listOf(UpdraftTileService::class.java.name), found.map { it.serviceInfo.name })
        assertTrue(android.service.quicksettings.TileService::class.java.isAssignableFrom(UpdraftTileService::class.java))
    }

    @Test
    fun mainActivityLaunchesAndShowsThisFlavor() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertNotNull(controller.get().window.decorView)
        assertTrue(Flavor.NAME == "full" || Flavor.NAME == "play")
        controller.pause().stop().destroy()
    }

    @Test
    fun packageManagerSeesTheProtectedServicesAndTheRequestedPermissions() {
        val pm = context.packageManager
        val a11y = pm.getServiceInfo(ComponentName(context, UpdraftAccessibilityService::class.java), PackageManager.GET_META_DATA)
        assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE", a11y.permission)
        assertTrue(a11y.exported)
        val tile = pm.getServiceInfo(ComponentName(context, UpdraftTileService::class.java), 0)
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", tile.permission)
        val requested = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toSet()
        assertTrue("android.permission.RECORD_AUDIO" in requested)
        assertTrue("android.permission.SYSTEM_ALERT_WINDOW" !in requested)
    }

    @Test
    fun applicationIsNotBackedUpAndNotDebuggableForCleartext() {
        val info = context.applicationInfo
        assertEquals(0, info.flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP)
        assertEquals(0, info.flags and android.content.pm.ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC)
    }
}
