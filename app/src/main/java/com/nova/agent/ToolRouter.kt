package com.nova.agent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Declares the functions Gemini may call (phone control, notes memory, pointing) and executes them.
 * Security: anything that acts for you (risky taps, calls, SMS) needs YOUR tap on an on-screen Allow prompt.
 * The model cannot approve its own actions.
 */
object ToolRouter {

    private fun fn(name: String, desc: String, vararg params: Triple<String, String, String>, required: List<String> = emptyList()): JSONObject {
        val o = JSONObject().put("name", name).put("description", desc)
        if (params.isNotEmpty()) {
            val props = JSONObject()
            params.forEach { (n, t, d) -> props.put(n, JSONObject().put("type", t).put("description", d)) }
            o.put("parameters", JSONObject().put("type", "OBJECT").put("properties", props)
                .put("required", JSONArray(required)))
        }
        return o
    }

    private val FUNCS: JSONArray by lazy {
        val f = JSONArray()
            .put(fn("open_app", "Open an installed app by name.", Triple("name", "STRING", "App name, e.g. WhatsApp"), required = listOf("name")))
            .put(fn("read_screen", "Read visible text and clickable elements with coordinates (0-1000)."))
            .put(fn("tap_text", "Tap the on-screen element containing this text. Risky buttons show an Allow prompt to the user.", Triple("text", "STRING", "Visible text or label"), required = listOf("text")))
            .put(fn("tap_xy", "Tap at normalized screen coordinates (0-1000, x right, y down).", Triple("x", "NUMBER", "0-1000"), Triple("y", "NUMBER", "0-1000"), required = listOf("x", "y")))
            .put(fn("type_text", "Type text into the focused input field (replaces its content).", Triple("text", "STRING", "Text to enter"), required = listOf("text")))
            .put(fn("scroll", "Scroll the screen.", Triple("direction", "STRING", "up, down, left or right"), required = listOf("direction")))
            .put(fn("press_button", "Press a system button.", Triple("button", "STRING", "back, home, recents, notifications, quick_settings, lock or screenshot"), required = listOf("button")))
            .put(fn("open_url", "Open an http(s) web link.", Triple("url", "STRING", "Full https URL"), required = listOf("url")))
            .put(fn("read_notifications", "Read the most recent phone notifications."))
            .put(fn("call_contact", "Open the dialer for a contact or number. The user gets an Allow prompt, then presses call.", Triple("who", "STRING", "Contact name or number"), required = listOf("who")))
            .put(fn("send_sms", "Prepare an SMS in the messages app. The user gets an Allow prompt and presses send.", Triple("who", "STRING", "Contact name or number"), Triple("message", "STRING", "Message text"), required = listOf("who", "message")))
            .put(fn("point_at", "Show the user where something is: draws a ring or arrow on screen for a few seconds.",
                Triple("x", "NUMBER", "0-1000"), Triple("y", "NUMBER", "0-1000"), Triple("label", "STRING", "Short caption"),
                Triple("style", "STRING", "ring or arrow"), required = listOf("x", "y")))
            .put(fn("draw_path", "Draw a line or shape on screen. points = 'x,y;x,y;x,y' in 0-1000.",
                Triple("points", "STRING", "Semicolon-separated x,y pairs"), Triple("label", "STRING", "Short caption"), required = listOf("points")))
            .put(fn("notes_search", "Search the user's notes folder. Use for questions about their notes, projects, people or past facts.", Triple("query", "STRING", "Keywords"), required = listOf("query")))
            .put(fn("notes_list", "List files in the notes folder."))
            .put(fn("notes_read", "Read a note.", Triple("path", "STRING", "e.g. projects/app.md"), required = listOf("path")))
            .put(fn("notes_write", "Write or append a note. Never in _raw. Outputs go in _research.", Triple("path", "STRING", "e.g. _research/summary.md"),
                Triple("content", "STRING", "Markdown text"), Triple("append", "BOOLEAN", "True to append"), required = listOf("path", "content")))
            .put(fn("remember", "Save a durable fact when the user asks you to remember something.", Triple("fact", "STRING", "One short fact"), required = listOf("fact")))
            .put(fn("save_routine", "Save the screen steps you just performed as a routine the user can run later by voice with no AI. Call right after finishing the steps, when the user says remember/learn this as <name>.", Triple("phrase", "STRING", "Short name, e.g. focus mode"), required = listOf("phrase")))
            .put(fn("run_routine", "Run a saved routine.", Triple("phrase", "STRING", "Routine name"), required = listOf("phrase")))
            .put(fn("list_routines", "List saved routines."))
            .put(fn("delete_routine", "Delete a saved routine.", Triple("phrase", "STRING", "Routine name"), required = listOf("phrase")))
            .put(fn("watch_notifications", "Alert the user (heads-up notification and a spoken line) the next time a notification arrives from this sender or app, or containing this word.", Triple("who", "STRING", "Sender or app name, may be empty"), Triple("keyword", "STRING", "Word to look for, may be empty")))
            .put(fn("stop_watching", "Cancel all notification watches."))
        f
    }

    fun declarations(withSearch: Boolean = true): JSONArray {
        val a = JSONArray().put(JSONObject().put("functionDeclarations", FUNCS))
        if (withSearch) a.put(JSONObject().put("googleSearch", JSONObject()))
        return a
    }

    private val UI_TOOLS = setOf("open_app", "tap_text", "tap_xy", "type_text", "scroll", "press_button", "open_url")
    private fun succeeded(r: String) =
        r == "tapped" || r == "typed" || r == "scrolled" || r == "pressed" || r.startsWith("opened")

    /** First line of a tool result is its status; later lines are the attached screen. */
    fun isSuccess(r: String): Boolean = succeeded(r.lineSequence().first())

    /** What goes in the activity log: tool and a short label, never typed text, messages or screen contents. */
    private fun summarize(name: String, a: JSONObject): String = when (name) {
        "open_app" -> "open_app ${a.optString("name")}"
        "tap_text" -> "tap_text ${a.optString("text").take(40)}"
        "type_text" -> "type_text (${a.optString("text").length} characters)"
        "send_sms" -> "send_sms to ${a.optString("who")}"
        "call_contact" -> "call_contact ${a.optString("who")}"
        "open_url" -> "open_url ${a.optString("url").take(60)}"
        "notes_write", "remember" -> name
        else -> name
    }

    /** After a screen action, wait a moment and attach the new screen so the model needs no extra read_screen call. */
    suspend fun execute(ctx: Context, name: String, a: JSONObject): String = withContext(Dispatchers.Default) {
        try {
            val r = run(ctx, name, a)
            val ok = succeeded(r)
            ActivityLog.add(ctx, "gemini", summarize(name, a) + " -> " + r.lineSequence().first().take(60))
            if (ok) Routines.record(name, a)
            if (name in UI_TOOLS && ok) {
                delay(450)
                val s = NovaAccessibilityService.instance
                if (s != null && !Safety.handsOff(s.currentPackage())) r + "\nScreen now:\n" + s.readScreen().take(1500) else r
            } else r
        } catch (e: Exception) { "error: ${e.message}" }
    }

    private const val NO_A11Y = "Accessibility is not enabled. Tell the user to enable Nova in Accessibility settings."
    private const val OFF = "Phone actions are turned off in Nova settings. Tell the user to switch 'Allow phone actions' on."
    private const val HANDS_OFF = "Blocked: this app handles money, passwords, permissions or installs, so Nova does not read or operate it. Ask the user to do it themselves."
    private const val DENIED = "The user denied this action."

    private suspend fun userOk(msg: String): Boolean {
        val d = OverlayService.instance?.requestConfirm(msg) ?: return false
        return withTimeoutOrNull(26_000) { d.await() } == true
    }

    private suspend fun run(ctx: Context, name: String, a: JSONObject): String {
        // ---- no accessibility needed ----
        when (name) {
            "notes_search" -> return Brain.search(ctx, a.getString("query"))
            "notes_list" -> return Brain.list(ctx)
            "notes_read" -> return Brain.read(ctx, a.getString("path"))
            "notes_write" -> return Brain.write(ctx, a.getString("path"), a.getString("content"), a.optBoolean("append", false))
            "remember" -> return Brain.remember(ctx, a.getString("fact"))
            "save_routine" -> return Routines.save(ctx, a.getString("phrase"), Routines.lastSteps())
            "list_routines" -> return Routines.list(ctx).joinToString("\n") { "${it.phrase} (${it.steps.size} steps)" }.ifEmpty { "No routines yet." }
            "delete_routine" -> return if (Routines.delete(ctx, a.getString("phrase"))) "deleted" else "no such routine"
            "run_routine" -> {
                val r = Routines.find(ctx, a.getString("phrase")) ?: return "no such routine"
                if (!Prefs.allowActions(ctx)) return OFF
                return Routines.run(ctx, r)
            }
            "watch_notifications" -> return Watches.add(ctx, a.optString("who"), a.optString("keyword"))
            "stop_watching" -> { Watches.clear(ctx); return "ok, no more watches" }
            "read_notifications" -> return NovaNotificationListener.snapshot()
            "point_at" -> {
                val o = OverlayService.instance ?: return "overlay is not running"
                o.showPointer(a.getDouble("x").toFloat(), a.getDouble("y").toFloat(), a.optString("label", ""), a.optString("style", "ring") == "arrow")
                return "pointing"
            }
            "draw_path" -> {
                val o = OverlayService.instance ?: return "overlay is not running"
                val pts = a.getString("points").split(";").mapNotNull {
                    val p = it.split(",")
                    if (p.size == 2) p[0].trim().toFloatOrNull()?.let { x -> p[1].trim().toFloatOrNull()?.let { y -> x to y } } else null
                }
                if (pts.size < 2) return "need at least 2 points"
                o.showPath(pts, a.optString("label", ""))
                return "drawn"
            }
        }

        when (name) {
            "open_app", "open_url", "call_contact", "send_sms" -> if (!Prefs.allowActions(ctx)) return OFF
        }
        when (name) {
            "open_app" -> return openApp(ctx, a.getString("name"))
            "open_url" -> return openUrl(ctx, a.getString("url"))
            "call_contact" -> return call(ctx, a.getString("who"))
            "send_sms" -> return sms(ctx, a.getString("who"), a.getString("message"))
        }

        // ---- screen-driving tools (need accessibility) ----
        val svc = NovaAccessibilityService.instance ?: return NO_A11Y
        if (Safety.handsOff(svc.currentPackage()) && name != "press_button") return HANDS_OFF
        if (name != "read_screen" && !Prefs.allowActions(ctx)) return OFF

        return when (name) {
            "read_screen" -> svc.readScreen()
            "tap_text" -> {
                val q = a.getString("text")
                val node = svc.findTarget(q) ?: return "no matching element found"
                val label = (q + " " + svc.labelOf(node)).trim()
                if (Prefs.askRisky(ctx) && Safety.isRisky(label) && !userOk("Nova wants to tap:\n\"${label.take(60)}\"\n\nAllow?")) return DENIED
                if (svc.clickNode(node)) "tapped" else "tap failed"
            }
            "tap_xy" -> {
                val (px, py) = svc.toPx(a.getDouble("x").toFloat(), a.getDouble("y").toFloat())
                val label = svc.nodeAt(px, py)?.let { svc.labelOf(it) }.orEmpty()
                if (Prefs.askRisky(ctx) && Safety.isRisky(label) && !userOk("Nova wants to tap:\n\"${label.take(60)}\"\n\nAllow?")) return DENIED
                if (svc.tap(px, py)) "tapped" else "tap failed"
            }
            "type_text" -> when {
                svc.focusedIsPassword() -> "Blocked: that is a password field. Ask the user to type it."
                svc.typeText(a.getString("text")) -> "typed"
                else -> "no focused input field; tap a text field first"
            }
            "scroll" -> if (svc.scroll(a.getString("direction"))) "scrolled" else "scroll failed"
            "press_button" -> if (svc.press(a.getString("button"))) "pressed" else "unsupported button"
            else -> "unknown function $name"
        }
    }

    private fun lev(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    /** Finds an installed app by (spoken) name: exact, contains, or close spelling like "whats app". */
    fun findApp(ctx: Context, spoken: String): Pair<Intent, String>? {
        val pm = ctx.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val q = spoken.lowercase().filter { it.isLetterOrDigit() }
        if (q.isEmpty()) return null
        fun key(r: android.content.pm.ResolveInfo) = r.loadLabel(pm).toString().lowercase().filter { it.isLetterOrDigit() }
        val match = apps.firstOrNull { key(it) == q }
            ?: apps.firstOrNull { q.length >= 3 && key(it).contains(q) }
            ?: apps.firstOrNull { q.length >= 5 && lev(key(it), q) <= 2 }
            ?: return null
        val intent = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return null
        return Pair(intent, match.loadLabel(pm).toString())
    }

    private fun openApp(ctx: Context, query: String): String {
        val found = findApp(ctx, query) ?: return "app not found"
        ctx.startActivity(found.first.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "opened ${found.second}"
    }

    private fun openUrl(ctx: Context, url: String): String {
        val u = Uri.parse(url.trim())
        val scheme = u.scheme?.lowercase()
        if ((scheme != "https" && scheme != "http") || u.host.isNullOrEmpty()) return "Only http(s) links are allowed."
        ctx.startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "opened link"
    }

    fun resolveNumber(ctx: Context, who: String): String? {
        if (who.count { it.isDigit() } >= 5) return who.filter { it.isDigit() || it == '+' }
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?", arrayOf("%$who%"), null
        )?.use { if (it.moveToFirst()) return it.getString(0) }
        return null
    }

    private suspend fun call(ctx: Context, who: String): String {
        val num = resolveNumber(ctx, who) ?: return "contact not found (or contacts permission missing)"
        if (!userOk("Nova wants to open the dialer for\n$who ($num).\n\nAllow?")) return DENIED
        ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(num)}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "opened dialer with $who; press the call button to dial"
    }

    private suspend fun sms(ctx: Context, who: String, msg: String): String {
        val num = resolveNumber(ctx, who) ?: return "contact not found (or contacts permission missing)"
        if (!userOk("Nova wants to prepare this SMS to $who:\n\n\"${msg.take(120)}\"\n\nAllow?")) return DENIED
        ctx.startActivity(
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(num)}")).putExtra("sms_body", msg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return "opened messages with the text ready; the Send button still needs a tap"
    }
}
