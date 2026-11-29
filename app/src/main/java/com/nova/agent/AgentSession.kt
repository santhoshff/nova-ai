package com.nova.agent

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.sqrt

/** One conversation: Gemini Live socket + mic + speaker + tool execution. */
class AgentSession(
    private val ctx: Context,
    private val onState: (State, String?) -> Unit,
    private val onLevel: (Float) -> Unit
) : GeminiLive.Listener {

    enum class State { IDLE, CONNECTING, LISTENING, ERROR }

    companion object {
        private const val BASE = """You are Nova, a warm, friendly, concise voice assistant living on the user's Android phone.
Speak naturally in short sentences, in the user's language. You control the phone with the provided functions.

Phone control
- Before tapping or typing in an app, call read_screen, then act step by step and re-check. Coordinates are always 0-1000 (x right, y down), the same in read_screen, tap_xy, point_at and draw_path.
- If a function says a permission is missing or actions are off, tell the user which setting to enable.
- Blank or secure screens (banking, passwords) cannot be read: say so.

Safety
- Never operate banking, payment or password apps; ask the user to do it.
- For calls, SMS, payments, deleting data, signing out or anything irreversible: say what will happen, wait for a yes, then call with confirmed=true. If a function replies ASK FIRST, do exactly that.

Showing things
- When the user asks where something is or how to do something on screen, call point_at (ring or arrow) or draw_path to show it, and say what you are showing.

Memory (the user's notes folder)
- When the user asks about their notes, projects, people or past facts, call notes_search first. When they say remember something, call remember. Never write in _raw; put outputs in _research.
- Use Google Search for current facts. If the user shares screen or camera, describe and help with what you see."""
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var live: GeminiLive? = null
    private var mic: Mic? = null
    private var speaker: Speaker? = null
    @Volatile private var stopped = false
    private val recent = ArrayDeque<String>() // loop guard: repeated identical calls
    @Volatile var muted = false
        set(v) { field = v; mic?.muted = v }

    fun start() {
        val key = Prefs.apiKey(ctx)
        if (key.isBlank()) { onState(State.ERROR, "Add your Gemini API key in the Nova app first"); return }
        onState(State.CONNECTING, null)
        scope.launch {
            val prompt = BASE + "\n\nUser notes context (from their notes folder):\n" + Brain.context(ctx)
            if (stopped) return@launch
            live = GeminiLive(key, Prefs.model(ctx), Prefs.DEFAULT_VOICE, ToolRouter.declarations(), prompt, this@AgentSession)
                .also { it.connect() }
        }
    }

    fun sendFrame(jpeg: ByteArray) { live?.sendVideo(jpeg) }

    override fun onReady() {
        try {
            speaker = Speaker()
            mic = Mic { chunk ->
                live?.sendAudio(chunk)
                var sum = 0.0
                var i = 0
                while (i + 1 < chunk.size) {
                    val s = (chunk[i].toInt() and 0xFF) or (chunk[i + 1].toInt() shl 8)
                    sum += s * s; i += 2
                }
                onLevel((sqrt(sum / (chunk.size / 2)) / 32768.0).toFloat())
            }.also { it.muted = muted; it.start() }
            onState(State.LISTENING, null)
        } catch (e: Exception) {
            stop(); onState(State.ERROR, "Microphone error: ${e.message}")
        }
    }

    override fun onAudio(pcm24k: ByteArray) { speaker?.play(pcm24k) }
    override fun onInterrupted() { speaker?.flush() }

    override fun onToolCall(id: String, name: String, args: JSONObject) {
        scope.launch {
            val sig = name + args.toString()
            val looping = synchronized(recent) {
                recent.addLast(sig)
                if (recent.size > 8) recent.removeFirst()
                recent.count { it == sig } >= 4
            }
            val result = if (looping) "Loop detected: you repeated this call 4 times. Stop and ask the user what to do."
            else ToolRouter.execute(ctx, name, args)
            live?.sendToolResponse(id, name, result)
        }
    }

    override fun onClosed(reason: String?) {
        if (stopped) return
        cleanup()
        onState(State.ERROR, reason ?: "Disconnected")
    }

    fun stop() {
        if (stopped) return
        cleanup()
        onState(State.IDLE, null)
    }

    private fun cleanup() {
        stopped = true
        mic?.stop(); mic = null
        speaker?.release(); speaker = null
        live?.close(); live = null
        scope.cancel()
    }
}
