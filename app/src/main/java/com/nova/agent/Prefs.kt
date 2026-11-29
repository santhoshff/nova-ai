package com.nova.agent

import android.content.Context

object Prefs {
    // Live API model. Change in the app if Google renames/retires it.
    const val DEFAULT_MODEL = "models/gemini-2.5-flash-native-audio-preview-09-2025"
    const val DEFAULT_VOICE = "Puck"

    private fun sp(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    fun apiKey(c: Context): String = sp(c).getString("key", "") ?: ""
    fun setApiKey(c: Context, v: String) = sp(c).edit().putString("key", v.trim()).apply()
    fun model(c: Context): String = sp(c).getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
    fun setModel(c: Context, v: String) = sp(c).edit().putString("model", v.trim()).apply()

    // Safety (idea from Jarvis): actions can be switched off; risky taps ask first.
    fun allowActions(c: Context) = sp(c).getBoolean("actions", true)
    fun setAllowActions(c: Context, v: Boolean) = sp(c).edit().putBoolean("actions", v).apply()
    fun askRisky(c: Context) = sp(c).getBoolean("risky", true)
    fun setAskRisky(c: Context, v: Boolean) = sp(c).edit().putBoolean("risky", v).apply()

    // Wake name (hands-free)
    fun wakeEnabled(c: Context) = sp(c).getBoolean("wake", false)
    fun setWakeEnabled(c: Context, v: Boolean) = sp(c).edit().putBoolean("wake", v).apply()
    fun wakeName(c: Context): String = sp(c).getString("wakeName", "Nova") ?: "Nova"
    fun setWakeName(c: Context, v: String) = sp(c).edit().putString("wakeName", v.trim()).apply()

    // Second brain: picked notes folder (SAF tree uri); empty = app-private folder
    fun notesTree(c: Context): String = sp(c).getString("tree", "") ?: ""
    fun setNotesTree(c: Context, v: String) = sp(c).edit().putString("tree", v).apply()
}
