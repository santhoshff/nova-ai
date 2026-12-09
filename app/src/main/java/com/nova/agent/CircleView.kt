package com.nova.agent

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen "circle to ask" layer. Draw a loop around anything on screen; when you lift your finger the
 * bounding box of your loop is handed back. A tiny or empty gesture cancels.
 */
class CircleView(ctx: Context, private val onDone: (RectF?) -> Unit) : View(ctx) {
    private val dp = ctx.resources.displayMetrics.density
    private val path = Path()
    private val pts = ArrayList<Float>()
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 10f * dp; color = 0x5535E0FF; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3.5f * dp; color = 0xFF35E0FF.toInt(); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 16f * dp; textAlign = Paint.Align.CENTER }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC121218.toInt() }

    init { setBackgroundColor(0x33000000) }

    override fun onDraw(c: Canvas) {
        if (pts.isEmpty()) {
            val text = "Circle what you want to ask about"
            val w = hint.measureText(text) + 40f * dp
            val x = width / 2f
            c.drawRoundRect(RectF(x - w / 2, 80f * dp, x + w / 2, 124f * dp), 22f * dp, 22f * dp, chip)
            c.drawText(text, x, 108f * dp, hint)
        }
        c.drawPath(path, glow)
        c.drawPath(path, line)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { path.reset(); pts.clear(); path.moveTo(e.x, e.y); pts.add(e.x); pts.add(e.y) }
            MotionEvent.ACTION_MOVE -> { path.lineTo(e.x, e.y); pts.add(e.x); pts.add(e.y) }
            MotionEvent.ACTION_UP -> {
                var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = 0f; var b = 0f
                var i = 0
                while (i + 1 < pts.size) {
                    l = min(l, pts[i]); r = max(r, pts[i]); t = min(t, pts[i + 1]); b = max(b, pts[i + 1]); i += 2
                }
                val big = pts.size > 8 && (r - l) > 40f * dp && (b - t) > 40f * dp
                onDone(if (big) RectF(l, t, r, b) else null)
            }
            MotionEvent.ACTION_CANCEL -> onDone(null)
        }
        invalidate()
        return true
    }
}
