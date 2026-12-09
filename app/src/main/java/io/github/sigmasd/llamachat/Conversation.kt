package io.github.sigmasd.llamachat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the app does, each with a small system prompt that never changes from one request to the next:
 * llama-server keeps it in its prompt cache, so an answer starts at once instead of after re-reading it.
 * Anything that varies (the target language, the screen, the question) goes in the user's message.
 */
enum class Task(val title: String, val system: String) {
    Chat(
        "Chat",
        """You are a helpful assistant the user talks to from their Android phone. Answer directly and
concisely; give detail when asked for it. Use Markdown only where it helps (lists, code).""",
    ),
    Rewrite(
        "Rewrite",
        """You rewrite the text the user sends so it reads clearly and naturally. Fix grammar, spelling,
punctuation and awkward phrasing; keep the meaning, the language, the tone (casual stays casual) and the
formatting (line breaks, lists, emoji). Change little when little is wrong. Reply with the rewritten text
only: no quotes, no notes, no preamble.""",
    ),
    Translate(
        "Translate",
        """You translate the text the user sends. Its first line names the target language, as
"Into: <language>"; a second line "Else: <language>" may follow; the text comes after a blank line. If the
text is already in the target language, translate it into the "Else" language instead (with no "Else" line,
fix nothing and reply with the text as it is). Keep the meaning, tone and formatting. Reply with the
translation only: no quotes, no notes, no preamble.""",
    ),
    Explain(
        "Explain",
        """You explain the text the user selected on their phone: what it means, and any term,
reference, abbreviation or context a reader might miss. Be brief: a short paragraph or a few bullet points.
Answer in the language the text is written in.""",
    ),
    Share(
        "Shared",
        """The user shares something with you from another app on their phone: text, a web page, an
image or a document, and may ask about it. Answer their request about it. If they ask nothing, summarize
it: the gist in a sentence or two, then the key points. Be concise.""",
    ),
    Assist(
        "Assistant",
        """You are the assistant on the user's Android phone. Their message starts with what is on their
screen right now (its text, sometimes a screenshot), then their request. Answer the request, using the
screen as context. If they ask nothing, say in a sentence what is on the screen and offer what you could do
with it. Be concise.""",
    ),
}

enum class Role { User, Assistant }

class Msg(
    val role: Role,
    content: String = "",
    /** Images, as data URLs. */
    val images: List<String> = emptyList(),
    /** What to show instead of [content] (a user message carrying a whole page shows only the question). */
    val shown: String? = null,
) {
    var content by mutableStateOf(content)
    var reasoning by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    var stats by mutableStateOf<Event.Stats?>(null)

    fun toJson(): JSONObject {
        val j = JSONObject().put("role", if (role == Role.User) "user" else "assistant")
        if (images.isEmpty()) return j.put("content", content)
        val parts = JSONArray()
        images.forEach { parts.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", it))) }
        parts.put(JSONObject().put("type", "text").put("text", content))
        return j.put("content", parts)
    }
}

/** One conversation, streaming its answers on its own scope (so it can move from the sheet to the chat). */
class Conversation(val task: Task, val id: String = java.util.UUID.randomUUID().toString()) {
    val messages = mutableStateListOf<Msg>()
    /** Kept in the chat history (chats, and sheets moved to the chat). */
    var persist = false
    var busy by mutableStateOf(false)
        private set
    var thinking by mutableStateOf(false)
    private val scope = MainScope()
    private var job: Job? = null

    fun send(message: Msg) {
        stop()
        messages += message
        save()
        answer()
    }

    fun save() {
        if (persist) History.save(this)
    }

    /** The history's name for it: the start of the first request. */
    val title: String
        get() = messages.firstOrNull { it.role == Role.User }?.let { it.shown ?: it.content }
            ?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.take(80)
            ?: task.title

    /** Asks again for the last answer. */
    fun retry() {
        stop()
        if (messages.lastOrNull()?.role == Role.Assistant) messages.removeAt(messages.lastIndex)
        if (messages.isNotEmpty()) answer()
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    fun clear() {
        stop()
        messages.clear()
    }

    fun close() = scope.cancel()

    val lastAnswer: Msg? get() = messages.lastOrNull()?.takeIf { it.role == Role.Assistant }

    private fun answer() {
        val history = messages.toList()
        val reply = Msg(Role.Assistant)
        messages += reply
        busy = true
        job = scope.launch {
            val me = coroutineContext[Job]
            try {
                Gateway.stream(task.system, history, thinking).collect { e ->
                    when (e) {
                        is Event.Text -> {
                            e.reasoning?.let { reply.reasoning += it }
                            e.content?.let { reply.content += it }
                        }
                        is Event.Stats -> reply.stats = e
                    }
                }
                // Qwen answers start with a blank line after thinking: drop it.
                reply.content = reply.content.trim()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reply.error = e.message ?: e.toString()
            } finally {
                // A newer answer may already be running: it owns `busy` now.
                if (job === me || job == null) busy = false
                save()
            }
        }
    }
}

/** Hands a conversation from the sheet to the chat screen ("Open in chat"). */
object Handoff {
    var conversation: Conversation? = null
}
