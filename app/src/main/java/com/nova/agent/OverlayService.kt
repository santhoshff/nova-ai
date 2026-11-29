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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min

/**
 * Floating orb -> expands to a bar (camera / share screen / voice pill / mic / close).
 * Tap orb: start Nova. Long-press orb: quit Nova.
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

    private lateinit var orb: View
    private lateinit var orbLp: WindowManager.LayoutParams
    private lateinit var bar: LinearLayout
    private lateinit var barLp: WindowManager.LayoutParams
    private lateinit var pill: View
    private lateinit var camBtn: ImageView
    private lateinit var shareBtn: ImageView
    private lateinit var micBtn: ImageView
    private var barShown = false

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
        startFg(false)
        buildOrb()
        buildBar()
        wm.addView(orb, orbLp)
        instance = this
        startWake()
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
        val n = Notification.Builder(this, CH)
            .setContentTitle("Nova is ready")
            .setContentText("Tap the floating orb to talk")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(Notification.Action.Builder(null, "Quit", stop).build())
            .setOngoing(true).build()
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (granted(Manifest.permission.RECORD_AUDIO)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (granted(Manifest.permission.CAMERA)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        if (withProjection) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        ServiceCompat.startForeground(this, 1, n, type)
    }

    // ---------- views ----------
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

    private fun buildOrb() {
        orb = View(this).apply { background = orbDrawable() }
        val m = resources.displayMetrics
        orbLp = lp(d(56), d(56)).apply {
            gravity = Gravity.TOP or Gravity.START
            x = m.widthPixels - d(64); y = (m.heightPixels * 0.45f).toInt()
        }
        orb.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0f; var sy = 0f; var px = 0; var py = 0; var moved = false; var down = 0L
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; px = orbLp.x; py = orbLp.y; moved = false; down = SystemClock.uptimeMillis() }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (e.rawX - sx).toInt(); val dy = (e.rawY - sy).toInt()
                        if (abs(dx) > 10 || abs(dy) > 10) moved = true
                        if (moved) { orbLp.x = px + dx; orbLp.y = py + dy; wm.updateViewLayout(orb, orbLp) }
                    }
                    MotionEvent.ACTION_UP -> if (!moved) {
                        if (SystemClock.uptimeMillis() - down > 700) stopSelf() else showBar()
                    }
                }
                return true
            }
        })
    }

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

    private fun buildBar() {
        camBtn = btn(android.R.drawable.ic_menu_camera) { toggleCamera() }
        shareBtn = btn(android.R.drawable.ic_menu_upload) { toggleShare() }
        micBtn = btn(android.R.drawable.ic_btn_speak_now) {
            val s = session ?: return@btn
            s.muted = !s.muted
            micBtn.alpha = if (s.muted) 0.4f else 1f
        }
        val closeBtn = btn(android.R.drawable.ic_menu_close_clear_cancel) { hideBar() }
        pill = View(this).apply {
            background = orbDrawable().apply { shape = GradientDrawable.RECTANGLE; cornerRadius = d(24).toFloat() }
            layoutParams = LinearLayout.LayoutParams(d(110), d(48)).apply { setMargins(d(5), 0, d(5), 0) }
        }
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(8), d(8), d(8), d(8))
            background = GradientDrawable().apply { setColor(0xE6121218.toInt()); cornerRadius = d(40).toFloat() }
            addView(camBtn); addView(shareBtn); addView(pill); addView(micBtn); addView(closeBtn)
        }
        barLp = lp(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = d(24)
        }
    }

    private fun showBar() {
        if (barShown) return
        barShown = true
        wake?.stop()
        orb.visibility = View.GONE
        wm.addView(bar, barLp)
        session = AgentSession(this, ::onState) { level ->
            main.post { val s = 1f + min(level * 4f, 0.4f); pill.scaleX = s; pill.scaleY = s }
        }.also { it.start() }
    }

    private fun hideBar() {
        if (!barShown) return
        barShown = false
        if (cameraOn) toggleCamera()
        stopShare()
        session?.stop(); session = null
        wm.removeView(bar)
        orb.visibility = View.VISIBLE
        micBtn.alpha = 1f
        startWake()
    }

    private fun onState(s: AgentSession.State, msg: String?) {
        main.post {
            pill.alpha = if (s == AgentSession.State.LISTENING) 1f else 0.55f
            if (s == AgentSession.State.ERROR) {
                Toast.makeText(this, msg ?: "Nova error", Toast.LENGTH_LONG).show()
                hideBar()
            }
        }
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

    // ---------- wake name (hands-free) ----------
    private fun startWake() {
        if (!running || !Prefs.wakeEnabled(this) || !granted(Manifest.permission.RECORD_AUDIO) || barShown) return
        wake?.stop()
        wake = WakeListener(this, Prefs.wakeName(this)) { main.post { showBar() } }.also { it.start() }
    }

    // ---------- point / draw on screen ----------
    fun showPointer(nx: Float, ny: Float, label: String, arrow: Boolean) = main.post {
        val m = resources.displayMetrics
        attachPointer(
            PointerView(this, listOf(android.graphics.PointF(nx / 1000f * m.widthPixels, ny / 1000f * m.heightPixels)),
                label, if (arrow) PointerView.ARROW else PointerView.RING)
        )
    }

    fun showPath(points: List<Pair<Float, Float>>, label: String) = main.post {
        val m = resources.displayMetrics
        attachPointer(
            PointerView(this, points.map { android.graphics.PointF(it.first / 1000f * m.widthPixels, it.second / 1000f * m.heightPixels) },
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

    override fun onDestroy() {
        running = false
        instance = null
        wake?.stop()
        clearPointer()
        hideBar()
        if (orb.isAttachedToWindow) wm.removeView(orb)
        camExec.shutdown()
        super.onDestroy()
    }
}
