package io.github.sigmasd.llamachat

import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.core.app.ShareCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Files on their way out of a page: what it shares (`navigator.share`) or downloads (`<a download>`), neither of which
 * WebView does. The page's script hands each over in pieces, as a call to the app carries only text ([Files.Bridge]);
 * they wait in [dir] until the share menu or Save as has them.
 */
class Outbox(private val dir: File, private val most: Long = MOST) {
    class Item(val file: File, val type: String) {
        val name: String get() = file.name
    }

    private class Parcel(val home: File) {
        val items = mutableListOf<Item>()
        var out: OutputStream? = null
        var size = 0L
    }

    private val open = ConcurrentHashMap<String, Parcel>()

    /** A new parcel's key. Those of an earlier day go: the apps they were shared with have read them. */
    fun open(): String {
        dir.listFiles { f -> System.currentTimeMillis() - f.lastModified() > DAY }?.forEach { it.deleteRecursively() }
        if (open.size >= 5) open.keys.toList().forEach(::drop) // (left by a page that never finished them)
        val key = UUID.randomUUID().toString()
        open[key] = Parcel(File(dir, key))
        return key
    }

    /** The next pieces are those of a file [name] of this [type]. */
    fun file(key: String, name: String, type: String): Boolean = with(key) { p ->
        if (p.items.size >= MOST_FILES) throw IOException("too many files")
        p.out?.close()
        // (each in a folder of its own: two may have the same name)
        val f = File(p.home, "${p.items.size}").apply { mkdirs() }.resolve(outName(name, type, MimeTypeMap.getSingleton()::getExtensionFromMimeType))
        p.items += Item(f, outType(type) ?: typeOf(f.name))
        p.out = f.outputStream()
    }

    fun part(key: String, base64: String): Boolean = with(key) { p ->
        val b = java.util.Base64.getDecoder().decode(base64)
        p.size += b.size
        if (p.size > most) throw IOException("too big")
        p.out!!.write(b)
    }

    /** All of it, once the page has handed it over; null when it didn't work. */
    fun take(key: String): List<Item>? {
        val p = open.remove(key) ?: return null
        return try {
            p.out?.close()
            p.items
        } catch (_: IOException) {
            p.home.deleteRecursively()
            null
        }
    }

    private fun drop(key: String) {
        val p = open.remove(key) ?: return
        runCatching { p.out?.close() }
        p.home.deleteRecursively()
    }

    /** False when it went wrong (the phone is full, it's too big): the parcel is gone then. */
    private fun with(key: String, f: (Parcel) -> Unit): Boolean {
        val p = open[key] ?: return false
        return try {
            f(p)
            true
        } catch (_: Exception) {
            drop(key)
            false
        }
    }

    companion object {
        private const val MOST = 300_000_000L
        private const val MOST_FILES = 50
        private const val DAY = 24 * 3600_000L

        fun of(context: Context) = Outbox(File(context.cacheDir, "pages"))

        /** A file's type by its name: what Save as goes by, which adds an ending of its own when the two don't match. */
        fun typeOf(name: String) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

        /** Android's share menu for [items] and [text]. */
        fun chooser(context: Context, items: List<Item>, title: String, text: String): Intent {
            val b = ShareCompat.IntentBuilder(context).setType(if (items.isEmpty()) "text/plain" else commonType(items.map { it.type }))
            items.forEach { b.addStream(FileProvider.getUriForFile(context, "${context.packageName}.files", it.file)) }
            if (text.isNotBlank()) b.setText(text)
            if (title.isNotBlank()) b.setSubject(title)
            return b.createChooserIntent()
        }
    }
}

/** The type that fits all of [types]: theirs, or as much of it as they have in common. */
fun commonType(types: List<String>): String = types.distinct().singleOrNull()
    ?: types.map { it.substringBefore('/') }.distinct().singleOrNull()?.let { "$it/*" } ?: "*/*"

/** What a page says a file's type is, without its parameters; null when it says nothing usable. */
fun outType(type: String): String? = type.substringBefore(';').trim().lowercase().takeIf { Regex("[a-z0-9.+-]+/[a-z0-9.+-]+").matches(it) }

/**
 * A name a page gives a file, as one a phone can keep: no folders, nothing unseen that could make it read as another
 * name. One with no ending gets its [type]'s ([ending]).
 */
fun outName(name: String, type: String, ending: (String) -> String?): String {
    val n = name.replace(Regex("[\\p{Cc}\\p{Cf}]"), "").replace(Regex("[/\\\\:*?\"<>|]+"), "-").trim().trimStart('.').trimEnd('.', ' ')
    val whole = n.ifEmpty { "file" }
    val dot = whole.lastIndexOf('.').takeIf { it > 0 && Regex("[\\p{L}\\p{N}_-]{1,15}").matches(whole.substring(it + 1)) }
    val end = if (dot != null) whole.substring(dot) else outType(type)?.takeIf { it != "application/octet-stream" }?.let(ending)?.let { ".$it" }.orEmpty()
    return whole.substring(0, dot ?: whole.length).take(80) + end
}
