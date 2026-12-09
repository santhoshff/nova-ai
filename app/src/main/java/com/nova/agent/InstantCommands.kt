package com.nova.agent

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/**
 * Instant commands: no AI, no network, no cost. The wake listener turns your voice into text on the phone,
 * and anything here runs immediately ("Nova, open WhatsApp", "Nova, 16 times 5", "Nova, flashlight on").
 * Anything not recognised here goes to Gemini with the audio you already spoke.
 */
object InstantCommands {

    class Cmd(val label: String, val run: suspend () -> String)

    private val ONES = mapOf(
        "zero" to 0, "oh" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
        "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19
    )
    private val TENS = mapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90
    )
    private val FILLER = setOf("please", "hey", "ok", "okay", "hi", "now", "can", "you", "could")

    private fun clean(raw: String): String {
        var t = raw.lowercase().replace("'", "").replace("\u2019", "").replace(Regex("[^a-z0-9:.% ]"), " ").replace(Regex("\\s+"), " ").trim()
        val words = t.split(" ").filter { it.isNotEmpty() && it !in FILLER }
        t = words.joinToString(" ")
        return t.replace(" a m", " am").replace(" p m", " pm")
    }

    /** "twenty five" -> "25", "one hundred and five" -> "105", "seven thirty" -> "7 30". Other words are kept. */
    private fun numbers(text: String): String {
        val toks = text.split(" ").filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        var i = 0
        while (i < toks.size) {
            val t = toks[i]
            val isNum = (t in ONES && t != "oh") || t in TENS || t == "hundred" || t == "thousand"
            if (!isNum) { out.add(t); i++; continue }
            var total = 0
            var cur = 0
            var last = 0 // 0 start, 1 units 1-9, 2 teens, 3 tens
            var j = i
            while (j < toks.size) {
                val w = toks[j]
                val v = ONES[w]
                if (v != null && w != "oh") {
                    val units = v in 1..9
                    if (!(if (units) (last == 0 || last == 3) else last == 0)) break
                    cur += v
                    last = if (units) 1 else 2
                } else if (w in TENS) {
                    if (last != 0) break
                    cur += TENS[w]!!
                    last = 3
                } else if (w == "hundred") {
                    if (!(last == 1 || (last == 0 && j == i))) break
                    cur = (if (cur == 0) 1 else cur) * 100
                    last = 0
                } else if (w == "thousand") {
                    total += (if (cur == 0) 1 else cur) * 1000
                    cur = 0
                    last = 0
                } else if (w == "and" && j > i && last == 0 && j + 1 < toks.size && (toks[j + 1] in ONES || toks[j + 1] in TENS)) {
                    // "one hundred and five"
                } else break
                j++
            }
            out.add((total + cur).toString())
            i = j
        }
        return out.joinToString(" ").replace(Regex("\\boh (\\d)\\b"), "0$1")
    }

    private fun fmt(d: Double): String =
        if (d == Math.floor(d) && Math.abs(d) < 1e12) d.toLong().toString() else String.format("%.4f", d).trimEnd('0').trimEnd('.')

    private fun off(ctx: Context) = !Prefs.allowActions(ctx)
    private const val OFF_MSG = "Phone actions are turned off in Nova settings."

    fun match(ctx: Context, raw: String): Cmd? {
        val t = clean(raw)
        if (t.isBlank()) return null
        val n = numbers(t)

        // ---- routines you taught Nova ----
        Routines.find(ctx, t)?.let { r -> return Cmd("routine ${r.phrase}") { if (off(ctx)) OFF_MSG else Routines.run(ctx, r) } }
        Regex("^(list|what are) (my )?(routines|shortcuts)$").matchEntire(t)?.let {
            return Cmd("list routines") {
                val l = Routines.list(ctx)
                if (l.isEmpty()) "You have no routines yet." else "Your routines: " + l.joinToString(", ") { it.phrase }
            }
        }
        Regex("^(forget|delete|remove) (the )?(routine|shortcut) (.+)$").matchEntire(t)?.let { m ->
            val p = m.groupValues[4]
            return Cmd("delete routine $p") { if (Routines.delete(ctx, p)) "Forgot $p." else "I don't have a routine called $p." }
        }

        // ---- watching notifications ----
        Regex("^(stop|cancel|clear) (all )?(watching|watches|alerts)$").matchEntire(t)?.let {
            return Cmd("stop watching") { "Stopped ${Watches.clear(ctx)} watches." }
        }
        Regex("^(tell|notify|alert|let) me (know )?(when|if|once) (.+?) (messages|message|messaged|texts|texted|calls|emails|emailed|sends|sent|replies|replied|posts|pings|comments)( me)?$")
            .matchEntire(t)?.let { m ->
                val who = m.groupValues[4].removePrefix("someone ").trim()
                return Cmd("watch $who") { Watches.add(ctx, who, "") }
            }

        // ---- circle to ask ----
        if (Regex("^(circle|circle this|circle to search|circle to ask|search this|whats this|what is this|what is that|whats that|look at this)$").matches(t)) {
            return Cmd("circle to ask") { OverlayService.instance?.startCircleMode(); "" }
        }

        // ---- maths ----
        Regex("^(what is |whats |calculate |compute )?(-?\\d+(?:\\.\\d+)?) ?(plus|minus|times|multiplied by|x|into|divided by|over) ?(-?\\d+(?:\\.\\d+)?)$")
            .matchEntire(n)?.let { m ->
                val a = m.groupValues[2].toDouble(); val b = m.groupValues[4].toDouble()
                val r = when (m.groupValues[3]) {
                    "plus" -> a + b; "minus" -> a - b
                    "times", "multiplied by", "x", "into" -> a * b
                    else -> if (b == 0.0) Double.NaN else a / b
                }
                return Cmd("math") { if (r.isNaN()) "I can't divide by zero." else fmt(r) }
            }
        Regex("^(what is |whats )?(\\d+(?:\\.\\d+)?) (percent|%) of (\\d+(?:\\.\\d+)?)$").matchEntire(n)?.let { m ->
            val r = m.groupValues[2].toDouble() / 100.0 * m.groupValues[4].toDouble()
            return Cmd("math") { fmt(r) }
        }
        Regex("^(what is |whats )?square root of (\\d+(?:\\.\\d+)?)$").matchEntire(n)?.let { m ->
            val r = Math.sqrt(m.groupValues[2].toDouble())
            return Cmd("math") { fmt(r) }
        }

        // ---- time, date, battery ----
        if (Regex("^(what time is it|whats the time|what is the time|time|what time)$").matches(t))
            return Cmd("time") { "It is " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()) }
        if (Regex("^(whats|what is) (the )?(date|day)( today)?$|^what day is it$|^date$").matches(t))
            return Cmd("date") { "Today is " + DateFormat.getDateInstance(DateFormat.FULL).format(Date()) }
        if (Regex("^(battery|battery level|battery percentage|whats my battery|how much battery( is left| do i have)?)$").matches(t))
            return Cmd("battery") {
                val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                "Battery is at ${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)} percent."
            }

        // ---- flashlight, volume, media ----
        if (Regex("^(turn )?(on |off )?(the )?(flashlight|torch)( on| off)?$").matches(t)) {
            val turnOff = t.contains("off")
            return Cmd("flashlight") { torch(ctx, !turnOff) }
        }
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (Regex("^(volume up|turn it up|turn the volume up|louder|raise the volume)$").matches(t))
            return Cmd("volume up") { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); "" }
        if (Regex("^(volume down|turn it down|turn the volume down|quieter|lower the volume)$").matches(t))
            return Cmd("volume down") { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); "" }
        if (t == "mute" || t == "unmute")
            return Cmd(t) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (t == "mute") AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI); ""
            }
        val media = mapOf(
            "pause" to KeyEvent.KEYCODE_MEDIA_PAUSE, "pause music" to KeyEvent.KEYCODE_MEDIA_PAUSE, "stop music" to KeyEvent.KEYCODE_MEDIA_PAUSE,
            "resume" to KeyEvent.KEYCODE_MEDIA_PLAY, "play music" to KeyEvent.KEYCODE_MEDIA_PLAY, "resume music" to KeyEvent.KEYCODE_MEDIA_PLAY,
            "next" to KeyEvent.KEYCODE_MEDIA_NEXT, "next song" to KeyEvent.KEYCODE_MEDIA_NEXT, "skip" to KeyEvent.KEYCODE_MEDIA_NEXT, "skip song" to KeyEvent.KEYCODE_MEDIA_NEXT,
            "previous" to KeyEvent.KEYCODE_MEDIA_PREVIOUS, "previous song" to KeyEvent.KEYCODE_MEDIA_PREVIOUS
        )
        media[t]?.let { code ->
            return Cmd("media $t") {
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)); ""
            }
        }

        // ---- timer / alarm ----
        Regex("^(set )?(a |an )?(\\d+) (second|seconds|minute|minutes|hour|hours) timer$|^(set )?(a )?timer (for )?(\\d+) (second|seconds|minute|minutes|hour|hours)$")
            .matchEntire(n)?.let { m ->
                val g = m.groupValues
                val amount = (if (g[3].isNotEmpty()) g[3] else g[8]).toInt()
                val unit = if (g[4].isNotEmpty()) g[4] else g[9]
                val secs = amount * (if (unit.startsWith("hour")) 3600 else if (unit.startsWith("minute")) 60 else 1)
                return Cmd("timer") {
                    if (off(ctx)) OFF_MSG else {
                        ctx.startActivity(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, secs)
                            .putExtra(AlarmClock.EXTRA_SKIP_UI, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        "Timer set for $amount $unit."
                    }
                }
            }
        Regex("^(set )?(an? )?alarm (for|at) (\\d{1,2})(?: (\\d{2}))? ?(am|pm)?$").matchEntire(n)?.let { m ->
            var h = m.groupValues[4].toInt()
            val min = m.groupValues[5].ifEmpty { "0" }.toInt()
            when (m.groupValues[6]) { "pm" -> if (h < 12) h += 12; "am" -> if (h == 12) h = 0 }
            if (h in 0..23 && min in 0..59) return Cmd("alarm") {
                if (off(ctx)) OFF_MSG else {
                    ctx.startActivity(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, h)
                        .putExtra(AlarmClock.EXTRA_MINUTES, min).putExtra(AlarmClock.EXTRA_SKIP_UI, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    "Alarm set for %d:%02d.".format(h, min)
                }
            }
        }

        // ---- phone navigation ----
        val nav = mapOf(
            "home" to "home", "go home" to "home", "home screen" to "home",
            "back" to "back", "go back" to "back",
            "recents" to "recents", "recent apps" to "recents", "app switcher" to "recents", "show recent apps" to "recents",
            "notifications" to "notifications", "show notifications" to "notifications", "open notifications" to "notifications",
            "quick settings" to "quick_settings", "open quick settings" to "quick_settings",
            "lock" to "lock", "lock screen" to "lock", "lock the screen" to "lock", "lock the phone" to "lock",
            "screenshot" to "screenshot", "take a screenshot" to "screenshot", "take screenshot" to "screenshot"
        )
        nav[t]?.let { b ->
            return Cmd("press $b") {
                if (off(ctx)) OFF_MSG else {
                    val s = NovaAccessibilityService.instance
                    if (s == null) "Turn on Nova's Accessibility first." else { s.press(b); "" }
                }
            }
        }
        Regex("^scroll (down|up)$").matchEntire(t)?.let { m ->
            return Cmd("scroll") {
                if (off(ctx)) OFF_MSG else {
                    val s = NovaAccessibilityService.instance
                    if (s == null) "Turn on Nova's Accessibility first." else { s.scroll(m.groupValues[1]); "" }
                }
            }
        }

        // ---- settings pages ----
        val settings = mapOf(
            "wifi settings" to Settings.ACTION_WIFI_SETTINGS, "wi fi settings" to Settings.ACTION_WIFI_SETTINGS, "open wifi" to Settings.ACTION_WIFI_SETTINGS,
            "bluetooth settings" to Settings.ACTION_BLUETOOTH_SETTINGS, "open bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
            "display settings" to Settings.ACTION_DISPLAY_SETTINGS, "sound settings" to Settings.ACTION_SOUND_SETTINGS,
            "battery settings" to Settings.ACTION_BATTERY_SAVER_SETTINGS, "open settings" to Settings.ACTION_SETTINGS, "settings" to Settings.ACTION_SETTINGS
        )
        settings[t]?.let { action ->
            return Cmd("settings $t") {
                if (off(ctx)) OFF_MSG else { ctx.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "" }
            }
        }

        // ---- call (always shows the Allow prompt, then the dialer) ----
        Regex("^(call|dial|phone) (.+)$").matchEntire(t)?.let { m ->
            val who = m.groupValues[2]
            if (ToolRouter.resolveNumber(ctx, who) != null) return Cmd("call $who") {
                if (off(ctx)) OFF_MSG else ToolRouter.execute(ctx, "call_contact", JSONObject().put("who", who)).lineSequence().first()
            }
        }

        // ---- web search (explicit only) ----
        Regex("^(google|search google for|search the web for) (.+)$").matchEntire(t)?.let { m ->
            val q = m.groupValues[2]
            return Cmd("google $q") {
                if (off(ctx)) OFF_MSG else {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    "Searching for $q."
                }
            }
        }

        // ---- open an app (only if it really exists; otherwise Gemini handles it) ----
        Regex("^(open|launch|start|run) (.+)$").matchEntire(t)?.let { m ->
            val spoken = m.groupValues[2]
            val found = ToolRouter.findApp(ctx, spoken)
            if (found != null) return Cmd("open ${found.second}") {
                if (off(ctx)) OFF_MSG else {
                    ctx.startActivity(found.first.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    "Opening ${found.second}."
                }
            }
        }
        return null
    }

    private fun torch(ctx: Context, on: Boolean): String {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: return "There is no flashlight on this phone."
        cm.setTorchMode(id, on)
        return if (on) "Flashlight on." else "Flashlight off."
    }
}
