package io.github.sigmasd.llamachat

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A chat in the drawer's list; [pinned]: in the Pinned group, on top. */
data class ChatInfo(val id: String, val title: String, val updated: Long, val pinned: Boolean = false)

/**
 * The chats, one JSON file each in the app's private storage (images included, as the data URLs they were
 * sent as), plus index.json (id, title, updated, pinned) for the drawer, in the order it shows them: the pinned
 * ones first, then the rest, each group as the user arranged it (a new chat goes on top of the rest; writing in a
 * chat doesn't move it). The same files as the desktop app's (desktop/src/history.ts): a chat's file carries
 * `named` when the user named it. Written off the main thread, one write at a time.
 */
object History {
    private lateinit var dir: File
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    /** In the drawer's order: the pinned ones first. */
    val chats = mutableStateListOf<ChatInfo>()

    fun init(context: Context) {
        dir = File(context.filesDir, "chats").apply { mkdirs() }
        try {
            chats.addAll(ChatOrder.indexFrom(File(dir, "index.json").readText()))
        } catch (_: Exception) {
        }
    }

    /** Where a chat's file has its model ([Conversation.model]), by its server's address: left out of an export. */
    const val MODEL = "goesOnWith"

    /** A chat as its file has it (as the desktop app's). */
    fun json(c: Conversation): JSONObject = JSONObject()
        .put("id", c.id)
        .put("task", c.task.name)
        .put("name", c.name)
        .apply { if (c.named) put("named", true) }
        .put("mailed", c.mailed)
        .apply { if (c.fromLocal) put("fromLocal", true) }
        .apply { if (c.paused) put("paused", true) }
        .apply { c.model?.let { put(MODEL, JSONObject().put("server", it.server).put("model", it.model)) } }
        .put("messages", JSONArray().apply { c.messages.forEach { put(json(it)) } })

    private fun json(m: Msg): JSONObject = JSONObject()
        .put("role", m.role.name)
        .put("content", m.content)
        .put("reasoning", m.reasoning)
        .put("shown", m.shown)
        .put("error", m.error)
        .put("stats", m.stats?.let { JSONArray(listOf(it.perSecond, it.cached, it.prompt, it.predicted)) })
        .put("model", m.model)
        .put("where", m.where)
        .put("local", m.local)
        .apply { if (m.at > 0) put("at", m.at).put("took", m.took) }
        .put("images", JSONArray(m.images))
        .put("toolCallId", m.toolCallId)
        .put("auto", m.auto)
        .apply { if (m.compact) put("compact", true) }
        .apply { if (m.forgot) put("forgot", true) }
        .put("toolCalls", JSONArray().apply {
            m.toolCalls.forEach {
                put(JSONObject().put("id", it.id).put("name", it.name).put("arguments", it.arguments).put("state", it.state.name).put("result", it.result).put("browser", it.browser).put("page", it.page).put("cut", it.cut))
            }
        })

    fun save(c: Conversation) {
        if (c.messages.none { it.role == Role.User }) return
        val json = json(c).toString()
        set(ChatOrder.placed(chats, ChatInfo(c.id, c.title, System.currentTimeMillis())))
        val index = ChatOrder.indexJson(chats)
        io.launch {
            lock.withLock {
                write(File(dir, "${c.id}.json"), json)
                write(File(dir, "index.json"), index)
            }
        }
    }

    fun load(id: String): Conversation? = try {
        from(JSONObject(File(dir, "$id.json").readText()), id)
    } catch (_: Exception) {
        null
    }

    /** The chat in [j] (as [json] writes it), as [id]. */
    fun from(j: JSONObject, id: String): Conversation {
        val task = runCatching { Task.valueOf(j.getString("task")) }.getOrDefault(Task.Chat)
        return Conversation(task, id).apply {
            persist = true
            name = j.optString("name").takeIf { j.has("name") && !j.isNull("name") && it.isNotBlank() }?.let(Titles::kept)
            named = j.optBoolean("named") && name != null
            mailed = j.optBoolean("mailed")
            fromLocal = j.optBoolean("fromLocal")
            paused = j.optBoolean("paused")
            val a = j.getJSONArray("messages")
            for (i in 0 until a.length()) {
                val m = a.getJSONObject(i)
                val imgs = m.optJSONArray("images")?.let { arr -> (0 until arr.length()).map { arr.getString(it) } }.orEmpty()
                messages += Msg(
                    Role.valueOf(m.getString("role")),
                    m.optString("content"),
                    imgs,
                    m.optString("shown").takeIf { m.has("shown") && !m.isNull("shown") },
                    m.optString("toolCallId").takeIf { m.has("toolCallId") && !m.isNull("toolCallId") },
                    m.optBoolean("auto"),
                    m.optBoolean("compact"),
                ).apply {
                    m.optJSONArray("toolCalls")?.let { calls ->
                        for (k in 0 until calls.length()) {
                            val t = calls.getJSONObject(k)
                            toolCalls += ToolCall(t.getString("id"), t.getString("name"), t.optString("arguments")).apply {
                                result = t.optString("result")
                                browser = t.optBoolean("browser")
                                // chats saved before it was kept: their written content was always left out
                                cut = t.optBoolean("cut", true)
                                page = t.optString("page").takeIf { it.isNotBlank() }
                                // A call still waiting when the app closed was never done.
                                state = runCatching { ToolCall.State.valueOf(t.getString("state")) }.getOrDefault(ToolCall.State.Done)
                                    .let { s -> if (s == ToolCall.State.Done || s == ToolCall.State.Failed) s else ToolCall.State.Declined }
                            }
                        }
                    }
                    reasoning = m.optString("reasoning")
                    forgot = m.optBoolean("forgot")
                    error = m.optString("error").takeIf { m.has("error") && !m.isNull("error") }
                    stats = m.optJSONArray("stats")?.let { a -> Event.Stats(a.optDouble(0), a.optInt(1), a.optInt(2), a.optInt(3)) }
                    model = m.opt("model") as? String
                    where = m.opt("where") as? String
                    local = m.opt("local") as? Boolean
                    at = m.optLong("at")
                    took = m.optLong("took")
                }
            }
            // Saved before chats kept their model: the one that answered last, by its server's name.
            model = j.optJSONObject(MODEL)?.let { ModelRef(it.optString("server"), it.optString("model")) }?.takeIf { it.server.isNotBlank() && it.model.isNotBlank() }
                ?: messages.lastOrNull { it.role == Role.Assistant && it.model != null }?.let { m -> Prefs.current.servers.firstOrNull { it.name == m.where }?.let { ModelRef(it.baseUrl, m.model!!) } }
            // A screenshot is kept in the message that took it to the model: back on its step's card.
            messages.forEachIndexed { i, m ->
                m.toolCalls.filter { it.name == "browser_screenshot" }.forEach { c ->
                    messages.drop(i + 1).firstOrNull { it.auto && it.images.isNotEmpty() }?.let { c.images = it.images }
                }
            }
        }
    }

    /** The chats whose title or messages contain [query] (case ignored), in the list's order. */
    suspend fun search(query: String): List<ChatInfo> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val q = query.trim()
        chats.toList().filter { chat ->
            chat.title.contains(q, ignoreCase = true) || runCatching {
                val a = JSONObject(File(dir, "${chat.id}.json").readText()).getJSONArray("messages")
                (0 until a.length()).any { i ->
                    val m = a.getJSONObject(i)
                    m.optString("role") != "Tool" && (m.optString("shown").ifEmpty { m.optString("content") }).contains(q, ignoreCase = true)
                }
            }.getOrDefault(false)
        }
    }

    /** Pins, unpins or reorders a chat: into the Pinned group or the rest, before [before] (null: at its end; [ChatOrder.moved]). */
    fun move(id: String, pinned: Boolean, before: String?) {
        set(ChatOrder.moved(chats, id, pinned, before))
        val index = ChatOrder.indexJson(chats)
        io.launch { lock.withLock { write(File(dir, "index.json"), index) } }
    }

    fun delete(id: String) {
        chats.removeAll { it.id == id }
        Files.deleteChat(id)
        val index = ChatOrder.indexJson(chats)
        io.launch {
            lock.withLock {
                File(dir, "$id.json").delete()
                write(File(dir, "index.json"), index)
            }
        }
    }

    /** The list as [list] (the drawer keeps its items by their ids). */
    private fun set(list: List<ChatInfo>) {
        if (list == chats.toList()) return
        chats.clear()
        chats.addAll(list)
    }

    private fun write(file: File, text: String) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(file)
    }
}

/** The drawer's order, kept in index.json: pure, tested in HistoryTest. */
object ChatOrder {
    /** The drawer's headings, as keys beside the chats' ids. */
    const val PINNED = "#pinned"
    const val RECENTS = "#recents"

    /**
     * Where a chat dragged over [over] (a chat's id, or a heading) lands, as [moved]'s pinned and before: over a
     * chat, in its place (before it when moving up, after it when moving [down]); over the Pinned heading, the top of
     * Pinned; over the Recents heading, the top of the rest from above, the end of Pinned from below. Null: nowhere.
     */
    fun dropAt(list: List<ChatInfo>, dragged: String, over: String, down: Boolean): Pair<Boolean, String?>? {
        if (list.none { it.id == dragged } || over == dragged) return null
        when (over) {
            PINNED -> return true to list.firstOrNull { it.pinned && it.id != dragged }?.id
            RECENTS -> return if (down) false to list.firstOrNull { !it.pinned && it.id != dragged }?.id else true to null
        }
        val target = list.firstOrNull { it.id == over } ?: return null
        if (!down) return target.pinned to target.id
        val group = list.filter { it.pinned == target.pinned && it.id != dragged }
        return target.pinned to group.getOrNull(group.indexOfFirst { it.id == over } + 1)?.id
    }

    /**
     * The chats in an index.json: an index written before pins (or by hand) is read with the pinned ones first, the
     * order kept otherwise.
     */
    fun indexFrom(text: String): List<ChatInfo> {
        val a = JSONArray(text)
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.opt("id") is String }
            .map { ChatInfo(it.getString("id"), Titles.kept(it.optString("title")), it.optLong("updated"), it.optBoolean("pinned")) }
            .sortedBy { !it.pinned }
    }

    fun indexJson(list: List<ChatInfo>): String = JSONArray().apply {
        list.forEach { put(JSONObject().put("id", it.id).put("title", it.title).put("updated", it.updated).put("pinned", it.pinned)) }
    }.toString()

    /** [list] with [info] saved: a new chat on top of the unpinned ones, one listed where it is (and pinned if it was). */
    fun placed(list: List<ChatInfo>, info: ChatInfo): List<ChatInfo> {
        val at = list.indexOfFirst { it.id == info.id }
        val out = list.toMutableList()
        if (at >= 0) out[at] = info.copy(pinned = list[at].pinned) else out.add(list.count { it.pinned }, info.copy(pinned = false))
        return out
    }

    /**
     * [list] with the chat [id] put in the Pinned group or the rest, before the chat [before] (null, or one in the
     * other group: at the group's end). Dragging and Pin/Unpin both come down to this.
     */
    fun moved(list: List<ChatInfo>, id: String, pinned: Boolean, before: String?): List<ChatInfo> {
        val chat = list.firstOrNull { it.id == id } ?: return list
        if (before == id) return list
        val rest = list.filter { it.id != id }.toMutableList()
        var at = if (before != null) rest.indexOfFirst { it.id == before } else -1
        if (at < 0 || rest[at].pinned != pinned) at = if (pinned) rest.count { it.pinned } else rest.size
        rest.add(at, chat.copy(pinned = pinned))
        return rest
    }
}

/** The names models give chats. */
object Titles {
    /** The title in a model's [answer]; null when there's none in it. */
    fun of(answer: String): String? =
        // Markdown first, so "**Title:** Fajr times" loses its label too.
        Thinking.without(answer).replace(Regex("[*`]|^#+\\s*"), "").trim().replace(Regex("^title\\s*:\\s*", RegexOption.IGNORE_CASE), "")
            .trim('"', '“', '”', '.', ' ').lineSequence().firstOrNull()?.take(60)
            ?.takeIf { it.firstOrNull()?.isLetterOrDigit() == true && !Regex("^(the )?(assistant|user|ai)\\b", RegexOption.IGNORE_CASE).containsMatchIn(it) }

    /** A [title] saved before the thinking was left out of them: what comes before the tag, as its end was cut. */
    fun kept(title: String): String = if ("</think>" !in title) title else title.substringBefore("</think>").removePrefix("<think>").trim(' ', '.').ifEmpty { Thinking.without(title) }
}
