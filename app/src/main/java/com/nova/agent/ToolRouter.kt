package com.nova.agent

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.telephony.SmsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Declares the functions Gemini may call (phone control, notes memory, pointing) and executes them. */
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

    private val CONF = Triple("confirmed", "BOOLEAN", "True only after the user said yes to this exact action")

    fun declarations(): JSONArray {
        val f = JSONArray()
            // phone control
            .put(fn("open_app", "Open an installed app by name.", Triple("name", "STRING", "App name, e.g. WhatsApp"), required = listOf("name")))
            .put(fn("read_screen", "Read visible text and clickable elements with coordinates (0-1000). Call before tapping."))
            .put(fn("tap_text", "Tap the on-screen element containing this text.", Triple("text", "STRING", "Visible text or label"), CONF, required = listOf("text")))
            .put(fn("tap_xy", "Tap at normalized screen coordinates (0-1000, x right, y down).", Triple("x", "NUMBER", "0-1000"), Triple("y", "NUMBER", "0-1000"), CONF, required = listOf("x", "y")))
            .put(fn("type_text", "Type text into the focused input field (replaces its content).", Triple("text", "STRING", "Text to enter"), required = listOf("text")))
            .put(fn("scroll", "Scroll the screen.", Triple("direction", "STRING", "up, down, left or right"), required = listOf("direction")))
            .put(fn("press_button", "Press a system button.", Triple("button", "STRING", "back, home, recents, notifications, quick_settings, lock or screenshot"), required = listOf("button")))
            .put(fn("open_url", "Open a web link.", Triple("url", "STRING", "Full https URL"), required = listOf("url")))
            .put(fn("read_notifications", "Read the most recent phone notifications."))
            .put(fn("call_contact", "Phone call. Only with confirmed=true after the user said yes.", Triple("who", "STRING", "Contact name or number"), CONF, required = listOf("who", "confirmed")))
            .put(fn("send_sms", "Send an SMS. Read it back first; only with confirmed=true after the user said yes.", Triple("who", "STRING", "Contact name or number"), Triple("message", "STRING", "Message text"), CONF, required = listOf("who", "message", "confirmed")))
            // show on screen
            .put(fn("point_at", "Show the user where something is: draws a ring or arrow on screen for a few seconds.",
                Triple("x", "NUMBER", "0-1000"), Triple("y", "NUMBER", "0-1000"), Triple("label", "STRING", "Short caption"),
                Triple("style", "STRING", "ring or arrow"), required = listOf("x", "y")))
            .put(fn("draw_path", "Draw a line or shape on screen to explain something. points = 'x,y;x,y;x,y' in 0-1000.",
                Triple("points", "STRING", "Semicolon-separated x,y pairs"), Triple("label", "STRING", "Short caption"), required = listOf("points")))
            // second brain
            .put(fn("notes_search", "Search the user's notes folder (second brain). Use when asked about their notes, projects, people or past facts.", Triple("query", "STRING", "Keywords"), required = listOf("query")))
            .put(fn("notes_list", "List files in the notes folder."))
            .put(fn("notes_read", "Read a note.", Triple("path", "STRING", "e.g. projects/app.md"), required = listOf("path")))
            .put(fn("notes_write", "Write or append a note. Never in _raw (read-only). Outputs go in _research.", Triple("path", "STRING", "e.g. _research/summary.md"),
                Triple("content", "STRING", "Markdown text"), Triple("append", "BOOLEAN", "True to append"), required = listOf("path", "content")))
            .put(fn("remember", "Save a durable fact about the user to memory when they ask you to remember something.", Triple("fact", "STRING", "One short fact"), required = listOf("fact")))
        return JSONArray()
            .put(JSONObject().put("functionDeclarations", f))
            .put(JSONObject().put("googleSearch", JSONObject()))
    }

    suspend fun execute(ctx: Context, name: String, a: JSONObject): String = withContext(Dispatchers.Default) {
        try { run(ctx, name, a) } catch (e: Exception) { "error: ${e.message}" }
    }

    private const val NO_A11Y = "Accessibility is not enabled. Tell the user to enable Nova in Accessibility settings."
    private const val OFF = "Phone actions are turned off in Nova settings. Tell the user to switch 'Allow phone actions' on."
    private const val NEED_CONFIRM = "Not confirmed. Ask the user to confirm out loud, then call again with confirmed=true."
    private const val HANDS_OFF = "Blocked: this app handles money or passwords, so Nova does not read or operate it. Ask the user to do it themselves."

    private fun riskyCheck(ctx: Context, label: String, a: JSONObject): String? =
        if (Prefs.askRisky(ctx) && Safety.isRisky(label) && !a.optBoolean("confirmed"))
            "ASK FIRST: '${label.trim()}' looks risky (delete / pay / send / sign out...). Tell the user exactly what will happen, wait for a yes, then call again with confirmed=true."
        else null

    private fun run(ctx: Context, name: String, a: JSONObject): String {
        // ---- tools that need no accessibility ----
        when (name) {
            "notes_search" -> return Brain.search(ctx, a.getString("query"))
            "notes_list" -> return Brain.list(ctx)
            "notes_read" -> return Brain.read(ctx, a.getString("path"))
            "notes_write" -> return Brain.write(ctx, a.getString("path"), a.getString("content"), a.optBoolean("append", false))
            "remember" -> return Brain.remember(ctx, a.getString("fact"))
            "read_notifications" -> return NovaNotificationListener.snapshot()
            "point_at" -> {
                val o = OverlayService.instance ?: return "overlay is not running"
                o.showPointer(a.getDouble("x").toFloat(), a.getDouble("y").toFloat(), a.optString("label", ""), a.optString("style", "ring") == "arrow")
                return "pointing"
            }
            "draw_path" -> {
                val o = OverlayService.instance ?: return "overlay is not running"
                val pts = a.getString("points").split(";").mapNotNull {
                    val p = it.split(","); if (p.size == 2) p[0].trim().toFloatOrNull()?.let { x -> p[1].trim().toFloatOrNull()?.let { y -> x to y } } else null
                }
                if (pts.size < 2) return "need at least 2 points"
                o.showPath(pts, a.optString("label", ""))
                return "drawn"
            }
            "open_app", "open_url", "call_contact", "send_sms" -> if (!Prefs.allowActions(ctx)) return OFF
        }

        when (name) {
            "open_app" -> return openApp(ctx, a.getString("name"))
            "open_url" -> {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(a.getString("url"))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return "opened"
            }
            "call_contact" -> return if (!a.optBoolean("confirmed")) NEED_CONFIRM else call(ctx, a.getString("who"))
            "send_sms" -> return if (!a.optBoolean("confirmed")) NEED_CONFIRM else sms(ctx, a.getString("who"), a.getString("message"))
        }

        // ---- tools that drive the screen (need accessibility) ----
        val svc = NovaAccessibilityService.instance ?: return NO_A11Y
        if (Safety.handsOff(svc.currentPackage())) return HANDS_OFF
        if (name != "read_screen" && !Prefs.allowActions(ctx)) return OFF

        return when (name) {
            "read_screen" -> svc.readScreen()
            "tap_text" -> {
                val q = a.getString("text")
                val node = svc.findTarget(q) ?: return "no matching element found"
                riskyCheck(ctx, q + " " + svc.labelOf(node), a)?.let { return it }
                if (svc.clickNode(node)) "tapped" else "tap failed"
            }
            "tap_xy" -> {
                val (px, py) = svc.toPx(a.getDouble("x").toFloat(), a.getDouble("y").toFloat())
                svc.nodeAt(px, py)?.let { n -> riskyCheck(ctx, svc.labelOf(n), a)?.let { return it } }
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

    private fun has(ctx: Context, p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun openApp(ctx: Context, query: String): String {
        val pm = ctx.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val q = query.lowercase()
        val match = apps.firstOrNull { it.loadLabel(pm).toString().lowercase() == q }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase().contains(q) }
            ?: return "app not found"
        val intent = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return "cannot launch"
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "opened ${match.loadLabel(pm)}"
    }

    private fun resolveNumber(ctx: Context, who: String): String? {
        if (who.count { it.isDigit() } >= 5) return who
        if (!has(ctx, Manifest.permission.READ_CONTACTS)) return null
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?", arrayOf("%$who%"), null
        )?.use { if (it.moveToFirst()) return it.getString(0) }
        return null
    }

    private fun call(ctx: Context, who: String): String {
        val num = resolveNumber(ctx, who) ?: return "contact not found or contacts permission missing"
        val action = if (has(ctx, Manifest.permission.CALL_PHONE)) Intent.ACTION_CALL else Intent.ACTION_DIAL
        ctx.startActivity(Intent(action, Uri.parse("tel:${Uri.encode(num)}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "calling $who"
    }

    private fun sms(ctx: Context, who: String, msg: String): String {
        if (!has(ctx, Manifest.permission.SEND_SMS)) return "SMS permission missing"
        val num = resolveNumber(ctx, who) ?: return "contact not found or contacts permission missing"
        val sm = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java)
        else @Suppress("DEPRECATION") SmsManager.getDefault()
        sm.sendMultipartTextMessage(num, null, sm.divideMessage(msg), null, null)
        return "sms sent to $who"
    }
}
