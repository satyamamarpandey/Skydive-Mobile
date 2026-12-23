package dev.updraft.core.act

import dev.updraft.core.screen.UiNode

/**
 * What a node can be told to do (`AccessibilityNodeInfo.ACTION_*`). There is no action for the clipboard (paste, copy, cut) on purpose: on
 * Android the clipboard is never read and never written (invariant A8, C-6). The selection and the cursor move without it ([SET_SELECTION],
 * [MOVE_GRANULARITY]); the text of a slider is its own range ([SET_PROGRESS]).
 *
 * The argument of [perform][ActableNode.perform]: [SET_TEXT] the new text; [SET_SELECTION] `"start:end"` (character offsets, equal for a cursor) or none (clears
 * the selection); [MOVE_GRANULARITY] `"next:word"` or `"previous:line"` (`char`, `word` or `line`); [SET_PROGRESS] the value as a decimal in the node's own range.
 */
enum class NodeAction { CLICK, LONG_CLICK, FOCUS, SET_TEXT, SET_SELECTION, MOVE_GRANULARITY, SET_PROGRESS, SCROLL_FORWARD, SCROLL_BACKWARD, SCROLL_UP, SCROLL_DOWN, SCROLL_LEFT, SCROLL_RIGHT, IME_ENTER }

/** Which ancestor [ActableNode.selfOrAncestor] looks for. */
enum class Ancestor { CLICKABLE, LONG_CLICKABLE, SCROLLABLE }

/**
 * A node that can be acted on: the acting half of an `AccessibilityNodeInfo`, kept apart from [UiNode] on purpose (A7 gave the read side no
 * `perform`). Only [AccessibilityHands] calls [perform]; a source scan checks that. Whatever it returns is the OS's answer.
 */
interface ActableNode : UiNode {
    fun perform(action: NodeAction, arg: String? = null): Boolean

    /** This node when it has the property, else the nearest ancestor that has it (bounded), else null. */
    fun selfOrAncestor(kind: Ancestor): ActableNode?
}

/**
 * Global actions. The first five are the ones `press` reaches (a model's line too); the rest are reached only by a `device` line, which only the
 * person's own words can write (G1, G2), so no key word, alias or model line can lock the phone or send the headset hook. The power dialog and the
 * screenshot are not here and so can never be asked for (4.4, C-5).
 */
enum class GlobalAction(val device: Boolean = false) {
    BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS,
    DISMISS_SHADE(true), ALL_APPS(true), SPLIT_SCREEN(true), LOCK_SCREEN(true), HEADSET_HOOK(true),
}

/** Touch injection (`dispatchGesture`). Coordinates are display pixels. Each call returns whether the OS completed the gesture. */
interface Gestures {
    suspend fun tap(x: Int, y: Int): Boolean
    suspend fun doubleTap(x: Int, y: Int): Boolean
    suspend fun press(x: Int, y: Int, ms: Int): Boolean
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int): Boolean

    /**
     * One gesture of two strokes (docs/PHONE-COVERAGE-SPEC.md 5.8): two fingers on a horizontal line through ([cx], [cy]), [fromRadius] pixels either side
     * of the point at the start and [toRadius] at the end, over [ms]. False when the phone's own limits (`getMaxStrokeCount`, `getMaxGestureDuration`) do not
     * allow it. The default refuses, so a seam written before it exists cannot be asked.
     */
    suspend fun pinch(cx: Int, cy: Int, fromRadius: Int, toRadius: Int, ms: Int): Boolean = false

    /** Ends a gesture in flight as soon as the OS allows. Called by [Hands.stop][dev.updraft.core.driver.Hands.stop]. */
    fun cancel()
}

interface GlobalActions {
    fun perform(action: GlobalAction): Boolean
}

/** Starts the launch activity of a package that the caller already checked. The package comes from the registry, never from the model. */
interface AppLauncher {
    fun launch(pkg: String): Boolean
}

/**
 * What the input method is connected to right now (`EditorInfo` of the current input connection): the package that owns the editor and
 * its input type. The OS vouches for the package; the input type is the app's own word about its field.
 */
class EditorTarget(val pkg: String?, val inputType: Int, val password: Boolean = false)

/** The input-method route (API 33): text into the focused field and the keys a node action cannot press. [available] is false below API 33. */
interface KeyInput {
    val available: Boolean

    /** The editor the three calls below would write to, or null when there is none or the OS will not say. Asked right before each use. */
    fun target(): EditorTarget?
    fun commitText(text: String): Boolean
    fun key(key: String): Boolean
    fun editorEnter(): Boolean
}

/** What a device action came to: [text] is a plain answer the person may read ("this device has a fixed volume"), never text from outside. */
class DeviceResult(val ok: Boolean, val text: String = "") {
    companion object {
        fun done(text: String = "") = DeviceResult(true, text)
        fun said(text: String) = DeviceResult(false, text)
    }
}

/**
 * The device seam (docs/PHONE-COVERAGE-SPEC.md 5.4): the closed catalogue of [dev.updraft.core.device.DeviceCall] and nothing else. Every method
 * is one documented call on the OS. Only [AccessibilityHands] calls the methods that act, after the gate and the token; [callState] only reads
 * the audio mode (never the call log or a number: C-10).
 */
interface DeviceActions {
    fun volume(stream: dev.updraft.core.device.AudioStream, change: dev.updraft.core.device.VolumeChange): DeviceResult
    fun mediaKey(key: dev.updraft.core.device.MediaKey): DeviceResult
    fun torch(on: Boolean): DeviceResult
    fun callState(): dev.updraft.core.device.CallState

    /**
     * Who would handle [call] now (`PackageManager.resolveActivity` with `MATCH_DEFAULT_ONLY`): the package and whether it is the system chooser, or
     * null when no app can. Pure reading; nothing starts. Asked by the gate (to refuse a protected package) and again by the hands (the answer must
     * still be the one the gate judged).
     */
    fun resolve(call: dev.updraft.core.device.LaunchCall): HandOffTarget?

    /** Starts [call]'s fixed template (`startActivity`, `FLAG_ACTIVITY_NEW_TASK` and nothing else), only if it still resolves to [expected]. */
    fun start(call: dev.updraft.core.device.LaunchCall, expected: HandOffTarget): DeviceResult
}

/** The package that would handle a hand-off, and whether it is the system chooser (then the person picks, with a finger). */
data class HandOffTarget(val pkg: String, val chooser: Boolean = false)

/** The seams of an executor that do nothing and say so. A surface built without device actions refuses them here too. */
object NoDeviceActions : DeviceActions {
    private val NO = DeviceResult.said("this phone does not do that here")
    override fun volume(stream: dev.updraft.core.device.AudioStream, change: dev.updraft.core.device.VolumeChange) = NO
    override fun mediaKey(key: dev.updraft.core.device.MediaKey) = NO
    override fun torch(on: Boolean) = NO
    override fun callState() = dev.updraft.core.device.CallState.NONE
    override fun resolve(call: dev.updraft.core.device.LaunchCall): HandOffTarget? = null
    override fun start(call: dev.updraft.core.device.LaunchCall, expected: HandOffTarget) = NO
}

/** The five seams an executor needs from the OS. The Android implementations live in `ActionExecutor.kt` and `DeviceActuators.kt` of the app. */
class Actuators(
    val gestures: Gestures,
    val globals: GlobalActions,
    val launcher: AppLauncher,
    val keys: KeyInput,
    val device: DeviceActions = NoDeviceActions,
    /** The apps that were in front earlier in this service's listening session (`device previous`). It lives with the actuators, which the service builds once and keeps. */
    val history: dev.updraft.core.device.FrontHistory = dev.updraft.core.device.FrontHistory(),
)
