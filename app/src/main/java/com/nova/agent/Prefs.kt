package com.nova.agent

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

object Prefs {
    // Live API model. Change in the app if Google renames/retires it.
    const val DEFAULT_MODEL = "models/gemini-3.8-live" // current low-latency Live model (GA)
    const val DEFAULT_VOICE = "Puck"

    private fun plain(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    // The API key lives only in encrypted storage (AES-256, key held in the Android Keystore).
    @Volatile private var secure: SharedPreferences? = null
    @Volatile private var memKey = ""

    private fun sec(c: Context): SharedPreferences? {
        secure?.let { return it }
        synchronized(this) {
            secure?.let { return it }
            return try {
                val app = c.applicationContext
                val master = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
                EncryptedSharedPreferences.create(
                    app, "nova_secure", master,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                ).also { secure = it }
            } catch (_: Exception) { null } // secure storage unavailable: keep the key in memory only
        }
    }

    fun apiKey(c: Context): String {
        val s = sec(c) ?: return memKey
        val v = s.getString("key", "") ?: ""
        if (v.isNotEmpty()) return v
        // one-time migration of a key saved by an older plain-text version
        val old = plain(c).getString("key", "") ?: ""
        if (old.isNotEmpty()) {
            s.edit().putString("key", old).apply()
            plain(c).edit().remove("key").apply()
            return old
        }
        return ""
    }

    fun setApiKey(c: Context, v: String) {
        val key = v.trim()
        val s = sec(c)
        if (s == null) memKey = key else s.edit().putString("key", key).apply()
    }

    fun secureStorageOk(c: Context) = sec(c) != null

    private val RETIRED_MODELS = setOf(
        "models/gemini-2.5-flash-native-audio-preview-09-2025", "models/gemini-2.5-flash-native-audio-preview-12-2025",
        "models/gemini-live-2.5-flash-preview", "models/gemini-2.0-flash-live-001", "models/gemini-3.1-flash-live-preview"
    )

    fun model(c: Context): String {
        val m = plain(c).getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
        return if (m in RETIRED_MODELS) DEFAULT_MODEL else m
    }
    fun setModel(c: Context, v: String) = plain(c).edit().putString("model", v.trim()).apply()

    // Fast start: keep a Gemini connection ready (no audio is sent until you talk)
    fun fastStart(c: Context) = plain(c).getBoolean("fast", true)
    fun setFastStart(c: Context, v: Boolean) = plain(c).edit().putBoolean("fast", v).apply()

    fun allowActions(c: Context) = plain(c).getBoolean("actions", true)
    fun setAllowActions(c: Context, v: Boolean) = plain(c).edit().putBoolean("actions", v).apply()
    fun askRisky(c: Context) = plain(c).getBoolean("risky", true)
    fun setAskRisky(c: Context, v: Boolean) = plain(c).edit().putBoolean("risky", v).apply()

    fun wakeEnabled(c: Context) = plain(c).getBoolean("wake", false)
    fun setWakeEnabled(c: Context, v: Boolean) = plain(c).edit().putBoolean("wake", v).apply()
    fun wakeName(c: Context): String = plain(c).getString("wakeName", "Nova") ?: "Nova"
    fun setWakeName(c: Context, v: String) = plain(c).edit().putString("wakeName", v.trim()).apply()

    fun notesTree(c: Context): String = plain(c).getString("tree", "") ?: ""
    fun setNotesTree(c: Context, v: String) = plain(c).edit().putString("tree", v).apply()
}
