package io.github.sigmasd.llamachat

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebResourceResponse
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A file the model keeps, by its path in the app's storage ("notes/fajr.md", "fajr/index.html"). */
data class StoredFile(val path: String, val size: Long, val updated: Long) {
    val page get() = path.endsWith(".html", ignoreCase = true) || path.endsWith(".htm", ignoreCase = true)
}

/**
 * The model's storage: files that last between chats and scheduled runs (notes, data, web pages), in a
 * folder of the app's own. The browser serves them at [BASE], so a page's relative links load its other
 * files, and pages read and write them through `window.llamachat` ([Bridge]).
 */
object Files {
    private lateinit var root: File
    private val main = Handler(Looper.getMainLooper())

    /** For the Files screen: newest first. */
    val list = mutableStateListOf<StoredFile>()

    /** An address no site has (Android keeps it for apps' own content). */
    const val HOST = "appassets.androidplatform.net"
    const val BASE = "https://$HOST/files/"

    /** What one write may hold: a page, a year of daily lines, a data file. */
    const val MAX = 1_000_000

    fun init(context: Context) {
        root = File(context.filesDir, "files").apply { mkdirs() }
        migrateNotes(context)
        refresh()
    }

    /** The notes of before files: each becomes notes/<name>.txt (the old file is kept aside). */
    private fun migrateNotes(context: Context) {
        val old = File(context.filesDir, "notes.json")
        if (!old.exists()) return
        try {
            val a = JSONArray(old.readText())
            for (i in 0 until a.length()) {
                val n = a.getJSONObject(i)
                val f = File(root, "notes/" + n.getString("name").replace('/', '-').replace(Regex("[#?\\\\]"), "").trim() + ".txt")
                f.parentFile?.mkdirs()
                if (!f.exists()) f.writeText(n.getString("text"))
                n.optLong("updated").takeIf { it > 0 }?.let { f.setLastModified(it) }
            }
            old.renameTo(File(context.filesDir, "notes.json.old"))
        } catch (_: Exception) {
        }
    }

    /** A path made safe: inside the storage, no "..", no leading slash, no characters that break an address. */
    fun clean(path: String): String {
        val p = path.trim().replace('\\', '/').removePrefix(BASE).removePrefix("/").removePrefix("files/")
            .replace(Regex("[#?]"), "-").split('/').map { it.trim() }.filter { it.isNotEmpty() && it != "." }
        if (p.isEmpty()) throw IllegalStateException("the file needs a path, like notes/list.md")
        if (p.any { it == ".." }) throw IllegalStateException("“..” isn't allowed in a path")
        return p.joinToString("/").take(200)
    }

    private fun file(path: String) = File(root, clean(path))

    fun exists(path: String) = runCatching { file(path).isFile }.getOrDefault(false)

    fun text(path: String): String? = runCatching { file(path).takeIf { it.isFile }?.readText() }.getOrNull()

    /** Writes [text] as the file at [path], replacing it. */
    fun write(path: String, text: String): StoredFile {
        val f = file(path)
        if (f.isDirectory) throw IllegalStateException("“${clean(path)}” is a folder")
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.writeText(text.take(MAX))
        if (!tmp.renameTo(f)) throw IllegalStateException("couldn't save the file")
        refresh()
        return StoredFile(clean(path), f.length(), f.lastModified())
    }

    /** Replaces the one place [find] is in the file. */
    fun edit(path: String, find: String, replace: String): StoredFile {
        val text = text(path) ?: throw IllegalStateException("there is no file “${clean(path)}”" + others())
        if (find.isEmpty()) throw IllegalStateException("find is empty")
        var count = 0
        var at = text.indexOf(find)
        while (at >= 0 && count < 2) { count++; at = text.indexOf(find, at + 1) }
        if (count == 0) throw IllegalStateException("the file doesn't contain that text exactly: read it and copy the text to change")
        if (count > 1) throw IllegalStateException("that text is in the file more than once: give more of it around the part to change")
        return write(path, text.replaceFirst(find, replace))
    }

    /** Deletes a file, or a folder with all it holds. */
    fun delete(path: String): Boolean {
        val f = file(path)
        if (!f.exists()) return false
        f.deleteRecursively()
        // Folders left empty go too.
        var dir = f.parentFile
        while (dir != null && dir != root && dir.list()?.isEmpty() == true) {
            dir.delete()
            dir = dir.parentFile
        }
        refresh()
        return true
    }

    /** The address a page is opened at in the browser. */
    fun url(path: String) = BASE + clean(path).split('/').joinToString("/") { android.net.Uri.encode(it) }

    /** The path of a file's address, or null for any other address. */
    fun pathOf(url: String): String? =
        if (url.startsWith(BASE)) android.net.Uri.decode(url.removePrefix(BASE).substringBefore('?').substringBefore('#')) else null

    private fun others() = all().takeIf { it.isNotEmpty() }?.let { ". The files are: " + it.take(30).joinToString(", ") { f -> f.path } } ?: ". There are no files yet."

    private fun all(): List<StoredFile> =
        root.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }
            .map { StoredFile(it.relativeTo(root).invariantSeparatorsPath, it.length(), it.lastModified()) }
            .sortedByDescending { it.updated }.toList()

    private fun refresh() {
        val now = all()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            list.clear(); list.addAll(now)
        } else {
            main.post { list.clear(); list.addAll(now) }
        }
    }

    /** What read_file returns: the list of files, a part of one, or its lines that contain [find]. */
    fun read(path: String, find: String, offset: Int): String {
        if (path.isBlank() || path.trim().trimEnd('/').let { p -> runCatching { file(p).isDirectory }.getOrDefault(false) }) {
            val under = path.trim().trimEnd('/').takeIf { it.isNotEmpty() }?.let { clean(it) + "/" } ?: ""
            val files = all().filter { it.path.startsWith(under) }.sortedBy { it.path }
            return if (files.isEmpty()) "There are no files" + (if (under.isEmpty()) " yet." else " in $under.")
            else files.joinToString("\n") { "- ${it.path} (${size(it.size)})" }
        }
        val text = text(path) ?: throw IllegalStateException("there is no file “${clean(path)}”" + others())
        if (find.isNotBlank()) {
            val lines = text.lines().withIndex().filter { it.value.contains(find.trim(), ignoreCase = true) }
            return if (lines.isEmpty()) "No line of ${clean(path)} contains “$find”." else lines.take(200).joinToString("\n") { "${it.index + 1}: ${it.value}" }
        }
        val from = offset.coerceIn(0, text.length)
        val to = minOf(from + PART, text.length)
        return text.substring(from, to) + when {
            to < text.length -> "\n[Characters $from-$to of ${text.length}. To read on: read_file with offset $to, or find the lines you need.]"
            else -> ""
        }
    }

    private const val PART = 12_000

    fun size(n: Long) = when {
        n >= 1_000_000 -> "%.1f MB".format(n / 1e6)
        n >= 1000 -> "${n / 1000} KB"
        else -> "$n bytes"
    }

    /** The browser's answer for a file's address (404 for one that isn't there). */
    fun serve(url: String): WebResourceResponse? {
        val path = pathOf(url) ?: return null
        val f = runCatching { file(path) }.getOrNull()?.let { if (it.isDirectory) File(it, "index.html") else it }
        if (f == null || !f.isFile) return WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, "Not found".byteInputStream())
        val ext = f.extension.lowercase()
        val mime = when (ext) {
            "html", "htm" -> "text/html"
            "js", "mjs" -> "text/javascript"
            "css" -> "text/css"
            "json" -> "application/json"
            "svg" -> "image/svg+xml"
            "md", "txt", "csv" -> "text/plain"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
        return WebResourceResponse(mime, "utf-8", 200, "OK", mapOf("Cache-Control" to "no-store", "Access-Control-Allow-Origin" to "*"), f.inputStream())
    }

    /**
     * `window.llamachat` in the model's pages: read, write, list and delete the files, so a page keeps its
     * data (a tracker, a list it edits). Other sites get nothing from it.
     */
    object Bridge {
        /** The browser is on one of the model's pages (set by the browser as pages load). */
        @Volatile
        var onPage = false

        private fun <T> guard(f: () -> T): T? = if (onPage) runCatching(f).getOrNull() else null

        @JavascriptInterface
        fun read(path: String): String? = guard { text(path) }

        @JavascriptInterface
        fun write(path: String, text: String): Boolean = guard { Files.write(path, text); true } ?: false

        @JavascriptInterface
        fun list(): String = guard { JSONArray(all().map { JSONObject().put("path", it.path).put("size", it.size).put("updated", it.updated) }).toString() } ?: "[]"

        @JavascriptInterface
        fun remove(path: String): Boolean = guard { delete(path) } ?: false
    }
}
