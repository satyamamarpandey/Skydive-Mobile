package dev.updraft.core.act

import dev.updraft.core.screen.UiNode
import java.util.concurrent.CopyOnWriteArrayList

/** One thing that reached the OS through a seam. The record the tests (and the containment fuzz) read. */
sealed interface Acted {
    data class OnNode(val node: UiNode, val action: NodeAction, val arg: String?) : Acted
    data class Tap(val x: Int, val y: Int) : Acted
    data class DoubleTap(val x: Int, val y: Int) : Acted
    data class Press(val x: Int, val y: Int, val ms: Int) : Acted
    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val ms: Int) : Acted

    /** A two-finger gesture: the fingers start [fromRadius] either side of the point and end [toRadius] from it (out is a zoom in). */
    data class Pinch(val cx: Int, val cy: Int, val fromRadius: Int, val toRadius: Int, val ms: Int) : Acted
    data class Global(val action: GlobalAction) : Acted
    data class Launch(val pkg: String) : Acted
    data class Key(val key: String) : Acted
    data class Commit(val text: String) : Acted
    data object Enter : Acted
    data class Device(val call: dev.updraft.core.device.DeviceCall) : Acted

    /** A hand-off that started: the call (id and slots) and the package it went to. */
    data class HandOff(val call: dev.updraft.core.device.HandOff, val pkg: String) : Acted
}

/** Everything the fakes were asked to do, in order. [listeners] see each entry after it is recorded (a replay uses it to change the screen). */
class ActionLog {
    val all: MutableList<Acted> = CopyOnWriteArrayList()
    val listeners: MutableList<(Acted) -> Unit> = CopyOnWriteArrayList()

    fun add(a: Acted) {
        all.add(a)
        for (l in listeners) l(a)
    }

    val size: Int get() = all.size
    fun clear() = all.clear()
}

/** Seams that only write down what they are asked to do (the `RecordingHands` of spec 11, one level lower). [result] decides what the "OS" answers. */
class RecordingActuators(
    val log: ActionLog = ActionLog(),
    var result: (Acted) -> Boolean = { true },
    var inputAvailable: Boolean = true,
    /** What the input method is connected to. Null (the default) is "nobody can say", and then the hands do not use it. */
    var editor: () -> EditorTarget? = { null },
) {
    /** What the phone's audio mode says (a test sets it to ring or to a call). */
    @Volatile var call: dev.updraft.core.device.CallState = dev.updraft.core.device.CallState.NONE

    /** Who handles an intent: a test sets it to nobody, to a protected package or to the chooser. The default is one ordinary package per catalogue row. */
    @Volatile var handler: (dev.updraft.core.device.LaunchCall) -> HandOffTarget? = { HandOffTarget("com.example.handler.${(it as? dev.updraft.core.device.HandOff)?.id ?: "clock"}") }

    var gestureDelayMs: Long = 0
    @Volatile var cancelled = 0

    val actuators: Actuators = Actuators(
        gestures = object : Gestures {
            private suspend fun rec(a: Acted): Boolean { log.add(a); if (gestureDelayMs > 0) kotlinx.coroutines.delay(gestureDelayMs); return result(a) }
            override suspend fun tap(x: Int, y: Int) = rec(Acted.Tap(x, y))
            override suspend fun doubleTap(x: Int, y: Int) = rec(Acted.DoubleTap(x, y))
            override suspend fun press(x: Int, y: Int, ms: Int) = rec(Acted.Press(x, y, ms))
            override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = rec(Acted.Swipe(x1, y1, x2, y2, ms))
            override suspend fun pinch(cx: Int, cy: Int, fromRadius: Int, toRadius: Int, ms: Int) = rec(Acted.Pinch(cx, cy, fromRadius, toRadius, ms))
            override fun cancel() { cancelled++ }
        },
        globals = object : GlobalActions {
            override fun perform(action: GlobalAction): Boolean { val a = Acted.Global(action); log.add(a); return result(a) }
        },
        launcher = object : AppLauncher {
            override fun launch(pkg: String): Boolean { val a = Acted.Launch(pkg); log.add(a); return result(a) }
        },
        keys = object : KeyInput {
            override val available: Boolean get() = inputAvailable
            override fun target(): EditorTarget? = editor()
            override fun commitText(text: String): Boolean { val a = Acted.Commit(text); log.add(a); return result(a) }
            override fun key(key: String): Boolean { val a = Acted.Key(key); log.add(a); return result(a) }
            override fun editorEnter(): Boolean { log.add(Acted.Enter); return result(Acted.Enter) }
        },
        device = object : DeviceActions {
            private fun rec(call: dev.updraft.core.device.DeviceCall): DeviceResult { val a = Acted.Device(call); log.add(a); return if (result(a)) DeviceResult.done() else DeviceResult.said("the phone did not accept that") }
            override fun volume(stream: dev.updraft.core.device.AudioStream, change: dev.updraft.core.device.VolumeChange) = rec(dev.updraft.core.device.DeviceCall.Volume(stream, change))
            override fun mediaKey(key: dev.updraft.core.device.MediaKey) = rec(dev.updraft.core.device.DeviceCall.Media(key))
            override fun torch(on: Boolean) = rec(dev.updraft.core.device.DeviceCall.Torch(on))
            override fun callState(): dev.updraft.core.device.CallState = call
            override fun resolve(call: dev.updraft.core.device.LaunchCall): HandOffTarget? = handler(call)
            override fun start(call: dev.updraft.core.device.LaunchCall, expected: HandOffTarget): DeviceResult {
                val a: Acted = if (call is dev.updraft.core.device.HandOff) Acted.HandOff(call, expected.pkg) else Acted.Device(call)
                log.add(a)
                return if (result(a)) DeviceResult.done() else DeviceResult.said("the phone did not accept that")
            }
        },
    )
}
