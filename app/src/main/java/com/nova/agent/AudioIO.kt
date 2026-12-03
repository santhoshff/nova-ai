package com.nova.agent

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.sin

/** Captures 16 kHz mono PCM from the mic with echo cancellation + noise suppression. */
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
        // Nova talks through the loudspeaker: echo cancellation keeps it from hearing itself
        try { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(r.audioSessionId)?.enabled = true } catch (_: Exception) {}
        try { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId)?.enabled = true } catch (_: Exception) {}
        rec = r
        running = true
        r.startRecording()
        Thread {
            val buf = ByteArray(1600) // 50 ms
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

/**
 * Plays Gemini's 24 kHz mono PCM replies OUT LOUD. It switches the phone to communication mode with the
 * loudspeaker (or your headset / Bluetooth if connected) and lifts the call volume if it is low, then restores both.
 * flush() drops queued speech when you interrupt.
 */
class Speaker(ctx: Context) {
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val oldMode = am.mode
    private val oldVolume = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)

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

    companion object {
        private val HEADSET_TYPES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 26 /* TYPE_BLE_HEADSET */
        )

        /** Plays a 1-second beep through the same path so you can check the volume. */
        fun testTone(ctx: Context) {
            val s = Speaker(ctx)
            val n = 24000
            val pcm = ByteArray(n * 2)
            for (i in 0 until n) {
                val v = (sin(2.0 * PI * 440.0 * i / 24000.0) * 9000).toInt()
                pcm[2 * i] = (v and 0xFF).toByte()
                pcm[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
            }
            s.play(pcm)
            try { Thread.sleep(1300) } catch (_: InterruptedException) {}
            s.release()
        }
    }

    init {
        try {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            route()
            val max = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
            if (oldVolume < (max * 0.7).toInt()) {
                am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, (max * 0.8).toInt().coerceAtLeast(1), 0)
            }
        } catch (_: Exception) {}
        track.play()
    }

    @Suppress("DEPRECATION")
    private fun route() {
        if (Build.VERSION.SDK_INT >= 31) {
            val devs = am.availableCommunicationDevices
            val pick = devs.firstOrNull { it.type in HEADSET_TYPES }
                ?: devs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (pick != null) am.setCommunicationDevice(pick)
        } else {
            if (!am.isWiredHeadsetOn && !am.isBluetoothScoOn) am.isSpeakerphoneOn = true
        }
    }

    fun play(pcm: ByteArray) {
        val g = gen
        exec.execute { if (g == gen) track.write(pcm, 0, pcm.size) }
    }

    fun flush() {
        gen++
        track.pause(); track.flush(); track.play()
    }

    @Suppress("DEPRECATION")
    fun release() {
        gen++
        exec.shutdownNow()
        try { track.stop() } catch (_: Exception) {}
        track.release()
        try {
            if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice() else am.isSpeakerphoneOn = false
            am.mode = oldMode
            am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, oldVolume, 0)
        } catch (_: Exception) {}
    }
}
