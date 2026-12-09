package com.nova.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class Watch(val id: Long, val who: String, val keyword: String)

/**
 * "Tell me when Mom messages me." Nova watches your notifications on the phone (no AI, no network) and, when one
 * matches, shows an alert and says it out loud. Each watch fires once. Banking/payment/password apps are never watched.
 */
object Watches {
    private const val FILE = "watches.json"
    private const val CH = "nova_alerts"

    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    @Synchronized fun list(ctx: Context): List<Watch> {
        val out = ArrayList<Watch>()
        try {
            val f = file(ctx)
            if (!f.exists()) return out
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Watch(o.getLong("id"), o.optString("who"), o.optString("kw")))
            }
        } catch (_: Exception) {}
        return out
    }

    @Synchronized private fun store(ctx: Context, list: List<Watch>) {
        val arr = JSONArray()
        for (w in list) arr.put(JSONObject().put("id", w.id).put("who", w.who).put("kw", w.keyword))
        file(ctx).writeText(arr.toString())
    }

    @Synchronized fun add(ctx: Context, who: String, keyword: String): String {
        val w = who.trim().lowercase()
        val k = keyword.trim().lowercase()
        if (w.isEmpty() && k.isEmpty()) return "Tell me who or what to watch for."
        val list = list(ctx).toMutableList()
        if (list.size >= 10) return "Too many watches. Say stop watching first."
        list.add(Watch(System.currentTimeMillis(), w, k))
        store(ctx, list)
        ActivityLog.add(ctx, "watch", "watching for '${(w + " " + k).trim()}'")
        return "OK, I'll tell you when ${(w + " " + k).trim()} shows up in your notifications."
    }

    @Synchronized fun remove(ctx: Context, id: Long) { store(ctx, list(ctx).filter { it.id != id }) }
    @Synchronized fun clear(ctx: Context): Int { val n = list(ctx).size; store(ctx, emptyList()); return n }

    fun matching(ctx: Context, app: String, title: String, text: String): List<Watch> {
        val hay = "$app $title $text".lowercase()
        return list(ctx).filter { (it.who.isEmpty() || hay.contains(it.who)) && (it.keyword.isEmpty() || hay.contains(it.keyword)) }
    }

    /** Heads-up notification + spoken alert. */
    fun alert(ctx: Context, title: String, body: String) {
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "Nova alerts", NotificationManager.IMPORTANCE_HIGH))
            val n = Notification.Builder(ctx, CH)
                .setContentTitle("Nova: $title")
                .setContentText(Safety.redact(body))
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setAutoCancel(true)
                .build()
            nm.notify((System.currentTimeMillis() % 100000).toInt() + 100, n)
        } catch (_: Exception) {}
        Say.speak(ctx, title)
    }
}
