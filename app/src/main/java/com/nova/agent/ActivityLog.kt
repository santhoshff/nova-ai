package com.nova.agent

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What Nova did, on this phone only. Never stores screen text or what you typed; numbers and codes are masked. */
object ActivityLog {
    private const val FILE = "activity.log"

    @Synchronized fun add(ctx: Context, source: String, text: String) {
        try {
            val f = File(ctx.filesDir, FILE)
            val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
            f.appendText("$stamp [$source] ${Safety.redact(text.replace('\n', ' ').take(140))}\n")
            if (f.length() > 60_000) f.writeText(f.readLines().takeLast(300).joinToString("\n") + "\n")
        } catch (_: Exception) {}
    }

    @Synchronized fun recent(ctx: Context, n: Int = 15): List<String> = try {
        val f = File(ctx.filesDir, FILE)
        if (f.exists()) f.readLines().takeLast(n).reversed() else emptyList()
    } catch (_: Exception) { emptyList() }

    @Synchronized fun clear(ctx: Context) { try { File(ctx.filesDir, FILE).delete() } catch (_: Exception) {} }
}
