package com.nova.agent

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Keeps a short in-memory list (never written to disk) of recent notifications so Nova can summarize them. */
class NovaNotificationListener : NotificationListenerService() {

    companion object {
        private val recent = ArrayDeque<String>()

        @Synchronized fun add(line: String) {
            recent.addFirst(line)
            while (recent.size > 30) recent.removeLast()
        }

        @Synchronized fun clear() { recent.clear() }

        @Synchronized fun snapshot(): String =
            if (recent.isEmpty()) "No recent notifications (or notification access is not enabled)."
            else recent.joinToString("\n")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val n = sbn.notification
        if (n.visibility == Notification.VISIBILITY_SECRET) return // app marked it private
        if (Safety.handsOff(sbn.packageName)) return              // banking / payment / password apps
        val e = n.extras
        val title = e.getCharSequence("android.title")?.toString().orEmpty()
        val text = e.getCharSequence("android.text")?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        val app = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (_: Exception) { sbn.packageName }
        add(Safety.redact("$app: $title - $text"))
        for (w in Watches.matching(this, app, title, text)) {
            Watches.remove(this, w.id)
            ActivityLog.add(this, "watch", "matched '${(w.who + " " + w.keyword).trim()}' in $app")
            Watches.alert(this, "$app: ${Safety.redact(title)}", text)
        }
    }

    override fun onListenerDisconnected() { clear() }
    override fun onDestroy() { clear(); super.onDestroy() }
}
