package dev.updraft.core.act

import dev.updraft.core.agent.signature
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.EditOp
import dev.updraft.core.commands.ZoomDir
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.Verb
import dev.updraft.core.device.CallAction
import dev.updraft.core.device.CallOp
import dev.updraft.core.device.CallState
import dev.updraft.core.device.DeviceCall
import dev.updraft.core.device.FrontHistory
import dev.updraft.core.device.HandOff
import dev.updraft.core.device.LaunchCall
import dev.updraft.core.device.SystemCall
import dev.updraft.core.driver.ActionResult
import dev.updraft.core.driver.ExecResult
import dev.updraft.core.driver.GatedAction
import dev.updraft.core.driver.GateToken
import dev.updraft.core.driver.HandCap
import dev.updraft.core.driver.Hands
import dev.updraft.core.policy.AppRef
import dev.updraft.core.policy.HOME
import dev.updraft.core.screen.ReaderSnapshot
import dev.updraft.core.screen.Rect
import dev.updraft.core.screen.ScreenReader
import dev.updraft.core.screen.ScreenState
import dev.updraft.core.screen.UiWindows
import dev.updraft.core.screen.Unread
import dev.updraft.core.screen.NodeLabeller
import dev.updraft.core.text.jsString
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.text.isTruthy
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException

/**
 * The hands of the Android driver (`ActionExecutor` of docs/NATIVE-APPS-SPEC.md 3.1 and 4.4; the `AccessibilityHands` of the driver table).
 * It never decides: the gate, `deviceGate` and the person decided before. What it does, for one [GatedAction] and nothing else:
 *
 *  1. Refuses while a confirmation is pending ([pending], A5: the call throws) and while the phone is locked or off (A7).
 *  2. Verifies, immediately before acting, against a table read again on this call (A2, 6.6 rule 3): the token's deadline and policy
 *     revision, the package and the window in front, the row's signature and bounds, the front app, that the node is still there
 *     (`refresh`), that nothing secure is typed into. Any mismatch: nothing happens and the answer is "the screen changed".
 *  3. Prefers a node action; a gesture only as the fallback or when the command is a point. Every gesture is hit-tested against the live
 *     windows first (6.6 rule 5) and may not start, pass or end in a protected surface, a secure window, another window or a covered row.
 *  4. Takes the model's words as data: `open` takes a label and the registry decides the package; there is no key that locks, powers off
 *     or takes a screenshot.
 *
 * The only code that calls the seams of [Actuators] and [ActableNode.perform] outside tests (a source scan checks it).
 */
class AccessibilityHands(
    private val reader: ScreenReader,
    private val windows: UiWindows,
    private val world: () -> DeviceWorld?,
    private val state: ScreenState,
    private val policyRev: () -> Long?,
    private val actuators: Actuators,
    private val book: ResolutionBook,
    private val pending: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val inkWindows: () -> Set<Int> = { emptySet() },
    /** The apps that were in front earlier in this listening session (`device previous`). */
    private val history: FrontHistory = FrontHistory(),
) : Hands {
    override val capabilities: Set<HandCap> = setOf(HandCap.TAP, HandCap.TEXT, HandCap.KEYS, HandCap.SCROLL, HandCap.GLOBAL, HandCap.LAUNCH, HandCap.DEVICE)

    private val epoch = AtomicInteger()

    /** Takes effect at once: the gesture in flight is cancelled and every step after it checks the epoch (A9, 100 ms). */
    override fun stop() {
        epoch.incrementAndGet()
        actuators.gestures.cancel()
    }

    /**
     * The one move that needs no token: the containment retreat (6.6 rule 6) after a run entered an app it may not. It goes to the launcher
     * and does nothing else; it is not reachable from a command.
     */
    fun containHome(): Boolean {
        if (!state.awake || state.locked) return false
        return actuators.globals.perform(GlobalAction.HOME)
    }

    override suspend fun perform(action: GatedAction): ActionResult {
        if (pending()) throw IllegalStateException("A confirmation is pending: nothing can be dispatched")
        val cmd = action.command
        val token = action.token
        val mine = epoch.get()
        if (!state.awake || state.locked) return fail("the phone is locked or off")
        if (token.expired(clock())) return fail(CHANGED)
        val rev = policyRev() ?: return fail(CHANGED)
        if (token.policyRev != rev) return fail(CHANGED)
        val res = book.take(cmd) ?: return fail(CHANGED)
        val w = world() ?: return fail(CHANGED)
        if (cmd.verb == Verb.DEVICE) return device(cmd, token, w, mine, res)
        val live = verify(cmd, token, res, w)
        if (live is Live.No) return fail(live.why)
        live as Live.Ok
        if (epoch.get() != mine) return fail(STOPPED)
        return try {
            run(cmd, live, w, mine)
        } catch (e: CancellationException) {
            throw e
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // the check right before acting (A2)
    // ---------------------------------------------------------------------------------------------------------------

    private sealed interface Live {
        class No(val why: String) : Live

        class Ok(
            val snap: ReaderSnapshot,
            val el: Element?,
            val node: ActableNode?,
            val focused: Element?,
            val focusedNode: ActableNode?,
        ) : Live
    }

    private fun verify(cmd: Command, token: GateToken, res: Resolution, w: DeviceWorld): Live {
        val snap = reader.read()
        val pkg = snap.pkg
        if (pkg == null || pkg != res.pkg || snap.windowId != res.windowId) return Live.No(CHANGED)
        val homeKey = cmd.verb == Verb.PRESS && cmd.args.key == "home" && cmd.args.element == null
        // A screen that was not parsed (a protected surface, a system prompt, an app that is off): nothing but the way home. A key or a
        // text for "the focused field" names no row, so nothing else here would stop it from landing on what nobody looked at.
        if (snap.unread != null && !homeKey) {
            return Live.No(
                when (snap.unread) {
                    Unread.PROTECTED -> "that is a protected screen"
                    Unread.NOT_PERMITTED -> "that app is not permitted"
                    else -> CHANGED
                },
            )
        }
        val app = snap.screen.appId
        if (app.isEmpty() || app != token.app || app != res.appId) return Live.No(CHANGED)
        if (w.isProtected(pkg)) return Live.No("that is a protected screen")
        if (app != HOME && !w.permitted(pkg) && !homeKey) return Live.No("that app is not permitted")
        val el = Targets.resolve(reader, snap, cmd)
        val wanted = cmd.args.element != null || cmd.args.target != null
        if (wanted && el == null) return Live.No(CHANGED)
        if (signature(el) != token.signature || Targets.full(el) != res.targetFull) return Live.No(CHANGED)
        if (el != null && !sameRect(res.rect, Targets.rectOf(el))) return Live.No(CHANGED)
        val focused = reader.focusedIn(snap)
        if (cmd.verb == Verb.TYPE || cmd.verb == Verb.PRESS || cmd.verb == Verb.EDIT) {
            if (Targets.full(focused) != res.focusedFull || !sameRect(res.focusedRect, Targets.rectOf(focused))) return Live.No(CHANGED)
        }
        var node: ActableNode? = null
        if (el != null) {
            val n = snap.node(el.id)
            if (n !is ActableNode) return Live.No("this driver cannot act on that node")
            if (!n.refresh()) return Live.No(CHANGED)
            // The node must be in the window the row was resolved in: the active window, or the pop-up of the same app that held the row (5.7).
            if (n.pkg != pkg || n.windowId != (res.rowWindowId ?: res.windowId)) return Live.No(CHANGED)
            node = n
        }
        var focusedNode: ActableNode? = null
        if (focused != null) {
            val n = snap.node(focused.id)
            if (n is ActableNode && n.refresh() && n.pkg == pkg && n.windowId == res.windowId) focusedNode = n
        }
        if (cmd.verb == Verb.TYPE) {
            val field = if (cmd.args.element != null) el else focused
            if (snap.screen.credential || field.secureField()) return Live.No(SECURE)
        }
        // Editing text is typing by another road: never on a credential screen, never in a secure field (5.7).
        if (cmd.verb == Verb.EDIT && (snap.screen.credential || focused.secureField())) return Live.No(SECURE)
        return Live.Ok(snap, el, node, focused, focusedNode)
    }

    /**
     * A device action touches nothing on the screen in front, so the checks about that screen (its window, its rows) do not apply to it; everything
     * else does: the phone is awake and unlocked, no confirmation is pending, the token is alive and made under the policy of now (a changed device
     * switch makes a new revision), the switch of the group is on in the world of now, and the person's own words wrote the line (the token's verdict
     * was issued by the loop for the person only: the gate refuses the model and a file). A hand-off, a system action and "answer" also look at the
     * screen once more (G5) and a hand-off or clock action must still resolve to the package the gate judged. Then exactly one call on a seam.
     */
    private fun device(cmd: Command, token: GateToken, w: DeviceWorld, mine: Int, res: Resolution): ExecResult {
        val call = cmd.args.device ?: return fail(BAD)
        if (!w.permissions.controls.has(call.cap)) return fail(DEVICE_OFF)
        if (token.verb != Verb.DEVICE.word) return fail(CHANGED)
        if (needsReadableScreen(call)) screenRefusal()?.let { return fail(it) }
        if (epoch.get() != mine) return fail(STOPPED)
        return when (call) {
            is DeviceCall.Volume -> actuators.device.volume(call.stream, call.change).toExec()
            is DeviceCall.Media -> actuators.device.mediaKey(call.key).toExec()
            is DeviceCall.Torch -> actuators.device.torch(call.on).toExec()
            is LaunchCall -> intent(call, res, w)
            is SystemCall -> system(call, w)
            is CallAction -> callAction(call)
        }
    }

    private fun DeviceResult.toExec() = ExecResult(ok, text)

    private fun needsReadableScreen(call: DeviceCall): Boolean =
        call is HandOff || (call is SystemCall && call != SystemCall.Lock) || (call is CallAction && call.op == CallOp.ANSWER)

    /** G5 once more, at the hands: nothing is opened from a protected surface, a credential screen or a window nobody could read. */
    private fun screenRefusal(): String? {
        val snap = reader.read()
        return when {
            snap.unread == Unread.PROTECTED -> "that is a protected screen"
            snap.unread == Unread.ASLEEP || snap.unread == Unread.NO_WINDOW || snap.unread == Unread.NO_WORLD -> CHANGED
            snap.screen.credential -> SECURE
            else -> null
        }
    }

    /** A hand-off or a clock action: the one `start` call, only to the package the gate judged (5.3 rules 2 and 3, 5.4). */
    private fun intent(call: LaunchCall, res: Resolution, w: DeviceWorld): ExecResult {
        val target = actuators.device.resolve(call) ?: return fail("no app on this phone can do that")
        if (!target.chooser && w.isProtected(target.pkg)) return fail("that is a protected screen")
        if (res.targetFull != handOffKey(target)) return fail(CHANGED)
        val r = actuators.device.start(call, target)
        return ExecResult(r.ok, r.text, if (r.ok) target.pkg else null)
    }

    private fun system(call: SystemCall, w: DeviceWorld): ExecResult {
        val said = "this phone did not accept that"
        fun global(a: GlobalAction) = if (actuators.globals.perform(a)) ok() else fail(said)
        return when (call) {
            SystemCall.ShadeClose -> global(GlobalAction.DISMISS_SHADE)
            SystemCall.AllApps -> global(GlobalAction.ALL_APPS)
            SystemCall.Split -> global(GlobalAction.SPLIT_SCREEN)
            SystemCall.Lock -> global(GlobalAction.LOCK_SCREEN)
            SystemCall.Previous -> {
                val back = history.previous(reader.frontApp().id) ?: return fail("I do not know which app was before")
                launch(back, w)
            }
        }
    }

    /**
     * Answer and hang up are the headset-hook key, which also starts and stops media. The audio mode decides whether it is sent at all: "answer" only
     * while the phone rings, "hang up" only in a call, so neither can start the music or answer a second call.
     */
    private fun callAction(call: CallAction): ExecResult {
        val state = actuators.device.callState()
        val wanted = if (call.op == CallOp.ANSWER) CallState.RINGING else CallState.IN_CALL
        if (state != wanted) return fail(if (call.op == CallOp.ANSWER) "no call is ringing" else "there is no call to end")
        return if (actuators.globals.perform(GlobalAction.HEADSET_HOOK)) ok() else fail("this phone did not accept that")
    }

    private fun Element?.secureField(): Boolean = this != null && (json["secure"].isTruthy() || role == "password")

    private fun sameRect(a: Rect?, b: Rect?): Boolean = a == null || b == null || near(a, b)

    private fun near(a: Rect, b: Rect): Boolean =
        Math.abs(a.left - b.left) <= SLOP && Math.abs(a.top - b.top) <= SLOP && Math.abs(a.right - b.right) <= SLOP && Math.abs(a.bottom - b.bottom) <= SLOP

    // ---------------------------------------------------------------------------------------------------------------
    // the verbs
    // ---------------------------------------------------------------------------------------------------------------

    private suspend fun run(cmd: Command, live: Live.Ok, w: DeviceWorld, mine: Int): ExecResult {
        val a = cmd.args
        val pt = if (a.element == null && a.target == null && a.x != null && a.y != null) a.x to a.y else null
        // The launcher is reachable, but only through what its table keeps: the icons of apps that are on. A tap at a point with no such icon
        // could land on a widget or an app that is off, and a drag moves icons or widgets: neither is offered there (6.2).
        if (live.snap.screen.appId == HOME) {
            if (pt != null && live.el == null && (cmd.verb == Verb.TAP || cmd.verb == Verb.DOUBLE || cmd.verb == Verb.LONG)) return fail("nothing to tap there on the home screen")
            if (cmd.verb == Verb.DRAG || cmd.verb == Verb.LONG || cmd.verb == Verb.FOCUS) return fail("that is not available on the home screen")
            // An icon is known by its label only, and anything on a launcher can carry that label (a widget of another app, a folder, a
            // shortcut). So the icon itself is never touched: the app the gate judged (`opens`) is started through the registry instead.
            if (cmd.verb == Verb.TAP || cmd.verb == Verb.DOUBLE || (cmd.verb == Verb.PRESS && a.element != null)) {
                val opens = live.el?.json?.get("opens").jsString()
                if (opens.isNullOrEmpty()) return fail("nothing to tap there on the home screen")
                return launch(opens, w)
            }
        }
        return when (cmd.verb) {
            Verb.TAP -> if (pt != null) pointGesture(live, w, pt.first, pt.second, mine) { x, y -> actuators.gestures.tap(x, y) } else click(live, w, mine, doubleTap = false)
            Verb.DOUBLE -> if (pt != null) pointGesture(live, w, pt.first, pt.second, mine) { x, y -> actuators.gestures.doubleTap(x, y) } else click(live, w, mine, doubleTap = true)
            Verb.LONG -> longPress(live, w, pt, mine)
            Verb.DRAG -> drag(live, w, a.x ?: return fail(BAD), a.y ?: return fail(BAD), a.x2 ?: return fail(BAD), a.y2 ?: return fail(BAD), mine)
            Verb.SCROLL -> scroll(live, w, a.x ?: return fail(BAD), a.y ?: return fail(BAD), a.dx ?: 0.0, a.dy ?: 0.0, mine)
            Verb.TYPE -> type(live, a.text ?: "", mine)
            Verb.PRESS -> if (a.element != null) click(live, w, mine, doubleTap = false) else press(live, a.key ?: "", mine)
            Verb.FOCUS -> focus(live)
            Verb.OPEN -> open(a.name ?: "", w)
            Verb.EDIT -> edit(live, a.edit ?: return fail(BAD), w, mine)
            Verb.ZOOM -> zoom(live, w, a.zoom ?: return fail(BAD), a.x, a.y, mine)
            Verb.SET -> setValue(live, a.value ?: return fail(BAD), mine)
            else -> fail("that is not an action")
        }
    }

    private fun covered(el: Element?): Boolean = el != null && el.json["covered"].isTruthy()

    private fun disabled(el: Element?): Boolean = el != null && el.json["disabled"].isTruthy()

    private suspend fun click(live: Live.Ok, w: DeviceWorld, mine: Int, doubleTap: Boolean): ExecResult {
        val el = live.el ?: return fail("there is nothing to tap")
        if (covered(el)) return fail(OBSCURED)
        if (disabled(el)) return fail("that control is disabled")
        val node = live.node ?: return fail(CHANGED)
        if (!doubleTap) {
            val target = node.selfOrAncestor(Ancestor.CLICKABLE)
            if (target != null && target.perform(NodeAction.CLICK)) return ok()
        }
        // The fallback: a tap at the middle of the node, hit-tested like any gesture.
        val cx = (el.x ?: 0.0) + (el.w ?: 0.0) / 2
        val cy = (el.y ?: 0.0) + (el.h ?: 0.0) / 2
        return pointGesture(live, w, cx, cy, mine, checkRow = false) { x, y -> if (doubleTap) actuators.gestures.doubleTap(x, y) else actuators.gestures.tap(x, y) }
    }

    private suspend fun longPress(live: Live.Ok, w: DeviceWorld, pt: Pair<Double, Double>?, mine: Int): ExecResult {
        val el = live.el
        val node = live.node
        if (pt != null) return pointGesture(live, w, pt.first, pt.second, mine) { x, y -> actuators.gestures.press(x, y, LONG_MS) }
        if (el == null || node == null) return fail("there is nothing to press")
        if (covered(el)) return fail(OBSCURED)
        if (disabled(el)) return fail("that control is disabled")
        val target = node.selfOrAncestor(Ancestor.LONG_CLICKABLE)
        if (target != null && target.perform(NodeAction.LONG_CLICK)) return ok()
        val cx = (el.x ?: 0.0) + (el.w ?: 0.0) / 2
        val cy = (el.y ?: 0.0) + (el.h ?: 0.0) / 2
        return pointGesture(live, w, cx, cy, mine, checkRow = false) { x, y -> actuators.gestures.press(x, y, LONG_MS) }
    }

    private fun display(): Rect = windows.displaySize().let { (w, h) -> Rect(0, 0, w, h) }

    private suspend fun pointGesture(
        live: Live.Ok, w: DeviceWorld, x: Double, y: Double, mine: Int, checkRow: Boolean = true, act: suspend (Int, Int) -> Boolean,
    ): ExecResult {
        val xi = Math.round(x).toInt()
        val yi = Math.round(y).toInt()
        if (checkRow && covered(live.el)) return fail(OBSCURED)
        landing(live, w, listOf(xi to yi))?.let { return fail(it) }
        if (epoch.get() != mine) return fail(STOPPED)
        return if (act(xi, yi)) ok() else fail("the gesture did not complete")
    }

    /** Null when the points may be touched, else the reason. Reads the window list now. */
    private fun landing(live: Live.Ok, w: DeviceWorld, pts: List<Pair<Int, Int>>): String? =
        when (val r = HitTest.check(pts, windows.windows(), live.snap.windowId, display(), w, inkWindows())) {
            Landing.Ok -> null
            is Landing.Refused -> when (r.why) {
                "outside" -> "that point is outside the screen"
                "secure" -> SECURE
                "protected" -> "that is a protected screen"
                else -> OBSCURED
            }
        }

    private suspend fun drag(live: Live.Ok, w: DeviceWorld, x1: Double, y1: Double, x2: Double, y2: Double, mine: Int): ExecResult {
        val a = Math.round(x1).toInt()
        val b = Math.round(y1).toInt()
        val c = Math.round(x2).toInt()
        val d = Math.round(y2).toInt()
        landing(live, w, HitTest.points(a, b, c, d))?.let { return fail(it) }
        if (epoch.get() != mine) return fail(STOPPED)
        return if (actuators.gestures.swipe(a, b, c, d, SWIPE_MS)) ok() else fail("the gesture did not complete")
    }

    private suspend fun scroll(live: Live.Ok, w: DeviceWorld, x: Double, y: Double, dx: Double, dy: Double, mine: Int): ExecResult {
        if (dx == 0.0 && dy == 0.0) return fail("nothing to scroll")
        // A scrollable row under the point: a node action reaches it without any touch.
        val under = live.snap.screen.elements.filter { it.json["scrollable"].isTruthy() && Targets.contains(it, x, y) }
            .minByOrNull { (it.w ?: 0.0) * (it.h ?: 0.0) }
        val node = under?.let { live.snap.node(it.id) as? ActableNode }?.selfOrAncestor(Ancestor.SCROLLABLE)
        if (node != null && node.refresh()) {
            val action = if (Math.abs(dy) >= Math.abs(dx)) (if (dy > 0) NodeAction.SCROLL_DOWN else NodeAction.SCROLL_UP) else (if (dx > 0) NodeAction.SCROLL_RIGHT else NodeAction.SCROLL_LEFT)
            if (node.perform(action)) return ok()
        }
        val disp = display()
        val sx = Math.round(x).toInt().coerceIn(0, disp.right - 1)
        val sy = Math.round(y).toInt().coerceIn(0, disp.bottom - 1)
        val ex = Math.round(x - dx).toInt().coerceIn(0, disp.right - 1)
        val ey = Math.round(y - dy).toInt().coerceIn(0, disp.bottom - 1)
        if (sx == ex && sy == ey) return fail("nothing to scroll")
        landing(live, w, HitTest.points(sx, sy, ex, ey))?.let { return fail(it) }
        if (epoch.get() != mine) return fail(STOPPED)
        return if (actuators.gestures.swipe(sx, sy, ex, ey, SWIPE_MS)) ok() else fail("the gesture did not complete")
    }


    // ---------------------------------------------------------------------------------------------------------------
    // the verbs of the app in front (docs/PHONE-COVERAGE-SPEC.md 5.7 and 5.8)
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * `edit` on the focused field: the selection, the cursor, clearing and deleting, all by node actions and none through the clipboard (A8). The text is read
     * only for the two deletions, which need it, and only when the field's value may be read: not a password and not in an app whose `read` is off.
     */
    private fun edit(live: Live.Ok, op: EditOp, w: DeviceWorld, mine: Int): ExecResult {
        if (live.snap.screen.appId == HOME) return fail(NO_FIELD_HOME)
        val el = live.focused
        val node = live.focusedNode
        if (node == null || el == null || el.role != "textfield") return fail("no text field is focused")
        if (disabled(el)) return fail("that field is disabled")
        if (live.snap.screen.credential || el.secureField() || node.flags.password) return fail(SECURE)
        if (epoch.get() != mine) return fail(STOPPED)
        val length = if (node.flags.showingHint) 0 else node.text.orEmpty().length
        fun did(ok: Boolean) = if (ok) ok() else fail("the field did not take that")
        return when (op) {
            EditOp.SelectAll -> did(node.perform(NodeAction.SET_SELECTION, "0:$length"))
            EditOp.SelectNone -> did(node.perform(NodeAction.SET_SELECTION, null))
            EditOp.CursorStart -> did(node.perform(NodeAction.SET_SELECTION, "0:0"))
            EditOp.CursorEnd -> did(node.perform(NodeAction.SET_SELECTION, "$length:$length"))
            is EditOp.Cursor -> did(node.perform(NodeAction.MOVE_GRANULARITY, "${if (op.right) "next" else "previous"}:${op.unit.word}"))
            EditOp.Clear -> did(node.perform(NodeAction.SET_TEXT, ""))
            EditOp.DeleteWord, is EditOp.DeleteLast -> {
                val app = live.snap.screen.appId
                if (!w.canRead(app)) return fail("reading is off for this app, so Updraft cannot see what to delete")
                val text = if (node.flags.showingHint) "" else node.text.orEmpty()
                val next = when (op) {
                    EditOp.DeleteWord -> EditText.deleteWord(text)
                    is EditOp.DeleteLast -> if (op.chars != null) EditText.deleteChars(text, op.chars) ?: return fail("there is less text than that") else EditText.deleteLastSentence(text)
                }
                did(node.perform(NodeAction.SET_TEXT, next))
            }
        }
    }

    /**
     * `zoom`: one gesture of two strokes around a point (the middle of the window in front unless the line names one), moving apart for in and together for
     * out. The hit test of 6.6 rule 5 runs on both paths at start, middle and end, so a foreign window or a protected surface under either finger refuses it.
     */
    private suspend fun zoom(live: Live.Ok, w: DeviceWorld, dir: ZoomDir, x: Double?, y: Double?, mine: Int): ExecResult {
        if (live.snap.screen.appId == HOME) return fail("that is not available on the home screen")
        val disp = display()
        val win = windows.windows().firstOrNull { it.id == live.snap.windowId }?.bounds?.clip(disp)?.takeIf { !it.isEmpty } ?: disp
        val cx = x?.let { Math.round(it).toInt() } ?: win.centerX
        val cy = y?.let { Math.round(it).toInt() } ?: win.centerY
        val room = minOf(cx - win.left, win.right - 1 - cx, win.width / 2)
        val small = maxOf(MIN_PINCH_PX, minOf(win.width, win.height) / 14)
        val large = minOf(room, maxOf(small * 3, minOf(win.width, win.height) / 3))
        if (room <= 0 || large <= small) return fail("there is not enough room to zoom there")
        val from = if (dir == ZoomDir.IN) small else large
        val to = if (dir == ZoomDir.IN) large else small
        val pts = HitTest.points(cx - from, cy, cx - to, cy) + HitTest.points(cx + from, cy, cx + to, cy)
        landing(live, w, pts)?.let { return fail(it) }
        if (epoch.get() != mine) return fail(STOPPED)
        return if (actuators.gestures.pinch(cx, cy, from, to, PINCH_MS)) ok() else fail("the gesture did not complete")
    }

    /** `set`: a slider to a percentage of its own range (`ACTION_SET_PROGRESS`). Only a row of role slider; the row's checks were made by [verify]. */
    private fun setValue(live: Live.Ok, percent: Int, mine: Int): ExecResult {
        val el = live.el ?: return fail("there is nothing to set")
        val node = live.node ?: return fail(CHANGED)
        if (el.role != "slider") return fail("that is not a slider")
        if (covered(el)) return fail(OBSCURED)
        if (disabled(el)) return fail("that control is disabled")
        val range = node.rangeInfo ?: return fail("that slider has no range")
        if (!(range.max > range.min)) return fail("that slider has no range")
        if (epoch.get() != mine) return fail(STOPPED)
        val v = range.min + (range.max - range.min) * (percent.coerceIn(0, 100) / 100f)
        return if (node.perform(NodeAction.SET_PROGRESS, v.toString())) ok() else fail("the slider did not take that")
    }

    private fun type(live: Live.Ok, text: String, mine: Int): ExecResult {
        if (text.isEmpty()) return ok()
        if (live.snap.screen.appId == HOME) return fail(NO_FIELD_HOME)
        val explicit = live.el
        val node = if (explicit != null) live.node else live.focusedNode
        val el = explicit ?: live.focused
        val segments = text.split('\n')
        val field: ActableNode? = node
        if (field != null && el != null && el.role != "textfield") return fail("that is not a text field")
        if (el != null && disabled(el)) return fail("that field is disabled")
        for ((i, seg) in segments.withIndex()) {
            if (epoch.get() != mine) return fail(STOPPED)
            if (seg.isNotEmpty()) {
                val done = if (field != null) {
                    val cur = if (field.flags.showingHint || field.flags.password) "" else field.text.orEmpty()
                    field.perform(NodeAction.SET_TEXT, cur + seg) || (field.perform(NodeAction.FOCUS) && ime(live) { actuators.keys.commitText(seg) })
                } else {
                    imeRefusal(live)?.let { if (it == SECURE || it == CHANGED) return fail(it) }
                    ime(live) { actuators.keys.commitText(seg) }
                }
                if (!done) return fail(if (field == null) "no text field is focused" else "the field did not take the text")
            }
            if (i < segments.size - 1) {
                if (epoch.get() != mine) return fail(STOPPED)
                val entered = (field?.perform(NodeAction.IME_ENTER) == true) || ime(live) { actuators.keys.editorEnter() }
                if (!entered) return fail("the line break did not go through")
            }
        }
        return ok()
    }

    private fun press(live: Live.Ok, key: String, mine: Int): ExecResult {
        if (epoch.get() != mine) return fail(STOPPED)
        val global = when (key) {
            "back" -> GlobalAction.BACK
            "home" -> GlobalAction.HOME
            "recents" -> GlobalAction.RECENTS
            "notifications" -> GlobalAction.NOTIFICATIONS
            "quicksettings" -> GlobalAction.QUICK_SETTINGS
            else -> null
        }
        if (global != null) return if (actuators.globals.perform(global)) ok() else fail("the phone did not accept that")
        if ((key == "enter" || key in INPUT_KEYS) && live.snap.screen.appId == HOME) return fail(NO_FIELD_HOME)
        if (key == "enter") {
            val f = live.focusedNode
            if (f != null && f.perform(NodeAction.IME_ENTER)) return ok()
            imeRefusal(live)?.let { if (it == SECURE || it == CHANGED) return fail(it) }
            return if (ime(live) { actuators.keys.editorEnter() }) ok() else fail("nothing to press Enter in")
        }
        if (key in INPUT_KEYS) {
            // On a credential screen no key reaches the input method: space and backspace would edit a password (A4), and the rest is not worth the risk.
            if (live.snap.screen.credential) return fail(SECURE)
            if (!actuators.keys.available) return fail("pressing $key needs Android 13 or newer")
            imeRefusal(live)?.let { return fail(if (it == NO_IME) "no field took that key" else it) }
            return if (actuators.keys.key(key)) ok() else fail("no field took that key")
        }
        return fail("that key is not available")
    }

    private fun focus(live: Live.Ok): ExecResult {
        val el = live.el ?: return fail("there is nothing to focus")
        val node = live.node ?: return fail(CHANGED)
        if (covered(el)) return fail(OBSCURED)
        if (disabled(el)) return fail("that control is disabled")
        val focused = node.perform(NodeAction.FOCUS)
        val editable = el.role == "textfield"
        if (editable) {
            val clicked = node.selfOrAncestor(Ancestor.CLICKABLE)?.perform(NodeAction.CLICK) == true || node.perform(NodeAction.CLICK)
            return if (focused || clicked) ok() else fail("that did not take focus")
        }
        return if (focused) ok() else fail("that did not take focus")
    }

    private fun open(name: String, w: DeviceWorld): ExecResult {
        // The model gives a label. What it names is decided by the registry: a package name, an intent or a URL matches no label.
        return when (val ref = w.registry.resolveApp(name)) {
            null -> fail("no app with that name")
            AppRef.Home -> if (actuators.globals.perform(GlobalAction.HOME)) ok() else fail("the phone did not accept that")
            is AppRef.App -> launch(ref.id, w)
        }
    }

    /** Starts an app the registry knows and the person switched on. The package never comes from the model or from the screen's own words alone. */
    private fun launch(pkg: String, w: DeviceWorld): ExecResult {
        if (w.registry.app(pkg) == null || !w.permitted(pkg)) return fail("that app is not permitted")
        return if (actuators.launcher.launch(pkg)) ok() else fail("that app could not be opened")
    }

    /**
     * Whether the input method may be used now (4.4, A4). It writes into whatever holds the input connection, which is not a node this
     * call checked, so the editor itself is asked: it must belong to the package in front and must not be a password field. An editor
     * that cannot be asked about is not written to.
     */
    private fun imeRefusal(live: Live.Ok): String? {
        if (!actuators.keys.available) return NO_IME
        val t = actuators.keys.target() ?: return NO_IME
        if (t.pkg == null || t.pkg != live.snap.pkg) return CHANGED
        if (t.password || NodeLabeller.isPasswordInputType(t.inputType)) return SECURE
        if (live.snap.screen.credential) return SECURE
        return null
    }

    private fun ime(live: Live.Ok, act: () -> Boolean): Boolean = imeRefusal(live) == null && act()

    private fun ok() = ExecResult(true, "")

    private fun fail(why: String) = ExecResult(false, why)

    companion object {
        /** What the surface writes into a [Resolution] for a hand-off, and the hands compare again before starting it. */
        fun handOffKey(t: HandOffTarget?): String = if (t == null) "handoff:none" else "handoff:${t.pkg}:${t.chooser}"

        const val NO_FIELD_HOME = "there is no text field on the home screen"
        const val BAD = "that command is incomplete"
        const val DEVICE_OFF = "that switch is off in This phone"
        const val CHANGED = "the screen changed"
        const val OBSCURED = "something is covering that spot"
        const val SECURE = "that screen is secure"
        const val STOPPED = "stopped"
        private const val NO_IME = "no input method"
        const val SLOP = 4
        const val LONG_MS = 600
        const val SWIPE_MS = 250
        const val PINCH_MS = 300
        const val MIN_PINCH_PX = 40
        private val INPUT_KEYS = setOf("backspace", "tab", "escape", "space", "up", "down", "left", "right")
    }
}
