package io.github.sigmasd.llamachat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.webkit.WebResourceResponse
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * What a page takes when the user shares something from another app: it says so in its head,
 * `<meta name="llamachat-share" content="text, link, image/&#42;">`, so it's known without running it. One that has
 * `llamachat.onShare` and doesn't say is offered everything ([guessed]): models forget that line.
 */
class Accepts(private val kinds: Set<String>, val guessed: Boolean = false) {
    val nothing get() = kinds.isEmpty()

    /** Whether it takes files of these [types] (all of them), or without files, this [text], which holds a [link] or not. */
    fun takes(types: List<String>, text: Boolean, link: Boolean): Boolean =
        if (types.isNotEmpty()) types.all { t -> kinds.any { fits(t.lowercase().substringBefore(';').trim(), it) } }
        else text && ("text" in kinds || (link && "link" in kinds))

    private fun fits(type: String, kind: String) = when {
        '/' !in kind -> false
        kind == "*/*" || kind == type -> true
        else -> kind.endsWith("/*") && type.startsWith(kind.dropLast(1))
    }

    /** For Android's share menu: which of res/xml/shortcuts.xml's targets it goes with. */
    val categories: Set<String>
        get() = kinds.mapNotNullTo(LinkedHashSet()) { k ->
            when {
                k == "text" || k == "link" -> "text"
                k == "*/*" -> "any"
                k == "application/pdf" -> "pdf"
                else -> k.substringBefore('/').takeIf { it in setOf("image", "audio", "video") }
            }
        }.mapTo(LinkedHashSet()) { "$CATEGORY.$it" }

    /** In words: "text, links and pictures". */
    val words: String
        get() = kinds.map {
            when (it) {
                "text" -> "text"
                "link" -> "links"
                "image/*" -> "pictures"
                "audio/*" -> "sound"
                "video/*" -> "videos"
                "application/pdf" -> "PDFs"
                "*/*" -> "any file"
                else -> "$it files"
            }
        }.let { if (it.size < 2) it.joinToString() else it.dropLast(1).joinToString() + " and " + it.last() }

    companion object {
        const val CATEGORY = "io.github.sigmasd.llamachat.share"

        private val META = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE)
        private val COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
        private val NAMES = mapOf(
            "text" to "text", "link" to "link", "links" to "link", "url" to "link", "image" to "image/*", "images" to "image/*", "audio" to "audio/*",
            "video" to "video/*", "pdf" to "application/pdf", "file" to "*/*", "files" to "*/*", "any" to "*/*", "*" to "*/*",
        )
        private val TYPE = Regex("(\\*/\\*|[a-z]+/(\\*|[a-z0-9.+-]+))")

        private fun attribute(tag: String, name: String) =
            Regex("\\b$name\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", RegexOption.IGNORE_CASE).find(tag)?.let { m -> m.groupValues.drop(1).first { it.isNotEmpty() || m.groupValues.drop(1).all(String::isEmpty) } }

        private val TAKES = Regex("\\bonShare\\b")

        /** What the page with this [html] says it takes; [code] is that of its folder. */
        fun of(html: String, code: () -> List<String> = { listOf(html) }): Accepts {
            val said = META.findAll(COMMENT.replace(html, "")).map { it.value }
                .firstOrNull { attribute(it, "name").equals("llamachat-share", true) }?.let { attribute(it, "content") }.orEmpty()
            val kinds =
                said.lowercase().split(',', ' ', ';').map { it.trim() }.filter { it.isNotEmpty() }.take(20)
                    .mapNotNull { NAMES[it] ?: it.takeIf(TYPE::matches) }.toCollection(LinkedHashSet())
            return if (kinds.isEmpty() && code().any(TAKES::containsMatchIn)) Accepts(linkedSetOf("text", "*/*"), guessed = true) else Accepts(kinds)
        }
    }
}

/** What another app shared, for an artifact: words, and files not read yet. */
class Given(val title: String?, val text: String?, val files: List<Item>) {
    class Item(val uri: Uri, val name: String, val type: String)

    /** The first web address in the text. */
    val link: String? = text?.let(::firstLink)

    fun goesTo(a: Accepts) = a.takes(files.map { it.type }, !text.isNullOrBlank(), link != null)
}

/** The first web address (http or https) in [text]. */
fun firstLink(text: String): String? = text.indices.firstNotNullOfOrNull { i ->
    if (text[i] != 'h' && text[i] != 'H') null else addressEnd(text, i)?.let { text.substring(i, it) }
}

/**
 * Things shared from other apps to an artifact: picked in Android's share menu, where the artifacts that say they
 * take something are ([Artifacts.offerShares]), or on the screen that asks where a share to Llama Chat goes ([ShareScreen]). A copy waits here until its page asks
 * for it (`llamachat.onShare`).
 */
object Shares {
    /** The most one share may bring to a page: it's all read into its memory. */
    private const val MAX_BYTES = 100_000_000L
    private const val MAX_FILES = 50

    /** Where a page finds the files, at its own address. */
    private const val PATH = "__llamachat-shared/"

    private class Waiting(val key: String, val dir: File, val json: String)

    private lateinit var root: File
    private val waiting = HashMap<String, ArrayDeque<Waiting>>()

    /** Handed to a page, which is reading the files: the artifact, and the folder, by key. */
    private val given = HashMap<String, Pair<String, File>>()

    fun init(context: Context) {
        root = File(context.cacheDir, "shares")
        root.deleteRecursively() // what a page never asked for
    }

    /** What [intent] (a share) brings. Asks the app it's from about its files: not on the main thread. */
    fun of(context: Context, intent: Intent): Given {
        val streams = if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        }
        val files = streams.map { uri ->
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
            val vague = setOf(null, "", "*/*", "application/octet-stream")
            val type = listOf(runCatching { context.contentResolver.getType(uri) }.getOrNull(), intent.type).firstOrNull { it !in vague }
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
            Given.Item(uri, name.take(200), type)
        }
        return Given(
            intent.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() },
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }, files,
        )
    }

    /** Copies what was shared for [a]'s page, which gets it once it's open. Fails when it can't be read, or is too big. */
    suspend fun hand(context: Context, a: Artifact, g: Given) {
        val key = java.util.UUID.randomUUID().toString().replace("-", "")
        val dir = File(root, key)
        withContext(Dispatchers.IO) {
            if (g.files.size > MAX_FILES) throw IOException("that's ${g.files.size} files: up to $MAX_FILES at a time")
            dir.mkdirs()
            try {
                var left = MAX_BYTES
                g.files.forEachIndexed { i, f ->
                    // (a file: address could name one of the app's own)
                    if (f.uri.scheme != "content") throw IOException("couldn't read ${f.name}")
                    val from = context.contentResolver.openInputStream(f.uri) ?: throw IOException("couldn't read ${f.name}")
                    from.use { s ->
                        File(dir, "$i").outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = s.read(buf)
                                if (n < 0) break
                                left -= n
                                if (left < 0) throw IOException("it's over ${Files.size(MAX_BYTES)}")
                                out.write(buf, 0, n)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                dir.deleteRecursively()
                throw e
            }
        }
        val json = JSONObject().put("key", key).put("title", g.title.orEmpty()).put("text", g.text.orEmpty()).put("url", g.link.orEmpty())
            .put("files", JSONArray(g.files.mapIndexed { i, f -> JSONObject().put("name", f.name).put("type", f.type).put("url", "/$PATH$key/$i") }))
        synchronized(waiting) { waiting.getOrPut(a.id) { ArrayDeque() }.add(Waiting(key, dir, json.toString())) }
    }

    /** The next thing shared to artifact [id], for its page: once. */
    fun next(id: String): String? = synchronized(waiting) {
        val w = waiting[id]?.removeFirstOrNull() ?: return null
        given[w.key] = id to w.dir
        w.json
    }

    /** The page of [id] has the files of [key]. */
    fun done(id: String, key: String) {
        val dir = synchronized(waiting) { if (given[key]?.first == id) given.remove(key)?.second else null }
        dir?.deleteRecursively()
    }

    /**
     * The answer for a shared file's address in artifact [id]'s page, or null when [path] isn't one. Never as a page:
     * someone else's HTML, opened at the artifact's address, would be the artifact.
     */
    fun serve(id: String, path: String, limits: Limits?): WebResourceResponse? {
        if (!path.startsWith(PATH)) return null
        val (key, n) = path.removePrefix(PATH).split('/').takeIf { it.size == 2 } ?: listOf("", "")
        val dir = synchronized(waiting) { given[key]?.takeIf { it.first == id }?.second }
        val f = n.toIntOrNull()?.let { i -> dir?.let { File(it, "$i") } }?.takeIf { it.isFile }
            ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, "Not found".byteInputStream())
        val headers = mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff") + limits?.headers.orEmpty()
        return WebResourceResponse("application/octet-stream", null, 200, "OK", headers, f.inputStream())
    }
}
