package dev.updraft.core.act

import dev.updraft.core.screen.UiNode

/**
 * What a node can be told to do (`AccessibilityNodeInfo.ACTION_*`). There is no action for the clipboard (paste, copy, cut) on purpose: on
 * Android the clipboard is never read and never written (invariant A8).
 */
enum class NodeAction { CLICK, LONG_CLICK, FOCUS, SET_TEXT, SCROLL_FORWARD, SCROLL_BACKWARD, SCROLL_UP, SCROLL_DOWN, SCROLL_LEFT, SCROLL_RIGHT, IME_ENTER }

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

/** Global actions the model's commands can reach. Lock screen, power dialog and screenshot are not here and so can never be asked for (4.4). */
enum class GlobalAction { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS }

/** Touch injection (`dispatchGesture`). Coordinates are display pixels. Each call returns whether the OS completed the gesture. */
interface Gestures {
    suspend fun tap(x: Int, y: Int): Boolean
    suspend fun doubleTap(x: Int, y: Int): Boolean
    suspend fun press(x: Int, y: Int, ms: Int): Boolean
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int): Boolean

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

/** The four seams an executor needs from the OS. The Android implementations live in `ActionExecutor.kt` of the app. */
class Actuators(val gestures: Gestures, val globals: GlobalActions, val launcher: AppLauncher, val keys: KeyInput)
