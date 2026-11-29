package com.nova.agent

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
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
    private lateinit var ball: View
    private lateinit var panel: LinearLayout
    private lateinit var pill: View
    private lateinit var camBtn: ImageView
    private lateinit var shareBtn: ImageView
    private lateinit var micBtn: ImageView
    private var expanded = false
    private var ballX = 0
    private var ballY = 0

    private var session: AgentSession? = null
    private var wake: WakeListener? = null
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
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val intent = intent ?: return START_STICKY
        when (intent.action) {
            ACTION_STOP -> stopSelf()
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
        setPadding(d(12), d(12), d(12), d(12))
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF1A1A22.toInt()) }
        layoutParams = LinearLayout.LayoutParams(d(48), d(48)).apply { setMargins(d(5), 0, d(5), 0) }
        setOnClickListener { onClick() }
    }

    private fun setActive(b: ImageView, on: Boolean) {
        (b.background as GradientDrawable).setColor(if (on) 0xFF2F6BFF.toInt() else 0xFF1A1A22.toInt())
    }

    private fun buildUi() {
        val m = resources.displayMetrics
        ball = View(this).apply {
            background = orbDrawable()
            layoutParams = FrameLayout.LayoutParams(d(56), d(56))
        }
        camBtn = btn(android.R.drawable.ic_menu_camera) { toggleCamera() }
        shareBtn = btn(android.R.drawable.ic_menu_upload) { toggleShare() }
        micBtn = btn(android.R.drawable.ic_btn_speak_now) {
            val s = session ?: return@btn
            s.muted = !s.muted
            micBtn.alpha = if (s.muted) 0.4f else 1f
        }
        val closeBtn = btn(android.R.drawable.ic_menu_close_clear_cancel) {
            endSession(); collapseToBall(); place()
        }
        pill = View(this).apply {
            background = orbDrawable().apply { shape = GradientDrawable.RECTANGLE; cornerRadius = d(24).toFloat() }
            layoutParams = LinearLayout.LayoutParams(0, d(48), 1f).apply { setMargins(d(5), 0, d(5), 0) }
        }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(8), d(8), d(8), d(8))
            background = GradientDrawable().apply { setColor(0xE6121218.toInt()); cornerRadius = d(40).toFloat() }
            layoutParams = FrameLayout.LayoutParams(m.widthPixels - d(24), FrameLayout.LayoutParams.WRAP_CONTENT)
            visibility = View.GONE
            addView(camBtn); addView(shareBtn); addView(pill); addView(micBtn); addView(closeBtn)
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
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; moved = false; downAt = SystemClock.uptimeMillis() }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && (abs(e.rawX - sx) > d(10) || abs(e.rawY - sy) > d(10))) {
                        moved = true
                        if (expanded) collapseToBall() // dragging the bar turns it into a ball
                    }
                    if (moved) { ballX = (e.rawX - d(28)).toInt(); ballY = (e.rawY - d(28)).toInt(); place() }
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) snapToEdge()
                    else if (!expanded) {
                        if (SystemClock.uptimeMillis() - downAt > 700 && session == null) stopSelf() else expand()
                    }
                }
                MotionEvent.ACTION_CANCEL -> if (moved) snapToEdge()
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
        ballX = if (ballX + d(28) < m.widthPixels / 2) d(4) else m.widthPixels - d(60)
        place()
    }

    private fun expand() {
        if (expanded) return
        expanded = true
        ball.visibility = View.GONE
        panel.visibility = View.VISIBLE
        place()
        startSession()
    }

    private fun collapseToBall() {
        expanded = false
        panel.visibility = View.GONE
        ball.visibility = View.VISIBLE
    }

    // ---------- conversation ----------
    private fun startSession() {
        if (session != null) return
        wake?.stop() // one microphone user at a time
        session = AgentSession(this, ::onState) { level ->
            main.post {
                val s = 1f + min(level * 4f, 0.4f)
                pill.scaleX = s; pill.scaleY = s; ball.scaleX = s; ball.scaleY = s
            }
        }.also { it.start() }
    }

    private fun endSession() {
        if (cameraOn) toggleCamera()
        stopShare()
        session?.stop(); session = null
        micBtn.alpha = 1f
        ball.scaleX = 1f; ball.scaleY = 1f
        startWake()
    }

    private fun onState(s: AgentSession.State, msg: String?) {
        main.post {
            pill.alpha = if (s == AgentSession.State.LISTENING) 1f else 0.55f
            if (s == AgentSession.State.ERROR || (s == AgentSession.State.IDLE && msg != null)) {
                Toast.makeText(this, msg ?: "Nova error", Toast.LENGTH_LONG).show()
                endSession(); collapseToBall(); place()
            }
        }
    }

    // ---------- wake name (offline, hands-free) ----------
    private fun startWake() {
        if (!running || !Prefs.wakeEnabled(this) || !granted(Manifest.permission.RECORD_AUDIO) || session != null) return
        wake?.stop()
        wake = WakeListener(
            this, Prefs.wakeName(this),
            onWake = { expand() },
            onProblem = { msg -> main.post { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() } }
        ).also { it.start() }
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
        wake?.stop()
        clearPointer()
        endSession()
        if (root.isAttachedToWindow) wm.removeView(root)
        camExec.shutdown()
        NovaNotificationListener.clear()
        super.onDestroy()
    }
}
