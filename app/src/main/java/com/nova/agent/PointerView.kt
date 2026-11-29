package com.nova.agent

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Full-screen, touch-through overlay that points at / circles / draws on whatever is on screen. */
class PointerView(
    ctx: Context,
    private val pts: List<PointF>,
    private val label: String,
    private val mode: Int
) : View(ctx) {

    companion object { const val RING = 0; const val ARROW = 1; const val PATH = 2 }

    private val dp = ctx.resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4 * dp; color = 0xFF35E0FF.toInt()
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF35E0FF.toInt() }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xEE121218.toInt() }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 14 * dp }
    private var t = 0f
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1100; repeatCount = ValueAnimator.INFINITE
        addUpdateListener { t = it.animatedValue as Float; invalidate() }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        if (pts.isEmpty()) return
        var anchor = pts[0]
        when (mode) {
            RING -> {
                line.alpha = (255 * (1f - t * 0.6f)).toInt()
                c.drawCircle(anchor.x, anchor.y, (26 + 14 * t) * dp, line)
                line.alpha = 255
                c.drawCircle(anchor.x, anchor.y, 5 * dp, dot)
            }
            ARROW -> {
                val len = 90 * dp
                val ang = atan2(1.0, -0.6).toFloat() // tail sits down-right of the target
                val back = (6 * dp) * t
                val tipX = anchor.x + cos(ang) * back
                val tipY = anchor.y + sin(ang) * back
                val tailX = tipX + cos(ang) * len
                val tailY = tipY + sin(ang) * len
                c.drawLine(tailX, tailY, tipX, tipY, line)
                val head = 16 * dp
                for (d in floatArrayOf(-0.5f, 0.5f)) {
                    c.drawLine(tipX, tipY, tipX + cos(ang + d) * head, tipY + sin(ang + d) * head, line)
                }
                anchor = PointF(tailX, tailY - 20 * dp)
            }
            PATH -> {
                val p = Path().apply {
                    moveTo(pts[0].x, pts[0].y)
                    for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
                }
                c.drawPath(p, line)
                anchor = pts.last()
            }
        }
        if (label.isNotBlank()) {
            val w = txt.measureText(label) + 24 * dp
            val h = 30 * dp
            val x = (anchor.x - w / 2).coerceIn(8 * dp, (width - w - 8 * dp).coerceAtLeast(8 * dp))
            var y = anchor.y + 44 * dp
            if (y + h > height - 8 * dp) y = anchor.y - 44 * dp - h
            c.drawRoundRect(RectF(x, y, x + w, y + h), 15 * dp, 15 * dp, chip)
            c.drawText(label, x + 12 * dp, y + h / 2 + 5 * dp, txt)
        }
    }
}
