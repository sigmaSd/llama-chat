package io.github.sigmasd.llamachat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * A model a server lists: a chat model, or (llamatop's tags) a speech-to-text model ("transcribe") or a voice, which
 * reads text aloud ("speak"; a lone llama-server's says that its model gives sound only), or one that does something
 * else, such as pictures ("other"). Lemonade says it with labels ([Gateway.kindOf]). [server] is its server's address, [where] the server's name, shown after it ("Qwen4-35B-A3B · pc").
 */
data class Model(
    val id: String,
    val ready: Boolean = true,
    val context: Int = 0,
    val kind: String = "chat",
    val server: String = "",
    val where: String = "",
    /**
     * The efforts it takes (`reasoning_effort`), least first, as the server lists them in `meta.efforts` (acp-chat's
     * agents; llamatop's runs, from their templates). "off" or "none" among them turns thinking off ([Thinking]).
     */
    val efforts: List<String> = emptyList(),
    /** Its template reads `chat_template_kwargs.enable_thinking` (llamatop's `meta.enable_thinking`; a lone llama-server's /props). */
    val thinkingSwitch: Boolean = false,
    /** Who serves it (`owned_by`): "llamatop", "acp-chat"…, or "". */
    val owner: String = "",
    /** acp-chat's agents: the agent's name for the model ("Sonnet"), and its line about it; else "". */
    val title: String = "",
    val description: String = "",
    /** acp-chat's agents: whose model it is ("claude"); "" elsewhere. */
    val agent: String = "",
    /** An agent's own entry ("claude"): the model a session opens with ("sonnet"), when the gateway knows (`meta.model`). */
    val opens: String = "",
    /** Its server sends a sign of life this often (seconds) while it works, when asked (llamatop's `meta.heartbeat`); 0: it doesn't. */
    val heartbeat: Double = 0.0,
    /** Takes tools (a provider lists which of its models don't). */
    val tools: Boolean = true,
    /** A provider's model that costs nothing. */
    val free: Boolean = false,
    /** It can read text aloud (`/audio/speech`): a voice, or a chat model that speaks too. */
    val speaks: Boolean = false,
    /** The languages it speaks ("en"), when its server says. */
    val languages: List<String> = emptyList(),
) {
    val isChat get() = kind != "transcribe" && kind != "speak" && kind != "other"
}

sealed interface Event {
    data class Text(val reasoning: String?, val content: String?) : Event
    /** A piece of a tool call: its name and id come first, its arguments (JSON text) in pieces. */
    data class ToolDelta(val index: Int, val id: String?, val name: String?, val arguments: String?) : Event
    /** Why the answer ended, as the chat API says it: "stop", "tool_calls", "length" (it was cut)… */
    data class Finish(val reason: String) : Event
    /** What the agent is doing meanwhile (acp-chat's gateway: the tool it's using, "" once done). */
    data class Status(val text: String) : Event
    /** How much of the prompt llama-server has read, before the first word (it reads a long chat in batches). */
    data class Progress(val done: Int, val total: Int) : Event
    /** What a provider wants back with this answer, as it gave it ([Msg.providerState]). */
    data class State(val text: String) : Event
    /** The connection was lost: what came of this answer is void, it's asked again. */
    data object Lost : Event
    /** The server is reached again after [Lost], and starts the answer over. */
    data object Back : Event
    /** llama-server's timings: how fast it wrote, and how much of the prompt came from its cache. */
    data class Stats(val perSecond: Double, val cached: Int, val prompt: Int, val predicted: Int) : Event {
        /** Tokens in the context after this answer. */
        val total get() = cached + prompt + predicted
    }
}

class GatewayError(message: String) : IOException(message)

/**
 * The OpenAI-compatible servers: llamatop's gateway, acp-chat's gateway, llama-server, Ollama, vLLM, a hosted
 * API… Each request goes to its model's server.
 */
object Gateway {
    internal val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        // The first bytes can take a long while: picking a run that isn't up starts it, llamatop answers one
        // request at a time (this one waits for the others), and a long chat is read again when its cache is
        // gone. Stop cancels the call meanwhile, so this only catches a server that went quiet for good.
        .readTimeout(15, TimeUnit.MINUTES)
        .build()

    private fun request(s: Server, path: String): Request.Builder {
        val b = Request.Builder().url(s.baseUrl.trim().trimEnd('/') + path)
        if (s.apiKey.isNotBlank()) b.header("Authorization", "Bearer ${s.apiKey.trim()}")
        return b
    }

    /** A server's models, each marked with the server. */
    suspend fun models(s: Server): List<Model> = if (Providers.idOf(s.baseUrl) != null) Providers.models(s) else withContext(Dispatchers.IO) {
        stoppable {
            friendly(s) {
                modelList(s)
            }
        }
    }

    private fun Stoppable.modelList(s: Server): List<Model> {
        val models = call(request(s, "/models").build()).execute().use { r ->
            if (!r.isSuccessful) throw failure(r)
            modelsFrom(JSONObject(r.body!!.string()), s)
        }
        // llama-server on its own (one model, owned by "llamacpp") lists nothing of its template: its /props has it
        val only = models.singleOrNull()
        if (only?.owner == "llamacpp" && only.efforts.isEmpty() && !only.thinkingSwitch) {
            val t = template(s)
            return listOf(only.copy(thinkingSwitch = Regex("\\benable_thinking\\b").containsMatchIn(t), efforts = Thinking.sorted(Thinking.templateEfforts(t))))
        }
        return models
    }

    /** A llama-server's chat template, from its /props (at the server's root, beside /v1); "" when it won't say. */
    private fun template(s: Server): String = try {
        val root = s.baseUrl.trim().trimEnd('/').removeSuffix("/v1")
        val quick = http.newBuilder().callTimeout(3, TimeUnit.SECONDS).build()
        val b = Request.Builder().url("$root/props")
        if (s.apiKey.isNotBlank()) b.header("Authorization", "Bearer ${s.apiKey.trim()}")
        quick.newCall(b.build()).execute().use { r -> if (r.isSuccessful) JSONObject(r.body!!.string()).optString("chat_template") else "" }
    } catch (_: Exception) {
        "" // not llama-server, or too slow: nothing known of its thinking
    }

    /**
     * What a Lemonade model does, by its labels, as Lemonade itself decides it: "chat" wins, and one that names no
     * job chats (versions before August 2026 didn't label chat models).
     */
    private fun kindOf(labels: List<String>) = when {
        "chat" in labels -> "chat"
        "transcription" in labels -> "transcribe"
        "tts" in labels -> "speak"
        labels.any { it in OTHER_JOBS } -> "other"
        else -> "chat"
    }

    private val OTHER_JOBS = setOf("image", "video", "3d", "audio-generation", "embeddings", "embedding", "reranking", "classification", "classifier")

    /** The models in a server's /models answer, each marked with the server [s]. */
    fun modelsFrom(j: JSONObject, s: Server): List<Model> {
        val data = j.getJSONArray("data")
        return (0 until data.length()).map {
            val m = data.getJSONObject(it)
            val meta = m.optJSONObject("meta") ?: JSONObject()
            fun text(key: String) = meta.opt(key) as? String ?: ""
            fun list(a: JSONArray?) = a?.let { (0 until it.length()).mapNotNull { k -> it.opt(k) as? String } }.orEmpty()
            val efforts = list(meta.optJSONArray("efforts"))
            val gives = list(m.optJSONObject("architecture")?.optJSONArray("output_modalities"))
            val owner = m.opt("owned_by") as? String ?: ""
            val kind = text("kind").ifBlank {
                if (owner == "lemonade") kindOf(list(m.optJSONArray("labels"))) else if (gives == listOf("audio")) "speak" else "chat"
            }
            Model(
                m.getString("id"),
                meta.optBoolean("ready", true),
                meta.optInt("n_ctx"),
                kind,
                s.baseUrl,
                s.name,
                efforts = Thinking.sorted(efforts),
                thinkingSwitch = meta.opt("enable_thinking") == true,
                owner = owner,
                title = text("title"),
                description = text("description"),
                agent = text("agent"),
                opens = text("model"),
                heartbeat = meta.optDouble("heartbeat", 0.0),
                speaks = kind == "speak" || "audio" in gives,
                languages = list(meta.optJSONArray("languages")),
            )
        }
    }

    /** The calls [stoppable] makes, to cancel. */
    private class Stoppable {
        val calls = CopyOnWriteArrayList<Call>()
        fun call(r: Request, on: OkHttpClient = http): Call = on.newCall(r).also { calls += it }
    }

    /**
     * Runs [f], cancelling the calls it makes as soon as the coroutine is cancelled. A call blocks its thread
     * until the server answers (minutes while llamatop starts a model) and doesn't notice the coroutine
     * stopping, so without this Stop waits for the answer to start.
     */
    private suspend fun <T> stoppable(f: suspend Stoppable.() -> T): T = coroutineScope {
        val s = Stoppable()
        val stopper = launch {
            try {
                awaitCancellation()
            } finally {
                s.calls.forEach { it.cancel() }
            }
        }
        try {
            s.f()
        } catch (e: IOException) {
            // A cancelled call fails ("Canceled", "Socket closed"): that's the stop, not an error to show.
            if (s.calls.any { it.isCanceled() }) throw CancellationException("Stopped", e) else throw e
        } finally {
            stopper.cancel()
        }
    }

    /** Says what to check when the gateway can't be reached at all (and the status shows it). */
    private suspend inline fun <T> friendly(s: Server, f: () -> T): T =
        try {
            f().also { Models.reached(s.baseUrl) }
        } catch (e: java.net.UnknownHostException) {
            held(s)
            throw GatewayError("Can't find ${host(s)}: check the address (and Tailscale, for an address on your tailnet)").also { Models.unreachable(s.baseUrl, it.message!!) }
        } catch (e: java.net.ConnectException) {
            held(s)
            throw GatewayError("Can't reach ${host(s)}: is the server running, and reachable from this phone?").also { Models.unreachable(s.baseUrl, it.message!!) }
        } catch (e: java.net.SocketTimeoutException) {
            held(s)
            throw GatewayError("${host(s)} didn't answer in time")
        } catch (e: IOException) {
            throw cut(s, e) ?: e
        }

    /**
     * What to say when a connection that was made broke, or null when [e] is something else: OkHttp's own words
     * for it ("java.io.EOFException", "unexpected end of stream") say nothing to people.
     */
    internal fun cut(s: Server, e: IOException): GatewayError? {
        val broke = when (e) {
            is GatewayError, is java.net.NoRouteToHostException -> false
            is java.io.EOFException, is java.net.SocketException, is java.net.ProtocolException, is java.net.SocketTimeoutException -> true
            else -> Regex("^(unexpected end of stream|stream was reset)").containsMatchIn(e.message.orEmpty())
        }
        return if (broke) GatewayError("The connection to ${host(s)} was lost before the answer was done") else null
    }

    /** Fails with what to allow when it's Android 17 that keeps the app from the local network: it only looks like a server that's off. */
    private suspend fun held(s: Server) {
        val app = LocalNetwork.app ?: return
        if (LocalNetwork.missing(app, android.net.Uri.parse(s.baseUrl.trim()).host.orEmpty())) throw GatewayError(LocalNetwork.held(host(s))).also { Models.unreachable(s.baseUrl, it.message!!) }
    }

    private fun host(s: Server) = s.baseUrl.substringAfter("://").substringBefore('/')

    /** The server [model] is on: the one picked with it ([at]), else the first that lists it, else the first. */
    fun serverOf(model: String = Prefs.current.model, at: String = Prefs.current.server): Server? {
        val servers = Prefs.current.servers
        return servers.firstOrNull { it.baseUrl == at }
            ?: Models.list.firstOrNull { it.id == model }?.let { m -> servers.firstOrNull { it.baseUrl == m.server } }
            ?: servers.firstOrNull()
    }

    /** The model to use and its server: the one picked in [p], else the first running one (and remember it). */
    suspend fun target(p: Settings = Prefs.current): Pair<Server, String> {
        if (p.servers.isEmpty()) throw GatewayError("No server yet: add one in Settings")
        if (p.model.isNotBlank()) return serverOf(p.model, p.server)!! to p.model
        val failures = mutableListOf<String>()
        for (server in p.servers) {
            val list = try {
                models(server).filter { it.isChat }
            } catch (e: GatewayError) {
                failures += e.message.orEmpty()
                continue
            }
            val m = list.firstOrNull { it.ready } ?: list.firstOrNull() ?: continue
            Prefs.update { it.picking(m) }
            return server to m.id
        }
        throw GatewayError(failures.firstOrNull() ?: "The servers list no models")
    }

    /**
     * Streams a chat completion (server-sent events). Cancelling the collector cancels the request. [conversation]
     * (the chat's id) or [oneShot] (a request outside any chat: a title, a page's `ask`) go as the x-conversation
     * and x-one-shot headers: acp-chat's gateway keeps an agent's session per chat by them, other servers ignore them.
     * [to]: the server and model, when the caller already chose them (an answer's rounds all go to the same one).
     * The model thinks as picked for it ([Prefs.thinking]), or as [effort] says (one of its [Thinking.choices]); [quick]: a request on its own (a title, a page's ask),
     * without thinking where it can stop.
     *
     * A busy model and a dead connection look the same: nothing comes. Where the server gives signs of life
     * ([Model.heartbeat]), silence means the connection is lost, and it's asked again ([Event.Lost], then
     * [Event.Back]): whoever collects drops what came so far. Elsewhere (an agent would do its work twice) it waits.
     */
    fun stream(
        system: String,
        messages: List<Msg>,
        quick: Boolean = false,
        tools: JSONArray? = null,
        conversation: String? = null,
        oneShot: Boolean = false,
        to: Pair<Server, String>? = null,
        effort: String? = null,
        /** Asked at the end of a chat, with its thinking ([Thinking.same]), so what the server read of it still serves. */
        same: Boolean = false,
    ): Flow<Event> = flow {
        val (s, model) = to ?: target()
        val beat = Models.list.firstOrNull { it.id == model && it.server == s.baseUrl }?.heartbeat ?: 0.0
        // (one id for all the tries: the server ends the one before, which would keep the model busy)
        val id = java.util.UUID.randomUUID().toString()
        var tries = 0
        while (true) {
            val attempt = if (beat > 0) Attempt(id, tries > 0, maxOf(SILENCE, (beat * 4000).toLong())) else null
            try {
                emitAll(once(system, messages, quick, tools, conversation, oneShot, s to model, effort, attempt, same))
                return@flow
            } catch (e: GatewayError) {
                throw e // the server's own words
            } catch (e: IOException) {
                if (attempt == null) throw cut(s, e) ?: e
                // Never reached: said at once, as before (it's off, or Tailscale is).
                if (tries == 0 && !attempt.sent) friendly(s) { throw e }
                if (tries == AGAIN.size) throw GatewayError("The connection to ${host(s)} was lost, and trying again didn't help. Is this phone's connection good enough?")
                emit(Event.Lost)
                http.connectionPool.evictAll() // the others to it are as dead
                kotlinx.coroutines.delay(AGAIN[tries++])
            }
        }
    }.flowOn(Dispatchers.IO)

    /** One try at an answer from a server that gives signs of life every so often: [silence] ms without any, and it's lost. */
    private class Attempt(val id: String, val again: Boolean, silence: Long) {
        /** A connection was made, and the request went into it. */
        @Volatile var sent = false
        val http: OkHttpClient = Gateway.http.newBuilder().readTimeout(silence, TimeUnit.MILLISECONDS).writeTimeout(silence, TimeUnit.MILLISECONDS)
            .eventListener(object : okhttp3.EventListener() {
                override fun requestHeadersStart(call: Call) {
                    sent = true
                }
            }).build()
    }

    /** How long without a sign of life means the connection is lost, in milliseconds. */
    internal var SILENCE = 30_000L

    /** How long before each new try, in milliseconds. */
    internal var AGAIN = listOf(1_000L, 3_000L, 5_000L, 10_000L, 20_000L, 30_000L)

    private val tellers = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Tells acp-chat's gateway that the user stopped this chat's answer ([conversation], the chat's id): its agent may be
     * waiting for what a tool came to, with no request open whose end would say so, and would go on by itself later. What
     * comes next in the chat waits for it, a few seconds at most ([Job.join]). Null for other servers: they keep nothing.
     */
    fun stopped(conversation: String, to: Pair<Server, String>): Job? {
        val (s, model) = to
        if (Models.list.firstOrNull { it.id == model && it.server == s.baseUrl }?.let(Picker::isAgent) != true) return null
        return tellers.launch {
            runCatching {
                http.newBuilder().callTimeout(8, TimeUnit.SECONDS).build().newCall(
                    request(s, "/conversations/$conversation/cancel").post("{}".toRequestBody("application/json".toMediaType())).build(),
                ).execute().close()
            }
        }
    }

    /** [stream], asked once; an [attempt]'s connection errors come as they are. */
    private fun once(
        system: String,
        messages: List<Msg>,
        quick: Boolean,
        tools: JSONArray?,
        conversation: String?,
        oneShot: Boolean,
        to: Pair<Server, String>,
        effort: String?,
        attempt: Attempt?,
        same: Boolean,
    ): Flow<Event> = flow {
        val (s, model) = to
        val provider = Providers.idOf(s.baseUrl) != null
        fun chat(thinker: String?) = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", system))
            messages.forEach { put(it.toJson(thinker, state = provider)) }
        }
        val body = JSONObject()
            .put("model", model)
            .put("stream", true)
            .put("messages", chat(model.takeIf { s.baseUrl !in noReasoning }))
        val listed = Models.list.firstOrNull { it.id == model && it.server == s.baseUrl } ?: Model(model, server = s.baseUrl)
        val thinks = if (same) Thinking.same(listed, effort ?: Prefs.thinking(listed)) else if (effort != null) Thinking.request(listed, effort) else if (quick) Thinking.quick(listed) else Thinking.request(listed, Prefs.thinking(listed))
        if (tools != null && listed.tools) body.put("tools", tools)
        if (provider) {
            thinks.effort?.let { body.put("reasoning_effort", it) }
            emitAll(provided(s, body))
            return@flow
        }
        thinkingFields(body, thinks, s.baseUrl)
        // llama-server says how far it has read the prompt (others ignore it, or refuse it once: see below)
        if (s.baseUrl !in noProgress) body.put("return_progress", true)
        stoppable {
            suspend fun send() = call(
                request(s, "/chat/completions")
                    .apply { if (conversation != null) header("x-conversation", conversation) }
                    .apply { if (oneShot) header("x-one-shot", "1") }
                    .apply { if (attempt != null) header("x-heartbeat", attempt.id) }
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                    .build(),
                attempt?.http ?: http,
            ).let { c -> if (attempt != null) c.execute().also { Models.reached(s.baseUrl) } else friendly(s) { c.execute() } }
            var r = send()
            // a field the server refuses: asked again without it (each once)
            repeat(4) {
                if (r.code !in 400..422) return@repeat
                val text = r.body?.string().orEmpty()
                r.close()
                when {
                    body.has("reasoning_effort") && text.contains("reasoning_effort") -> {
                        noEffort += s.baseUrl
                        body.remove("reasoning_effort")
                    }
                    body.has("chat_template_kwargs") && text.contains("chat_template_kwargs") -> {
                        noTemplateKwargs += s.baseUrl
                        body.remove("chat_template_kwargs")
                    }
                    body.has("return_progress") && text.contains("return_progress") -> {
                        noProgress += s.baseUrl
                        body.remove("return_progress")
                    }
                    s.baseUrl !in noReasoning && text.contains("reasoning_content") -> {
                        noReasoning += s.baseUrl
                        body.put("messages", chat(null))
                    }
                    else -> throw failure(r.code, text)
                }
                r = send()
            }
            r.use { r ->
                if (!r.isSuccessful) throw failure(r)
                if (attempt?.again == true) emit(Event.Back)
                val source = r.body!!.source()
                var ended = false
                while (true) {
                    // (llamatop always ends with [DONE]: without it, it was cut)
                    val line = source.readUtf8Line() ?: if (attempt != null) throw java.io.EOFException("cut") else {
                        if (!ended) emit(Event.Finish(Steps.UNFINISHED))
                        break
                    }
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    val j = JSONObject(data)
                    j.optJSONObject("error")?.let { throw GatewayError(it.optString("message", data)) }
                    said(j)
                    if (finish(j) != null) ended = true
                    // counted without what came from the cache, as llama-server's own page does
                    j.optJSONObject("prompt_progress")?.let {
                        val cache = it.optInt("cache")
                        val total = it.optInt("total") - cache
                        if (total > 0) emit(Event.Progress(it.optInt("processed") - cache, total))
                    }
                    j.optJSONObject("timings")?.let {
                        emit(
                            Event.Stats(
                                it.optDouble("predicted_per_second", 0.0),
                                it.optInt("cache_n"),
                                it.optInt("prompt_n"),
                                it.optInt("predicted_n"),
                            ),
                        )
                    }
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun finish(j: JSONObject): String? = j.optJSONArray("choices")?.optJSONObject(0)?.optStringOrNull("finish_reason")

    /** What a chunk of an answer says: text, thinking, pieces of tool calls. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<Event>.said(j: JSONObject) {
        finish(j)?.let { emit(Event.Finish(it)) }
        val delta = j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: return
        val reasoning = delta.optStringOrNull("reasoning_content")
        val content = delta.optStringOrNull("content")
        if (reasoning != null || content != null) emit(Event.Text(reasoning, content))
        delta.optStringOrNull("status")?.let { emit(Event.Status(it)) }
        delta.optJSONArray("tool_calls")?.let { calls ->
            for (k in 0 until calls.length()) {
                val t = calls.getJSONObject(k)
                val f = t.optJSONObject("function")
                emit(Event.ToolDelta(t.optInt("index", k), t.optStringOrNull("id"), f?.optStringOrNull("name"), f?.optStringOrNull("arguments")))
            }
        }
        delta.optStringOrNull("provider_state")?.let { emit(Event.State(it)) }
    }

    /** A provider's answer ([Providers.chat]). It counts tokens but not time: the speed is measured here, from the first word. */
    private fun provided(s: Server, body: JSONObject): Flow<Event> = flow {
        var first = 0L
        Providers.chat(s, body).collect { j ->
            said(j)
            if (first == 0L && j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")?.let { d -> d.has("reasoning_content") || d.has("tool_calls") || d.optString("content").isNotEmpty() } == true) first = System.nanoTime()
            j.optJSONObject("usage")?.let { u ->
                val cached = u.optJSONObject("prompt_tokens_details")?.optInt("cached_tokens") ?: 0
                val written = u.optInt("completion_tokens")
                val seconds = if (first == 0L) 0.0 else (System.nanoTime() - first) / 1e9
                emit(Event.Stats(if (seconds > 0.2) written / seconds else 0.0, cached, maxOf(0, u.optInt("prompt_tokens") - cached), written))
            }
        }
    }

    /**
     * Puts how the model thinks in a request: enable_thinking (and the effort) in the chat template's arguments,
     * where llama-server, vLLM, SGLang… read them (Qwen4's template reads its effort there), and the effort as
     * `reasoning_effort` too (OpenAI's field, acp-chat's agents). A server that refused either (OpenAI's own API
     * refuses unknown fields) is asked without it from then on.
     */
    fun thinkingFields(body: JSONObject, t: Thinking.Request, server: String) {
        val kwargs = JSONObject()
        t.thinking?.let { kwargs.put("enable_thinking", it) }
        t.effort?.let { kwargs.put("reasoning_effort", it) }
        if (kwargs.length() > 0 && server !in noTemplateKwargs) body.put("chat_template_kwargs", kwargs)
        if (t.effort != null && server !in noEffort) body.put("reasoning_effort", t.effort)
    }

    /** Servers that refused `chat_template_kwargs`, by address. */
    private val noTemplateKwargs = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** Servers that refused `reasoning_content` in the messages, by address. */
    private val noReasoning = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** Servers that refused `return_progress`, by address. */
    private val noProgress = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** Servers that refused `reasoning_effort`, by address. */
    private val noEffort = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private fun failure(r: Response): GatewayError = failure(r.code, r.body?.string().orEmpty())

    private fun failure(code: Int, text: String): GatewayError {
        val message = try {
            val e = JSONObject(text).opt("error")
            if (e is JSONObject) e.optString("message") else e?.toString()
        } catch (_: Exception) {
            null
        }
        return GatewayError("${code}: ${message?.takeIf { it.isNotBlank() } ?: text.take(300)}")
    }

    /** A page's text: [blocked] when the site answered with a browser check or an error instead. */
    class Fetched(val title: String, val text: String, val blocked: Boolean = false)

    /**
     * Fetches a page and keeps its main text: `<main>` or `<article>` when there is one, without the
     * header, menus, footer and lists that are nearly all links (a shop's category menu would otherwise
     * fill the model's share of the page before the products).
     */
    suspend fun fetch(url: String): Fetched = withContext(Dispatchers.IO) {
        val r = http.newCall(Request.Builder().url(url).header("User-Agent", USER_AGENT).build()).execute()
        r.use {
            val type = it.header("content-type").orEmpty()
            val raw = it.body!!.string().take(3_000_000)
            val title = Regex("(?is)<title[^>]*>(.*?)</title>").find(raw)?.groupValues?.get(1)?.let(::htmlToText).orEmpty()
            if (CHECK.containsMatchIn(title) || it.code in setOf(403, 429, 503)) return@withContext Fetched(title, "", blocked = true)
            if (!it.isSuccessful) throw GatewayError("the page answered ${it.code}")
            if (!(type.contains("html") || type.startsWith("text/") || type.contains("json") || type.contains("xml"))) {
                throw GatewayError("it isn't a web page (${type.substringBefore(';').ifBlank { "unknown type" }})")
            }
            if (!type.contains("html")) return@withContext Fetched("", raw.take(MAX_PAGE))
            val text = htmlToText(mainPart(raw)).take(MAX_PAGE)
            // Little text and a page of scripts: it's built in the browser.
            val scripted = text.length < 500 && (Regex("(?i)<script").findAll(raw).count() > 5 || raw.contains("__NEXT_DATA__") || raw.contains("id=\"root\""))
            Fetched(title, text, blocked = scripted)
        }
    }

    private fun mainPart(html: String): String {
        var h = html.replace(Regex("(?is)<(script|style|noscript|svg|head|template)\\b.*?</\\1>"), " ")
        fun region(tag: String): String? {
            val open = Regex("(?i)<$tag\\b[^>]*>").find(h) ?: return null
            val close = h.lastIndexOf("</$tag>", ignoreCase = true).takeIf { it > open.range.last } ?: return null
            return h.substring(open.range.last + 1, close).takeIf { htmlToText(it).length > 400 }
        }
        h = region("main") ?: region("article") ?: h
        h = h.replace(Regex("(?is)<(nav|header|footer|aside)\\b.*?</\\1>"), " ")
        // Innermost lists that are nearly all links (menus, category trees, footers' link farms).
        val list = Regex("(?is)<(ul|ol)\\b[^>]*>((?:(?!<(?:ul|ol)\\b).)*?)</\\1>")
        repeat(4) {
            h = h.replace(list) { m ->
                val inner = m.groupValues[2]
                val links = Regex("(?is)<a\\b[^>]*>(.*?)</a>").findAll(inner).toList()
                val all = htmlToText(inner).length
                val linked = links.sumOf { htmlToText(it.groupValues[1]).length }
                if (links.size >= 12 && all > 0 && linked * 4 >= all * 3) " " else m.value.replace("<${m.groupValues[1]}", "<x${m.groupValues[1]}").replace("</${m.groupValues[1]}>", "</x${m.groupValues[1]}>")
            }
        }
        return h
    }

    /**
     * A page's text for a shared link: fetched, or read in the browser when the site needs one (a check
     * or a page built by scripts).
     */
    suspend fun pageText(url: String): Pair<String, String>? = try {
        val f = fetch(url)
        if (!f.blocked) f.title to f.text.take(MAX_DOC) else Browser.open(url).takeIf { !it.check }?.let { it.title to it.text.take(MAX_DOC) }
    } catch (_: Exception) {
        null
    }

    /** Speech to text on the server (`/audio/transcriptions`; llamatop runs Cohere Transcribe, Lemonade Whisper): a WAV recording in, its text out. */
    suspend fun transcribe(wav: ByteArray, language: String?): String = withContext(Dispatchers.IO) {
        // the server listing a speech model, else the chat model's
        val listed = Models.transcriber
        val s = listed?.let { m -> Prefs.current.servers.firstOrNull { it.baseUrl == m.server } } ?: serverOf()
            ?: throw GatewayError("No server yet: add one in Settings")
        if (Providers.idOf(s.baseUrl) != null) throw GatewayError("${s.name} doesn't do speech to text here: in Settings → Voice, choose the phone's own, or add a server that does (llamatop)")
        val form = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("file", "speech.wav", wav.toRequestBody("audio/wav".toMediaType()))
        if (listed?.server == s.baseUrl) form.addFormDataPart("model", listed.id) // Lemonade wants it, llamatop has one
        if (!language.isNullOrBlank()) form.addFormDataPart("language", language)
        friendly(s) { http.newCall(request(s, "/audio/transcriptions").post(form.build()).build()).execute() }.use { r ->
            if (!r.isSuccessful) throw failure(r)
            JSONObject(r.body!!.string()).optString("text").trim()
        }
    }

    /** [text] said by [m] (`/audio/speech`; llama-server and llamatop), as a WAV; [lang]: for a voice that knows several. */
    suspend fun speak(m: Model, text: String, lang: String?): ByteArray = withContext(Dispatchers.IO) {
        val s = Prefs.current.servers.firstOrNull { it.baseUrl == m.server } ?: throw GatewayError("Its server isn't in the settings any more")
        val body = JSONObject().put("model", m.id).put("input", text).put("response_format", "wav")
        if (!lang.isNullOrBlank()) body.put("lang", lang)
        stoppable {
            friendly(s) {
                call(request(s, "/audio/speech").post(body.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
                    if (!r.isSuccessful) throw failure(r)
                    r.body!!.bytes()
                }
            }
        }
    }

    /**
     * A web search through DuckDuckGo's plain HTML results (no key, nothing to run): the top results'
     * titles, links and snippets, as text for the model.
     */
    suspend fun search(query: String): String = withContext(Dispatchers.IO) {
        Prefs.current.searxng.takeIf { it.isNotBlank() }?.let { return@withContext searxng(it, query) }
        val r = http.newCall(
            Request.Builder()
                .url("https://html.duckduckgo.com/html/?q=" + java.net.URLEncoder.encode(query, "UTF-8"))
                .header("User-Agent", USER_AGENT)
                .build(),
        ).execute()
        val (ok, html) = r.use { it.isSuccessful to it.body!!.string() }
        val links = Regex("(?s)<a[^>]*class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>").findAll(html).toList()
        val snippets = Regex("(?s)class=\"result__snippet\"[^>]*>(.*?)</a>").findAll(html).map { htmlToText(it.groupValues[1]) }.toList()
        if (links.isEmpty()) {
            // After a few quick searches DuckDuckGo wants a captcha (or answers 202 with none): search in the browser.
            if (!ok || html.contains("anomaly", true) || html.contains("captcha", true)) return@withContext Browser.search(query)
            throw GatewayError("no results")
        }
        links.take(6).mapIndexed { i, m ->
            var url = android.text.Html.fromHtml(m.groupValues[1], 0).toString()
            Regex("[?&]uddg=([^&]+)").find(url)?.let { url = java.net.URLDecoder.decode(it.groupValues[1], "UTF-8") }
            if (url.startsWith("//")) url = "https:$url"
            "${i + 1}. ${htmlToText(m.groupValues[2])}\n   $url\n   ${snippets.getOrElse(i) { "" }}"
        }.joinToString("\n")
    }

    /** A search on the user's SearXNG instance, through its JSON format. */
    private fun searxng(base: String, query: String): String {
        val url = base.trim().trimEnd('/').let { if (it.startsWith("http")) it else "https://$it" } +
            "/search?format=json&q=" + java.net.URLEncoder.encode(query, "UTF-8")
        val body = http.newCall(Request.Builder().url(url).build()).execute().use {
            if (it.code == 403) throw GatewayError("SearXNG refused the JSON format: add “json” to search.formats in its settings.yml")
            if (!it.isSuccessful) throw GatewayError("SearXNG search failed (${it.code})")
            it.body!!.string()
        }
        val results = JSONObject(body).optJSONArray("results") ?: JSONArray()
        if (results.length() == 0) throw GatewayError("no results")
        return (0 until minOf(6, results.length())).joinToString("\n") { i ->
            val r = results.getJSONObject(i)
            "${i + 1}. ${r.optString("title")}\n   ${r.optString("url")}\n   ${r.optString("content")}"
        }
    }

    private fun htmlToText(html: String): String =
        android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_COMPACT).toString()
            .replace('￼', ' ')
            .replace(Regex("[ \\t\\u00A0]+"), " ")
            .replace(Regex("\\n\\s*\\n+"), "\n\n")
            .trim()
}

/** The most text a document or page adds to a prompt. */
const val MAX_DOC = 60_000

/** The most of a page kept (the model reads it in parts). */
const val MAX_PAGE = 400_000

/** Titles of the pages sites show instead while they check for a browser. */
val CHECK = Regex("(?i)just a moment|attention required|verify you are human|checking your browser|un instant")

const val USER_AGENT = "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Mobile Safari/537.36"

private fun JSONObject.optStringOrNull(key: String): String? =
    if (has(key) && !isNull(key)) getString(key).takeIf { it.isNotEmpty() } else null

/** Every server's models, as last listed: shared by the chat, the sheet and Settings. */
object Models {
    var list by androidx.compose.runtime.mutableStateOf<List<Model>>(emptyList())
        private set
    /** The models to chat with. */
    val chat get() = list.filter { it.isChat }
    /** A server's speech-to-text model, when one lists one (llamatop and Lemonade tag it). */
    val transcriber get() = list.firstOrNull { it.kind == "transcribe" }
    /** What reads answers aloud on the user's own computer: a voice first, else a chat model that speaks. Never a cloud server's. */
    val speaker get() = list.filter { it.speaks && Local.of(it) }.let { all -> all.firstOrNull { it.kind == "speak" } ?: all.firstOrNull() }
    /** The model picked in [p], as its server lists it (null while it isn't listed). */
    fun picked(p: Settings = Prefs.current): Model? = list.firstOrNull { it.id == p.model && (p.server.isBlank() || it.server == p.server) }
    /** Listed at least once (so a missing speech model means there is none). */
    var loaded by androidx.compose.runtime.mutableStateOf(false)
        private set
    /** Why a server couldn't be reached or listed, by its address, kept while it's checked again. */
    var errors by androidx.compose.runtime.mutableStateOf<Map<String, String>>(emptyMap())
        private set
    /** The errors as one text: each with its server's name when there are several servers. */
    val error: String?
        get() {
            if (errors.isEmpty()) return null
            val servers = Prefs.current.servers
            return errors.entries.joinToString("\n") { (url, e) ->
                if (servers.size > 1) "${servers.firstOrNull { it.baseUrl == url }?.name ?: serverName(url)}: $e" else e
            }
        }
    var loading by androidx.compose.runtime.mutableStateOf(false)
        private set
    private val scope = kotlinx.coroutines.MainScope()

    enum class Status { Checking, Connected, Unreachable }

    /** Whether the picked model's server answers (or, none picked, any server), for the dot on the model chip. */
    val status get() = statusOf(Prefs.current.server)

    /** [status], for the server at [server] (a chat's own model's). */
    fun statusOf(server: String) = when {
        loading || Tailscale.waiting -> Status.Checking
        errors.isNotEmpty() && (list.isEmpty() || server in errors) -> Status.Unreachable
        loaded -> Status.Connected
        else -> Status.Checking
    }

    /** A request got through to [server] (a chat, a transcription): it's back if it was away. */
    fun reached(server: String) = scope.launch {
        if (server in errors) {
            errors = errors - server
            if (!loaded || list.none { it.server == server }) load()
        }
    }

    /** A request couldn't reach [server]. */
    fun unreachable(server: String, message: String) = scope.launch { errors = errors + (server to message) }

    /** Lists every server's models, all at once: one that can't be reached leaves the others' models listed. */
    fun load() {
        val servers = Prefs.current.servers
        // No server yet (Settings asks for one): nothing to check.
        if (servers.isEmpty()) {
            list = emptyList()
            errors = emptyMap()
            return
        }
        // Asked while listing: all are listed again once this one is done. A server added or changed meanwhile doesn't
        // wait for that, as another that's off can take long to say so.
        if (loading) {
            again = true
            servers.map(::asked).filter { it !in asking }.forEach { s ->
                asking = asking + s
                scope.launch { show(s, runCatching { Gateway.models(s) }) }
            }
            return
        }
        loading = true
        asking = servers.map(::asked).toSet()
        scope.launch {
            try {
                servers.map { s -> async { show(s, runCatching { Gateway.models(s) }) } }.awaitAll()
                // a server removed meanwhile is left out
                val kept = Prefs.current.servers.map { it.baseUrl }.toSet()
                list = list.filter { it.server in kept }
                errors = errors.filterKeys { it in kept }
                loaded = true
                // who each server is, kept for when it isn't listed yet (Local); an empty list says nothing
                val owners = list.groupBy { it.server }.mapValues { (_, m) -> m.map { it.owner }.distinct().singleOrNull().orEmpty() }
                if (Prefs.current.servers.any { s -> owners[s.baseUrl]?.let { it != s.owner } == true }) {
                    Prefs.update { p -> p.copy(servers = p.servers.map { s -> owners[s.baseUrl]?.let { s.copy(owner = it) } ?: s }) }
                }
                // None picked, or its server answered without it: the first running model. A server that can't be
                // reached keeps its model picked (it's back when the PC is).
                val p = Prefs.current
                if (p.model.isBlank() || (p.server !in errors && picked(p) == null)) {
                    (chat.firstOrNull { it.ready } ?: chat.firstOrNull())?.let { m -> Prefs.update { it.picking(m) } }
                }
                // a local model picked before this was remembered
                picked()?.takeIf { m -> Prefs.current.localModel != m.id || Prefs.current.localServer != m.server }?.takeIf(Local::of)?.let { m -> Prefs.update { it.picking(m) } }
            } finally {
                loading = false
                if (again) {
                    again = false
                    load()
                }
            }
        }
    }

    /** One server's models as soon as it answers: a slow one, or one that's off, doesn't keep the others' waiting. */
    private fun show(s: Server, r: Result<List<Model>>) {
        val now = Prefs.current.servers
        if (now.none { asked(it) == asked(s) }) return // removed meanwhile, or its key changed: the new one's answer counts
        val order = now.map { it.baseUrl }
        list = (list.filter { it.server != s.baseUrl } + r.getOrNull().orEmpty()).sortedBy { order.indexOf(it.server) }
        errors = r.exceptionOrNull()?.let { errors + (s.baseUrl to (it.message ?: it.toString())) } ?: (errors - s.baseUrl)
    }

    private var again = false

    /** The servers asked in this listing, each as it was then ([asked]). */
    private var asking = emptySet<Server>()

    /** [s] without what the listing itself fills in. */
    private fun asked(s: Server) = s.copy(owner = "")

    /** [load], waited for. */
    suspend fun fresh() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        load()
        kotlinx.coroutines.withTimeoutOrNull(20_000) { while (loading) kotlinx.coroutines.delay(100) }
        Unit
    }
}
