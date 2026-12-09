package com.nova.agent

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Minimal client for the Gemini Live API (BidiGenerateContent WebSocket).
 * profile 0 = full setup (captions + fast end-of-speech), 1 = plain setup, 2 = plain setup without Google Search.
 * AgentSession steps down a profile if the server rejects the setup, so a connection always gets through.
 */
class GeminiLive(
    private val apiKey: String,
    private val model: String,
    private val voice: String,
    private val tools: JSONArray,
    private val systemPrompt: String,
    private val profile: Int,
    private val l: Listener
) {
    interface Listener {
        fun onReady()
        fun onAudio(pcm24k: ByteArray)
        fun onInterrupted()
        fun onToolCall(id: String, name: String, args: JSONObject)
        fun onTranscript(fromModel: Boolean, text: String)
        fun onClosed(reason: String?)
    }

    private val http = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()
    private var ws: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var closedByUs = false

    fun connect() {
        val url = "wss://generativelanguage.googleapis.com/ws/" +
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
        ws = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(setup().toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                ready = false
                if (!closedByUs) l.onClosed("Connection failed: ${response?.code ?: ""} ${t.message ?: ""}".trim())
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                ready = false
                if (!closedByUs) l.onClosed("Closed ($code) $reason".trim())
            }
        })
    }

    private fun setup(): JSONObject {
        val cfg = JSONObject()
            .put("model", if (model.startsWith("models/")) model else "models/$model")
            .put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject().put("voiceConfig", JSONObject()
                    .put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice)))))
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put("tools", tools)
        if (profile == 0) {
            cfg.put("inputAudioTranscription", JSONObject())
            cfg.put("outputAudioTranscription", JSONObject())
            cfg.put("realtimeInputConfig", JSONObject().put("automaticActivityDetection", JSONObject()
                .put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                .put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                .put("prefixPaddingMs", 40)
                .put("silenceDurationMs", 350)))
        }
        return JSONObject().put("setup", cfg)
    }

    private fun handle(text: String) {
        val j = try { JSONObject(text) } catch (e: Exception) { return }
        if (j.has("setupComplete")) { ready = true; l.onReady(); return }

        j.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            for (i in 0 until calls.length()) {
                val c = calls.getJSONObject(i)
                l.onToolCall(c.optString("id"), c.getString("name"), c.optJSONObject("args") ?: JSONObject())
            }
        }

        j.optJSONObject("serverContent")?.let { sc ->
            if (sc.optBoolean("interrupted")) l.onInterrupted()
            sc.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { l.onTranscript(true, it) }
            sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { l.onTranscript(false, it) }
            val parts = sc.optJSONObject("modelTurn")?.optJSONArray("parts") ?: return
            for (i in 0 until parts.length()) {
                val data = parts.getJSONObject(i).optJSONObject("inlineData")?.optString("data").orEmpty()
                if (data.isNotEmpty()) l.onAudio(Base64.decode(data, Base64.DEFAULT))
            }
        }
    }

    private fun media(bytes: ByteArray, mime: String) = JSONObject()
        .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
        .put("mimeType", mime)

    private fun send(o: JSONObject) { ws?.send(o.toString()) }

    fun sendAudio(pcm16k: ByteArray) {
        if (ready) send(JSONObject().put("realtimeInput", JSONObject().put("audio", media(pcm16k, "audio/pcm;rate=16000"))))
    }

    fun sendVideo(jpeg: ByteArray) {
        if (ready) send(JSONObject().put("realtimeInput", JSONObject().put("video", media(jpeg, "image/jpeg"))))
    }

    fun sendText(t: String) {
        if (ready) send(JSONObject().put("realtimeInput", JSONObject().put("text", t)))
    }

    fun sendToolResponse(id: String, name: String, result: String) {
        val r = JSONObject().put("id", id).put("name", name).put("response", JSONObject().put("result", result))
        send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", JSONArray().put(r))))
    }

    fun close() {
        closedByUs = true
        ready = false
        ws?.close(1000, "bye")
        http.dispatcher.executorService.shutdown()
    }
}
