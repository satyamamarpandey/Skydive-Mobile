package dev.updraft.android.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.updraft.android.model.isolate
import dev.updraft.core.agent.Blocked
import dev.updraft.core.confirm.ButtonGuard
import dev.updraft.core.confirm.ConfirmView
import dev.updraft.core.confirm.ConfirmationController
import dev.updraft.core.confirm.Press
import dev.updraft.core.confirm.TouchSample
import dev.updraft.core.i18n.I18n

/*
 * The windows of docs/NATIVE-APPS-SPEC.md 4.5 and 6.4, as views. Text from the model or from another app is set only through
 * [plain] (an isolated plain string: no links, no spans, no movement method, not selectable; invariant I5). Nothing here reads the
 * screen of another app or acts on it.
 */

private val CARD = Color.rgb(0x1F, 0x24, 0x30)
private val PRIMARY = Color.rgb(0x3B, 0x82, 0xF6)
private val NEUTRAL = Color.rgb(0x47, 0x4E, 0x5E)
private val DANGER = Color.rgb(0xC6, 0x3B, 0x3B)
private val WARN = Color.rgb(0xFF, 0xD5, 0x4A)

internal fun TextView.plain(s: String): TextView {
    text = isolate(s)
    autoLinkMask = 0
    linksClickable = false
    movementMethod = null
    setTextIsSelectable(false)
    return this
}

private fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

private fun card(context: Context, rtl: Boolean): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
    setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
    background = GradientDrawable().apply { setColor(CARD); cornerRadius = context.dp(18).toFloat() }
    filterTouchesWhenObscured = true
}

private fun label(context: Context, s: String, size: Float = 15f, color: Int = Color.WHITE, bold: Boolean = false): TextView = TextView(context).apply {
    setTextColor(color)
    textSize = size
    if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    plain(s)
}

private fun style(b: Button, color: Int): Button = b.apply {
    setTextColor(Color.WHITE)
    isAllCaps = false
    background = GradientDrawable().apply { setColor(color); cornerRadius = context.dp(12).toFloat() }
    minHeight = context.dp(48)
    filterTouchesWhenObscured = true
}

/**
 * A button that answers only to touch events (6.4 rule 3). It sees every event first, with its flags, hands a [TouchSample] to [onEvent] (the
 * controller's guard decides) and consumes the event. It has no click listener, so a click that did not come as a touch (an accessibility
 * action, the keyboard) does nothing.
 */
@android.annotation.SuppressLint("ViewConstructor")
internal class TouchButton(context: Context, text: String, color: Int, private val onEvent: (TouchSample) -> Unit) : Button(context) {
    init { style(this, color); plain(text) }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        onEvent(TouchAdapter.sample(e))
        return true
    }
}

/** The confirmation pill (6.4): what will happen, why, who wrote it, the number to say, Cancel and Allow once. */
@android.annotation.SuppressLint("ViewConstructor")
class ConfirmPillView(context: Context, private val strings: I18n, private val controller: () -> ConfirmationController?) : LinearLayout(context) {
    private var allow: TouchButton? = null
    private var shownId = 0L

    init {
        orientation = VERTICAL
        filterTouchesWhenObscured = true
    }

    private fun t(key: String, vararg p: Pair<String, Any?>) = strings.t(key, mapOf(*p))

    fun bind(v: ConfirmView) {
        shownId = v.id
        removeAllViews()
        val c = card(context, strings.isRtl)
        c.addView(label(context, t("n.pill.title"), 13f, WARN, true))
        c.addView(label(context, v.what, 18f, Color.WHITE, true))
        v.typedText?.let {
            c.addView(label(context, t("n.pill.typed"), 13f, Color.LTGRAY))
            c.addView(ScrollView(context).apply { addView(label(context, it, 16f)); layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, context.dp(110)) })
        }
        v.preview?.let { c.addView(label(context, t("n.pill.preview"), 13f, Color.LTGRAY)); c.addView(label(context, it, 15f)) }
        v.draft?.let { c.addView(label(context, t("n.pill.draft"), 13f, Color.LTGRAY)); c.addView(label(context, it, 15f)) }
        c.addView(label(context, t("ui.confirm.because", "reason" to v.reason), 14f, Color.LTGRAY))
        if (v.modelWritten) c.addView(label(context, t("ui.confirm.origin"), 14f, WARN, true))
        c.addView(label(context, v.voiceNumber?.let { t("n.pill.voice", "number" to it) } ?: t("n.pill.touchOnly"), 14f, Color.LTGRAY))
        val row = LinearLayout(context).apply { orientation = HORIZONTAL }
        // Cancel comes first in reading order and is the one a screen reader lands on (6.4 rule 4); Allow is off until the arm delay is over.
        val cancel = TouchButton(context, t("ui.confirm.cancel"), NEUTRAL) { controller()?.cancelTouch(it) }
        val ok = TouchButton(context, t("ui.confirm.allow"), PRIMARY) { controller()?.allowTouch(it) }
        ok.isEnabled = false
        ok.alpha = 0.5f
        allow = ok
        row.addView(cancel, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).also { it.marginEnd = context.dp(8) })
        row.addView(ok, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        c.addView(row)
        addView(c, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).also { it.setMargins(context.dp(8), 0, context.dp(8), context.dp(8)) })
    }

    /** The arm delay of [id] is over. */
    fun armed(id: Long) {
        if (id != shownId) return
        allow?.apply { isEnabled = true; alpha = 1f }
    }

    internal val allowEnabled: Boolean get() = allow?.isEnabled == true
}

/** The status pill (4.5): the state in words, Stop, and Resume when a touch paused the run. */
@android.annotation.SuppressLint("ViewConstructor")
class StatusPillView(context: Context, private val strings: I18n, private val onStop: () -> Unit, private val onResume: () -> Unit, private val onMic: () -> Unit = {}) : LinearLayout(context) {
    private val state = label(context, "", 14f)
    private val stop: Button = style(Button(context), DANGER).also { it.plain(strings.t("n.status.stop")); it.setOnClickListener { onStop() } }
    private val resumeGuard = ButtonGuard()
    private val resume = TouchButton(context, strings.t("n.status.resume"), PRIMARY) { if (resumeGuard.on(it) == Press.PRESSED) onResume() }
    private val micGuard = ButtonGuard()

    /** Only a real touch on the pill turns the microphone on (the guard drops obscured, synthetic and too-short touches), as for Resume and Allow. */
    private val mic = TouchButton(context, strings.t("n.status.mic"), NEUTRAL) { if (micGuard.on(it) == Press.PRESSED) onMic() }

    init {
        orientation = HORIZONTAL
        layoutDirection = if (strings.isRtl) LAYOUT_DIRECTION_RTL else LAYOUT_DIRECTION_LTR
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(context.dp(12), context.dp(6), context.dp(8), context.dp(6))
        background = GradientDrawable().apply { setColor(CARD); cornerRadius = context.dp(24).toFloat() }
        filterTouchesWhenObscured = true
        addView(state)
        addView(mic)
        addView(resume)
        addView(stop)
        resume.visibility = GONE
    }

    fun show(text: String, paused: Boolean) {
        state.plain(text)
        resume.visibility = if (paused) VISIBLE else GONE
    }
}

/** The Blocked card: one sentence, the way to the panel, and a way to close it. It grants nothing (D5, D6). */
@android.annotation.SuppressLint("ViewConstructor")
class BlockedCardView(context: Context, private val strings: I18n, private val onOpen: () -> Unit, private val onDismiss: () -> Unit) : LinearLayout(context) {
    init { orientation = VERTICAL }

    fun bind(b: Blocked) {
        removeAllViews()
        val c = card(context, strings.isRtl)
        c.addView(label(context, strings.t("ui.blocked.title"), 16f, WARN, true))
        c.addView(label(context, b.reason, 15f))
        val row = LinearLayout(context).apply { orientation = HORIZONTAL }
        row.addView(style(Button(context), NEUTRAL).also { it.plain(strings.t("n.blocked.dismiss")); it.setOnClickListener { onDismiss() } }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).also { it.marginEnd = context.dp(8) })
        row.addView(style(Button(context), PRIMARY).also { it.plain(strings.t("n.blocked.open")); it.setOnClickListener { onOpen() } }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        c.addView(row)
        addView(c, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).also { it.setMargins(context.dp(8), 0, context.dp(8), context.dp(8)) })
    }
}
