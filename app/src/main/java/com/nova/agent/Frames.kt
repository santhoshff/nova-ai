package com.nova.agent

import android.graphics.Bitmap
import android.graphics.Matrix
import java.io.ByteArrayOutputStream

object Frames {
    /** Rotates, downsizes (max side 768px) and JPEG-encodes a frame for Gemini. */
    fun toJpeg(src: Bitmap, rotation: Int): ByteArray {
        val scale = 768f / maxOf(src.width, src.height)
        val m = Matrix().apply {
            postRotate(rotation.toFloat())
            if (scale < 1f) postScale(scale, scale)
        }
        val b = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, 60, out)
        return out.toByteArray()
    }
}
