package io.github.sigmasd.llamachat

import android.app.Application
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** What a server's address looks like (llamatop's gateway here; its QR code fills it in). */
const val EXAMPLE_URL = "http://my-pc.tailnet-name.ts.net:9931/v1"

const val SOURCE_URL = "https://github.com/sigmaSd/llama-chat"

/** A server the models come from: llamatop's gateway, acp-chat's gateway, llama-server… */
data class Server(
    /** Where it runs, shown after each of its models ("Qwen4-35B-A3B · pc"): the host's name unless given one. */
    val name: String,
    /** Its address, with its /v1. Tells servers apart. */
    val baseUrl: String,
    val apiKey: String = "",
    /** Whether its models run on the user's own computer, when they said so in Settings; null: worked out ([Local]). */
    val local: Boolean? = null,
    /** Who it said it is when last listed (`owned_by`: "llamatop"…), so [Local] knows before it's listed again. */
    val owner: String = "",
    /** For an AI provider ([Providers]): what it asked for, by name (its key…). Secret. */
    val settings: Map<String, String> = emptyMap(),
)

/** A server's name from its address: the host's first label ("my-pc.tailnet.ts.net" → "my-pc"), an IP whole. */
fun serverName(baseUrl: String): String {
    val host = baseUrl.trim().substringAfter("://").substringBefore('/').substringBefore('?').replace(Regex(":\\d+$"), "")
    return when {
        host.isBlank() -> "server"
        host.startsWith("[") || host.all { it.isDigit() || it == '.' } -> host
        else -> host.substringBefore('.')
    }
}

/** A model picked for a use of its own: its server's address and its id. */
data class ModelRef(val server: String, val model: String)

data class Settings(
    /** The servers, each added by its QR codes or typed; their models are all in one list. */
    val servers: List<Server> = emptyList(),
    /** The model requests go to; empty until one is picked (or the first one listed is taken). */
    val model: String = "",
    /** The address of the server [model] is on (two servers may list the same model). */
    val server: String = "",
    /** Where Translate translates to. */
    val translateTo: String = "English",
    /** Where text already in [translateTo] goes instead (none: it comes back as it is). */
    val translateElse: String = "",
    /** Start listening as soon as the assistant opens. */
    val listenOnAssist: Boolean = true,
    /** Speech to text: "pc" (the server's `/audio/transcriptions`, e.g. llamatop's Cohere Transcribe) or "phone" (the phone's own recognizer). */
    val voice: String = "pc",
    /** The language spoken, as an ISO code; empty: the model detects it (fine for English, less for short Arabic). */
    val dictationLanguage: String = defaultDictationLanguage(),
    /** Web search: empty for DuckDuckGo, else a SearXNG instance's address (with its JSON format on). */
    val searxng: String = "",
    /**
     * The Thinking switch that came before the Thinking chip: the models it was on for (off for the others), or null
     * (an install that never had it). Read only for the models nothing was picked for since ([Thinking.choiceFor]).
     */
    val thinking: Set<String>? = null,
    /** The thinking picked for each model (model → "high", "off"…; "" its Default, or On); absent: none yet. */
    val efforts: Map<String, String> = emptyMap(),
    /** The user's own instructions, put on top of the system prompt of the tasks with tools. */
    val instructions: String = "",
    /** The Gmail the model may read, and its app password (empty: none). */
    val mailAddress: String = "",
    val mailPassword: String = "",
    /** The tools turned off in Settings → Tools, by name. */
    val toolsOff: Set<String> = emptySet(),
    /** Those of [Tools.OPT_IN] the user turned on. */
    val toolsOn: Set<String> = emptySet(),
    /** The tools only local models get ([Local]), by name. */
    val toolsLocal: Set<String> = emptySet(),
    /** The tools only cloud models get, by name: long ones a local model would take a while to read. */
    val toolsCloud: Set<String> = emptySet(),
    /** Once a chat read the notifications, what reaches the web waits for a tap, as after email ([Tools.run]). */
    val guardNotes: Boolean = true,
    /** The local model last picked, and its server's address: what answers when only a local one may. */
    val localModel: String = "",
    val localServer: String = "",
    /** What a page's plain `ask` goes to; null: the one picked last, as for a new chat. */
    val pageModel: ModelRef? = null,
    /** What answers when only a local model may; null: worked out ([Local.pick]). */
    val onlyLocal: ModelRef? = null,
    /** The model list shows only what costs nothing ([Picker.free]). */
    val freeOnly: Boolean = false,
    /** A chat is compacted by itself after an answer, once it takes this percent of the model's context; 0: only when it no longer fits. */
    val compactAt: Int = 0,
    /** A waiting command's notification can also allow all of its chat's ("Allow all", [Answering]); else only the chat can. */
    val allowAllNotified: Boolean = false,
    /** Tells when something from the gallery has a newer version there ([GalleryUpdates]). */
    val galleryUpdates: Boolean = true,
    /** Answers are read aloud as they're written ([Aloud]). */
    val speakAnswers: Boolean = false,
    /** What reads them: "phone" (its own voice), or "server" (a voice model on the user's own computer, when one is listed). */
    val speakWith: String = "phone",
) {
    /** Whether the tool [name] is on: all are until turned off, but for [Tools.OPT_IN]. */
    fun has(name: String) = if (name in Tools.OPT_IN) name in toolsOn else name !in toolsOff

    fun with(name: String, on: Boolean): Settings =
        if (name in Tools.OPT_IN) copy(toolsOn = if (on) toolsOn + name else toolsOn - name) else copy(toolsOff = if (on) toolsOff - name else toolsOff + name)

    /** The tools [names] for local models only ([local] true), for cloud ones only (false), or for both (null). */
    fun keep(names: Collection<String>, local: Boolean?): Settings = names.toSet().let {
        copy(toolsLocal = if (local == true) toolsLocal + it else toolsLocal - it, toolsCloud = if (local == false) toolsCloud + it else toolsCloud - it)
    }
}

/** Cohere Transcribe's languages. */
val DICTATION_LANGUAGES = listOf("en", "fr", "de", "it", "es", "pt", "el", "nl", "pl", "zh", "ja", "ko", "vi", "ar")

/** A dictation language's name in Settings and the mic's menu ("" detects it, or is the phone's own). */
fun languageName(code: String, voice: String) =
    if (code.isBlank()) (if (voice == "phone") "The phone's language" else "Detect it") else java.util.Locale(code).getDisplayLanguage(java.util.Locale.ENGLISH)

private fun defaultDictationLanguage() = java.util.Locale.getDefault().language.takeIf { it in DICTATION_LANGUAGES }.orEmpty()

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        // A backup the user chose to restore goes in place before anything reads the files.
        val restored = Backup.applyPending(this)
        Backup.relist(this)
        History.init(this)
        Tools.init(this)
        Providers.init(this)
        Browser.init(this)
        Schedules.init(this)
        Answering.init(this)
        Aloud.init(this)
        PageTests.init(this)
        Background.init(this)
        Tailscale.init(this)
        LocalNetwork.app = applicationContext
        Files.init(this)
        Shares.init(this)
        Incoming.init(this)
        Artifacts.init(this)
        GalleryUpdates.init(this)
        Backup.cleanUp(this)
        Backup.keepDaily(this)
        if (restored != null) {
            Schedules.rearm()
            android.widget.Toast.makeText(this, "Restored: ${restored.text()}", android.widget.Toast.LENGTH_LONG).show()
        }
    }
}

/** The choices for [Settings.compactAt]. */
val COMPACT_AT = listOf(0, 90, 80, 70, 60, 50)

/**
 * The settings from their JSON, anything missing taking its default. A blob from before the list (one baseUrl
 * and its key) gives a list of one.
 */
fun settingsFrom(j: JSONObject): Settings {
    val d = Settings()
    val listed = j.optJSONArray("servers")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
        ?: listOf(j).filter { it.optString("baseUrl").isNotBlank() }
    val servers = listed.mapNotNull { o ->
        val url = o.optString("baseUrl").trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
        Server(o.optString("name").trim().ifBlank { serverName(url) }, url, o.optString("apiKey"), o.opt("local") as? Boolean, o.optString("owner"),
            o.optJSONObject("settings")?.let { m -> m.keys().asSequence().associateWith { k -> m.optString(k) } }.orEmpty())
    }.distinctBy { it.baseUrl }
    val model = j.optString("model", d.model)
    return Settings(
        servers = servers,
        model = model,
        // an old blob's model is on its one server
        server = j.optString("server").ifBlank { if (model.isNotBlank() && servers.size == 1) servers[0].baseUrl else "" },
        translateTo = j.optString("translateTo", d.translateTo),
        translateElse = j.optString("translateElse", d.translateElse),
        listenOnAssist = j.optBoolean("listenOnAssist", d.listenOnAssist),
        voice = j.optString("voice", d.voice),
        dictationLanguage = j.optString("dictationLanguage", d.dictationLanguage),
        searxng = j.optString("searxng", d.searxng),
        thinking = j.optJSONArray("thinking")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: d.thinking,
        efforts = j.optJSONObject("efforts")?.let { o -> o.keys().asSequence().mapNotNull { k -> (o.opt(k) as? String)?.let { k to it } }.toMap() } ?: d.efforts,
        instructions = j.optString("instructions", d.instructions),
        mailAddress = j.optString("mailAddress", d.mailAddress),
        mailPassword = j.optString("mailPassword", d.mailPassword),
        toolsOff = names(j, "toolsOff"),
        toolsOn = names(j, "toolsOn"),
        toolsLocal = names(j, "toolsLocal"),
        toolsCloud = names(j, "toolsCloud"),
        guardNotes = j.optBoolean("guardNotes", d.guardNotes),
        localModel = j.optString("localModel"),
        localServer = j.optString("localServer"),
        pageModel = ref(j, "pageModel"),
        onlyLocal = ref(j, "onlyLocal"),
        freeOnly = j.optBoolean("freeOnly"),
        compactAt = j.optInt("compactAt", d.compactAt).takeIf { it in COMPACT_AT } ?: 0,
        allowAllNotified = j.optBoolean("allowAllNotified"),
        galleryUpdates = j.optBoolean("galleryUpdates", d.galleryUpdates),
        speakAnswers = j.optBoolean("speakAnswers"),
        speakWith = j.optString("speakWith", d.speakWith),
    )
}

private fun ref(j: JSONObject, key: String): ModelRef? =
    j.optJSONObject(key)?.let { ModelRef(it.optString("server"), it.optString("model")) }?.takeIf { it.server.isNotBlank() && it.model.isNotBlank() }

private fun ModelRef.toJson() = JSONObject().put("server", server).put("model", model)

private fun names(j: JSONObject, key: String): Set<String> =
    j.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }.toSet() }.orEmpty()

fun Settings.toJson(): JSONObject = JSONObject()
    .put("servers", org.json.JSONArray(servers.map { JSONObject().put("name", it.name).put("baseUrl", it.baseUrl).put("apiKey", it.apiKey).put("local", it.local).put("owner", it.owner)
        .apply { if (it.settings.isNotEmpty()) put("settings", JSONObject(it.settings)) } }))
    .put("model", model)
    .put("server", server)
    .put("translateTo", translateTo)
    .put("translateElse", translateElse)
    .put("listenOnAssist", listenOnAssist)
    .put("voice", voice)
    .put("dictationLanguage", dictationLanguage)
    .put("searxng", searxng)
    .apply { thinking?.let { put("thinking", org.json.JSONArray(it.toList())) } }
    .put("efforts", JSONObject(efforts))
    .put("instructions", instructions)
    .put("mailAddress", mailAddress)
    .put("mailPassword", mailPassword)
    .put("toolsOff", org.json.JSONArray(toolsOff.sorted()))
    .put("toolsOn", org.json.JSONArray(toolsOn.sorted()))
    .put("toolsLocal", org.json.JSONArray(toolsLocal.sorted()))
    .put("toolsCloud", org.json.JSONArray(toolsCloud.sorted()))
    .put("guardNotes", guardNotes)
    .put("localModel", localModel)
    .put("localServer", localServer)
    .put("pageModel", pageModel?.toJson())
    .put("onlyLocal", onlyLocal?.toJson())
    .put("freeOnly", freeOnly)
    .put("compactAt", compactAt)
    .put("allowAllNotified", allowAllNotified)
    .put("galleryUpdates", galleryUpdates)
    .put("speakAnswers", speakAnswers)
    .put("speakWith", speakWith)

/** The settings, kept as one JSON blob encrypted with a key that never leaves the Android Keystore. */
object Prefs {
    private lateinit var app: Context
    private val _state = MutableStateFlow(Settings())
    val state: StateFlow<Settings> = _state
    val current: Settings get() = _state.value

    fun init(context: Context) {
        app = context.applicationContext
        val blob = prefs().getString("blob", null)
        try {
            _state.value = settingsFrom(JSONObject(Crypt.decrypt(blob ?: return)))
            // Settings saved before the copy without secrets existed get one now.
            if (prefs().getString("plain", null) == null) prefs().edit().putString("plain", Backup.withoutSecrets(_state.value.toJson()).toString()).apply()
        } catch (_: Exception) {
            // The key is gone: Android deletes it when the app is uninstalled, even with its data kept. The
            // copy without secrets brings back the rest: servers, model, voice… (their keys are asked again).
            prefs().getString("plain", null)?.let { p -> runCatching { _state.value = settingsFrom(JSONObject(p)) } }
        }
    }

    fun update(change: (Settings) -> Settings) {
        val s = change(_state.value)
        _state.value = s
        val j = s.toJson()
        prefs().edit().putString("blob", Crypt.encrypt(j.toString())).putString("plain", Backup.withoutSecrets(j).toString()).apply()
    }

    /**
     * A backup's settings ([Backup.applyPending]), which have no secrets: [replace] takes them, keeping the key of a
     * server that's here too and the email password for the same address; else only the servers not here are added.
     */
    fun restore(j: JSONObject, replace: Boolean) {
        val there = settingsFrom(j)
        update { here ->
            if (!replace) {
                here.copy(servers = here.servers + there.servers.filter { t -> here.servers.none { it.baseUrl == t.baseUrl } })
            } else {
                there.copy(
                    servers = there.servers.map { t -> here.servers.firstOrNull { it.baseUrl == t.baseUrl }?.let { t.copy(apiKey = it.apiKey, settings = it.settings) } ?: t },
                    mailPassword = if (there.mailAddress == here.mailAddress) here.mailPassword else "",
                )
            }
        }
    }

    /**
     * Adds [server], or puts it in place of the one at [was] (its old address) or at the same address. A blank
     * name keeps the old one, or is the host's. What's known of the server (local or not) stays only while its
     * address does: another address may be another computer. Returns why not, or null.
     */
    fun saveServer(server: Server, was: String? = null): String? {
        val at = was ?: server.baseUrl
        val s = current
        val i = s.servers.indexOfFirst { it.baseUrl == at }
        if (s.servers.withIndex().any { (k, it) -> k != i && it.baseUrl == server.baseUrl }) return "That server is already in the list"
        val old = s.servers.getOrNull(i)
        val same = old?.takeIf { it.baseUrl == server.baseUrl }
        val named = server.copy(name = server.name.trim().ifBlank { same?.name ?: serverName(server.baseUrl) }, local = same?.local, owner = same?.owner.orEmpty())
        val list = s.servers.toMutableList()
        if (i >= 0) list[i] = named else list += named
        // the picked models stay on their server when the address changes
        fun moved(r: ModelRef?) = if (r?.server == at) r.copy(server = named.baseUrl) else r
        update {
            it.copy(
                servers = list, server = if (it.server == at) named.baseUrl else it.server, localServer = if (it.localServer == at) named.baseUrl else it.localServer,
                pageModel = moved(it.pageModel), onlyLocal = moved(it.onlyLocal),
            )
        }
        return null
    }

    /** The user says whether the server at [baseUrl] runs its models on their own computer. */
    fun setLocal(baseUrl: String, local: Boolean) = update { s -> s.copy(servers = s.servers.map { if (it.baseUrl == baseUrl) it.copy(local = local) else it }) }

    /** Takes a server out of the list, and the models picked if they were on it. */
    fun removeServer(baseUrl: String) = update { s ->
        val gone = s.server == baseUrl
        s.copy(servers = s.servers.filter { it.baseUrl != baseUrl }, model = if (gone) "" else s.model, server = if (gone) "" else s.server,
            pageModel = s.pageModel?.takeIf { it.server != baseUrl }, onlyLocal = s.onlyLocal?.takeIf { it.server != baseUrl })
    }

    /** How [m] thinks: the choice picked for it, else the old switch's, else Default ([Thinking.choiceFor]). */
    fun thinking(m: Model) = Thinking.choiceFor(m, current.efforts[m.id], current.thinking)

    /** How [model] thinks in its next answers: "" (Default, or On), a level, or "off"; remembered per model. */
    fun setThinking(model: String, choice: String) =
        // kept even when "": the switch that came before no longer speaks for it
        update { it.copy(efforts = it.efforts + (model to choice)) }

    private fun prefs() = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
}

private object Crypt {
    private const val ALIAS = "settings"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    fun encrypt(text: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    fun decrypt(blob: String): String {
        val bytes = Base64.decode(blob, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        return String(c.doFinal(bytes, 12, bytes.size - 12))
    }
}
