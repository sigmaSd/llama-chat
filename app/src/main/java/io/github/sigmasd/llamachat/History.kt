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

data class ChatInfo(val id: String, val title: String, val updated: Long)

/**
 * The chats, one JSON file each in the app's private storage (images included, as the data URLs they were
 * sent as), plus an index of titles for the drawer. Written off the main thread, one write at a time.
 */
object History {
    private lateinit var dir: File
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    /** Newest first. */
    val chats = mutableStateListOf<ChatInfo>()

    fun init(context: Context) {
        dir = File(context.filesDir, "chats").apply { mkdirs() }
        try {
            val a = JSONArray(File(dir, "index.json").readText())
            chats.addAll((0 until a.length()).map { a.getJSONObject(it) }.map { ChatInfo(it.getString("id"), it.getString("title"), it.getLong("updated")) })
        } catch (_: Exception) {
        }
    }

    fun save(c: Conversation) {
        if (c.messages.none { it.role == Role.User }) return
        val json = JSONObject()
            .put("id", c.id)
            .put("task", c.task.name)
            .put("name", c.name)
            .put("mailed", c.mailed)
            .put("messages", JSONArray().apply {
                c.messages.forEach { m ->
                    put(
                        JSONObject()
                            .put("role", m.role.name)
                            .put("content", m.content)
                            .put("reasoning", m.reasoning)
                            .put("shown", m.shown)
                            .put("error", m.error)
                            .put("stats", m.stats?.let { JSONArray(listOf(it.perSecond, it.cached, it.prompt, it.predicted)) })
                            .put("images", JSONArray(m.images))
                            .put("toolCallId", m.toolCallId)
                            .put("auto", m.auto)
                            .put("toolCalls", JSONArray().apply {
                                m.toolCalls.forEach {
                                    put(JSONObject().put("id", it.id).put("name", it.name).put("arguments", it.arguments).put("state", it.state.name).put("result", it.result).put("browser", it.browser).put("page", it.page))
                                }
                            }),
                    )
                }
            })
            .toString()
        val info = ChatInfo(c.id, c.title, System.currentTimeMillis())
        chats.removeAll { it.id == c.id }
        chats.add(0, info)
        val index = indexJson()
        io.launch {
            lock.withLock {
                write(File(dir, "${c.id}.json"), json)
                write(File(dir, "index.json"), index)
            }
        }
    }

    fun load(id: String): Conversation? = try {
        val j = JSONObject(File(dir, "$id.json").readText())
        val task = runCatching { Task.valueOf(j.getString("task")) }.getOrDefault(Task.Chat)
        Conversation(task, id).apply {
            persist = true
            name = j.optString("name").takeIf { j.has("name") && !j.isNull("name") && it.isNotBlank() }
            mailed = j.optBoolean("mailed")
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
                ).apply {
                    m.optJSONArray("toolCalls")?.let { calls ->
                        for (k in 0 until calls.length()) {
                            val t = calls.getJSONObject(k)
                            toolCalls += ToolCall(t.getString("id"), t.getString("name"), t.optString("arguments")).apply {
                                result = t.optString("result")
                                browser = t.optBoolean("browser")
                                page = t.optString("page").takeIf { it.isNotBlank() }
                                // A call still waiting when the app closed was never done.
                                state = runCatching { ToolCall.State.valueOf(t.getString("state")) }.getOrDefault(ToolCall.State.Done)
                                    .let { s -> if (s == ToolCall.State.Done || s == ToolCall.State.Failed) s else ToolCall.State.Declined }
                            }
                        }
                    }
                    reasoning = m.optString("reasoning")
                    error = m.optString("error").takeIf { m.has("error") && !m.isNull("error") }
                    stats = m.optJSONArray("stats")?.let { a -> Event.Stats(a.optDouble(0), a.optInt(1), a.optInt(2), a.optInt(3)) }
                }
            }
            // A screenshot is kept in the message that took it to the model: back on its step's card.
            messages.forEachIndexed { i, m ->
                m.toolCalls.filter { it.name == "browser_screenshot" }.forEach { c ->
                    messages.drop(i + 1).firstOrNull { it.auto && it.images.isNotEmpty() }?.let { c.images = it.images }
                }
            }
        }
    } catch (_: Exception) {
        null
    }

    /** The chats whose title or messages contain [query] (case ignored), newest first. */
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

    fun delete(id: String) {
        chats.removeAll { it.id == id }
        Files.deleteChat(id)
        val index = indexJson()
        io.launch {
            lock.withLock {
                File(dir, "$id.json").delete()
                write(File(dir, "index.json"), index)
            }
        }
    }

    private fun indexJson() = JSONArray().apply {
        chats.forEach { put(JSONObject().put("id", it.id).put("title", it.title).put("updated", it.updated)) }
    }.toString()

    private fun write(file: File, text: String) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(file)
    }
}
