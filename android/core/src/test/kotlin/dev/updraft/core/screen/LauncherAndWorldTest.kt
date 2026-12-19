package dev.updraft.core.screen

import dev.updraft.core.driver.Screen
import dev.updraft.core.policy.AndroidCategory
import dev.updraft.core.policy.DevicePolicy
import dev.updraft.core.policy.DeviceRegistry
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.policy.InstalledApp
import dev.updraft.core.policy.ModelView
import dev.updraft.core.policy.Permissions
import dev.updraft.core.policy.SensitiveRules
import dev.updraft.core.screen.T.n
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The launcher table rule (spec 6.2) and the device world the reader works in (spec 3.2). */
class LauncherAndWorldTest {
    private val L = "com.example.launcher"

    private fun icon(label: String, y: Int = 100) = n("android.widget.TextView", t = label, f = NodeFlags(clickable = true, longClickable = true), b = Rect(0, y, 200, y + 100), pkg = L)

    private fun launcher(vararg kids: UiNode, world: DeviceWorld? = ScreenFx.world): Screen =
        T.reader(T.windows(T.window(T.root(*kids, pkg = L), pkg = L)), world = world).read().screen

    private fun world(enabled: List<String>, apps: List<InstalledApp>): DeviceWorld {
        val reg = DeviceRegistry(apps, SensitiveRules.load(), "dev.updraft.android")
        val pol = DevicePolicy(reg)
        var p = pol.reconcile(Permissions(), 1L)
        for (e in enabled) p = pol.setApp(p, e, true, credentialOk = true)
        return DeviceWorld(reg, p, setOf(L))
    }

    @Test fun theLauncherTableHoldsOnlyTheIconsOfAppsThatAreOn() {
        val s = launcher(icon("Chat"), icon("Thing", 300), icon("Mail", 500), icon("Game", 700))
        assertEquals(listOf("Chat", "Mail"), T.names(s))
        assertEquals(listOf("com.example.chat", "com.example.mail"), s.elements.map { it.json["opens"].toString().trim('"') })
        assertEquals("home", s.appId)
    }

    @Test fun widgetsSearchBarsAndOtherTextOnTheLauncherAreWithheld() {
        val s = launcher(
            n("android.appwidget.AppWidgetHostView", b = Rect(0, 500, 1080, 900), pkg = L, k = listOf(n("android.widget.TextView", t = "Dentist at 5 pm", b = Rect(0, 500, 1080, 600), pkg = L))),
            n("android.widget.TextView", t = "Search", f = NodeFlags(clickable = true), b = Rect(0, 1000, 500, 1100), pkg = L),
            n("android.widget.TextView", t = "Work", f = NodeFlags(clickable = true), b = Rect(0, 1200, 500, 1300), pkg = L), icon("Chat"),
        )
        assertEquals(listOf("Chat"), T.names(s))
        assertFalse(s.toString().contains("Dentist"))
    }

    @Test fun theLauncherRowsAreButtonsThatOpenTheAppWithTheRegistryLabel() {
        val e = launcher(icon("  chat  ")).elements.single()
        assertEquals("button", e.role)
        assertEquals("Chat", e.name)
        assertEquals("\"home\"", e.json["app"].toString())
    }

    @Test fun anIconWithABadgeSuffixStillMatchesAndADuplicateIsListedOnce() {
        val s = launcher(icon("Chat, 3 notifications", 100), icon("Chat", 300))
        assertEquals(1, s.elements.size)
    }

    @Test fun twoEnabledAppsWithTheSameLabelNameNeitherIcon() {
        val apps = listOf(InstalledApp("com.a.one", "Same", AndroidCategory.UNDEFINED), InstalledApp("com.b.two", "Same", AndroidCategory.UNDEFINED), InstalledApp("com.c.three", "Other"))
        val w = world(listOf("com.a.one", "com.b.two", "com.c.three"), apps)
        assertEquals(listOf("Other"), T.names(launcher(icon("Same"), icon("Other", 300), world = w)))
    }

    @Test fun anAppSwitchedOffDisappearsFromTheLauncherOnTheNextRead() {
        val apps = listOf(InstalledApp("com.a.one", "One"), InstalledApp("com.c.three", "Three"))
        val on = world(listOf("com.a.one", "com.c.three"), apps)
        val off = world(listOf("com.c.three"), apps)
        assertEquals(listOf("One", "Three"), T.names(launcher(icon("One"), icon("Three", 300), world = on)))
        assertEquals(listOf("Three"), T.names(launcher(icon("One"), icon("Three", 300), world = off)))
    }

    @Test fun theModelViewKeepsTheLauncherRowsOfEnabledAppsOnly() {
        val s = launcher(icon("Chat"), icon("Mail", 300))
        val p = ScreenFx.world.permissions
        assertEquals(s.elements.size, ModelView.of(s, p, ScreenFx.world.registry).elements.size)
        val none = ModelView.of(s, Permissions(), ScreenFx.world.registry)
        assertEquals(0, none.elements.size)
    }

    @Test fun theLauncherIsNeverACredentialScreen() {
        assertFalse(launcher(icon("Chat"), n("android.widget.EditText", f = NodeFlags(editable = true, password = true), pkg = L)).credential)
    }

    // ---------- the world ----------

    @Test fun theLauncherIsHomeAndEverythingElseKeepsItsPackage() {
        val w = ScreenFx.world
        assertEquals("home", w.appIdOf(L))
        assertEquals("com.example.chat", w.appIdOf("com.example.chat"))
        assertTrue(w.isLauncher(L))
        assertFalse(w.isLauncher(null))
    }

    @Test fun permittedMeansOnAndNotProtected() {
        val w = ScreenFx.world
        assertTrue(w.permitted("com.example.chat"))
        assertFalse(w.permitted("com.example.thing"))
        assertFalse(w.permitted("dev.updraft.android"))
        assertFalse(w.permitted("com.google.android.permissioncontroller"))
        assertFalse(w.permitted("com.unknown.stranger"))
        assertTrue(w.permittedOrHome(L))
    }

    @Test fun eventPackagesAreTheEnabledAppsAndTheLaunchersNothingProtected() {
        val pk = ScreenFx.world.eventPackages()
        assertTrue("com.example.chat" in pk && L in pk)
        assertFalse("com.example.thing" in pk)
        assertFalse("dev.updraft.android" in pk)
        assertFalse("com.google.android.permissioncontroller" in pk)
    }

    @Test fun aLauncherThatIsProtectedGetsNoEvents() {
        val reg = DeviceRegistry(listOf(InstalledApp("com.example.chat", "Chat")), SensitiveRules.load(), "dev.updraft.android")
        val w = DeviceWorld(reg, Permissions(), setOf("com.android.vpndialogs", "com.example.launcher"))
        assertEquals(setOf("com.example.launcher"), w.eventPackages())
    }

    @Test fun readingIsOnlyWhenTheReadCapabilityIsOn() {
        val w = ScreenFx.world
        assertTrue(w.canRead("com.example.chat"))
        assertFalse("sensitive apps start without read", w.canRead("com.bigbank.mobile"))
        assertNull(null as String?)
    }
}
