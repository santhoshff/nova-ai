package com.nova.agent

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** The pill in the bar: Siri-style flowing waves that follow your voice, then Nova's voice. */
class WaveView(ctx: Context) : View(ctx) {

    enum class Mode { CONNECTING, LISTENING, MUTED }

    var mode = Mode.CONNECTING
    @Volatile var micLevel = 0f
    @Volatile var outLevel = 0f

    private val dp = ctx.resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val clip = Path()
    private val rect = RectF()
    private val twoPi = (2.0 * PI).toFloat()
    private var t = 0f
    private var amp = 0.1f
    private var lastOut = 0L
    private var speaking = false

    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1800
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { t = it.animatedValue as Float; step(); invalidate() }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        bg.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(0xFF0D1B4D.toInt(), 0xFF05050A.toInt()), null, Shader.TileMode.CLAMP
        )
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        clip.reset()
        clip.addRoundRect(rect, h / 2f, h / 2f, Path.Direction.CW)
    }

    private fun step() {
        val now = SystemClock.uptimeMillis()
        if (outLevel > 0.03f) lastOut = now
        speaking = now - lastOut < 300
        val voice = if (speaking) min(1f, outLevel * 4f) else min(1f, micLevel * 5f)
        val target = when {
            mode == Mode.MUTED -> 0.03f
            mode == Mode.CONNECTING -> 0.25f + 0.10f * sin(t * twoPi * 2f)
            speaking -> 0.22f + 0.78f * voice
            else -> 0.14f + 0.86f * voice
        }
        amp += (target - amp) * 0.3f
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawRoundRect(rect, h / 2f, h / 2f, bg)
        c.save()
        c.clipPath(clip)
        val alpha = if (mode == Mode.MUTED) 0.35f else 1f
        WaveDraw.draw(c, wave, path, 6f * dp, h / 2f, w - 12f * dp, h, t, amp, dp, speaking && mode != Mode.MUTED, alpha)
        c.restore()
        edge.color = 0xFF6F9BFF.toInt()
        edge.alpha = 70
        edge.strokeWidth = 1f * dp
        c.drawRoundRect(rect, h / 2f, h / 2f, edge)
    }
}
