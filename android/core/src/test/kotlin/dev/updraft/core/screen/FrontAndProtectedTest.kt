package dev.updraft.core.screen

import dev.updraft.core.driver.FrontApp
import dev.updraft.core.policy.HOME
import dev.updraft.core.screen.T.CHAT
import dev.updraft.core.screen.T.btn
import dev.updraft.core.screen.T.n
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Live front-app tracking (spec 4.1, 6.6), protected surfaces (6.2, A3) and credential screens (6.2, A4). */
class FrontAndProtectedTest {
    private val chat = T.root(btn("Send"))

    // ---------- front app ----------

    @Test fun theFrontAppIsThePackageOfTheActiveRoot() {
        val r = T.reader(T.windows(T.window(chat)))
        assertEquals(FrontApp.Known(CHAT), r.frontApp())
        assertEquals(2, r.frontApp().certainty)
    }

    @Test fun aLauncherIsHome() {
        val r = T.reader(T.windows(T.window(T.root(pkg = "com.example.launcher"), pkg = "com.example.launcher")))
        assertEquals(FrontApp.Known(HOME), r.frontApp())
    }

    @Test fun noActiveRootIsUnknownAndUnknownHasTheEmptyId() {
        val r = T.reader(T.windows(T.window(chat, active = false)))
        assertEquals(FrontApp.Unknown, r.frontApp())
        assertEquals("", r.frontApp().id)
    }

    @Test fun aLockedOrSleepingPhoneIsUnknown() {
        val w = T.windows(T.window(chat))
        assertEquals(FrontApp.Unknown, T.reader(w, state = FakeScreenState(locked = true)).frontApp())
        assertEquals(FrontApp.Unknown, T.reader(w, state = FakeScreenState(awake = false)).frontApp())
        assertEquals(0, T.reader(w, state = FakeScreenState(locked = true)).read().screen.elements.size)
    }

    @Test fun theFrontAppIsQueriedLiveEveryTimeNeverCached() {
        val w = T.windows(T.window(chat))
        val r = T.reader(w)
        assertEquals(FrontApp.Known(CHAT), r.frontApp())
        w.list = listOf(T.window(T.root(pkg = "com.example.mail"), pkg = "com.example.mail"))
        assertEquals(FrontApp.Known("com.example.mail"), r.frontApp())
        assertEquals(2, w.activeReads)
    }

    @Test fun aBlankPackageIsUnknown() {
        val w = T.windows(T.window(T.n("android.widget.FrameLayout", b = T.FULL, pkg = "")))
        assertEquals(FrontApp.Unknown, T.reader(w).frontApp())
    }

    @Test fun withNoWorldNothingIsReadButThePackageIsStillNamed() {
        val s = T.reader(T.windows(T.window(chat)), world = null).read().screen
        assertEquals(CHAT, s.appId)
        assertEquals(0, s.elements.size)
    }

    // ---------- not permitted ----------

    @Test fun anAppThatIsNotOnIsNotRead() {
        val s = T.reader(T.windows(T.window(T.root(btn("Get started", pkg = "com.example.thing"), pkg = "com.example.thing"), pkg = "com.example.thing"))).read().screen
        assertEquals("Thing", s.app)
        assertEquals(0, s.elements.size)
    }

    @Test fun aNotPermittedAppIsNeverParsed() {
        val spy = SpyNode()
        val w = T.windows(T.window(spy, pkg = "com.example.thing"))
        T.reader(w).read()
        assertEquals("only the package of the root was looked at", 0, spy.childReads)
    }

    // ---------- protected surfaces ----------

    @Test fun protectedPackagesAreNeverReadAndTheirChildrenNeverTouched() {
        // com.google.android.gms is on the list for every build, with accounts or without (ACCOUNTS-SPEC 5): the Google account picker and consent UI run in it
        for (pkg in listOf("com.google.android.permissioncontroller", "com.android.packageinstaller", "com.android.vpndialogs", "android", "dev.updraft.android", "com.google.android.gms", "com.google.android.gms.credentialmanager", "com.android.credentialmanager")) {
            val spy = SpyNode(pkg)
            val s = T.reader(T.windows(T.window(spy, pkg = pkg))).read().screen
            assertEquals(pkg, 0, s.elements.size)
            assertEquals(pkg, 0, spy.childReads)
            assertEquals(pkg, s.appId)
        }
    }

    @Test fun aPlayServicesWindowIsAProtectedSurfaceAndOnlyThatPackageIs() {
        val w = FakeUiWindow(4, WindowType.APPLICATION, 9, "com.google.android.gms", T.FULL, true, false, T.root(btn("Continue as Someone", pkg = "com.google.android.gms"), pkg = "com.google.android.gms"))
        assertEquals(ProtectedReason.PACKAGE, ProtectedSurfaces.reason(w, w.root, ScreenFx.world))
        assertEquals("no table, no target", 0, T.reader(T.windows(w)).read().screen.elements.size)
        for (other in listOf("com.google.android.apps.maps", "com.google.android.gm", "com.google.android.gmsx", "com.google.android.gms.example")) {
            val o = FakeUiWindow(5, WindowType.APPLICATION, 9, other, T.FULL, true, false, T.root(btn("Open", pkg = other), pkg = other))
            assertNull(other, ProtectedSurfaces.reason(o, o.root, ScreenFx.world).takeIf { it == ProtectedReason.PACKAGE })
        }
    }

    @Test fun anOverlayWindowOfAnAppThatIsNotOnIsProtected() {
        val w = FakeUiWindow(3, WindowType.ACCESSIBILITY_OVERLAY, 9, "com.example.thing", T.FULL, true, false, T.root(btn("Win!", pkg = "com.example.thing"), pkg = "com.example.thing"))
        assertEquals(ProtectedReason.OVERLAY, ProtectedSurfaces.reason(w, w.root, ScreenFx.world))
        assertEquals(0, T.reader(T.windows(w)).read().screen.elements.size)
    }

    @Test fun anOverlayOfAnEnabledAppIsNotProtectedByThatRule() {
        val w = FakeUiWindow(3, WindowType.SYSTEM, 9, CHAT, T.FULL, true, false, chat)
        assertNull(ProtectedSurfaces.reason(w, w.root, ScreenFx.world))
    }

    @Test fun aSystemWindowWithNoOwnerIsProtected() {
        val w = FakeUiWindow(3, WindowType.SYSTEM, 9, null, T.FULL, true, false, null)
        assertEquals(ProtectedReason.OVERLAY, ProtectedSurfaces.reason(w, null, ScreenFx.world))
    }

    @Test fun theKeyguardAndBiometricPromptsOfSystemUiAreProtectedButTheShadeIsNot() {
        fun sysui(id: String) = T.root(n("android.widget.FrameLayout", id = id, b = T.FULL, pkg = "com.android.systemui", k = listOf(btn("1", pkg = "com.android.systemui"))), pkg = "com.android.systemui")
        for (id in listOf("com.android.systemui:id/keyguard_bouncer_container", "com.android.systemui:id/biometric_prompt_layout", "com.android.systemui:id/media_projection_dialog")) {
            val win = T.window(sysui(id), pkg = "com.android.systemui")
            assertEquals(id, ProtectedReason.SYSTEM_PROMPT, ProtectedSurfaces.reason(win, win.root, ScreenFx.world))
        }
        val shade = T.window(sysui("com.android.systemui:id/notification_panel"), pkg = "com.android.systemui")
        assertNull(ProtectedSurfaces.reason(shade, shade.root, ScreenFx.world))
    }

    @Test fun thePromptMarkerScanIsBounded() {
        var deep: FakeUiNode = n(id = "keyguard_deep")
        repeat(30) { deep = n(k = listOf(deep)) }
        assertFalse(ProtectedSurfaces.hasPromptMarker(deep))
        val wide = n(k = (0 until 200).map { n(id = if (it == 150) "keyguard" else "x$it") })
        assertFalse("the 150th child is past the scan limit", ProtectedSurfaces.hasPromptMarker(wide))
    }

    @Test fun anAppWindowUnderAnotherAppsOverlayMarksCoveredRows() {
        val overlay = FakeUiWindow(7, WindowType.ACCESSIBILITY_OVERLAY, 9, "com.example.thing", Rect(0, 0, 1080, 300), false, false, null)
        val s = T.reader(T.windows(T.window(T.root(btn("Top", Rect(0, 100, 500, 200)), btn("Bottom", Rect(0, 1000, 500, 1100))), layer = 1), overlay)).read().screen
        assertEquals("true", s.elements.first { it.name == "Top" }.json["covered"].toString())
        assertNull(s.elements.first { it.name == "Bottom" }.json["covered"])
    }

    @Test fun aWindowBelowTheAppNeverCoversIt() {
        val under = FakeUiWindow(7, WindowType.APPLICATION, 0, "com.example.mail", T.FULL, false, false, null)
        val s = T.reader(T.windows(T.window(T.root(btn("B")), layer = 1), under)).read().screen
        assertNull(s.elements.single().json["covered"])
    }

    // ---------- credential screens ----------

    @Test fun aPasswordFieldMakesTheScreenACredentialScreenAndHidesEveryName() {
        val pw = n("android.widget.EditText", h = "Password", t = "hunter2", f = NodeFlags(editable = true, password = true), b = Rect(0, 300, 1080, 400))
        val s = T.read(btn("Sign in", Rect(0, 500, 1080, 600)), pw, T.text("Welcome back, Ana", Rect(0, 100, 1080, 200)))
        assertTrue(s.credential)
        assertEquals(setOf("[hidden]"), T.names(s).toSet())
        assertTrue(s.elements.all { it.json["hidden"] != null })
    }

    @Test fun thePasswordTextIsNeverReadNotEvenAsAValueOrName() {
        val pw = n("android.widget.EditText", t = "hunter2", f = NodeFlags(editable = true, password = true))
        val all = T.read(pw).toString() + dev.updraft.core.prompt.formatElements(T.read(pw).elements)
        assertFalse(all.contains("hunter2"))
        val spy = SpyText(secret = "hunter2")
        T.read(spy)
        assertEquals("the text of a password node is not even asked for", 0, spy.textReads)
    }

    @Test fun aPasswordInputTypeIsEnoughEvenWithoutTheFlag() {
        val s = T.read(n("android.widget.EditText", t = "1234", inType = 0x12, f = NodeFlags(editable = true)))
        assertTrue(s.credential)
        assertEquals("true", s.elements.single().json["secure"].toString())
    }

    @Test fun theRiskOfAHiddenRowIsKeptSoTheGateStillSeesIt() {
        val s = T.read(btn("Sign in"), n("android.widget.EditText", h = "Password", f = NodeFlags(editable = true, password = true), b = Rect(0, 300, 1080, 400)))
        assertEquals("credentials", s.elements.first { it.role == "button" }.json["risk"].toString().trim('"'))
        assertEquals("true", s.elements.first { it.role == "textfield" }.json["secure"].toString())
    }

    @Test fun aSecureWindowIsACredentialScreenWithoutAnyPasswordField() {
        val s = T.reader(T.windows(T.window(chat, secure = true))).read().screen
        assertTrue(s.credential)
        assertEquals(listOf("[hidden]"), T.names(s))
    }

    @Test fun anOrdinaryScreenIsNotACredentialScreenAndFrameIsNeverTaken() {
        val r = T.reader(T.windows(T.window(chat)))
        assertFalse(r.read().screen.credential)
        assertNull(kotlinx.coroutines.runBlocking { r.observe() }.frame)
    }

    @Test fun aPasswordInsideAMergedClickableStillMarksTheScreen() {
        val row = n("android.view.ViewGroup", f = NodeFlags(clickable = true), b = Rect(0, 100, 1080, 300), k = listOf(n("android.widget.EditText", t = "secret!", f = NodeFlags(password = true, editable = false), b = Rect(0, 100, 500, 200))))
        val s = T.read(row)
        assertTrue(s.credential)
        assertFalse(s.toString().contains("secret!") || T.names(s).any { it.contains("secret") })
    }

    // ---------- fakes that count what was read ----------

    private class SpyNode(pkg: String = "com.example.thing") : UiNode {
        override val pkg: String? = pkg
        var childReads = 0
        override val className = "android.widget.FrameLayout"
        override val viewId: String? = null
        override val text: String? = null
        override val desc: String? = null
        override val hint: String? = null
        override val tooltip: String? = null
        override val paneTitle: String? = null
        override val bounds = T.FULL
        override val flags = NodeFlags()
        override val inputType = 0
        override val windowId = 1
        override val imeAction: Int? = null
        override val children: List<UiNode> get() { childReads++; return emptyList() }
        override fun refresh() = true
    }

    private class SpyText(private val secret: String) : UiNode by SpyNode(CHAT) {
        var textReads = 0
        override val flags = NodeFlags(editable = true, password = true)
        override val className = "android.widget.EditText"
        override val text: String? get() { textReads++; return secret }
    }
}
