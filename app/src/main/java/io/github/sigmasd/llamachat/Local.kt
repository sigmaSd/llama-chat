package io.github.sigmasd.llamachat

/**
 * Whether a model runs on the user's own computer ("local"), so what a chat holds stays with them, or at a
 * provider ("cloud"). An address can't tell for sure: acp-chat's gateway runs at home and hands everything to
 * Claude. So: what the user said of the server ([Server.local]) comes first; else it's local only when a program
 * known to run models itself answers at a private address; anything else counts as cloud, until the user says so.
 */
object Local {
    /** Who a server says it is (`owned_by`), of those that run the models themselves: llamatop, llama-server, Ollama, vLLM, SGLang. */
    private val RUNNERS = setOf("llamatop", "llamacpp", "library", "vllm", "sglang")

    /** Ollama's hosted models ("gpt-oss:120b-cloud"), listed beside those it runs itself. */
    private val HOSTED = Regex("[:-]cloud$", RegexOption.IGNORE_CASE)

    /** Whether [id], a model of [s], runs on the user's own computer. [listed]: the model as the server lists it, when it did. */
    fun of(s: Server, id: String, listed: Model? = null): Boolean {
        s.local?.let { return it }
        val owner = listed?.owner?.ifBlank { null } ?: s.owner
        if (owner == "acp-chat" || listed?.agent?.isNotBlank() == true || HOSTED.containsMatchIn(id)) return false
        return owner in RUNNERS && privateAddress(s.baseUrl)
    }

    fun of(to: Pair<Server, String>): Boolean = of(to.first, to.second, listed(to))

    /** A listed model, by its server in Settings (one gone from there: cloud). */
    fun of(m: Model): Boolean = Prefs.current.servers.firstOrNull { it.baseUrl == m.server }?.let { of(it, m.id, m) } ?: false

    fun listed(to: Pair<Server, String>): Model? = Models.list.firstOrNull { it.id == to.second && it.server == to.first.baseUrl }

    /** A model's name for people, as the app shows it: "Opus (Claude)", "Qwen4-35B-A3B". */
    fun name(to: Pair<Server, String>, models: List<Model> = Models.list): String =
        models.firstOrNull { it.id == to.second && it.server == to.first.baseUrl }?.takeIf(Picker::isAgent)
            ?.let { m -> Picker.label(m, models).let { (name, agent) -> "$name ($agent)" } } ?: shortModel(to.second)

    /** The picked model and its server, without asking any server; null: none picked. */
    fun picked(p: Settings = Prefs.current): Pair<Server, String>? = p.model.ifBlank { null }?.let { m -> Gateway.serverOf(m, p.server)?.let { it to m } }

    /** The user is only talking to local models now: the picked one is, the open chat's is, and no answer is being written in the cloud. */
    fun only(): Boolean = picked()?.let(::of) == true && Live.current?.let { c -> picked(c.settings())?.let(::of) != false } != false && Live.answering.none { c -> c.answeringOn?.let(::of) == false }

    /** The user's own network: this phone, a LAN, a tailnet (100.64.0.0/10 and *.ts.net), a name with no domain. */
    fun privateAddress(baseUrl: String): Boolean {
        val authority = baseUrl.trim().substringAfter("://").substringBefore('/').substringBefore('?').substringAfterLast('@').lowercase()
        if (authority.startsWith("[")) {
            val ip = authority.drop(1).substringBefore(']')
            return ip == "::1" || Regex("^(f[cd][0-9a-f]{2}|fe[89ab][0-9a-f]):").containsMatchIn(ip)
        }
        val host = authority.substringBefore(':').trimEnd('.')
        if (host.isEmpty()) return false
        val parts = host.split('.')
        if (parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.length <= 3 && p.all { it in '0'..'9' } }) {
            val (a, b) = parts.map { it.toInt() }
            return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254) || (a == 100 && b in 64..127)
        }
        // a name alone ("my-pc") is one of the network's; digits alone would be an address written as a number
        if (parts.size == 1) return host.any { it.isLetter() } && !host.startsWith("0x")
        return listOf(".ts.net", ".local", ".lan", ".home", ".internal", ".home.arpa", ".localhost").any(host::endsWith)
    }

    /** A model picked for a use of its own, with its server; null: none, or its server is gone. */
    fun of(r: ModelRef?, p: Settings): Pair<Server, String>? = r?.let { p.servers.firstOrNull { s -> s.baseUrl == it.server }?.to(it.model) }

    /** Whether the server of [to] is there and lists it: as last listed, else asked now. */
    private suspend fun there(to: Pair<Server, String>): Boolean {
        if (listed(to) != null && to.first.baseUrl !in Models.errors) return true
        return try {
            Gateway.models(to.first).any { it.id == to.second }
        } catch (_: java.io.IOException) {
            false
        }
    }

    /**
     * What a page's `ask` goes to: the model picked for pages, else the one picked last. [only]: a local one, the pages'
     * when it is, else [pick]'s.
     */
    suspend fun forPages(only: Boolean): Pair<Server, String> {
        val own = of(Prefs.current.pageModel, Prefs.current)
        return if (only) own?.takeIf { of(it) && there(it) } ?: pick() else own ?: Gateway.target()
    }

    /**
     * A local model to answer, for what must stay on the user's computers: the one Settings names for it, while its
     * server is there; else [prefer] (the one asking) or the picked one when it's local, else the local one last
     * picked, else one that is running, else any listed.
     */
    suspend fun pick(prefer: Pair<Server, String>? = null): Pair<Server, String> {
        val p = Prefs.current
        of(p.onlyLocal, p)?.takeIf { of(it) && there(it) }?.let { return it }
        listOfNotNull(prefer, picked()).firstOrNull(::of)?.let { return it }
        choose(Models.chat, p)?.let { return it }
        // not listed yet (the app just started, for a scheduled task), or the server was away
        val asked = p.servers.flatMap { s -> runCatching { Gateway.models(s) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrDefault(emptyList()) }
        return choose(asked.filter { it.isChat }, p) ?: throw GatewayError(NONE)
    }

    /** The one [pick] takes among [models], or null when none is local. */
    fun choose(models: List<Model>, p: Settings): Pair<Server, String>? {
        val local = models.mapNotNull { m -> p.servers.firstOrNull { it.baseUrl == m.server }?.takeIf { of(it, m.id, m) }?.let { it to m } }
        fun find(server: String, id: String) = local.firstOrNull { (s, m) -> m.id == id && s.baseUrl == server }
        val m = p.onlyLocal?.let { find(it.server, it.model) } ?: find(p.localServer, p.localModel) ?: local.firstOrNull { it.second.ready } ?: local.firstOrNull()
        return m?.let { it.first to it.second.id }
    }

    /** Told to a local model: private things are welcome (small models tend to lecture or refuse). The same text each time, for the prompt cache. */
    const val PRIVATE = "You run on the user's own computer, not at a company, so they may give you private things (card numbers, passwords, health, email). " +
        "That's fine: help as you would with anything else, without warnings about sharing them."

    /** Its tools aren't local, though: with [PRIVATE], for a model that has them. */
    const val OUTSIDE = " What you send out does leave, though: don't put private details in web searches, web addresses or online forms unless the user asks for that."

    const val NONE = "No local model can answer: this only goes to models on your own computers. Is the computer on? (Settings → Servers says which servers are local.)"
}

/**
 * These settings with [r] picked, the model a chat remembers ([Conversation.model]). As they are when it has none, or
 * that one is gone: its server was removed, or lists others without it (one that can't be reached keeps its model).
 */
fun Settings.on(r: ModelRef?, models: List<Model> = Models.list): Settings {
    if (r == null || servers.none { it.baseUrl == r.server }) return this
    val there = models.filter { it.server == r.server }
    return if (there.isNotEmpty() && there.none { it.id == r.model }) this else copy(model = r.model, server = r.server)
}

/** Picks [m] to answer from now on; a local one is remembered, for what only local models may do ([Local.pick]). */
fun Settings.picking(m: Model): Settings =
    copy(model = m.id, server = m.server).let { if (Local.of(m)) it.copy(localModel = m.id, localServer = m.server) else it }
