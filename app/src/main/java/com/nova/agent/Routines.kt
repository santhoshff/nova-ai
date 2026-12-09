package com.nova.agent

import android.content.Context
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class Step(val name: String, val args: String)
class Routine(val phrase: String, val steps: List<Step>)

/**
 * Routines Nova learns. While Nova does a task for you it records the steps that worked (open app, tap, type,
 * scroll...). Say "remember this as focus mode" and the steps are saved under that phrase. Next time, "Nova, focus mode"
 * replays them on the phone with no AI at all. Risky taps still show the Allow prompt on every replay.
 */
object Routines {
    private const val FILE = "routines.json"
    private val UI = setOf("open_app", "tap_text", "tap_xy", "type_text", "scroll", "press_button", "open_url")
    private val recent = ArrayDeque<Triple<Long, String, String>>()

    // ---- recorder ----
    @Synchronized fun record(name: String, args: JSONObject) {
        if (name !in UI) return
        recent.addLast(Triple(System.currentTimeMillis(), name, args.toString()))
        while (recent.size > 20) recent.removeFirst()
    }

    @Synchronized fun lastSteps(maxAgeMs: Long = 120_000L): List<Step> {
        val now = System.currentTimeMillis()
        return recent.filter { now - it.first <= maxAgeMs }.map { Step(it.second, it.third) }
    }

    // ---- store ----
    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    @Synchronized private fun load(ctx: Context): MutableList<Routine> {
        val out = ArrayList<Routine>()
        try {
            val f = file(ctx)
            if (!f.exists()) return out
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val steps = ArrayList<Step>()
                val sa = o.getJSONArray("steps")
                for (j in 0 until sa.length()) {
                    val s = sa.getJSONObject(j)
                    steps.add(Step(s.getString("n"), s.getString("a")))
                }
                out.add(Routine(o.getString("phrase"), steps))
            }
        } catch (_: Exception) {}
        return out
    }

    @Synchronized private fun store(ctx: Context, list: List<Routine>) {
        val arr = JSONArray()
        for (r in list) {
            val sa = JSONArray()
            for (s in r.steps) sa.put(JSONObject().put("n", s.name).put("a", s.args))
            arr.put(JSONObject().put("phrase", r.phrase).put("steps", sa))
        }
        file(ctx).writeText(arr.toString())
    }

    fun norm(s: String): String =
        s.lowercase().filter { it.isLetterOrDigit() || it == ' ' }.trim().replace(Regex("\\s+"), " ")

    @Synchronized fun list(ctx: Context): List<Routine> = load(ctx)

    @Synchronized fun save(ctx: Context, phrase: String, steps: List<Step>): String {
        val p = norm(phrase)
        if (p.isEmpty() || p.length > 60) return "Give the routine a short name."
        if (steps.isEmpty()) return "I have no recent steps to save. Do the task first, then ask me to remember it."
        val list = load(ctx)
        list.removeAll { it.phrase == p }
        list.add(Routine(p, steps.takeLast(15)))
        store(ctx, list)
        ActivityLog.add(ctx, "routine", "saved '$p' (${steps.takeLast(15).size} steps)")
        return "Saved routine '$p' with ${steps.takeLast(15).size} steps. Say it to run it instantly."
    }

    @Synchronized fun delete(ctx: Context, phrase: String): Boolean {
        val p = norm(phrase)
        val list = load(ctx)
        val removed = list.removeAll { it.phrase == p }
        if (removed) { store(ctx, list); ActivityLog.add(ctx, "routine", "deleted '$p'") }
        return removed
    }

    /** Finds a routine from what was said: exact phrase, or "run / start / do <phrase>". */
    fun find(ctx: Context, spoken: String): Routine? {
        val s = norm(spoken)
        val stripped = s.removePrefix("run ").removePrefix("start ").removePrefix("do ").removePrefix("activate ").trim()
        return list(ctx).firstOrNull { it.phrase == s || it.phrase == stripped }
    }

    suspend fun run(ctx: Context, r: Routine): String {
        for ((i, s) in r.steps.withIndex()) {
            val res = ToolRouter.execute(ctx, s.name, JSONObject(s.args))
            val first = res.lineSequence().firstOrNull().orEmpty()
            if (!ToolRouter.isSuccess(first)) return "Stopped at step ${i + 1}: ${first.take(80)}"
            delay(600)
        }
        return "Done: ${r.phrase}"
    }
}
