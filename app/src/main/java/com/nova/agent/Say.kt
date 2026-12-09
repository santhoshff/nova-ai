package com.nova.agent

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Short spoken confirmations for instant commands and alerts, using the phone's own offline voice. */
object Say {
    private var tts: TextToSpeech? = null
    private var ready = false
    private val queue = ArrayDeque<String>()

    @Synchronized fun speak(ctx: Context, text: String) {
        if (text.isBlank()) return
        val t = tts
        if (t != null && ready) { t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nova"); return }
        queue.addLast(text)
        if (t == null) {
            tts = TextToSpeech(ctx.applicationContext) { status ->
                synchronized(this) {
                    ready = status == TextToSpeech.SUCCESS
                    if (ready) {
                        tts?.setLanguage(Locale.getDefault())
                        while (queue.isNotEmpty()) tts?.speak(queue.removeFirst(), TextToSpeech.QUEUE_ADD, null, "nova")
                    } else queue.clear()
                }
            }
        }
    }

    @Synchronized fun shutdown() {
        tts?.shutdown(); tts = null; ready = false; queue.clear()
    }
}
