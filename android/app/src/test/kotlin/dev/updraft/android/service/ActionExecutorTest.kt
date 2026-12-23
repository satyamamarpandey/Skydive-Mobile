package dev.updraft.android.service

import dev.updraft.core.agent.Utterance

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect as AndroidRect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.UpdraftAccessibilityService
import dev.updraft.core.act.ActableNode
import dev.updraft.core.act.Ancestor
import dev.updraft.core.act.DeviceSurface
import dev.updraft.core.act.GlobalAction
import dev.updraft.core.act.NodeAction
import dev.updraft.core.act.ScreenshotSource
import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.Settle
import dev.updraft.core.gate.Mode
import dev.updraft.core.provider.ModelRequest
import dev.updraft.core.provider.ModelStream
import kotlinx.coroutines.flow.flowOf
import dev.updraft.core.screen.ReaderBudget
import dev.updraft.core.screen.ScreenReader
import dev.updraft.core.settings.AskLevel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** `ActionExecutor.kt` and the real nodes: what each seam asks of the OS, and the whole chain from a command to a performed node action. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 37])
class ActionExecutorTest {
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

    /** The actions done on a node, however the OS hands the node out (a child is returned as a copy, so the listener is what is watched). */
    private fun watch(n: AccessibilityNodeInfo): MutableList<Int> {
        val seen = java.util.concurrent.CopyOnWriteArrayList<Int>()
        shadowOf(n).setOnPerformActionListener { action, _ -> seen.add(action); true }
        return seen
    }

    private fun service() = Robolectric.buildService(UpdraftAccessibilityService::class.java).create().get()

    // ---------- node actions ----------

    @Test fun everyNodeActionIsTheMatchingAccessibilityAction() {
        val expected = mapOf(
            NodeAction.CLICK to AccessibilityNodeInfo.ACTION_CLICK,
            NodeAction.LONG_CLICK to AccessibilityNodeInfo.ACTION_LONG_CLICK,
            NodeAction.FOCUS to AccessibilityNodeInfo.ACTION_FOCUS,
            NodeAction.SET_TEXT to AccessibilityNodeInfo.ACTION_SET_TEXT,
            NodeAction.SET_SELECTION to AccessibilityNodeInfo.ACTION_SET_SELECTION,
            NodeAction.MOVE_GRANULARITY to AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY,
            NodeAction.SET_PROGRESS to AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
            NodeAction.SCROLL_FORWARD to AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
            NodeAction.SCROLL_BACKWARD to AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
            NodeAction.SCROLL_UP to AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
            NodeAction.SCROLL_DOWN to AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id,
            NodeAction.SCROLL_LEFT to AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id,
            NodeAction.SCROLL_RIGHT to AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id,
            NodeAction.IME_ENTER to AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id,
        )
        assertEquals(NodeAction.entries.toSet(), expected.keys)
        // what each takes: the text, "start:end", "next:word", a slider value; the rest take nothing
        val args = mapOf(NodeAction.SET_SELECTION to "2:5", NodeAction.MOVE_GRANULARITY to "next:word", NodeAction.SET_PROGRESS to "42.5")
        for ((a, id) in expected) {
            val raw = info()
            AndroidUiNode(raw).perform(a, args[a] ?: "text")
            assertEquals(a.name, listOf(id), shadowOf(raw).performedActions)
        }
    }

    @Test fun theSelectionTheCursorAndTheSliderValueCarryTheirArgumentsAndABadOneDoesNothing() {
        val seen = ArrayList<Pair<Int, android.os.Bundle?>>()
        fun node(): AndroidUiNode {
            val raw = info()
            shadowOf(raw).setOnPerformActionListener { action, args -> seen.add(action to args); true }
            return AndroidUiNode(raw)
        }
        node().perform(NodeAction.SET_SELECTION, "3:9")
        val sel = seen.last()
        assertEquals(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel.first)
        assertEquals(3, sel.second!!.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT))
        assertEquals(9, sel.second!!.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT))
        node().perform(NodeAction.SET_SELECTION, null) // no arguments clears the selection (documented)
        assertEquals(AccessibilityNodeInfo.ACTION_SET_SELECTION, seen.last().first)
        assertNull(seen.last().second)
        node().perform(NodeAction.MOVE_GRANULARITY, "previous:line")
        val mv = seen.last()
        assertEquals(AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY, mv.first)
        assertEquals(AccessibilityNodeInfo.MOVEMENT_GRANULARITY_LINE, mv.second!!.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT))
        assertFalse(mv.second!!.getBoolean(AccessibilityNodeInfo.ACTION_ARGUMENT_EXTEND_SELECTION_BOOLEAN, true))
        node().perform(NodeAction.SET_PROGRESS, "42.5")
        assertEquals(42.5f, seen.last().second!!.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE), 0.0f)
        val before = seen.size
        for ((a, bad) in listOf(NodeAction.SET_SELECTION to "x:y", NodeAction.SET_SELECTION to "-1:3", NodeAction.MOVE_GRANULARITY to "next:sentence", NodeAction.MOVE_GRANULARITY to null, NodeAction.SET_PROGRESS to "NaN", NodeAction.SET_PROGRESS to null)) {
            assertFalse("$a $bad", node().perform(a, bad))
        }
        assertEquals("a malformed argument reaches the OS as nothing", before, seen.size)
    }

    @Test fun aSliderNodeGivesItsRangeToTheCore() {
        val raw = info("com.example.music", "android.widget.SeekBar") { rangeInfo = AccessibilityNodeInfo.RangeInfo(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0f, 300f, 120f) }
        val r = AndroidUiNode(raw).rangeInfo!!
        assertEquals(0f, r.min, 0f)
        assertEquals(300f, r.max, 0f)
        assertEquals(120f, r.current, 0f)
        assertNull(AndroidUiNode(info()).rangeInfo)
    }

    @Test fun aPinchIsOneGestureOfTwoStrokesOnOneLine() = runBlocking {
        val s = service()
        val g = AndroidGestures(s)
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { g.pinch(540, 1200, 80, 360, 300) }
        val t0 = System.currentTimeMillis()
        while (shadowOf(s).gesturesDispatched.isEmpty() && System.currentTimeMillis() - t0 < 2000) kotlinx.coroutines.delay(5)
        val d = shadowOf(s).gesturesDispatched.single().description()
        assertEquals(2, d.strokeCount)
        assertEquals(300L, d.getStroke(0).duration)
        assertEquals(300L, d.getStroke(1).duration)
        g.cancel()
        job.join()
    }

    @Test fun aNodeIsAnActableNodeAndPassesTheOsAnswerOn() {
        val raw = info { isClickable = true }
        val n: ActableNode = AndroidUiNode(raw)
        assertTrue(n.perform(NodeAction.CLICK))
        assertEquals(1, shadowOf(raw).performedActions.size)
    }

    @Test fun theNearestAncestorWithAPropertyIsFound() {
        val row = info("com.example.chat", "android.widget.LinearLayout") { isClickable = true; isLongClickable = true }
        val label = info("com.example.chat", "android.widget.TextView") { text = "Row" }
        shadowOf(row).addChild(label)
        val n = AndroidUiNode(label)
        assertNotNull(n.selfOrAncestor(Ancestor.CLICKABLE))
        assertNotNull(n.selfOrAncestor(Ancestor.LONG_CLICKABLE))
        assertNull(n.selfOrAncestor(Ancestor.SCROLLABLE))
        val self = AndroidUiNode(row)
        assertSame(self, self.selfOrAncestor(Ancestor.CLICKABLE))
    }

    // ---------- the seams ----------

    @Test fun globalActionsAreTheFiveAPressMayAskAndTheFiveOnlyADeviceLineMay() {
        val s = service()
        val g = AndroidGlobals(s)
        for (a in GlobalAction.entries.filter { !it.device }) g.perform(a)
        assertEquals(
            listOf(
                AccessibilityService.GLOBAL_ACTION_BACK, AccessibilityService.GLOBAL_ACTION_HOME, AccessibilityService.GLOBAL_ACTION_RECENTS,
                AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS,
            ),
            shadowOf(s).globalActionsPerformed,
        )
        // the other five (phase C5): each is one documented global action, and nothing else is in the enum (no power dialog, no screenshot)
        val d = service()
        val gd = AndroidGlobals(d)
        for (a in GlobalAction.entries.filter { it.device }) gd.perform(a)
        assertEquals(
            listOf(
                AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE, AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS, AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN,
                AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, AccessibilityService.GLOBAL_ACTION_KEYCODE_HEADSETHOOK,
            ),
            shadowOf(d).globalActionsPerformed,
        )
        assertEquals(10, GlobalAction.entries.size)
    }

    @Test fun noExecutorCodeNamesALockPowerOrScreenshotAction() {
        val src = java.io.File("src/main/kotlin/dev/updraft/android/service/ActionExecutor.kt").readText()
        // the power dialog and the screenshot are never offered (C-5); the lock screen and the four others of phase C5 are named once each, in the one `when` that
        // maps the actions only a `device` line reaches (the core scans that nothing else reaches them)
        for (w in listOf("GLOBAL_ACTION_POWER_DIALOG", "GLOBAL_ACTION_TAKE_SCREENSHOT")) assertFalse(w, src.contains(w))
        for (w in listOf("GLOBAL_ACTION_LOCK_SCREEN", "GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE", "GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS", "GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN", "GLOBAL_ACTION_KEYCODE_HEADSETHOOK")) {
            assertEquals(w, 1, Regex(w).findAll(src).count())
        }
    }

    @Test fun anAppThatHasNoLaunchIntentIsNotStarted() {
        val s = service()
        assertFalse(AndroidAppLauncher(s).launch("com.example.nothing"))
        assertNull(shadowOf(context).nextStartedActivity)
    }

    @Test fun editingKeysAreUnavailableWithoutAnInputMethodConnection() {
        val k = AndroidKeyInput(service())
        assertFalse(k.available)
        assertFalse(k.commitText("x"))
        assertFalse(k.key("tab"))
        assertFalse(k.key("not-a-key"))
        assertFalse(k.editorEnter())
    }

    @Test fun withoutAnInputConnectionThereIsNoEditorToWriteTo() {
        // The hands use the input method only for an editor they could ask about (security review of A8): no answer, no text.
        assertNull(AndroidKeyInput(service()).target())
    }

    @Test fun aTapDispatchesOneStrokeOf60MsAndCancelReleasesTheCaller() = runBlocking {
        val s = service()
        val g = AndroidGestures(s)
        var answer: Boolean? = null
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).let { sc -> sc.launch { answer = g.tap(10, 20) } }
        val t0 = System.currentTimeMillis()
        while (shadowOf(s).gesturesDispatched.isEmpty() && System.currentTimeMillis() - t0 < 2000) kotlinx.coroutines.delay(5)
        val d = shadowOf(s).gesturesDispatched.single().description()
        assertEquals(1, d.strokeCount)
        assertEquals(60L, d.getStroke(0).duration)
        g.cancel()
        job.join()
        assertEquals(false, answer)
    }

    @Test fun theSecureWindowErrorCodeIsTheSdksOwn() {
        assertEquals(AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW, ScreenshotSource.ERROR_SECURE_WINDOW)
    }

    // ---------- the whole chain on real nodes ----------

    private fun window(id: Int, root: AccessibilityNodeInfo): AccessibilityWindowInfo {
        val w = AccessibilityWindowInfo()
        val sw = shadowOf(w)
        sw.setId(id)
        sw.setType(AccessibilityWindowInfo.TYPE_APPLICATION)
        sw.setLayer(1)
        sw.setActive(true)
        sw.setBoundsInScreen(AndroidRect(0, 0, 1080, 2400))
        sw.setRoot(root)
        return w
    }

    private class Chain(val service: UpdraftAccessibilityService, val surface: DeviceSurface, val reader: ScreenReader)

    private fun chain(root: AccessibilityNodeInfo, world: dev.updraft.core.policy.DeviceWorld = ServiceFx.world()): Chain {
        val s = service()
        shadowOf(s).setRootInActiveWindow(root)
        shadowOf(s).setWindows(listOf(window(1, root)))
        val windows = AndroidUiWindows(s, { 1080 to 2400 })
        val state = AndroidScreenState(context)
        val reader = ScreenReader(windows, { world }, state, budget = ReaderBudget(cacheMillis = 0))
        val surface = DeviceSurface(reader, windows, { world }, state, androidActuators(s), { AskLevel.WHEN_IT_MATTERS }, true)
        return Chain(s, surface, reader)
    }

    private fun root(vararg kids: AccessibilityNodeInfo): AccessibilityNodeInfo {
        val p = info("com.example.chat", "android.widget.FrameLayout") { setBoundsInScreen(AndroidRect(0, 0, 1080, 2400)) }
        for (k in kids) shadowOf(p).addChild(k)
        return p
    }

    /** One drive run with a scripted model, through the real loop, both gates, the Actor, the hands and the real node classes. */
    private fun drive(c: Chain, reply: String, task: String = "do it"): dev.updraft.core.agent.RunResult = runBlocking {
        val world = ServiceFx.world()
        val model = ModelStream { _: ModelRequest -> flowOf(reply) }
        val agent = Agent(
            surface = c.surface, ui = c.surface.ui(object : AgentUi {}), config = { RunConfig() }, model = model, policy = { world.permissions },
            settle = Settle.none, fly = 0, native = true,
        )
        agent.run(Utterance.typed(task), Mode.DRIVE)
    }

    @Test fun aTapGoesFromTheCommandThroughTheLoopAndTheActorToAClickOnTheRealNode() {
        val attach = info { text = "Attach"; isClickable = true; viewIdResourceName = "com.example.chat:id/attach" }
        val seen = watch(attach)
        val r = drive(chain(root(attach)), "tap #1\ndone \"ok\"\n")
        assertTrue(r.summary, r.ok)
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK), seen)
    }

    @Test fun typedTextReachesTheFieldAsSetText() {
        val field = info("com.example.chat", "android.widget.EditText") { hintText = "Message"; isEditable = true; isFocused = true; isClickable = true; setBoundsInScreen(AndroidRect(0, 300, 500, 400)) }
        val seen = watch(field)
        val r = drive(chain(root(field)), "type #1 \"hello\"\ndone \"ok\"\n")
        assertTrue(r.summary, r.ok)
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_SET_TEXT), seen)
    }

    @Test fun nothingIsTypedIntoAPasswordFieldOnRealNodes() {
        val pw = info("com.example.chat", "android.widget.EditText") { hintText = "Password"; isEditable = true; isPassword = true; isFocused = true; setBoundsInScreen(AndroidRect(0, 300, 500, 400)) }
        val seen = watch(pw)
        val r = drive(chain(root(pw)), "type \"secret\"\n")
        assertFalse(r.ok)
        assertTrue(seen.isEmpty())
    }

    @Test fun anAppThatIsNotSwitchedOnIsNeverActedOnOnRealNodes() {
        val btn = info("com.example.thing") { text = "Go"; isClickable = true }
        val seen = watch(btn)
        val c = chain(info("com.example.thing", "android.widget.FrameLayout") { setBoundsInScreen(AndroidRect(0, 0, 1080, 2400)) }.also { shadowOf(it).addChild(btn) })
        drive(c, "tap #1\n")
        assertTrue(seen.isEmpty())
    }

    @Test fun aDryRunOnRealNodesTouchesNothing() = runBlocking {
        val attach = info { text = "Attach"; isClickable = true }
        val seen = watch(attach)
        val c = chain(root(attach))
        val world = ServiceFx.world()
        val agent = Agent(
            surface = c.surface, ui = c.surface.ui(object : AgentUi {}), config = { RunConfig() }, model = ModelStream { _: ModelRequest -> flowOf("tap #1\ndone \"planned\"\n") },
            policy = { world.permissions }, settle = Settle.none, fly = 0, native = true,
        )
        val r = agent.run(Utterance.typed("do it"), Mode.DRY_RUN)
        assertTrue(r.summary, r.ok)
        assertTrue(seen.isEmpty())
    }
}
