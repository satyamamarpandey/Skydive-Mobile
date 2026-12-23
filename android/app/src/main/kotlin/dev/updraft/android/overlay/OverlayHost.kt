package dev.updraft.android.overlay

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.FrameLayout
import dev.updraft.core.agent.Blocked
import dev.updraft.core.confirm.BlockedSink
import dev.updraft.core.confirm.CancelCause
import dev.updraft.core.confirm.ConfirmSink
import dev.updraft.core.confirm.ConfirmView
import dev.updraft.core.confirm.ConfirmationController
import dev.updraft.core.confirm.StatusSink
import dev.updraft.core.i18n.I18n
import dev.updraft.core.overlay.Badge
import dev.updraft.core.overlay.BadgeSink
import dev.updraft.core.overlay.InkFrame
import dev.updraft.core.overlay.InkSink
import dev.updraft.core.overlay.LabelSession

/** What the overlay needs from the service. The overlay holds no run, no agent and no way to start one: it can ask to stop or resume and nothing else. */
interface OverlayCallbacks {
    /** The Stop button. */
    fun stop()

    /** The Resume button of a run paused by touch (a real touch on Updraft's own pill, never automatic). */
    fun resume()

    /** The confirmation of the session that is running, or null. */
    fun confirmations(): ConfirmationController?

    /** A touch landed on one of Updraft's own windows. */
    fun ownTouch(timeMs: Long)

    /** `ACTION_OUTSIDE` reached the sentinel: a touch outside Updraft's windows. */
    fun outsideTouch(timeMs: Long)

    /** The microphone button of the status pill: a real touch on Updraft's own window (spec 4.8, A10). */
    fun mic()

    /** The Blocked card's way to the panel: opens the app's own screen. */
    fun openPanel()
}

/**
 * `OverlayHost` (docs/NATIVE-APPS-SPEC.md 3.2, 4.5): every window Updraft draws over other apps, all `TYPE_ACCESSIBILITY_OVERLAY` added from the
 * service context. The ink layer (full screen, not touchable) carries the pointer, the marks and the number badges; the status pill
 * (Stop, Resume) and the confirm pill and the Blocked card are touchable; a 1 x 1 sentinel hears `ACTION_OUTSIDE` for touch-to-pause.
 *
 * It is the [ConfirmSink], [InkSink], [BadgeSink], [BlockedSink] and [StatusSink] of the core. Every call may come from any thread and is
 * posted to the main thread. A window that cannot be added never leaves a confirmation hanging: a pill that cannot be shown cancels.
 * Windows exist only while there is something to show; with nothing running no window of Updraft is on the screen.
 */
class OverlayHost(
    private val service: AccessibilityService,
    private val strings: () -> I18n,
    private val callbacks: OverlayCallbacks,
    private val main: Handler = Handler(Looper.getMainLooper()),
    private val wm: WindowManager = service.getSystemService(WindowManager::class.java),
) : InkSink, ConfirmSink, BadgeSink, BlockedSink, StatusSink {
    private var ink: InkView? = null
    private var status: StatusPillView? = null
    private var confirm: ConfirmPillView? = null
    private var blocked: View? = null
    private var sentinel: View? = null
    private var caption: CaptionPillView? = null

    private val wrappers = HashMap<View, View>()
    @Volatile private var inkIds: Set<Int> = emptySet()
    private var lastFrame = InkFrame()
    private var statusText = ""
    private var paused = false

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun own(v: View): View = OwnTouchFrame(service, callbacks).also { it.addView(v) }

    private fun add(v: View, lp: WindowManager.LayoutParams): Boolean = try {
        val w = own(v)
        wm.addView(w, lp)
        wrappers[v] = w
        true
    } catch (_: RuntimeException) {
        false
    }

    private fun remove(v: View?) {
        if (v == null) return
        val w = wrappers.remove(v) ?: return
        try { wm.removeViewImmediate(w) } catch (_: RuntimeException) { /* already gone */ }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // ink layer and badges
    // ---------------------------------------------------------------------------------------------------------------

    /** Window ids of the ink layer: only windows of the accessibility-overlay type that carry its title; the core adds the package check. */
    fun inkWindowIds(): Set<Int> {
        if (ink == null && caption == null) return emptySet()
        val cached = inkIds
        if (cached.isNotEmpty()) return cached
        val found = try {
            // The caption takes no touch and is looked through like the ink layer, so a row under it is not taken for covered.
            service.windows.filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && (it.title?.toString() == OverlayWindows.INK_TITLE || it.title?.toString() == OverlayWindows.CAPTION_TITLE) }.map { it.id }.toSet()
        } catch (_: RuntimeException) {
            emptySet()
        }
        inkIds = found
        return found
    }

    /** The ink layer is hidden for the moment a screenshot of the whole display is taken (API 31 to 33, spec 4.12) and shown again after. */
    fun setInkVisible(visible: Boolean) = onMain {
        val v = if (visible) View.VISIBLE else View.INVISIBLE
        ink?.visibility = v
        caption?.visibility = v // the caption is looked through like the ink layer, so it is hidden for a picture too
    }

    override fun render(frame: InkFrame) {
        onMain {
            lastFrame = frame
            val idle = frame.marks.isEmpty() && frame.pointer == null && frame.badges.isEmpty()
            if (idle) { dropInk(); return@onMain }
            val v = ink ?: InkView(service).also { if (add(it, OverlayWindows.ink())) ink = it else return@onMain }
            v.render(frame)
        }
    }

    private fun dropInk() {
        remove(ink)
        ink = null
        inkIds = emptySet()
    }

    override fun showBadges(session: LabelSession) = showBadgeList(session.badges)

    override fun hideBadges() = showBadgeList(emptyList())

    private var badges: List<Badge> = emptyList()

    private fun showBadgeList(list: List<Badge>) {
        onMain {
            badges = list
            render(lastFrame.copy(badges = list))
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // status pill, sentinel
    // ---------------------------------------------------------------------------------------------------------------

    override fun state(state: String, label: String) {
        onMain {
            val s = strings()
            val words = label.ifEmpty { if (s.has("ui.status.$state")) s.t("ui.status.$state") else s.t("n.status.working") }
            statusText = words
            ensureStatus()
            status?.show(if (paused) s.t("n.status.paused") else words, paused)
        }
    }

    override fun paused(on: Boolean, reason: String) {
        onMain {
            paused = on
            ensureStatus()
            val s = strings()
            status?.show(if (on) s.t("n.status.paused") else statusText, on)
        }
    }

    override fun idle() {
        onMain {
            paused = false
            remove(status); status = null
            remove(sentinel); sentinel = null
            val f = lastFrame
            if (f.marks.isEmpty() && f.pointer == null && badges.isEmpty()) dropInk()
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // the sentinel has no click: it only hears ACTION_OUTSIDE
    private fun ensureStatus() {
        if (status == null) {
            val s = strings()
            val v = StatusPillView(service, s, { callbacks.stop() }, { callbacks.resume() }, { callbacks.mic() })
            if (add(v, OverlayWindows.status())) status = v
        }
        if (sentinel == null) {
            val v = View(service)
            v.setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    // The pills hear the same touch as their own; the core compares the two, so wait for both to have arrived.
                    val at = e.eventTime
                    main.postDelayed({ callbacks.outsideTouch(at) }, OUTSIDE_DELAY_MS)
                }
                false
            }
            if (add(v, OverlayWindows.sentinel())) sentinel = v
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // the live caption (docs/REALTIME-VOICE-SPEC.md 8)
    // ---------------------------------------------------------------------------------------------------------------

    /** Shows the caption of the sentence being spoken, or takes it away when [view] is null. Its window is added only while there is something to show. */
    fun showCaption(view: dev.updraft.core.voice.stream.CaptionView?, state: String, textShown: Boolean, note: String? = null) {
        onMain {
            if (view == null && note == null && (state == "OFF" || state == "LISTENING")) { dropCaption(); return@onMain }
            val v = caption ?: CaptionPillView(service, strings()).also { if (add(it, OverlayWindows.caption())) { caption = it; inkIds = emptySet() } else return@onMain }
            v.bind(view, state, textShown, note)
        }
    }

    private fun dropCaption() {
        remove(caption)
        caption = null
        inkIds = emptySet()
    }

    /** The haptic tick of a clause that was taken before the sentence ended. It needs a window of ours to be on the screen, and needs no permission. */
    fun haptic() {
        onMain { (caption ?: status)?.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK) }
    }

    internal val captionView: CaptionPillView? get() = caption

    // ---------------------------------------------------------------------------------------------------------------
    // the confirmation pill
    // ---------------------------------------------------------------------------------------------------------------

    override fun show(view: ConfirmView) {
        onMain {
            remove(confirm); confirm = null
            val p = ConfirmPillView(service, strings(), callbacks::confirmations)
            p.bind(view)
            if (add(p, OverlayWindows.confirm())) confirm = p else callbacks.confirmations()?.cancel(CancelCause.STOP)
        }
    }

    override fun armed(id: Long) {
        onMain { confirm?.armed(id) }
    }

    override fun hide(id: Long) {
        onMain { remove(confirm); confirm = null }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // the Blocked card
    // ---------------------------------------------------------------------------------------------------------------

    override fun show(blocked: Blocked) {
        onMain {
            remove(this.blocked); this.blocked = null
            val v = BlockedCardView(service, strings(), { hide(); callbacks.openPanel() }, { hide() })
            v.bind(blocked)
            if (add(v, OverlayWindows.blocked())) this.blocked = v
        }
    }

    override fun hide() {
        onMain { remove(blocked); blocked = null }
    }

    /** Takes every window away (the service is going away, or the agent was switched off). */
    fun removeAll() {
        onMain {
            for (v in listOf(confirm, blocked, status, sentinel, ink, caption)) remove(v)
            confirm = null; blocked = null; status = null; sentinel = null; ink = null; caption = null
            inkIds = emptySet()
            badges = emptyList()
            lastFrame = InkFrame()
        }
    }

    internal val windowCount: Int get() = wrappers.size

    private companion object {
        const val OUTSIDE_DELAY_MS = 60L
    }
}

/** Reports every touch on one of Updraft's own windows, so that the sentinel's `ACTION_OUTSIDE` for the same touch is not read as the person's touch elsewhere. */
@android.annotation.SuppressLint("ViewConstructor")
internal class OwnTouchFrame(context: android.content.Context, private val callbacks: OverlayCallbacks) : FrameLayout(context) {
    init { filterTouchesWhenObscured = false }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        callbacks.ownTouch(ev.eventTime)
        return super.dispatchTouchEvent(ev)
    }
}
