package io.github.sigmasd.llamachat

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One chat, out of the app: as text to read, or as a file with everything in it (the messages as kept, each tool
 * call with its result, and what they were answered with), which opens in Llama Chat again and is what to send when
 * something went wrong. Never a server's key.
 */
object Export {
    /** Marks a chat's file, in its `format`. */
    const val FORMAT = "llama-chat-chat"
    private const val VERSION = 1

    /** The most text handed over as text; more goes as a file (Android refuses a share of about a megabyte). */
    private const val MAX_TEXT = 60_000

    /**
     * The chat as Markdown: who said what, and each step as one line. [details]: with the model's thinking and what
     * each step was given and gave.
     */
    fun markdown(c: Conversation, details: Boolean, step: (ToolCall) -> String = Tools::describe): String {
        val b = StringBuilder("# ").append(c.title).append("\n")
        var who: Role? = null
        for (m in c.messages) {
            if (m.role == Role.Tool || m.auto) continue
            // an answer in several rounds (between its tools) is one answer
            if (m.role != who || m.role == Role.User) b.append("\n**").append(if (m.role == Role.User) "You" else m.model?.let(::shortModel) ?: "Llama Chat").append("**\n")
            who = m.role
            if (m.images.isNotEmpty()) b.append("\n_[").append(if (m.images.size == 1) "a picture" else "${m.images.size} pictures").append("]_\n")
            if (details && m.reasoning.isNotBlank()) b.append("\n_Thinking:_\n\n").append(quoted(m.reasoning)).append("\n")
            val text = (if (m.role == Role.User) m.shown ?: m.content else m.content).trim()
            if (text.isNotEmpty()) b.append("\n").append(text).append("\n")
            m.toolCalls.forEach { t ->
                val how = when (t.state) {
                    ToolCall.State.Done -> ""
                    ToolCall.State.Failed -> " (failed)"
                    else -> " (not done)"
                }
                // its first line: what it wrote or sent goes on below it, and isn't asked for here
                b.append("\n- _").append(step(t).lineSequence().first().trim().replace("_", "\\_")).append("_").append(how).append("\n")
                if (details) {
                    if (t.arguments.isNotBlank()) b.append("\n").append(fenced(t.arguments)).append("\n")
                    if (t.result.isNotBlank()) b.append("\n").append(fenced(t.result)).append("\n")
                }
            }
            m.error?.let { b.append("\n_Error: ").append(it).append("_\n") }
        }
        return b.toString()
    }

    private fun quoted(text: String) = text.trim().lineSequence().joinToString("\n") { "> $it".trimEnd() }

    /** In a code block whose fence is longer than any in the text. */
    private fun fenced(text: String): String {
        val fence = "`".repeat(maxOf(3, (Regex("`{3,}").findAll(text).maxOfOrNull { it.value.length } ?: 0) + 1))
        return "$fence\n${text.trim()}\n$fence"
    }

    /** The chat's file: [History.json], and under `setup` what it's answered with now. */
    fun json(c: Conversation): JSONObject {
        val chat = History.json(c).apply { remove(History.MODEL) } // its server's address isn't for others
        // an agent's steps are only in memory: they go too while they are
        val messages = chat.getJSONArray("messages")
        c.messages.forEachIndexed { i, m ->
            m.toolCalls.forEachIndexed { k, t -> t.agent?.let { messages.getJSONObject(i).getJSONArray("toolCalls").getJSONObject(k).put("agent", History.json(it).apply { remove(History.MODEL) }) } }
        }
        return JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("exported", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ENGLISH).format(Date()))
            .put("app", BuildConfig.VERSION_NAME)
            .put("setup", setup(c))
            .put("chat", chat)
    }

    private fun setup(c: Conversation): JSONObject {
        val p = c.settings()
        val j = JSONObject().put("android", Build.VERSION.SDK_INT).put("phone", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("toolsOff", JSONArray(p.toolsOff.sorted())).put("toolsOn", JSONArray(p.toolsOn.sorted())).put("toolsLocal", JSONArray(p.toolsLocal.sorted()))
            .put("skills", JSONArray(runCatching { Skills.list().map { it.name } }.getOrDefault(emptyList())))
        val to = Local.picked(p) ?: return j
        val m = Local.listed(to)
        val local = Local.of(to)
        return j.put("model", to.second).put("server", to.first.name).put("owner", m?.owner ?: to.first.owner).put("local", local)
            .put("context", m?.context ?: 0)
            .put("thinking", Prefs.thinking(m ?: Model(to.second, server = to.first.baseUrl)))
            .put("system", c.system(local)).put("tools", JSONArray(c.toolNames(local)))
    }

    /** The private things the chat read, in words for the dialog ("your email and your calendar"); null: none. */
    fun read(c: Conversation): String? {
        val done = c.messages.flatMap { it.toolCalls }.filter { it.state == ToolCall.State.Done }.map { it.name }.toSet()
        val what = listOf(
            "your email" to Tools.mailReading, "your notifications" to setOf("read_notifications"), "your calendar" to setOf("read_calendar"),
            "your contacts" to setOf("read_contacts"), "your location" to setOf("get_location"), "your files" to setOf("read_file"), "Termux" to setOf("termux"),
        ).filter { (_, names) -> names.any(done::contains) }.map { it.first }
        return when (what.size) {
            0 -> null
            1 -> what[0]
            else -> what.dropLast(1).joinToString(", ") + " and " + what.last()
        }
    }

    private fun name(c: Conversation) = c.title.replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-').take(50).trim('-').ifEmpty { "chat" }

    fun shareText(context: Context, c: Conversation, details: Boolean) {
        val text = markdown(c, details)
        if (text.length > MAX_TEXT) return shareFile(context, c, name(c) + ".md", "text/markdown", text)
        context.startActivity(chooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SUBJECT, c.title), c))
    }

    fun shareChat(context: Context, c: Conversation) = shareFile(context, c, name(c) + ".llamachat.json", "application/json", json(c).toString(1))

    private fun shareFile(context: Context, c: Conversation, name: String, type: String, text: String) {
        val out = File(context.cacheDir, "exports").apply { deleteRecursively(); mkdirs() }.resolve(name)
        out.writeText(text)
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", out)
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(name, uri)
        context.startActivity(chooser(send, c))
    }

    private fun chooser(send: Intent, c: Conversation) = Intent.createChooser(send, "Export ${c.title}")

    /**
     * The chat in a shared file's [text], or null when it isn't one. It gets an id of its own, so it never takes the
     * place of a chat here, and only pictures it carries itself (an address in it would be loaded).
     */
    fun chatIn(text: String): JSONObject? {
        if (FORMAT !in text) return null
        val j = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (j.optString("format") != FORMAT) return null
        val chat = j.optJSONObject("chat") ?: return null
        val messages = chat.optJSONArray("messages") ?: return null
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i) ?: return null
            val images = m.optJSONArray("images") ?: continue
            m.put("images", JSONArray((0 until images.length()).map { images.optString(it) }.filter { it.startsWith("data:image/") }))
        }
        return chat
    }

    /** A chat from [chatIn], as a chat of its own (for [Handoff]), or why it can't be read. */
    fun open(chat: JSONObject): Result<Conversation> = runCatching {
        val c = History.from(chat, java.util.UUID.randomUUID().toString())
        require(c.messages.any { it.role == Role.User }) { "there is nothing in it" }
        c
    }
}
