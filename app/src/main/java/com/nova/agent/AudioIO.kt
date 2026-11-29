package com.nova.agent

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import java.util.concurrent.Executors

/** Captures 16 kHz mono PCM from the mic. VOICE_COMMUNICATION enables echo cancellation. */
class Mic(private val onChunk: (ByteArray) -> Unit) {
    @Volatile private var running = false
    @Volatile var muted = false
    private var rec: AudioRecord? = null

    @SuppressLint("MissingPermission")
    fun start() {
        val size = maxOf(
            AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 6400
        )
        val r = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size
        )
        rec = r
        running = true
        r.startRecording()
        Thread {
            val buf = ByteArray(1600) // 50 ms: lower latency
            while (running) {
                val n = r.read(buf, 0, buf.size)
                if (n > 0 && !muted) onChunk(buf.copyOf(n))
            }
        }.apply { name = "nova-mic"; start() }
    }

    fun stop() {
        running = false
        try { rec?.stop() } catch (_: Exception) {}
        rec?.release()
        rec = null
    }
}

/** Plays Gemini's 24 kHz mono PCM replies. flush() drops queued speech when the user interrupts. */
class Speaker {
    private val track = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        )
        .setAudioFormat(
            AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(24000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        )
        .setBufferSizeInBytes(
            AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT) * 4
        )
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()
    private val exec = Executors.newSingleThreadExecutor()
    @Volatile private var gen = 0

    init { track.play() }

    fun play(pcm: ByteArray) {
        val g = gen
        exec.execute { if (g == gen) track.write(pcm, 0, pcm.size) }
    }

    fun flush() {
        gen++
        track.pause(); track.flush(); track.play()
    }

    fun release() {
        gen++
        exec.shutdownNow()
        try { track.stop() } catch (_: Exception) {}
        track.release()
    }
}
