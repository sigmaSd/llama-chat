package io.github.sigmasd.llamachat

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * What another app shared with Llama Chat: read while the user picks its chat ([ShareScreen]), then over the message box
 * ([IncomingCard]) until a message takes it along ([message]). Its files wait in the cache, and go in a chat's own
 * folder only with that message: until then the user can still change chats, or take it off.
 */
class Incoming private constructor(private val dir: File) {
    /** A file for the chat's folder; [text]: its text goes in the message too. */
    private class Kept(val name: String, val file: File, val text: Boolean)

    /** What it is, by its names: known at once, before any of it is read. */
    var given by mutableStateOf<Given?>(null)
        private set

    /** The user's artifacts that take it. */
    var takers by mutableStateOf<List<Artifact>>(emptyList())
        private set
    var reading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)

    /** A chat exported from Llama Chat ([Export.chatIn]), to open as it is. */
    var chat by mutableStateOf<org.json.JSONObject?>(null)
        private set

    val images = mutableStateListOf<String>()
    private val docs = mutableStateListOf<Doc>()
    private val kept = mutableListOf<Kept>()

    /** The page behind a shared link, its title and text: the model can't open it. */
    private var page by mutableStateOf<Pair<String, String>?>(null)
    private var url: String? = null
    private var job: Job? = null

    /** In a few words, for the user. */
    val label: String
        get() {
            val g = given ?: return ""
            val pictures = g.files.count { it.type.startsWith("image/") }
            return buildList {
                (g.title ?: page?.first?.takeIf { it.isNotBlank() } ?: url)?.let { add(it) }
                g.text?.takeIf { it.trim() != url || isEmpty() }?.let { add(it.trim().take(200)) }
                if (pictures > 0) add(if (pictures == 1) "1 picture" else "$pictures pictures")
                g.files.filter { !it.type.startsWith("image/") }.forEach { f ->
                    add(f.name + (docs.firstOrNull { it.name == f.name }?.let { d -> " (${d.pageCount} ${if (d.pageCount == 1) "page" else "pages"}${if (d.text.isEmpty()) ", read as pictures" else ""})" } ?: ""))
                }
            }.joinToString(" · ")
        }

    val onlyPictures get() = images.isNotEmpty() && docs.isEmpty() && kept.isEmpty() && given?.text == null

    /** Roughly how many characters it adds to a message for a model with this [context]. */
    fun weight(context: Int): Int {
        val most = Reading.inMessage(context)
        return (given?.text?.length ?: 0) + (page?.second?.length ?: 0) + docs.sumOf { minOf(it.text.length, most) } + kept.sumOf { if (it.text) minOf(it.file.length().toInt(), most) else 0 }
    }

    private suspend fun read(context: Context, intent: Intent) {
        try {
            val g = withContext(Dispatchers.IO) { Shares.of(context, intent) }
            given = g
            takers = withContext(Dispatchers.IO) { Artifacts.list.toList().filter { g.goesTo(Artifacts.accepts(it)) } }
            // One that can't be read doesn't keep the others out.
            for (f in g.files) try {
                read(context, f)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't read ${f.name}: ${e.message ?: e}"
            }
            val link = g.link
            if (link != null && g.text!!.length - link.length < 300) {
                url = link
                page = Gateway.pageText(link)
            }
        } finally {
            reading = false
        }
    }

    private suspend fun read(context: Context, f: Given.Item) {
        // (a file: address could name one of the app's own)
        if (f.uri.scheme != "content") throw IOException("its address isn't one apps share")
        when {
            f.type == "application/pdf" -> docs += Attach.pdf(context, f.uri, MAX_PAGE)
            f.type.startsWith("image/") -> runCatching { Attach.image(context, f.uri) }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                ?.let { images += it } ?: keep(context, f) // not a picture Android reads (an SVG)
            else -> keep(context, f)
        }
    }

    /**
     * Text is read into the message, and kept in the chat's folder too (a SKILL.md to install); any other file is only
     * kept there, and a zip unpacked, for the model's file tools.
     */
    private suspend fun keep(context: Context, f: Given.Item) {
        val to = File(dir, kept.size.toString())
        val found = withContext(Dispatchers.IO) {
            dir.mkdirs()
            (context.contentResolver.openInputStream(f.uri) ?: throw IOException("the other app didn't give it")).use { from ->
                to.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        val n = from.read(buf)
                        if (n < 0) break
                        size += n
                        if (size > Files.MAX_SHARED) throw IOException("it's over ${Files.size(Files.MAX_SHARED.toLong())}")
                        out.write(buf, 0, n)
                    }
                }
            }
            // (what comes with it can hide its type: a chat's file says what it is itself)
            val bytes = to.readBytes()
            if (Files.isZip(bytes)) null else Export.chatIn(bytes.decodeToString())
        }
        found?.let { chat = it }
        kept += Kept(f.name, to, f.type.startsWith("text/"))
    }

    /**
     * The message that takes it into [c], with what the user [typed] and the pictures they added ([more]). Nothing typed: a
     * new chat sums it up, and one that's under way takes it as what comes next.
     */
    suspend fun message(c: Conversation, typed: String, more: List<String>): Msg {
        val p = c.settings()
        val reads = "read_file" !in Tools.withheld(p, Local.picked(p)?.let(Local::of) == true)
        val most = if (reads) Reading.inMessage(Models.picked(p)?.context ?: 0) else MAX_DOC
        // A long text would stay in the chat for good: its start goes, and the model reads on in the file.
        fun part(text: String, path: String?) = if (text.length <= most) text else if (reads && path != null) Reading.start(text, path) else text.take(MAX_DOC) + "\n[cut here]"
        val g = given ?: Given(null, null, emptyList())
        val b = StringBuilder()
        g.title?.let { b.append("Title: ").append(it).append('\n') }
        url?.let { b.append("Link: ").append(it).append('\n') }
        page?.let { (title, body) ->
            if (title.isNotBlank() && title != g.title) b.append("Page title: ").append(title).append('\n')
            if (body.isNotBlank()) b.append("\n<page>\n").append(body).append("\n</page>\n")
        }
        g.text?.takeIf { it.trim() != url }?.let { b.append("\n<text>\n").append(it).append("\n</text>\n") }
        val about = StringBuilder()
        for (k in kept) {
            val name = Files.freeName(c.id, k.name)
            val (text, said) = withContext(Dispatchers.IO) { k.file.readBytes().let { (if (k.text) it.decodeToString() else null) to Files.saveShared(c.id, name, it) } }
            text?.let { b.append("\n<file name=\"").append(name).append("\">\n").append(part(it, Files.sharedPath(c.id, name))).append("\n</file>\n") }
            about.append("- ").append(name).append(": ").append(said).append('\n')
        }
        if (about.isNotEmpty()) b.append("\nShared files, kept in this chat's folder (read_file reads them, install_skill adds a skill from one):\n").append(about)
        for (d in docs) {
            b.append("\n<document name=\"").append(d.name).append("\" pages=\"").append(d.pageCount).append("\">\n")
            // (a PDF itself isn't kept: its text is, when it doesn't go whole)
            val path = Files.sharedPath(c.id, Files.freeName(c.id, "${d.name}.txt")).takeIf { path ->
                reads && d.text.length > most && withContext(Dispatchers.IO) { runCatching { Files.write(path, d.text) }.isSuccess }
            }
            b.append(part(d.text, path).ifEmpty { "(its first ${d.pages.size} pages are attached as images)" }).append("\n</document>\n")
        }
        val asked = typed.ifEmpty { if (c.messages.isEmpty()) ask else "" }
        b.append('\n').append(if (asked.isEmpty()) NOTHING_SAID else Skills.message(asked) ?: asked)
        return Msg(Role.User, b.toString().trim(), images + docs.flatMap { it.pages } + more, shown = (listOf(asked).filter { it.isNotEmpty() } + clips()).joinToString("\n"))
    }

    /** What a new chat is asked when the user only sends. */
    private val ask get() = when {
        onlyPictures -> "Describe it."
        kept.isNotEmpty() && kept.none { it.text } && docs.isEmpty() && given?.text == null -> "What's in it?"
        else -> "Summarize it."
    }

    /** What came with the message, as the chat shows it (its pictures show themselves). */
    private fun clips(): List<String> = clips(given?.title, page?.first, url, given?.text, docs.map { it.name } + kept.map { it.name })

    /** It's been sent, taken off, or given to an artifact. */
    fun drop() {
        job?.cancel()
        dir.deleteRecursively()
    }

    companion object {
        private const val NOTHING_SAID = "[The user shared this and said nothing more: take it as the next thing in your conversation.]"
        private lateinit var root: File

        fun init(context: Context) {
            root = File(context.cacheDir, "incoming")
            root.deleteRecursively() // what was never sent
        }

        fun isShare(intent: Intent) = intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE

        /** What [intent] (a share) brings, being read in [scope]. */
        fun of(context: Context, intent: Intent, scope: CoroutineScope): Incoming {
            val app = context.applicationContext
            val from = Intent(intent)
            return Incoming(File(root, java.util.UUID.randomUUID().toString())).apply { job = scope.launch { read(app, from) } }
        }

        /** The lines that say what came with a message. */
        internal fun clips(title: String?, pageTitle: String?, url: String?, text: String?, files: List<String>): List<String> = buildList {
            val words = text?.trim()?.takeIf { it.isNotEmpty() && it != url }?.replace(Regex("\\s+"), " ")
            if (url != null) add(listOf(title, pageTitle).firstOrNull { !it.isNullOrBlank() }?.let { "$it ($url)" } ?: url)
            else if (words != null) add(title ?: if (words.length > 80) "“${words.take(80).trimEnd()}…”" else "“$words”")
            addAll(files)
        }.map { "📎 $it" }
    }
}

/**
 * The chats to share to: the one to go on with (the chat that's open, [current], or after the app was closed the one
 * written in last), and the others, in the drawer's order.
 */
internal fun shareTargets(current: String?, chats: List<ChatInfo>): Pair<ChatInfo?, List<ChatInfo>> {
    val first = if (current != null) chats.firstOrNull { it.id == current } else chats.maxByOrNull { it.updated }
    return first to chats.filter { it.id != first?.id }
}
