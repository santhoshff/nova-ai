package com.nova.agent

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Hands-free wake name. Listens with Android's on-device speech recognizer and fires when it hears the name.
 * Must be created/started/stopped on the main thread. Note: some phones play a small beep on each restart.
 */
class WakeListener(private val ctx: Context, name: String, private val onWake: () -> Unit) {
    private val wake = name.trim().lowercase()
    private val h = Handler(Looper.getMainLooper())
    private var rec: SpeechRecognizer? = null
    private var on = false
    private var lastFire = 0L

    fun start() {
        if (on || wake.isEmpty() || !SpeechRecognizer.isRecognitionAvailable(ctx)) return
        on = true
        listen()
    }

    fun stop() {
        on = false
        h.removeCallbacksAndMessages(null)
        rec?.destroy(); rec = null
    }

    private fun listen() {
        if (!on) return
        rec?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(ctx)
        rec = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) { check(results); again(300) }
            override fun onPartialResults(partial: Bundle?) { check(partial) }
            override fun onError(error: Int) {
                again(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 2000 else 500)
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        )
    }

    private fun again(ms: Long) { if (on) h.postDelayed({ listen() }, ms) }

    private fun check(b: Bundle?) {
        val list = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return
        if (list.any { it.lowercase().contains(wake) }) {
            val now = System.currentTimeMillis()
            if (now - lastFire > 3000) { lastFire = now; onWake() }
        }
    }
}
