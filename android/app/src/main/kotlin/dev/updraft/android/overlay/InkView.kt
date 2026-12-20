package dev.updraft.android.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import dev.updraft.core.overlay.Ink
import dev.updraft.core.overlay.InkFrame

/**
 * The ink layer (spec 4.5): the companion pointer, the marks the agent draws and the number badges. It draws and nothing else: the window
 * is not touchable, the view takes no focus and has no listener. It always lays out left to right, because the coordinates it is given are
 * screen pixels (also in a right-to-left language). Text comes cut and plain from [InkFrame].
 */
class InkView(context: Context) : View(context) {
    private var frame = InkFrame()
    private val d = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d; color = ACCENT }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = ACCENT }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 14f * d; isFakeBoldText = true }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 13f * d; isFakeBoldText = true; textAlign = Paint.Align.CENTER }
    private val rect = RectF()
    private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = BADGE }

    init {
        layoutDirection = LAYOUT_DIRECTION_LTR
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        isClickable = false
    }

    fun render(next: InkFrame) {
        frame = next
        invalidate()
    }

    private fun tag(label: String, x: Float, y: Float, c: Canvas) {
        if (label.isEmpty()) return
        val w = text.measureText(label) + 12f * d
        rect.set(x, y - 22f * d, x + w, y + 4f * d)
        c.drawRoundRect(rect, 6f * d, 6f * d, fill)
        c.drawText(label, x + 6f * d, y - 4f * d, text)
    }

    override fun onDraw(c: Canvas) {
        for (m in frame.marks) when (m) {
            is Ink.Point -> { c.drawCircle(m.x.toFloat(), m.y.toFloat(), 10f * d, fill); tag(m.label, m.x.toFloat() + 14f * d, m.y.toFloat(), c) }
            is Ink.Box -> { rect.set(m.x.toFloat(), m.y.toFloat(), (m.x + m.w).toFloat(), (m.y + m.h).toFloat()); c.drawRoundRect(rect, 6f * d, 6f * d, stroke); tag(m.label, m.x.toFloat(), m.y.toFloat(), c) }
            is Ink.Circle -> { c.drawCircle(m.x.toFloat(), m.y.toFloat(), m.r.toFloat(), stroke); tag(m.label, m.x.toFloat() + m.r.toFloat(), m.y.toFloat(), c) }
            is Ink.Arrow -> {
                c.drawLine(m.x1.toFloat(), m.y1.toFloat(), m.x2.toFloat(), m.y2.toFloat(), stroke)
                c.drawCircle(m.x2.toFloat(), m.y2.toFloat(), 6f * d, fill)
                tag(m.label, m.x1.toFloat(), m.y1.toFloat(), c)
            }
            is Ink.Step -> { c.drawCircle(m.x.toFloat(), m.y.toFloat(), 14f * d, fill); c.drawText(m.k.toString(), m.x.toFloat() - 5f * d, m.y.toFloat() + 5f * d, text); tag(m.label, m.x.toFloat() + 18f * d, m.y.toFloat(), c) }
            is Ink.Text -> tag(m.label, m.x.toFloat(), m.y.toFloat(), c)
        }
        frame.pointer?.takeIf { it.visible }?.let { p ->
            c.drawCircle(p.x.toFloat(), p.y.toFloat(), 12f * d, fill)
            c.drawCircle(p.x.toFloat(), p.y.toFloat(), 18f * d, stroke)
            tag(p.label, p.x.toFloat() + 22f * d, p.y.toFloat(), c)
        }
        for (b in frame.badges) {
            val w = Math.max(22f * d, badgeText.measureText(b.n.toString()) + 10f * d)
            val x = b.x.toFloat()
            val y = b.y.toFloat()
            rect.set(x, y, x + w, y + 20f * d)
            c.drawRoundRect(rect, 5f * d, 5f * d, badgeFill)
            c.drawText(b.n.toString(), rect.centerX(), rect.centerY() + 5f * d, badgeText)
        }
    }

    private companion object {
        val ACCENT: Int = Color.rgb(0x1E, 0x6F, 0xFF)
        val BADGE: Int = Color.rgb(0xFF, 0xD5, 0x4A)
    }
}
