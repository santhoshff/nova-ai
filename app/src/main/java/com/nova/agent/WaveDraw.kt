package com.nova.agent

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.PI
import kotlin.math.sin

/** Siri-style flowing sine waves: three glowing layers (cyan, blue, violet) that taper to calm at both ends. */
object WaveDraw {
    private val COLORS = intArrayOf(0xFF35E0FF.toInt(), 0xFF6F9BFF.toInt(), 0xFFB48CFF.toInt())
    private val SPEED = intArrayOf(1, -1, 2) // whole cycles per loop, so the animation never jumps
    private val TWO_PI = (2.0 * PI).toFloat()

    /**
     * @param left   x of the left edge of the wave area
     * @param cy     vertical centre line
     * @param w,h    size of the wave area
     * @param t      loop position 0..1
     * @param amp    0..1 height of the waves
     * @param alpha  overall opacity 0..1
     */
    fun draw(
        c: Canvas, p: Paint, path: Path, left: Float, cy: Float, w: Float, h: Float,
        t: Float, amp: Float, dp: Float, speaking: Boolean, alpha: Float
    ) {
        val n = (w / (3f * dp)).toInt().coerceAtLeast(8)
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        for (k in 2 downTo 0) {
            val freq = 1.3f + k * 0.55f
            val phase = t * TWO_PI * SPEED[k]
            val a = amp * (1f - k * 0.2f) * (h / 2f) * 0.9f
            path.reset()
            for (i in 0..n) {
                val u = i / n.toFloat()
                val s = sin(u * PI.toFloat())
                val y = cy + sin(u * freq * TWO_PI + phase) * s * s * a
                if (i == 0) path.moveTo(left, y) else path.lineTo(left + u * w, y)
            }
            val col = if (speaking && k == 0) 0xFFFFFFFF.toInt() else COLORS[k]
            p.color = col
            p.alpha = (50 * alpha).toInt().coerceIn(0, 255)
            p.strokeWidth = 6f * dp
            c.drawPath(path, p)
            p.color = col
            p.alpha = (235 * alpha).toInt().coerceIn(0, 255)
            p.strokeWidth = 2.2f * dp
            c.drawPath(path, p)
        }
    }
}
