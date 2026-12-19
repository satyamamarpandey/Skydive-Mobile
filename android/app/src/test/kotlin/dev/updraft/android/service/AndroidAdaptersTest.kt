package dev.updraft.android.service

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.graphics.Rect as AndroidRect
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.UpdraftAccessibilityService
import dev.updraft.core.driver.FrontApp
import dev.updraft.core.screen.ReaderBudget
import dev.updraft.core.screen.ScreenReader
import dev.updraft.core.screen.WindowType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The thin wrappers over the real classes (T4): what `AndroidUiNode` and friends read, and the whole chain from nodes to the table. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 37])
class AndroidAdaptersTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun info(pkg: String = "com.example.chat", cls: String = "android.widget.Button", configure: AccessibilityNodeInfo.() -> Unit = {}): AccessibilityNodeInfo {
        val n = AccessibilityNodeInfo()
        n.packageName = pkg
        n.className = cls
        n.setBoundsInScreen(AndroidRect(0, 100, 500, 200))
        n.isVisibleToUser = true
        n.isEnabled = true
        n.configure()
        return n
    }

    private fun parent(vararg kids: AccessibilityNodeInfo, pkg: String = "com.example.chat"): AccessibilityNodeInfo {
        val p = info(pkg, "android.widget.FrameLayout") { setBoundsInScreen(AndroidRect(0, 0, 1080, 2400)) }
        for (k in kids) shadowOf(p).addChild(k)
        return p
    }

    // ---------- AndroidUiNode ----------

    @Test fun aNodeShowsItsStringsBoundsAndFlags() {
        val n = AndroidUiNode(
            info(configure = {
                text = "Send"
                contentDescription = "Send message"
                hintText = "hint"
                tooltipText = "tip"
                paneTitle = "pane"
                viewIdResourceName = "com.example.chat:id/send"
                isClickable = true
                isLongClickable = true
                isCheckable = true
                isScrollable = true
                isFocused = true
                isSelected = true
            }),
        )
        assertEquals("com.example.chat", n.pkg)
        assertEquals("android.widget.Button", n.className)
        assertEquals("Send", n.text)
        assertEquals("Send message", n.desc)
        assertEquals("hint", n.hint)
        assertEquals("tip", n.tooltip)
        assertEquals("pane", n.paneTitle)
        assertEquals("com.example.chat:id/send", n.viewId)
        assertEquals(dev.updraft.core.screen.Rect(0, 100, 500, 200), n.bounds)
        val f = n.flags
        assertTrue(f.visible && f.enabled && f.clickable && f.longClickable && f.checkable && f.scrollable && f.focused && f.selected)
        assertFalse(f.password || f.editable)
        assertNull("the tree does not expose the IME action", n.imeAction)
    }

    @Test fun aPasswordNodesTextIsNeverReturned() {
        val byFlag = AndroidUiNode(info(cls = "android.widget.EditText") { text = "hunter2"; isPassword = true; isEditable = true })
        assertNull(byFlag.text)
        assertTrue(byFlag.flags.password)
        val byType = AndroidUiNode(info(cls = "android.widget.EditText") { text = "1234"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD })
        assertNull(byType.text)
        assertTrue(byType.flags.password)
        val plain = AndroidUiNode(info(cls = "android.widget.EditText") { text = "hello"; isEditable = true })
        assertEquals("hello", plain.text)
    }

    @Test fun childrenAreFetchedOnceAndKept() {
        val a = info { text = "A" }
        val b = info { text = "B" }
        val root = AndroidUiNode(parent(a, b))
        val kids = root.children
        assertEquals(listOf("A", "B"), kids.map { it.text })
        assertTrue(kids === root.children)
    }

    @Test fun refreshAsksTheOs() {
        val n = info()
        shadowOf(n).setRefreshReturnValue(false)
        assertFalse(AndroidUiNode(n).refresh())
        shadowOf(n).setRefreshReturnValue(true)
        assertTrue(AndroidUiNode(n).refresh())
    }

    // ---------- windows ----------

    private fun window(id: Int, type: Int, layer: Int, root: AccessibilityNodeInfo?, active: Boolean = false): AccessibilityWindowInfo {
        val w = AccessibilityWindowInfo()
        val s = shadowOf(w)
        s.setId(id)
        s.setType(type)
        s.setLayer(layer)
        s.setActive(active)
        s.setBoundsInScreen(AndroidRect(0, 0, 1080, 2400))
        if (root != null) s.setRoot(root)
        return w
    }

    @Test fun windowsMapTypeLayerOwnerAndActivity() {
        val service = Robolectric.buildService(UpdraftAccessibilityService::class.java).create().get()
        val app = window(3, AccessibilityWindowInfo.TYPE_APPLICATION, 1, parent(), active = true)
        val ime = window(4, AccessibilityWindowInfo.TYPE_INPUT_METHOD, 5, parent(pkg = "com.google.android.inputmethod.latin"))
        val overlay = window(5, AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, 9, null)
        shadowOf(service).setWindows(listOf(app, ime, overlay))
        val ws = AndroidUiWindows(service, { 1080 to 2400 }).windows()
        assertEquals(listOf(WindowType.APPLICATION, WindowType.INPUT_METHOD, WindowType.ACCESSIBILITY_OVERLAY), ws.map { it.type })
        assertEquals(listOf(1, 5, 9), ws.map { it.layer })
        assertEquals(listOf("com.example.chat", "com.google.android.inputmethod.latin", null), ws.map { it.pkg })
        assertEquals(listOf(true, false, false), ws.map { it.active })
        assertEquals(dev.updraft.core.screen.Rect(0, 0, 1080, 2400), ws[0].bounds)
        assertEquals(1080 to 2400, AndroidUiWindows(service, { 1080 to 2400 }).displaySize())
    }

    @Test fun aWindowIsNotSecureUntilAProbeSaysSo() {
        val w = window(3, AccessibilityWindowInfo.TYPE_APPLICATION, 1, parent())
        assertFalse(AndroidUiWindow(w) { false }.secure)
        assertTrue(AndroidUiWindow(w) { id -> id == 3 }.secure)
    }

    // ---------- the whole chain ----------

    private fun connectedService(root: AccessibilityNodeInfo): UpdraftAccessibilityService {
        val service = Robolectric.buildService(UpdraftAccessibilityService::class.java).create().get()
        shadowOf(service).setRootInActiveWindow(root)
        shadowOf(service).setWindows(listOf(window(1, AccessibilityWindowInfo.TYPE_APPLICATION, 1, root, active = true)))
        return service
    }

    private fun reader(service: UpdraftAccessibilityService, world: dev.updraft.core.policy.DeviceWorld? = ServiceFx.world()) =
        ScreenReader(AndroidUiWindows(service, { 1080 to 2400 }), { world }, AndroidScreenState(context), budget = ReaderBudget(cacheMillis = 0))

    @Test fun realNodesBecomeTheSameTableAsFakes() {
        val send = info { text = "Send"; isClickable = true; viewIdResourceName = "com.example.chat:id/send" }
        val field = info(cls = "android.widget.EditText") { hintText = "Message"; text = "hi"; isEditable = true; isClickable = true; setBoundsInScreen(AndroidRect(0, 300, 500, 400)) }
        val label = info(cls = "android.widget.TextView") { text = "Mum"; setBoundsInScreen(AndroidRect(0, 500, 500, 600)) }
        val screen = runBlocking { reader(connectedService(parent(send, field, label))).observe() }.screen
        assertEquals("Chat", screen.app)
        assertEquals(listOf("Send", "Message", "Mum"), screen.elements.map { it.name })
        assertEquals(listOf("button", "textfield", "text"), screen.elements.map { it.role })
        assertEquals("\"send\"", screen.elements[0].json["risk"].toString())
        assertEquals("\"hi\"", screen.elements[1].json["value"].toString())
    }

    @Test fun aPasswordFieldInRealNodesMakesACredentialScreenAndTheSecretNeverAppears() {
        val field = info(cls = "android.widget.EditText") { hintText = "Password"; text = "hunter2"; isPassword = true; isEditable = true; setBoundsInScreen(AndroidRect(0, 300, 500, 400)) }
        val go = info { text = "Sign in"; isClickable = true }
        val screen = reader(connectedService(parent(go, field))).read().screen
        assertTrue(screen.credential)
        assertFalse(screen.toString().contains("hunter2"))
        assertEquals(setOf("[hidden]"), screen.elements.map { it.name }.toSet())
    }

    @Test fun theFrontAppIsLiveFromTheServicesActiveRoot() {
        val service = connectedService(parent())
        val r = reader(service)
        assertEquals(FrontApp.Known("com.example.chat"), r.frontApp())
        shadowOf(service).setRootInActiveWindow(parent(pkg = ServiceFx.LAUNCHER))
        assertEquals(FrontApp.Known("home"), r.frontApp())
        shadowOf(service).setRootInActiveWindow(null)
        assertEquals(FrontApp.Unknown, r.frontApp())
    }

    @Test fun anAppThatIsNotOnIsNotParsedOnTheRealClassesEither() {
        val root = parent(info(pkg = "com.example.thing") { text = "Secret"; isClickable = true }, pkg = "com.example.thing")
        assertEquals(0, reader(connectedService(root)).read().screen.elements.size)
    }

    // ---------- the device probes ----------

    @Test fun theScreenStateReadsPowerAndKeyguard() {
        val s = AndroidScreenState(context)
        assertTrue(s.awake)
        assertFalse(s.locked)
        shadowOf(context.getSystemService(android.app.KeyguardManager::class.java)).setKeyguardLocked(true)
        assertTrue(s.locked)
        shadowOf(context.getSystemService(android.os.PowerManager::class.java)).turnScreenOn(false)
        assertFalse(s.awake)
    }

    private fun home(pkg: String) = ResolveInfo().also { it.activityInfo = ActivityInfo().also { a -> a.packageName = pkg; a.name = "Home" } }

    private val homeQuery = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

    @Suppress("DEPRECATION")
    @Test fun homeLookupNamesTheOneHomeAppThePhoneUses() {
        shadowOf(context.packageManager).addResolveInfoForIntent(homeQuery, home("com.example.launcher"))
        assertEquals(setOf("com.example.launcher"), HomeLookup(context.packageManager).packages())
    }

    /**
     * Security review of A7: any app may declare a `MAIN`/`HOME` activity (Settings ships one), and `home` needs no switch. Only the
     * default the person chose is the launcher; while the phone would show its chooser there is none.
     */
    @Suppress("DEPRECATION")
    @Test fun anAppThatMerelyAnswersHomeIsNotTheLauncher() {
        val pm = shadowOf(context.packageManager)
        for (p in listOf("com.example.launcher", "com.android.settings", "com.evil.fakehome")) pm.addResolveInfoForIntent(homeQuery, home(p))
        pm.setShouldShowActivityChooser(true)
        assertEquals("nobody was chosen: the chooser answers", emptySet<String>(), HomeLookup(context.packageManager).packages())
        val filter = android.content.IntentFilter(Intent.ACTION_MAIN).also { it.addCategory(Intent.CATEGORY_HOME) }
        val all = arrayOf("com.example.launcher", "com.android.settings", "com.evil.fakehome").map { android.content.ComponentName(it, "Home") }.toTypedArray()
        context.packageManager.addPreferredActivity(filter, android.content.IntentFilter.MATCH_CATEGORY_EMPTY, all, android.content.ComponentName("com.example.launcher", "Home"))
        assertEquals(setOf("com.example.launcher"), HomeLookup(context.packageManager).packages())
    }

    @Suppress("DEPRECATION")
    @Test fun updraftItselfIsNeverTheLauncher() {
        shadowOf(context.packageManager).addResolveInfoForIntent(homeQuery, home(context.packageName))
        assertEquals(emptySet<String>(), HomeLookup(context.packageManager, context.packageName).packages())
    }

    @Test fun theDisplaySizeIsPositive() {
        val (w, h) = displaySize(context)
        assertTrue(w > 0 && h > 0)
    }

    @Test fun anAppNodeOfAnotherPackageInsideTheTreeIsDroppedOnTheRealClassesToo() {
        val foreign = info(pkg = "com.example.mail") { text = "Other app text"; isClickable = true }
        val mine = info { text = "Mine"; isClickable = true; setBoundsInScreen(AndroidRect(0, 300, 500, 400)) }
        val screen = reader(connectedService(parent(foreign, mine))).read().screen
        assertEquals(listOf("Mine"), screen.elements.map { it.name })
    }
}
