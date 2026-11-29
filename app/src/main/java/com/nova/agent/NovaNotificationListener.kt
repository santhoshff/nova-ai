package com.nova.agent

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Keeps a short rolling list of recent notifications so Nova can read/summarize them. */
class NovaNotificationListener : NotificationListenerService() {

    companion object {
        private val recent = ArrayDeque<String>()

        @Synchronized fun add(line: String) {
            recent.addFirst(line)
            while (recent.size > 30) recent.removeLast()
        }

        @Synchronized fun snapshot(): String =
            if (recent.isEmpty()) "No recent notifications (or notification access is not enabled)."
            else recent.joinToString("\n")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val e = sbn.notification.extras
        val title = e.getCharSequence("android.title")?.toString().orEmpty()
        val text = e.getCharSequence("android.text")?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        val app = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (_: Exception) { sbn.packageName }
        add("$app: $title - $text")
    }
}
