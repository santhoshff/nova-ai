package com.nova.agent

import android.content.Context
import android.content.res.AssetManager
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File

/**
 * Hands-free wake name, fully OFFLINE (Vosk). One continuous microphone stream, no restarts, so no beeps/ticks.
 * Audio never leaves the phone until the wake name is heard and a Gemini session starts.
 * The small English model is bundled into the APK by the GitHub build (assets/model-en-us).
 * Create / start / stop on the main thread.
 */
class WakeListener(
    private val ctx: Context,
    name: String,
    private val onWake: () -> Unit,
    private val onProblem: (String) -> Unit
) : RecognitionListener {

    companion object {
        @Volatile private var model: Model? = null
        private const val VERSION = "1"
    }

    private val wake = name.lowercase().filter { it.isLetter() }
    private val main = Handler(Looper.getMainLooper())
    private var service: SpeechService? = null
    @Volatile private var on = false
    private var lastFire = 0L

    fun start() {
        if (on || wake.isEmpty()) return
        on = true
        val m = model
        if (m != null) { begin(m); return }
        Thread {
            try {
                val dir = File(ctx.filesDir, "wake-model") // private app storage
                val ok = File(dir, ".ok-$VERSION")
                if (!ok.exists()) {
                    dir.deleteRecursively()
                    copyAssets(ctx.assets, "model-en-us", dir)
                    ok.writeText("ok")
                }
                val mdl = Model(dir.absolutePath)
                model = mdl
                main.post { if (on) begin(mdl) }
            } catch (e: Exception) {
                main.post { on = false; onProblem("Wake-word model missing or failed to load") }
            }
        }.start()
    }

    private fun begin(m: Model) {
        try {
            val rec = Recognizer(m, 16000f, "[\"$wake\", \"hey $wake\", \"[unk]\"]")
            val s = SpeechService(rec, 16000f)
            service = s
            s.startListening(this)
        } catch (e: Exception) {
            on = false
            onProblem("Wake word could not start: ${e.message}")
        }
    }

    fun stop() {
        on = false
        service?.let { it.stop(); it.shutdown() }
        service = null
    }

    override fun onPartialResult(hypothesis: String?) = check(hypothesis, "partial")
    override fun onResult(hypothesis: String?) = check(hypothesis, "text")
    override fun onFinalResult(hypothesis: String?) {}
    override fun onError(exception: Exception?) {}
    override fun onTimeout() {}

    private fun check(h: String?, key: String) {
        if (h == null) return
        val t = try { JSONObject(h).optString(key) } catch (_: Exception) { return }
        if (t.contains(wake)) {
            val now = System.currentTimeMillis()
            if (now - lastFire > 3000) { lastFire = now; main.post { onWake() } }
        }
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
