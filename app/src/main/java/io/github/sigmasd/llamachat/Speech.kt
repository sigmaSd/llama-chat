package io.github.sigmasd.llamachat

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * The phone's text-to-speech, for the web's speechSynthesis in the model's pages (WebView has none): started
 * when a page bridge is made, so its voices are there by the time a page asks.
 */
object Speech {
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready = false

    /** Each utterance's listener: "start", then "end" or "error". */
    private val waiting = ConcurrentHashMap<String, (String, String?) -> Unit>()

    fun warm(context: Context) {
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) {
                    waiting[id]?.invoke("start", null)
                }

                override fun onDone(id: String) {
                    waiting.remove(id)?.invoke("end", null)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String) {
                    waiting.remove(id)?.invoke("error", "synthesis-failed")
                }

                override fun onError(id: String, errorCode: Int) {
                    waiting.remove(id)?.invoke("error", "synthesis-failed")
                }

                override fun onStop(id: String, interrupted: Boolean) {
                    waiting.remove(id)?.invoke("end", null)
                }
            })
        }
    }

    /** The installed languages, one voice each, as JSON ({name, lang}); empty until the engine is ready. */
    fun voices(): String {
        val t = tts?.takeIf { ready } ?: return "[]"
        val locales = runCatching {
            t.voices.orEmpty().filter { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }.map { it.locale }
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: runCatching { t.availableLanguages.orEmpty().toList() }.getOrDefault(emptyList())
        val default = runCatching { t.voice?.locale }.getOrNull()
        return JSONArray(
            locales.distinctBy { it.toLanguageTag() }.sortedBy { if (it == default) "" else it.toLanguageTag() }
                .map { JSONObject().put("name", it.getDisplayName(Locale.ENGLISH)).put("lang", it.toLanguageTag()) },
        ).toString()
    }

    /** Says [text] after what's already being said; [lang] like "en-US", or empty for the phone's voice. */
    fun speak(id: String, text: String, lang: String, rate: Float, pitch: Float, listener: (String, String?) -> Unit) {
        val t = tts?.takeIf { ready } ?: return listener("error", "not-allowed")
        if (lang.isNotBlank()) {
            val asked = Locale.forLanguageTag(lang.replace('_', '-'))
            if (t.isLanguageAvailable(asked) >= TextToSpeech.LANG_AVAILABLE) t.language = asked
        } else {
            t.language = t.defaultVoice?.locale ?: Locale.getDefault()
        }
        t.setSpeechRate(rate.coerceIn(0.1f, 4f))
        t.setPitch(pitch.coerceIn(0.1f, 2f))
        waiting[id] = listener
        if (t.speak(text, TextToSpeech.QUEUE_ADD, Bundle(), id) != TextToSpeech.SUCCESS) waiting.remove(id)?.invoke("error", "synthesis-failed")
    }

    /** Stops speaking and drops what's waiting (each utterance ends). */
    fun stop() {
        tts?.stop()
        waiting.keys.toList().forEach { waiting.remove(it)?.invoke("end", null) }
    }
}
