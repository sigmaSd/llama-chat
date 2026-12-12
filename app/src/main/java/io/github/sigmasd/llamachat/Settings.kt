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

data class Settings(
    val baseUrl: String = "",
    val apiKey: String = "",
    /** The model requests go to; empty until one is picked (or the first one listed is taken). */
    val model: String = "",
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
    /** The models whose answers start with thinking on: the Thinking switch is remembered for each model. */
    val thinking: Set<String> = emptySet(),
    /** The user's own instructions, put on top of the system prompt of the tasks with tools. */
    val instructions: String = "",
    /** The Gmail the model may read, and its app password (empty: none). */
    val mailAddress: String = "",
    val mailPassword: String = "",
)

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
        History.init(this)
        Tools.init(this)
        Browser.init(this)
        Schedules.init(this)
        Answering.init(this)
        Files.init(this)
        Artifacts.init(this)
    }
}

/** The settings, kept as one JSON blob encrypted with a key that never leaves the Android Keystore. */
object Prefs {
    private lateinit var app: Context
    private val _state = MutableStateFlow(Settings())
    val state: StateFlow<Settings> = _state
    val current: Settings get() = _state.value

    fun init(context: Context) {
        app = context.applicationContext
        val blob = prefs().getString("blob", null) ?: return
        try {
            val j = JSONObject(Crypt.decrypt(blob))
            val d = Settings()
            _state.value = Settings(
                baseUrl = j.optString("baseUrl", d.baseUrl),
                apiKey = j.optString("apiKey", d.apiKey),
                model = j.optString("model", d.model),
                translateTo = j.optString("translateTo", d.translateTo),
                translateElse = j.optString("translateElse", d.translateElse),
                listenOnAssist = j.optBoolean("listenOnAssist", d.listenOnAssist),
                voice = j.optString("voice", d.voice),
                dictationLanguage = j.optString("dictationLanguage", d.dictationLanguage),
                searxng = j.optString("searxng", d.searxng),
                thinking = j.optJSONArray("thinking")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: d.thinking,
                instructions = j.optString("instructions", d.instructions),
                mailAddress = j.optString("mailAddress", d.mailAddress),
                mailPassword = j.optString("mailPassword", d.mailPassword),
            )
        } catch (_: Exception) {
            // The key is gone (app data restored elsewhere, keystore reset): start over.
        }
    }

    fun update(change: (Settings) -> Settings) {
        val s = change(_state.value)
        _state.value = s
        val j = JSONObject()
            .put("baseUrl", s.baseUrl)
            .put("apiKey", s.apiKey)
            .put("model", s.model)
            .put("translateTo", s.translateTo)
            .put("translateElse", s.translateElse)
            .put("listenOnAssist", s.listenOnAssist)
            .put("voice", s.voice)
            .put("dictationLanguage", s.dictationLanguage)
            .put("searxng", s.searxng)
            .put("thinking", org.json.JSONArray(s.thinking.toList()))
            .put("instructions", s.instructions)
            .put("mailAddress", s.mailAddress)
            .put("mailPassword", s.mailPassword)
        prefs().edit().putString("blob", Crypt.encrypt(j.toString())).apply()
    }

    /** Whether a new chat with [model] starts with thinking on (the last choice made for that model). */
    fun thinks(model: String = current.model) = model in current.thinking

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
