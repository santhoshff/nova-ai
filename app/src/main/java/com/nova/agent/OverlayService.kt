package com.nova.agent

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min

/**
 * One floating window that is either a round ball or the full bar (camera / share screen / voice pill / mic / close).
 *  - Tap the ball: the bar pops up and Nova starts listening.
 *  - Drag the ball or the bar: it turns into a ball and follows your finger, then snaps to the nearest edge.
 *  - Long-press the idle ball: quit Nova.
 */
class OverlayService : LifecycleService() {

    companion object {
        const val ACTION_START = "nova.start"
        const val ACTION_STOP = "nova.stop"
        const val ACTION_PROJECTION = "nova.projection"
        const val ACTION_WAKE_REFRESH = "nova.wake.refresh"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CH = "nova"
        @Volatile var running = false
        @Volatile var instance: OverlayService? = null
    }

    private lateinit var wm: WindowManager
    private val main = Handler(Looper.getMainLooper())

    private lateinit var root: FrameLayout
    private lateinit var rootLp: WindowManager.LayoutParams
    private lateinit var ball: OrbView
    private lateinit var panel: LinearLayout
    private lateinit var pill: WaveView
    private lateinit var camBtn: ImageView
    private lateinit var shareBtn: ImageView
    private lateinit var circleBtn: ImageView
    private lateinit var micBtn: ImageView
    private var expanded = false
    private var ballX = 0
    private var ballY = 0

    private var session: AgentSession? = null
    private var circleView: CircleView? = null
    private var pendingPre: ByteArray? = null
    private val cmdScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var standby: AgentSession? = null
    private var wake: WakeListener? = null
    private var wakeArmed = false
    private var announceWake = true
    private var listening = false
    private var pointerView: PointerView? = null
    private var projection: MediaProjection? = null
    private var capture: ScreenCapture? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraOn = false
    private val camExec = Executors.newSingleThreadExecutor()

    private fun d(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        running = true
        instance = this
        startFg(false)
        buildUi()
        place() // set position before the window is added
        wm.addView(root, rootLp)
        startWake()
        Thread { Brain.context(this) }.start() // warm the notes cache so a chat starts instantly
        ensureStandby()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val intent = intent ?: return START_STICKY
        when (intent.action) {
            ACTION_STOP -> stopSelf()
            ACTION_WAKE_REFRESH -> { stopWake(); announceWake = true; startWake(); look() }
            ACTION_PROJECTION -> {
                val code = intent.getIntExtra(EXTRA_CODE, 0)
                val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra<Intent>(EXTRA_DATA)
                if (data != null) startProjection(code, data)
            }
        }
        return START_STICKY
    }

    // ---------- foreground notification ----------
    private fun startFg(withProjection: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Nova", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val hint = if (Prefs.wakeEnabled(this)) "Say \"${Prefs.wakeName(this)}\" or tap the orb" else "Tap the orb to talk"
        val n = Notification.Builder(this, CH)
            .setContentTitle("Nova is ready")
            .setContentText(hint)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(Notification.Action.Builder(null, "Quit", stop).build())
            .setOngoing(true).build()
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (granted(Manifest.permission.RECORD_AUDIO)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (granted(Manifest.permission.CAMERA)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        if (withProjection) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        ServiceCompat.startForeground(this, 1, n, type)
    }

    // ---------- the floating window ----------
    private fun lp(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    )

    private fun orbDrawable() = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(0xFF05050A.toInt(), 0xFF0D1B4D.toInt(), 0xFF2F6BFF.toInt())
    ).apply { shape = GradientDrawable.OVAL }

    private fun btn(icon: Int, onClick: () -> Unit) = ImageView(this).apply {
        setImageResource(icon)
        setColorFilter(Color.WHITE)
        setPadding(d(11), d(11), d(11), d(11))
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF1A1A22.toInt()) }
        layoutParams = LinearLayout.LayoutParams(d(44), d(44)).apply { setMargins(d(3), 0, d(3), 0) }
        setOnClickListener { onClick() }
        setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.86f).scaleY(0.86f).setStartDelay(0).setDuration(90).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(220).setInterpolator(OvershootInterpolator(3f)).start()
            }
            false
        }
    }

    private fun setActive(b: ImageView, on: Boolean) {
        (b.background as GradientDrawable).setColor(if (on) 0xFF2F6BFF.toInt() else 0xFF1A1A22.toInt())
    }

    private fun buildUi() {
        val m = resources.displayMetrics
        ball = OrbView(this).apply { layoutParams = FrameLayout.LayoutParams(d(56), d(56)) }
        camBtn = btn(android.R.drawable.ic_menu_camera) { toggleCamera() }
        shareBtn = btn(android.R.drawable.ic_menu_upload) { toggleShare() }
        circleBtn = btn(android.R.drawable.ic_menu_search) { startCircleMode() }
        micBtn = btn(android.R.drawable.ic_btn_speak_now) {
            val s = session ?: return@btn
            s.muted = !s.muted
            micBtn.alpha = if (s.muted) 0.4f else 1f
            look()
        }
        val closeBtn = btn(android.R.drawable.ic_menu_close_clear_cancel) {
            endSession(); collapseToBall()
        }
        pill = WaveView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, d(44), 1f).apply { setMargins(d(3), 0, d(3), 0) }
        }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(8), d(8), d(8), d(8))
            background = GradientDrawable().apply { setColor(0xE6121218.toInt()); cornerRadius = d(40).toFloat() }
            layoutParams = FrameLayout.LayoutParams(m.widthPixels - d(24), FrameLayout.LayoutParams.WRAP_CONTENT)
            visibility = View.GONE
            addView(camBtn); addView(shareBtn); addView(circleBtn); addView(pill); addView(micBtn); addView(closeBtn)
        }
        root = FrameLayout(this).apply {
            addView(ball); addView(panel)
            filterTouchesWhenObscured = true // tapjacking protection
        }
        rootLp = lp(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        ballX = m.widthPixels - d(60)
        ballY = (m.heightPixels * 0.45f).toInt()

        var sx = 0f; var sy = 0f; var moved = false; var downAt = 0L
        root.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; moved = false; downAt = SystemClock.uptimeMillis()
                    if (!expanded) {
                        ensureStandby() // start connecting before the finger lifts
                        ball.animate().cancel()
                        ball.animate().scaleX(0.88f).scaleY(0.88f).setStartDelay(0).setDuration(90).start()
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && (abs(e.rawX - sx) > d(10) || abs(e.rawY - sy) > d(10))) {
                        moved = true
                        if (expanded) collapseToBall(animated = false) // dragging the bar turns it into a ball
                    }
                    if (moved) { ballX = (e.rawX - d(28)).toInt(); ballY = (e.rawY - d(28)).toInt(); place() }
                }
                MotionEvent.ACTION_UP -> {
                    if (!expanded) ball.animate().scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(220).setInterpolator(OvershootInterpolator(3f)).start()
                    if (moved) snapToEdge()
                    else if (!expanded) {
                        if (SystemClock.uptimeMillis() - downAt > 700 && session == null) startCircleMode() else expand()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (!expanded) ball.animate().scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(200).start()
                    if (moved) snapToEdge()
                }
            }
            true
        }
    }

    private fun place() {
        val m = resources.displayMetrics
        if (expanded) {
            rootLp.x = d(12); rootLp.y = m.heightPixels - d(150)
        } else {
            rootLp.x = ballX.coerceIn(0, m.widthPixels - d(56))
            rootLp.y = ballY.coerceIn(d(24), m.heightPixels - d(120))
            ballX = rootLp.x; ballY = rootLp.y
        }
        if (root.isAttachedToWindow) wm.updateViewLayout(root, rootLp)
    }

    private fun snapToEdge() {
        val m = resources.displayMetrics
        val target = if (ballX + d(28) < m.widthPixels / 2) d(4) else m.widthPixels - d(60)
        ValueAnimator.ofInt(ballX, target).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener { ballX = it.animatedValue as Int; place() }
        }.start()
    }

    private fun expand() {
        if (expanded) return
        expanded = true
        root.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        ball.animate().cancel()
        ball.animate().alpha(0f).scaleX(0.4f).scaleY(0.4f).setStartDelay(0).setDuration(120)
            .withEndAction { if (expanded) ball.visibility = View.GONE }.start()
        panel.animate().cancel()
        panel.visibility = View.VISIBLE
        panel.alpha = 0f; panel.translationY = d(28).toFloat(); panel.scaleX = 0.94f; panel.scaleY = 0.94f
        panel.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(280)
            .setInterpolator(OvershootInterpolator(1f)).start()
        var i = 0
        for (v in listOf<View>(camBtn, shareBtn, circleBtn, micBtn)) { popIn(v, 70L + 50L * i++) }
        popIn(findCloseButton(), 70L + 50L * i)
        pill.alpha = 0f
        pill.animate().alpha(1f).setStartDelay(60).setDuration(260).start()
        place()
        startSession()
    }

    private fun popIn(v: View, delay: Long) {
        v.animate().cancel()
        v.scaleX = 0f; v.scaleY = 0f
        v.animate().scaleX(1f).scaleY(1f).setStartDelay(delay).setDuration(240).setInterpolator(OvershootInterpolator(2f)).start()
    }

    private fun findCloseButton(): View = panel.getChildAt(panel.childCount - 1)

    private fun collapseToBall(animated: Boolean = true) {
        expanded = false
        panel.animate().cancel()
        if (animated) {
            panel.animate().alpha(0f).translationY(d(20).toFloat()).scaleX(0.94f).scaleY(0.94f).setStartDelay(0).setDuration(160)
                .withEndAction { if (!expanded) { panel.visibility = View.GONE; place() } }.start()
        } else {
            panel.visibility = View.GONE
            place()
        }
        ball.animate().cancel()
        ball.visibility = View.VISIBLE
        ball.alpha = 0f; ball.scaleX = 0.5f; ball.scaleY = 0.5f
        ball.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(if (animated) 100L else 0L).setDuration(240)
            .setInterpolator(OvershootInterpolator(2f)).start()
        look()
    }

    /** Keeps the ball and the pill in step with what Nova is doing. */
    private fun look() {
        if (!::ball.isInitialized) return
        ball.mode = when {
            session != null -> if (listening) OrbView.Mode.ACTIVE else OrbView.Mode.CONNECTING
            wakeArmed -> OrbView.Mode.ARMED
            else -> OrbView.Mode.IDLE
        }
        pill.mode = when {
            session?.muted == true -> WaveView.Mode.MUTED
            listening -> WaveView.Mode.LISTENING
            else -> WaveView.Mode.CONNECTING
        }
    }

    // ---------- conversation ----------
    private fun newSession() = AgentSession(
        this,
        onState = { st, msg -> onState(st, msg) },
        onLevel = { lv -> main.post { pill.micLevel = lv; ball.level = lv } },
        onSpeak = { lv -> main.post { pill.outLevel = lv; ball.outLevel = lv } },
        onCaption = { fromModel, t -> main.post { showCaption(fromModel, t) } },
        onStandbyDead = { main.post { standby = null } }
    )

    /** Fast start: keep a Gemini connection open and idle (no mic, no audio) so the first answer is instant. */
    private fun ensureStandby() {
        if (!running || !Prefs.fastStart(this) || Prefs.apiKey(this).isBlank() || standby != null || session != null) return
        standby = newSession().also { it.connect() }
    }

    private fun startSession() {
        if (session != null) return
        stopWake() // one microphone user at a time
        val s = standby ?: newSession()
        standby = null
        session = s
        listening = false
        look()
        val pre = pendingPre
        pendingPre = null
        s.activate(pre)
    }

    private fun endSession() {
        if (cameraOn) toggleCamera()
        stopShare()
        session?.stop(); session = null
        listening = false
        clearCaption()
        micBtn.alpha = 1f
        pill.micLevel = 0f; pill.outLevel = 0f; ball.level = 0f; ball.outLevel = 0f
        startWake()
        look()
        main.postDelayed({ ensureStandby() }, 1500)
    }

    private fun onState(s: AgentSession.State, msg: String?) {
        main.post {
            if (s == AgentSession.State.LISTENING) listening = true
            if (s == AgentSession.State.CONNECTING) listening = false
            look()
            if (s == AgentSession.State.ERROR || (s == AgentSession.State.IDLE && msg != null)) {
                Toast.makeText(this, msg ?: "Nova error", Toast.LENGTH_LONG).show()
                endSession(); collapseToBall()
            }
        }
    }

    // ---------- wake name (offline, hands-free) ----------
    private fun stopWake() { wake?.stop(); wake = null; wakeArmed = false }

    private fun chime() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 55)
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 140)
            main.postDelayed({ tg.release() }, 500)
        } catch (_: Exception) {}
    }

    private fun startWake() {
        if (!running || !Prefs.wakeEnabled(this) || !granted(Manifest.permission.RECORD_AUDIO) || session != null) return
        wake?.stop()
        val name = Prefs.wakeName(this)
        wake = WakeListener(
            this, name,
            onWake = { chime(); expand() },
            onCommand = { text, audio -> handleCommand(text, audio) },
            onStatus = { msg -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show(); wakeArmed = false; look() },
            onArmed = {
                wakeArmed = true
                look()
                if (announceWake) {
                    announceWake = false
                    Toast.makeText(this, "Say \"$name\" to wake Nova", Toast.LENGTH_SHORT).show()
                }
            }
        ).also { it.start() }
    }

    // ---------- instant commands (no AI) ----------
    private fun toast(msg: String) { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }

    /** You said "Nova <words>". Runs on the phone if it is an instant command; otherwise Gemini gets the audio. */
    private fun handleCommand(text: String, audio: ByteArray) {
        val cmd = InstantCommands.match(this, text)
        if (cmd == null) {
            pendingPre = audio
            expand()
            return
        }
        ActivityLog.add(this, "instant", cmd.label)
        chime()
        showCaption(false, text)
        cmdScope.launch {
            val say = try { cmd.run() } catch (e: Exception) { "That didn't work." }
            if (say.isNotBlank()) {
                main.post { showCaption(true, say) }
                Say.speak(this@OverlayService, say)
            }
        }
    }

    // ---------- circle it, ask about it ----------
    fun startCircleMode() {
        main.post {
            val svc = NovaAccessibilityService.instance
            if (svc == null) { toast("Turn on Nova's Accessibility first."); return@post }
            if (Safety.handsOff(svc.currentPackage())) { toast("Nova doesn't look at banking, payment or password apps."); return@post }
            if (circleView != null) return@post
            root.visibility = View.INVISIBLE
            val v = CircleView(this) { rect -> main.post { finishCircle(rect) } }
            val p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            wm.addView(v, p)
            circleView = v
        }
    }

    private fun finishCircle(rect: RectF?) {
        circleView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        circleView = null
        if (rect == null) { root.visibility = View.VISIBLE; return }
        // let our own layers disappear before the screenshot
        main.postDelayed({
            val svc = NovaAccessibilityService.instance
            if (svc == null) { root.visibility = View.VISIBLE; return@postDelayed }
            svc.screenshot { bmp ->
                main.post {
                    root.visibility = View.VISIBLE
                    if (bmp == null) { toast("Couldn't capture the screen (secure screen?)."); return@post }
                    val padX = rect.width() * 0.08f + d(12)
                    val padY = rect.height() * 0.08f + d(12)
                    val l = (rect.left - padX).toInt().coerceIn(0, bmp.width - 2)
                    val t = (rect.top - padY).toInt().coerceIn(0, bmp.height - 2)
                    val r = (rect.right + padX).toInt().coerceIn(l + 1, bmp.width)
                    val b = (rect.bottom + padY).toInt().coerceIn(t + 1, bmp.height)
                    val crop = Bitmap.createBitmap(bmp, l, t, r - l, b - t)
                    ActivityLog.add(this, "circle", "circled part of the screen")
                    sendCircle(Frames.toJpeg(crop, 0))
                }
            }
        }, 160)
    }

    private fun sendCircle(jpeg: ByteArray) {
        val note = "The user just circled this part of their screen (the image above). Answer what they ask about it. If they say nothing, say briefly what it is."
        if (session == null) expand() // opens the bar and starts Gemini (uses the warm standby if there is one)
        session?.sendStill(jpeg, note)
    }

    // ---------- Allow / Deny prompt: only the user's tap can approve risky actions ----------
    fun requestConfirm(text: String): CompletableDeferred<Boolean> {
        val result = CompletableDeferred<Boolean>()
        main.post {
            val card = LinearLayout(this)
            var done = false
            fun finish(ok: Boolean) {
                if (done) return
                done = true
                try { wm.removeView(card) } catch (_: Exception) {}
                result.complete(ok)
            }
            fun pillBtn(label: String, primary: Boolean) = TextView(this).apply {
                this.text = label
                setTextColor(Color.WHITE)
                textSize = 15f
                setPadding(d(20), d(10), d(20), d(10))
                background = GradientDrawable().apply {
                    setColor(if (primary) 0xFF2F6BFF.toInt() else 0xFF2A2A34.toInt()); cornerRadius = d(14).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { setMargins(d(8), 0, 0, 0) }
                setOnClickListener { finish(primary) }
            }
            val msg = TextView(this).apply { this.text = text; setTextColor(Color.WHITE); textSize = 16f }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, d(14), 0, 0)
                addView(pillBtn("Deny", false)); addView(pillBtn("Allow", true))
            }
            card.apply {
                orientation = LinearLayout.VERTICAL
                setPadding(d(20), d(18), d(20), d(14))
                background = GradientDrawable().apply { setColor(0xF2121218.toInt()); cornerRadius = d(20).toFloat() }
                filterTouchesWhenObscured = true
                addView(msg); addView(row)
            }
            val p = WindowManager.LayoutParams(
                resources.displayMetrics.widthPixels - d(40), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.CENTER }
            wm.addView(card, p)
            main.postDelayed({ finish(false) }, 25_000)
        }
        return result
    }

    // ---------- live captions: see what Nova heard and said ----------
    private var captionView: TextView? = null
    private var captionBuf = StringBuilder()
    private var captionFromModel: Boolean? = null
    private val hideCaption = Runnable { clearCaption() }

    private fun showCaption(fromModel: Boolean, text: String) {
        if (captionFromModel != fromModel) { captionBuf = StringBuilder(); captionFromModel = fromModel }
        captionBuf.append(text)
        val tv = captionView ?: TextView(this).apply {
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(d(16), d(10), d(16), d(10))
            background = GradientDrawable().apply { setColor(0xE6121218.toInt()); cornerRadius = d(18).toFloat() }
            val p = WindowManager.LayoutParams(
                resources.displayMetrics.widthPixels - d(40), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = d(190) }
            wm.addView(this, p)
        }.also { captionView = it }
        tv.setTextColor(if (fromModel) 0xFFB8F4FF.toInt() else Color.WHITE)
        tv.text = (if (fromModel) "" else "You: ") + captionBuf.toString().takeLast(140).trim()
        main.removeCallbacks(hideCaption)
        main.postDelayed(hideCaption, 5000)
    }

    private fun clearCaption() {
        main.removeCallbacks(hideCaption)
        captionView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        captionView = null
        captionBuf = StringBuilder()
        captionFromModel = null
    }

    // ---------- point / draw on screen ----------
    fun showPointer(nx: Float, ny: Float, label: String, arrow: Boolean) = main.post {
        val m = resources.displayMetrics
        attachPointer(
            PointerView(this, listOf(PointF(nx / 1000f * m.widthPixels, ny / 1000f * m.heightPixels)),
                label, if (arrow) PointerView.ARROW else PointerView.RING)
        )
    }

    fun showPath(points: List<Pair<Float, Float>>, label: String) = main.post {
        val m = resources.displayMetrics
        attachPointer(
            PointerView(this, points.map { PointF(it.first / 1000f * m.widthPixels, it.second / 1000f * m.heightPixels) },
                label, PointerView.PATH)
        )
    }

    private fun attachPointer(v: PointerView) {
        clearPointer()
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(v, p)
        pointerView = v
        main.postDelayed({ if (pointerView === v) clearPointer() }, 7000)
    }

    private fun clearPointer() {
        pointerView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        pointerView = null
    }

    // ---------- camera ----------
    private fun toggleCamera() {
        if (cameraOn) {
            cameraProvider?.unbindAll(); cameraOn = false; setActive(camBtn, false); return
        }
        if (!granted(Manifest.permission.CAMERA)) {
            Toast.makeText(this, "Grant camera permission in the Nova app, then restart Nova", Toast.LENGTH_LONG).show(); return
        }
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            val p = f.get(); cameraProvider = p
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888).build()
            var last = 0L
            analysis.setAnalyzer(camExec) { img ->
                try {
                    val now = SystemClock.uptimeMillis()
                    if (now - last >= 1000) {
                        last = now
                        session?.sendFrame(Frames.toJpeg(img.toBitmap(), img.imageInfo.rotationDegrees))
                    }
                } finally { img.close() }
            }
            p.unbindAll()
            p.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
            cameraOn = true; setActive(camBtn, true)
        }, ContextCompat.getMainExecutor(this))
    }

    // ---------- screen share ----------
    private fun toggleShare() {
        if (capture != null) { stopShare(); return }
        startActivity(Intent(this, ProjectionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun startProjection(code: Int, data: Intent) {
        startFg(true)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = mpm.getMediaProjection(code, data)
        projection = p
        capture = ScreenCapture(this, p) { jpeg -> session?.sendFrame(jpeg) }.also {
            it.start { main.post { stopShare() } }
        }
        main.post { setActive(shareBtn, true) }
    }

    private fun stopShare() {
        capture?.stop(); capture = null; projection = null
        if (::shareBtn.isInitialized) setActive(shareBtn, false)
    }

    override fun onDestroy() {
        running = false
        instance = null
        stopWake()
        clearPointer()
        standby?.stop(); standby = null
        endSession()
        clearCaption()
        circleView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        cmdScope.cancel()
        if (root.isAttachedToWindow) wm.removeView(root)
        camExec.shutdown()
        NovaNotificationListener.clear()
        super.onDestroy()
    }
}
