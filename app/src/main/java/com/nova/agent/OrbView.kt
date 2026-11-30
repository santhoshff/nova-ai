package com.nova.agent

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * The ball, Siri-wave style: glowing sine waves flow inside a dark glass sphere. Calm when idle, gentle while
 * armed for the wake name, rippling while connecting, and they swell with your voice, then Nova's voice.
 */
class OrbView(ctx: Context) : View(ctx) {

    enum class Mode { IDLE, ARMED, CONNECTING, ACTIVE }

    var mode = Mode.IDLE
    @Volatile var level = 0f      // your voice 0..1
    @Volatile var outLevel = 0f   // Nova's voice 0..1

    private val dp = ctx.resources.displayMetrics.density
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val clip = Path()
    private var r = 0f
    private var t = 0f
    private var smooth = 0f
    private var lastOut = 0L
    private val twoPi = (2.0 * PI).toFloat()

    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2600
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            t = it.animatedValue as Float
            val speaking = SystemClock.uptimeMillis() - lastOut < 300
            val target = if (speaking) min(1f, outLevel * 4f) else min(1f, level * 5f)
            smooth += (target - smooth) * 0.3f
            invalidate()
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        r = min(w, h) / 2f * 0.86f
        body.shader = RadialGradient(
            w / 2f, h / 2f, r, intArrayOf(0xFF0D1B4D.toInt(), 0xFF05050A.toInt()), null, Shader.TileMode.CLAMP
        )
        clip.reset()
        clip.addCircle(w / 2f, h / 2f, r, Path.Direction.CW)
    }

    override fun onDraw(c: Canvas) {
        if (r <= 0f) return
        val cx = width / 2f
        val cy = height / 2f
        val now = SystemClock.uptimeMillis()
        if (outLevel > 0.03f) lastOut = now
        val speaking = now - lastOut < 300
        val active = mode == Mode.ACTIVE
        val accent = if (active && speaking) 0xFF35E0FF.toInt() else 0xFF6F9BFF.toInt()

        val breathe = 1f + 0.03f * sin(t * twoPi) + (if (active) smooth * 0.08f else 0f)
        c.save()
        c.scale(breathe, breathe, cx, cy)
        c.drawCircle(cx, cy, r, body)

        c.save()
        c.clipPath(clip)
        val amp = when (mode) {
            Mode.IDLE -> 0.10f
            Mode.ARMED -> 0.16f
            Mode.CONNECTING -> 0.24f + 0.10f * sin(t * twoPi * 2f)
            Mode.ACTIVE -> 0.18f + 0.75f * smooth
        }
        WaveDraw.draw(c, wave, path, cx - r, cy, 2f * r, 2f * r, t, amp, dp, active && speaking, if (mode == Mode.IDLE) 0.7f else 1f)
        c.restore()

        rim.color = accent
        rim.alpha = if (mode == Mode.IDLE) 70 else 120
        rim.strokeWidth = 1.5f * dp
        c.drawCircle(cx, cy, r, rim)
        c.restore()
    }
}
