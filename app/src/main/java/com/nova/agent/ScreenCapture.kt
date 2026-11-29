package com.nova.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock

/** Streams ~1 fps JPEG frames of the screen (screen share). */
class ScreenCapture(
    private val ctx: Context,
    private val projection: MediaProjection,
    private val onFrame: (ByteArray) -> Unit
) {
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private val thread = HandlerThread("nova-capture").apply { start() }
    private val handler = Handler(thread.looper)
    private var last = 0L
    @Volatile private var stopped = false

    fun start(onStopped: () -> Unit) {
        val m = ctx.resources.displayMetrics
        val w = 720
        val h = (720f * m.heightPixels / m.widthPixels).toInt()
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { if (!stopped) onStopped() }
        }, handler)
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = r
        display = projection.createVirtualDisplay(
            "nova", w, h, m.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler
        )
        r.setOnImageAvailableListener({ rd ->
            val img = rd.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.uptimeMillis()
                if (now - last < 1000) return@setOnImageAvailableListener
                last = now
                val p = img.planes[0]
                val rowPad = p.rowStride - p.pixelStride * w
                val bmp = Bitmap.createBitmap(w + rowPad / p.pixelStride, h, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(p.buffer)
                onFrame(Frames.toJpeg(Bitmap.createBitmap(bmp, 0, 0, w, h), 0))
            } finally { img.close() }
        }, handler)
    }

    fun stop() {
        if (stopped) return
        stopped = true
        display?.release()
        reader?.close()
        try { projection.stop() } catch (_: Exception) {}
        thread.quitSafely()
    }
}
