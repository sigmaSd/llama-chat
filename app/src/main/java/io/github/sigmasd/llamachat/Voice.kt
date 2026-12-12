package io.github.sigmasd.llamachat

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.RemoteException
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The phone's own speech recognizer (Google's, Samsung's...), never ours: once this app is the assistant,
 * Android makes our [ProxyRecognitionService] the default recognizer. Used only when Settings says "phone".
 */
fun phoneRecognizer(context: Context): SpeechRecognizer? {
    val others = context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
        .map { it.serviceInfo }
        .filter { it.packageName != context.packageName }
    val pick = others.firstOrNull { it.packageName == "com.google.android.googlequicksearchbox" }
        ?: others.firstOrNull { it.packageName == "com.google.android.tts" }
        ?: others.firstOrNull()
    if (pick != null) return SpeechRecognizer.createSpeechRecognizer(context, ComponentName(pick.packageName, pick.name))
    if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
        return SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
    }
    return null
}

/**
 * Dictation for the app's own text fields: recorded here and written down by the server's speech
 * model (llamatop's is Cohere Transcribe), or, if chosen in Settings, by the phone's own recognizer. Main thread only.
 */
class Voice(private val context: Context) {
    var listening by mutableStateOf(false)
        private set
    /** The recording is on its way to the PC. */
    var transcribing by mutableStateOf(false)
        private set
    var partial by mutableStateOf("")
        private set
    /** Loudness while listening, 0–1. */
    var level by mutableStateOf(0f)
        private set
    var error by mutableStateOf<String?>(null)
    private var recognizer: SpeechRecognizer? = null
    private var recorder: Recorder? = null
    private var job: Job? = null
    private val scope = MainScope()

    /** The language of the recording being made (Settings' Language), or null to detect it. */
    private var language: String? = null

    fun start(onText: (String) -> Unit) {
        cancel()
        error = null
        language = Prefs.current.dictationLanguage.ifBlank { null }
        if (Prefs.current.voice == "phone") startPhone(onText) else startPc(onText)
    }

    /** Ends listening; what was said is still written down. */
    fun stop() {
        recorder?.stop()
        recognizer?.stopListening()
    }

    /** Ends listening and drops what was said. */
    fun cancel() {
        job?.cancel()
        job = null
        recorder = null
        recognizer?.destroy()
        recognizer = null
        listening = false
        transcribing = false
        partial = ""
    }

    /**
     * Records and has the server write it down phrase by phrase while you speak (shown as [partial]); the
     * whole text goes to [onText] at the end.
     */
    private fun startPc(onText: (String) -> Unit) {
        val r = Recorder()
        recorder = r
        listening = true
        job = scope.launch {
            val language = language
            val phrases = kotlinx.coroutines.channels.Channel<ByteArray>(kotlinx.coroutines.channels.Channel.UNLIMITED)
            val said = StringBuilder()
            // Phrases are written down one at a time, in order.
            val writer = launch {
                for (wav in phrases) {
                    val t = try {
                        Gateway.transcribe(wav, language).trim()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: e.toString()
                        ""
                    }
                    if (t.isNotEmpty()) {
                        if (said.isNotEmpty()) said.append(' ')
                        said.append(t)
                        partial = said.toString()
                    }
                }
            }
            try {
                val rest = r.record(onLevel = { db -> level = ((db - 30f) / 50f).coerceIn(0f, 1f) }, onPhrase = { phrases.trySend(it) })
                listening = false
                rest?.let { phrases.trySend(it) }
                phrases.close()
                transcribing = true
                writer.join()
                partial = ""
                if (said.isNotBlank()) onText(said.toString())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            } finally {
                listening = false
                transcribing = false
                level = 0f
                if (recorder === r) recorder = null
            }
        }
    }

    private fun startPhone(onText: (String) -> Unit) {
        val r = phoneRecognizer(context) ?: run {
            error = "No speech recognizer on this phone"
            return
        }
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                level = (rmsdB / 10f).coerceIn(0f, 1f)
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onError(code: Int) {
                listening = false
                error = when (code) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow the microphone in the app's settings"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition needs the network"
                    else -> "Speech recognition failed ($code)"
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            }
            override fun onResults(results: Bundle?) {
                listening = false
                partial = ""
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    ?.takeIf { it.isNotBlank() }?.let(onText)
            }
        })
        listening = true
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                // Without one, the recognizer hears the phone's own language.
                .apply { language?.let { putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) } },
        )
    }
}

/**
 * The recognizer Android makes the default once this app is the assistant: other apps asking for speech
 * recognition get the server's (recorded here, written down by the server), or the phone's own if Settings says so.
 */
class ProxyRecognitionService : RecognitionService() {
    private var inner: SpeechRecognizer? = null

    private val scope = MainScope()
    private var job: Job? = null
    private var recorder: Recorder? = null

    override fun onStartListening(intent: Intent, callback: Callback) {
        if (Prefs.current.voice != "phone") return pc(intent, callback)
        inner?.destroy()
        val r = phoneRecognizer(this) ?: return safe { callback.error(SpeechRecognizer.ERROR_CLIENT) }
        inner = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle) = safe { callback.readyForSpeech(params) }
            override fun onBeginningOfSpeech() = safe { callback.beginningOfSpeech() }
            override fun onRmsChanged(rmsdB: Float) = safe { callback.rmsChanged(rmsdB) }
            override fun onBufferReceived(buffer: ByteArray) = safe { callback.bufferReceived(buffer) }
            override fun onEndOfSpeech() = safe { callback.endOfSpeech() }
            override fun onError(error: Int) = safe { callback.error(error) }
            override fun onResults(results: Bundle) = safe { callback.results(results) }
            override fun onPartialResults(partialResults: Bundle) = safe { callback.partialResults(partialResults) }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        r.startListening(intent)
    }

    /** Records here and has the server write it down, for any app asking the phone's default recognizer. */
    private fun pc(intent: Intent, callback: Callback) {
        job?.cancel()
        val r = Recorder()
        recorder = r
        // The app asking may say the language ("ar-TN"); else the one in Settings.
        val asked = intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE)?.substringBefore('-')?.substringBefore('_')?.lowercase()
        val language = asked?.takeIf { it in DICTATION_LANGUAGES } ?: Prefs.current.dictationLanguage.ifBlank { null }
        job = scope.launch {
            try {
                safe { callback.readyForSpeech(Bundle()) }
                val wav = r.record(onLevel = { db -> safe { callback.rmsChanged((db - 30f) / 5f) } }, onSpeech = { safe { callback.beginningOfSpeech() } })
                safe { callback.endOfSpeech() }
                if (wav == null) return@launch safe { callback.error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT) }
                val text = Gateway.transcribe(wav, language)
                if (text.isBlank()) return@launch safe { callback.error(SpeechRecognizer.ERROR_NO_MATCH) }
                safe { callback.results(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                safe { callback.error(if (e is java.io.IOException) SpeechRecognizer.ERROR_NETWORK else SpeechRecognizer.ERROR_CLIENT) }
            }
        }
    }

    override fun onStopListening(callback: Callback) {
        recorder?.stop()
        inner?.stopListening()
    }

    override fun onCancel(callback: Callback) {
        job?.cancel()
        inner?.cancel()
    }

    override fun onDestroy() {
        scope.cancel()
        inner?.destroy()
        inner = null
        super.onDestroy()
    }

    private inline fun safe(f: () -> Unit) {
        try {
            f()
        } catch (_: RemoteException) {
        }
    }
}
