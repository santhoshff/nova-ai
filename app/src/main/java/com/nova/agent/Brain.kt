package com.nova.agent

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Second brain": a plain notes folder as long-term memory (idea from Jarvis, rewritten for Android).
 *   AGENTS.md          rules Nova reads at the start of every chat
 *   _context/          index.md + memory.md (facts Nova remembers)
 *   _raw/              your source material, READ-ONLY for Nova (fixed rule)
 *   _research/         Nova's outputs
 */
interface Store {
    fun read(p: String): String?
    fun write(p: String, text: String, append: Boolean): Boolean
    fun mkdir(p: String)
    fun list(): List<String>
}

private class FileStore(private val root: File) : Store {
    init { root.mkdirs() }
    override fun read(p: String) = File(root, p).takeIf { it.isFile }?.readText()
    override fun write(p: String, text: String, append: Boolean): Boolean {
        val f = File(root, p)
        f.parentFile?.mkdirs()
        if (append) f.appendText(text) else f.writeText(text)
        return true
    }
    override fun mkdir(p: String) { File(root, p).mkdirs() }
    override fun list(): List<String> =
        root.walkTopDown().maxDepth(3).filter { it.isFile }.map { it.relativeTo(root).path }.take(300).toList()
}

private class DocStore(private val ctx: Context, private val root: DocumentFile) : Store {
    private fun find(p: String, create: Boolean, dir: Boolean = false): DocumentFile? {
        var cur: DocumentFile = root
        val parts = p.split("/").filter { it.isNotEmpty() }
        for ((i, part) in parts.withIndex()) {
            val last = i == parts.lastIndex
            var next = cur.findFile(part)
            if (next == null) {
                if (!create) return null
                next = if (last && !dir) cur.createFile("application/octet-stream", part) else cur.createDirectory(part)
            }
            cur = next ?: return null
        }
        return cur
    }

    override fun read(p: String): String? {
        val f = find(p, false)?.takeIf { it.isFile } ?: return null
        return ctx.contentResolver.openInputStream(f.uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    override fun write(p: String, text: String, append: Boolean): Boolean {
        val f = find(p, true)?.takeIf { it.isFile } ?: return false
        ctx.contentResolver.openOutputStream(f.uri, if (append) "wa" else "wt")?.use { it.write(text.toByteArray()) }
        return true
    }

    override fun mkdir(p: String) { find(p, true, dir = true) }

    override fun list(): List<String> {
        val out = ArrayList<String>()
        fun walk(d: DocumentFile, prefix: String, depth: Int) {
            if (depth > 3 || out.size > 300) return
            for (c in d.listFiles()) {
                val n = c.name ?: continue
                if (c.isDirectory) walk(c, "$prefix$n/", depth + 1) else out.add("$prefix$n")
            }
        }
        walk(root, "", 0)
        return out
    }
}

object Brain {
    private val DEFAULT_AGENTS = """
        # AGENTS.md

        - Read _context first (index.md, memory.md)
        - Cite _raw, never edit it
        - Put outputs in _research
        - Keep facts about the user in _context/memory.md
    """.trimIndent() + "\n"

    fun store(ctx: Context): Store {
        val u = Prefs.notesTree(ctx)
        if (u.isNotBlank()) {
            val doc = try { DocumentFile.fromTreeUri(ctx, Uri.parse(u)) } catch (_: Exception) { null }
            if (doc != null && doc.canWrite()) return DocStore(ctx, doc)
        }
        return FileStore(File(ctx.filesDir, "Notes"))
    }

    fun location(ctx: Context) =
        if (Prefs.notesTree(ctx).isNotBlank()) "Folder you picked on the phone" else "Nova app folder (default)"

    fun ensure(ctx: Context) {
        val s = store(ctx)
        if (s.read("AGENTS.md") == null) {
            s.write("AGENTS.md", DEFAULT_AGENTS, false)
            s.write("_context/index.md", "# Index\n\nList your projects and people here.\n", false)
            s.mkdir("_raw"); s.mkdir("_research")
        }
    }

    private fun clean(p: String): String? {
        val s = p.trim().replace('\\', '/').trimStart('/')
        if (s.isEmpty() || s.split("/").any { it == ".." || it == "." }) return null
        return s
    }

    fun list(ctx: Context): String = store(ctx).list().joinToString("\n").ifEmpty { "(empty)" }

    fun read(ctx: Context, p: String): String {
        val c = clean(p) ?: return "invalid path"
        return store(ctx).read(c)?.take(8000) ?: "not found"
    }

    fun write(ctx: Context, p: String, text: String, append: Boolean): String {
        val c = clean(p) ?: return "invalid path"
        if (c == "_raw" || c.startsWith("_raw/")) return "Blocked: _raw is read-only. Put outputs in _research."
        if (!c.endsWith(".md") && !c.endsWith(".txt")) return "Only .md or .txt notes are allowed."
        if (text.length > 20_000) return "Note too long (max 20,000 characters)."
        cache = null
        return if (store(ctx).write(c, text, append)) "saved $c" else "write failed"
    }

    fun remember(ctx: Context, fact: String): String {
        val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        return write(ctx, "_context/memory.md", "- $d: ${fact.trim()}\n", true)
    }

    fun search(ctx: Context, query: String): String {
        val words = query.lowercase().split(" ").filter { it.length > 1 }
        if (words.isEmpty()) return "empty query"
        val s = store(ctx)
        val hits = ArrayList<String>()
        for (path in s.list().filter { it.endsWith(".md") || it.endsWith(".txt") }) {
            val text = s.read(path)?.take(200_000) ?: continue
            for (line in text.lineSequence()) {
                val l = line.lowercase()
                if (words.any { l.contains(it) }) hits.add("$path: ${line.trim().take(200)}")
                if (hits.size >= 25) return hits.joinToString("\n")
            }
        }
        return if (hits.isEmpty()) "no matches" else hits.joinToString("\n")
    }

    /** What Nova is told at the start of every chat. */
    @Volatile private var cache: Pair<Long, String>? = null

    fun context(ctx: Context): String {
        cache?.let { if (System.currentTimeMillis() - it.first < 30_000) return it.second }
        ensure(ctx)
        val s = store(ctx)
        val sb = StringBuilder()
        s.read("AGENTS.md")?.let { sb.append("[AGENTS.md]\n").append(it.take(2000)).append('\n') }
        s.read("_context/index.md")?.let { sb.append("[_context/index.md]\n").append(it.take(2000)).append('\n') }
        s.read("_context/memory.md")?.let { sb.append("[_context/memory.md, latest]\n").append(it.takeLast(1800)) }
        val out = sb.toString().take(6000)
        cache = System.currentTimeMillis() to out
        return out
    }
}
