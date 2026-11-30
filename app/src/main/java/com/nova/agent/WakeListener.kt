package com.nova.agent

import android.content.Context
import android.content.res.AssetManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File

/**
 * Hands-free wake name, fully OFFLINE (Vosk). One continuous mic stream (no restarts, so no beeps).
 * Open-vocabulary recognition + fuzzy match, so "Nova", "no va", "novo" all count. Audio gets a 3x boost for far-field
 * speech and is only analysed while there is sound. Nothing leaves the phone until the name is heard.
 * The model is bundled into the APK by the Gradle build (assets/model-en-us). Call start/stop from the main thread.
 */
class WakeListener(
    private val ctx: Context,
    name: String,
    private val onWake: () -> Unit,
    private val onStatus: (String) -> Unit,
    private val onArmed: () -> Unit
) {
    companion object {
        @Volatile private var model: Model? = null
        private const val VERSION = "1"
    }

    private val wake = name.lowercase().filter { it.isLetter() }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var on = false
    @Volatile private var gen = 0
    private var lastFire = 0L

    fun start() {
        if (on || wake.isEmpty()) return
        on = true
        val my = ++gen
        Thread({ run(my) }, "nova-wake").start()
    }

    fun stop() { on = false; gen++ }

    private fun alive(my: Int) = on && my == gen

    private fun loadModel(): Model? {
        model?.let { return it }
        return try {
            val dir = File(ctx.filesDir, "wake-model") // private app storage
            val ok = File(dir, ".ok-$VERSION")
            if (!ok.exists()) {
                dir.deleteRecursively()
                copyAssets(ctx.assets, "model-en-us", dir)
                ok.writeText("ok")
            }
            Model(dir.absolutePath).also { model = it }
        } catch (t: Throwable) {
            val bundled = try { (ctx.assets.list("model-en-us") ?: emptyArray()).isNotEmpty() } catch (_: Exception) { false }
            main.post {
                onStatus(
                    if (!bundled) "Wake-word model is not inside this APK. Update build.gradle.kts and rebuild."
                    else "Wake-word model failed to load (${t.javaClass.simpleName})"
                )
            }
            null
        }
    }

    private fun run(my: Int) {
        var rec: Recognizer? = null
        var ar: AudioRecord? = null
        try {
            val m = loadModel() ?: return
            rec = Recognizer(m, 16000f)
            val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            @Suppress("MissingPermission")
            val a = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 8000)
            )
            ar = a
            if (a.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("microphone busy")
            try { if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(a.audioSessionId)?.enabled = true } catch (_: Exception) {}
            a.startRecording()
            if (alive(my)) main.post { onArmed() }

            val buf = ShortArray(1600) // 100 ms
            var lastLoud = 0L
            var quiet = false
            while (alive(my)) {
                val n = a.read(buf, 0, buf.size)
                if (n <= 0) continue
                var sum = 0.0
                for (i in 0 until n) {
                    val v = (buf[i] * 3).coerceIn(-32768, 32767)
                    buf[i] = v.toShort()
                    sum += v.toDouble() * v
                }
                val level = Math.sqrt(sum / n) / 32768.0
                val now = SystemClock.uptimeMillis()
                if (level > 0.01) lastLoud = now
                if (now - lastLoud > 1500) { // silence: skip the recogniser to save battery
                    if (!quiet) { rec.reset(); quiet = true }
                    continue
                }
                quiet = false
                val text = if (rec.acceptWaveForm(buf, n)) JSONObject(rec.result).optString("text")
                else JSONObject(rec.partialResult).optString("partial")
                if (text.isNotEmpty() && matches(text) && alive(my)) {
                    val t = System.currentTimeMillis()
                    if (t - lastFire > 3000) { lastFire = t; main.post { onWake() } }
                    rec.reset()
                }
            }
        } catch (t: Throwable) {
            if (alive(my)) main.post { onStatus("Wake word stopped: ${t.message ?: t.javaClass.simpleName}") }
        } finally {
            try { ar?.stop() } catch (_: Exception) {}
            ar?.release()
            try { rec?.close() } catch (_: Exception) {}
            if (my == gen) on = false
        }
    }

    private fun matches(text: String): Boolean {
        val t = text.lowercase()
        if (t.filter { it.isLetter() }.contains(wake)) return true
        if (wake.length >= 4) for (w in t.split(" ")) if (w.length >= 4 && lev(w, wake) <= 1) return true
        return false
    }

    private fun lev(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    private fun copyAssets(am: AssetManager, src: String, dst: File) {
        val kids = am.list(src) ?: emptyArray()
        if (kids.isEmpty()) {
            dst.parentFile?.mkdirs()
            am.open(src).use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
        } else {
            dst.mkdirs()
            for (k in kids) copyAssets(am, "$src/$k", File(dst, k))
        }
    }
}
