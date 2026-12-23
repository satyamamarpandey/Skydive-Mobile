package dev.updraft.android.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import dev.updraft.core.act.Actuators
import dev.updraft.core.act.FrameMask
import dev.updraft.core.act.FrameSpec
import dev.updraft.core.act.FullShotResult
import dev.updraft.core.act.ScreenshotSource
import dev.updraft.core.act.ShotResult
import dev.updraft.core.driver.Frame
import dev.updraft.core.act.EditorTarget
import dev.updraft.core.act.AppLauncher
import dev.updraft.core.act.GlobalAction
import dev.updraft.core.act.GlobalActions
import dev.updraft.core.act.Gestures
import dev.updraft.core.act.KeyInput
import dev.updraft.core.act.NodeAction
import dev.updraft.core.kill.GestureClock
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

/*
 * The one file of the app that reaches the OS to act (docs/NATIVE-APPS-SPEC.md 6.6 rule 1, invariant A1). Everything else in the app reads.
 * `AccessibilityHands` of the core is the only caller of what is written here; a source scan in the tests checks both sides.
 *
 * There is deliberately no clipboard action (A8), and no lock-screen, power-dialog or screenshot global action: the model can never ask for
 * them because the seam has no name for them (4.4). A picture of the screen is read-only and is taken only through [AndroidScreenshots], which
 * `DeviceSurface` calls after its own rules (4.12); it never reaches the model except as the scaled frame those rules allow.
 */

/** Node actions, translated. [AndroidUiNode] calls this and nothing else; it is the only place `performAction` appears. */
internal object NodeActuator {
    fun perform(node: AccessibilityNodeInfo, action: NodeAction, arg: String?): Boolean = when (action) {
        NodeAction.CLICK -> node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        NodeAction.LONG_CLICK -> node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
        NodeAction.FOCUS -> node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        NodeAction.SET_TEXT -> {
            val b = Bundle()
            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, arg ?: "")
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)
        }
        // The selection and the cursor (docs/PHONE-COVERAGE-SPEC.md 5.7): "start:end" in characters, or no argument to clear the selection. No clipboard action is made here (A8).
        NodeAction.SET_SELECTION -> {
            if (arg == null) {
                node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION)
            } else {
                val parts = arg.split(':')
                val a = parts.getOrNull(0)?.toIntOrNull()
                val b = parts.getOrNull(1)?.toIntOrNull()
                if (parts.size != 2 || a == null || b == null || a < 0 || b < 0) {
                    false
                } else {
                    val bundle = Bundle()
                    bundle.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, a)
                    bundle.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, b)
                    node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, bundle)
                }
            }
        }
        NodeAction.MOVE_GRANULARITY -> {
            val parts = (arg ?: "").split(':')
            val unit = when (parts.getOrNull(1)) {
                "char" -> AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER
                "word" -> AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD
                "line" -> AccessibilityNodeInfo.MOVEMENT_GRANULARITY_LINE
                else -> null
            }
            val action = when (parts.getOrNull(0)) {
                "next" -> AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY
                "previous" -> AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY
                else -> null
            }
            if (parts.size != 2 || unit == null || action == null) {
                false
            } else {
                val bundle = Bundle()
                bundle.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT, unit)
                bundle.putBoolean(AccessibilityNodeInfo.ACTION_ARGUMENT_EXTEND_SELECTION_BOOLEAN, false)
                node.performAction(action, bundle)
            }
        }
        NodeAction.SET_PROGRESS -> {
            val v = arg?.toFloatOrNull()
            if (v == null || !v.isFinite()) {
                false
            } else {
                val bundle = Bundle()
                bundle.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, v)
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, bundle)
            }
        }
        NodeAction.SCROLL_FORWARD -> node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        NodeAction.SCROLL_BACKWARD -> node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        NodeAction.SCROLL_UP -> node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id)
        NodeAction.SCROLL_DOWN -> node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id)
        NodeAction.SCROLL_LEFT -> node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id)
        NodeAction.SCROLL_RIGHT -> node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id)
        NodeAction.IME_ENTER -> node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }
}

/** `dispatchGesture`. One gesture at a time; [cancel] releases the waiting caller at once (a gesture the OS already started runs out its <= 600 ms). */
class AndroidGestures(private val service: AccessibilityService, private val clock: GestureClock? = null) : Gestures {
    @Volatile private var waiting: kotlinx.coroutines.CancellableContinuation<Boolean>? = null

    private fun stroke(path: Path, start: Long, ms: Long) = GestureDescription.StrokeDescription(path, start, maxOf(1L, ms))

    private fun point(x: Int, y: Int) = Path().apply { moveTo(x.toFloat(), y.toFloat()) }

    private suspend fun dispatch(g: GestureDescription): Boolean = suspendCancellableCoroutine { cont ->
        waiting = cont
        // The touch sentinel must not take this gesture for the person's (4.6 rule 4): it is told when the gesture starts and when it ends.
        clock?.begin(SystemClock.uptimeMillis())
        val cb = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { clock?.end(SystemClock.uptimeMillis()); if (cont.isActive) cont.resume(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { clock?.end(SystemClock.uptimeMillis()); if (cont.isActive) cont.resume(false) }
        }
        if (!service.dispatchGesture(g, cb, null)) {
            clock?.end(SystemClock.uptimeMillis())
            if (cont.isActive) cont.resume(false)
        }
        cont.invokeOnCancellation { waiting = null }
    }

    override suspend fun tap(x: Int, y: Int): Boolean = dispatch(GestureDescription.Builder().addStroke(stroke(point(x, y), 0, TAP_MS)).build())

    override suspend fun doubleTap(x: Int, y: Int): Boolean = dispatch(
        GestureDescription.Builder().addStroke(stroke(point(x, y), 0, DOUBLE_MS)).addStroke(stroke(point(x, y), DOUBLE_MS + DOUBLE_GAP_MS, DOUBLE_MS)).build(),
    )

    override suspend fun press(x: Int, y: Int, ms: Int): Boolean = dispatch(GestureDescription.Builder().addStroke(stroke(point(x, y), 0, ms.toLong())).build())

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int): Boolean {
        val p = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }
        return dispatch(GestureDescription.Builder().addStroke(stroke(p, 0, ms.toLong())).build())
    }

    /**
     * One gesture of two strokes on a horizontal line through the point (docs/PHONE-COVERAGE-SPEC.md 5.8): a gesture may hold several strokes, and the
     * phone's own limits are read now, not assumed. A phone that allows fewer than two strokes or a shorter gesture does not get one.
     */
    override suspend fun pinch(cx: Int, cy: Int, fromRadius: Int, toRadius: Int, ms: Int): Boolean {
        if (GestureDescription.getMaxStrokeCount() < 2 || ms.toLong() > GestureDescription.getMaxGestureDuration()) return false
        val left = Path().apply { moveTo((cx - fromRadius).toFloat(), cy.toFloat()); lineTo((cx - toRadius).toFloat(), cy.toFloat()) }
        val right = Path().apply { moveTo((cx + fromRadius).toFloat(), cy.toFloat()); lineTo((cx + toRadius).toFloat(), cy.toFloat()) }
        return dispatch(GestureDescription.Builder().addStroke(stroke(left, 0, ms.toLong())).addStroke(stroke(right, 0, ms.toLong())).build())
    }

    override fun cancel() {
        waiting?.let { if (it.isActive) it.resume(false) }
        waiting = null
    }

    private companion object {
        const val TAP_MS = 60L
        const val DOUBLE_MS = 40L
        const val DOUBLE_GAP_MS = 90L
    }
}

class AndroidGlobals(private val service: AccessibilityService) : GlobalActions {
    override fun perform(action: GlobalAction): Boolean = service.performGlobalAction(
        when (action) {
            GlobalAction.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
            GlobalAction.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            GlobalAction.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
            GlobalAction.NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            GlobalAction.QUICK_SETTINGS -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            // Reached only by a `device` line, which only the person's own words can write (minSdk is 31, the level of the highest of these).
            GlobalAction.DISMISS_SHADE -> AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE
            GlobalAction.ALL_APPS -> AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS
            GlobalAction.SPLIT_SCREEN -> AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
            GlobalAction.LOCK_SCREEN -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            GlobalAction.HEADSET_HOOK -> AccessibilityService.GLOBAL_ACTION_KEYCODE_HEADSETHOOK
        },
    )
}

/** Starts the launch activity of a package the registry named. The package never comes from the model (I10). */
class AndroidAppLauncher(private val service: AccessibilityService) : AppLauncher {
    override fun launch(pkg: String): Boolean {
        val launchIntent = service.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return try {
            service.startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: RuntimeException) {
            false
        }
    }
}

/** The input-method route of API 33: text into the focused field and the keys a node action cannot press. Below 33 it says it is not available. */
class AndroidKeyInput(private val service: AccessibilityService) : KeyInput {
    override val available: Boolean
        get() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
            return service.inputMethod?.currentInputConnection != null
        }

    /**
     * The editor the input connection belongs to. The framework checks the package name an app reports for its editor against the app's
     * uid before the input method sees it, so [EditorTarget.pkg] can be believed; the input type is the app's own.
     */
    override fun target(): EditorTarget? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val ime = service.inputMethod ?: return null
        if (!ime.currentInputStarted || ime.currentInputConnection == null) return null
        val info = ime.currentInputEditorInfo ?: return null
        return EditorTarget(info.packageName, info.inputType)
    }

    override fun commitText(text: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val c = service.inputMethod?.currentInputConnection ?: return false
        c.commitText(text, 1, null)
        return true
    }

    override fun key(key: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val code = when (key) {
            "backspace" -> KeyEvent.KEYCODE_DEL
            "tab" -> KeyEvent.KEYCODE_TAB
            "escape" -> KeyEvent.KEYCODE_ESCAPE
            "space" -> KeyEvent.KEYCODE_SPACE
            "up" -> KeyEvent.KEYCODE_DPAD_UP
            "down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "left" -> KeyEvent.KEYCODE_DPAD_LEFT
            "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
            else -> return false
        }
        val c = service.inputMethod?.currentInputConnection ?: return false
        c.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        c.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return true
    }

    override fun editorEnter(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val c = service.inputMethod?.currentInputConnection ?: return false
        c.performEditorAction(EditorInfo.IME_ACTION_UNSPECIFIED)
        return true
    }
}

/** The five seams of the running service (the fifth is the device seam of `DeviceActuators.kt`: sound, light, hand-offs and the clock). */
fun androidActuators(service: AccessibilityService, gestures: GestureClock? = null): Actuators =
    Actuators(AndroidGestures(service, gestures), AndroidGlobals(service), AndroidAppLauncher(service), AndroidKeyInput(service), AndroidDeviceControls(service), historyOf(service))

/**
 * The apps that were in front earlier, for `device previous`: one per running service, so a new run (a new device surface) still knows the app before. It
 * is held weakly by the service, so it is gone with the service; only package names of apps the person switched on are ever put in it.
 */
private val histories = java.util.WeakHashMap<AccessibilityService, dev.updraft.core.device.FrontHistory>()

private fun historyOf(service: AccessibilityService): dev.updraft.core.device.FrontHistory =
    synchronized(histories) { histories.getOrPut(service) { dev.updraft.core.device.FrontHistory() } }

/**
 * `AccessibilityService.takeScreenshot` as the [ScreenshotSource] of the device surface (docs/NATIVE-APPS-SPEC.md 4.12). On API 34 and later it takes
 * the window asked for (`takeScreenshotOfWindow`): only that window, and a `FLAG_SECURE` one answers `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW`, which
 * [ScreenshotSource.failure] maps to a secure window for good. Below that it takes the display, with the ink layer hidden ([hideInk]) for the moment
 * of the capture, and keeps of that picture only the window that was asked for: [mask] reads the window list right after the capture, the picture is
 * cut to that window and every other window over it is painted black ([FrameMasks]); with no mask there is no picture. A frame is scaled to 1,024 px on the long side and encoded as JPEG quality 70 in memory; the person's own screenshot is the full PNG.
 * Nothing is written to storage here and the buffers are closed at once.
 */
class AndroidScreenshots(
    private val service: AccessibilityService,
    private val hideInk: (Boolean) -> Unit = {},
    /** For a picture of the whole display: what of it belongs to the window with this id, or null when nothing may be kept. */
    private val mask: (windowId: Int) -> FrameMask? = { null },
) : ScreenshotSource {
    private sealed interface Taken {
        class Picture(val bitmap: Bitmap) : Taken
        class Failed(val code: Int) : Taken
    }

    override suspend fun capture(windowId: Int): ShotResult = when (val t = take(windowId)) {
        is Taken.Failed -> ScreenshotSource.failure(t.code)
        is Taken.Picture -> try {
            val (w, h) = FrameSpec.scaledSize(t.bitmap.width, t.bitmap.height)
            val scaled = if (w == t.bitmap.width && h == t.bitmap.height) t.bitmap else t.bitmap.scale(w, h)
            val out = ByteArrayOutputStream()
            val ok = scaled.compress(Bitmap.CompressFormat.JPEG, FrameSpec.JPEG_QUALITY, out)
            if (scaled !== t.bitmap) scaled.recycle()
            if (ok) ShotResult.Ok(Frame(FrameSpec.dataUrl(out.toByteArray()))) else ShotResult.Failed(ScreenshotSource.NOT_AVAILABLE)
        } finally {
            t.bitmap.recycle()
        }
    }

    override suspend fun captureFull(windowId: Int): FullShotResult = when (val t = take(windowId)) {
        is Taken.Failed -> ScreenshotSource.fullFailure(t.code)
        is Taken.Picture -> try {
            val out = ByteArrayOutputStream()
            if (t.bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) FullShotResult.Png(out.toByteArray()) else FullShotResult.Failed(ScreenshotSource.NOT_AVAILABLE)
        } finally {
            t.bitmap.recycle()
        }
    }

    private suspend fun take(windowId: Int): Taken {
        val ofWindow = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        if (!ofWindow) { hideInk(true); delay(HIDE_MS) }
        try {
            if (ofWindow) return grab(windowId, true)
            // The picture is of the whole display: only the window that was asked for leaves this function. The window list is read before and
            // after the capture, and a window that was there at either moment is painted over; a window in front that moved gives no picture.
            val before = maskOrNull(windowId) ?: return Taken.Failed(ScreenshotSource.NOT_AVAILABLE)
            val taken = grab(windowId, false)
            if (taken !is Taken.Picture) return taken
            val m = maskOrNull(windowId)?.let { before.with(it) }
            val cut = if (m == null) null else DisplayCut.apply(taken.bitmap, m)
            taken.bitmap.recycle()
            return if (cut != null) Taken.Picture(cut) else Taken.Failed(ScreenshotSource.NOT_AVAILABLE)
        } finally {
            if (!ofWindow) hideInk(false)
        }
    }

    private fun maskOrNull(windowId: Int): FrameMask? = try { mask(windowId) } catch (_: RuntimeException) { null }

    private suspend fun grab(windowId: Int, ofWindow: Boolean): Taken = suspendCancellableCoroutine { cont ->
        val cb = object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                val hw = result.hardwareBuffer
                val wrapped = try { Bitmap.wrapHardwareBuffer(hw, result.colorSpace) } finally { hw.close() }
                // A software copy: the hardware buffer is closed, and a hardware bitmap cannot be scaled everywhere.
                val soft = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                wrapped?.recycle()
                if (cont.isActive) cont.resume(if (soft != null) Taken.Picture(soft) else Taken.Failed(ScreenshotSource.NOT_AVAILABLE)) else soft?.recycle()
            }

            override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(Taken.Failed(errorCode)) }
        }
        try {
            if (ofWindow && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) service.takeScreenshotOfWindow(windowId, service.mainExecutor, cb)
            else service.takeScreenshot(android.view.Display.DEFAULT_DISPLAY, service.mainExecutor, cb)
        } catch (_: RuntimeException) {
            if (cont.isActive) cont.resume(Taken.Failed(ScreenshotSource.NOT_AVAILABLE))
        }
    }

    private companion object {
        /** Time for the window manager to take the ink layer off the screen before the display is captured. */
        const val HIDE_MS = 60L
    }
}

/** Applies a [FrameMask] to a picture of the display: the part of the window in front, with what other windows cover painted black. */
internal object DisplayCut {
    fun apply(display: Bitmap, m: FrameMask): Bitmap? {
        val k = m.keep
        // A picture that is not the size the window list was measured in cannot be cut safely: no picture.
        if (display.width != m.displayWidth || display.height != m.displayHeight) return null
        if (k.left < 0 || k.top < 0 || k.right > display.width || k.bottom > display.height || k.isEmpty) return null
        val out = createBitmap(k.width, k.height)
        val row = IntArray(k.width)
        for (y in 0 until k.height) {
            display.getPixels(row, 0, k.width, k.left, k.top + y, k.width, 1)
            for (r in m.black) if (y >= r.top && y < r.bottom) java.util.Arrays.fill(row, maxOf(0, r.left), minOf(k.width, r.right), BLACK)
            out.setPixels(row, 0, k.width, 0, y, k.width, 1)
        }
        return out
    }

    private const val BLACK = 0xFF000000.toInt()
}
