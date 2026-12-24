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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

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

/** What the writer gets when it read a growing phrase: no whole phrase to write down. */
private val NOTHING = ByteArray(0)

/**
 * The words of a phrase still being spoken, read again each time it grows: those two readings in a row agree on are
 * sure, the ones after them may still change ("next week" becomes "next weekend").
 */
class LiveWords {
    private var last = emptyList<String>()
    private var slow = 0

    /** The sure words, and the ones that may change. No full stop at the end: the model ends every reading with one. */
    fun read(text: String): Pair<String, String> {
        val now = text.trim().trimEnd('.', '?', '!', ',', '…', '-', '–', '—', '؟', '،', '。', '？', '！').split(Regex("\\s+")).filter { it.isNotEmpty() }
        // never the last word: it may be half said
        val sure = now.zip(last).takeWhile { (a, b) -> a.equals(b, ignoreCase = true) }.size.coerceAtMost(maxOf(0, now.size - 1))
        last = now
        return now.take(sure).joinToString(" ") to now.drop(sure).joinToString(" ")
    }

    /** Another phrase starts. */
    fun next() {
        last = emptyList()
    }

    /** A reading was slow: whether it's the second. */
    fun slow() = ++slow >= 2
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
    /** How many characters at [partial]'s end may still change, as more is said. */
    var guess by mutableStateOf(0)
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
        guess = 0
    }

    /**
     * Records and has the server write it down phrase by phrase while you speak (shown as [partial]); the
     * whole text goes to [onText] at the end. A speech model on your own server also reads the phrase being
     * spoken again as it grows, so its words show before the pause; the phrase's own text then replaces them.
     */
    private fun startPc(onText: (String) -> Unit) {
        val r = Recorder()
        recorder = r
        listening = true
        job = scope.launch {
            val language = language
            val phrases = Channel<ByteArray>(Channel.UNLIMITED)
            // The latest of the phrase being spoken, with how many phrases came before it. Only the latest matters.
            val growing = Channel<Pair<Int, ByteArray>>(Channel.CONFLATED)
            val cut = java.util.concurrent.atomic.AtomicInteger()
            // Listed by a server as one (llamatop): not a hosted one, paid by the minute.
            var live = Models.transcriber != null
            val said = StringBuilder()
            // Written down one at a time, in order, and a whole phrase before a growing one.
            val writer = launch {
                var written = 0
                val words = LiveWords()
                while (true) {
                    val wav = select<ByteArray?> {
                        phrases.onReceiveCatching { it.getOrNull() }
                        growing.onReceive { (before, wav) ->
                            if (live && before == written) {
                                val from = System.nanoTime()
                                val heard = try {
                                    Gateway.transcribe(wav, language)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    live = false // the phrase itself says what's wrong
                                    ""
                                }
                                // Too slow twice (the first may load the model): it would only hold up the phrases.
                                if (System.nanoTime() - from > 1_200_000_000L && words.slow()) live = false
                                if (heard.isNotBlank() && cut.get() == written) {
                                    val (sure, unsure) = words.read(heard)
                                    val now = listOf(said.toString(), sure, unsure).filter { it.isNotEmpty() }.joinToString(" ")
                                    guess = unsure.length
                                    partial = now
                                }
                            }
                            NOTHING
                        }
                    } ?: break
                    if (wav === NOTHING) continue
                    written++
                    words.next()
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
                    }
                    guess = 0
                    partial = said.toString()
                }
            }
            try {
                // On mobile data, half as often.
                val metered = context.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered == true
                val rest = r.record(
                    onLevel = { db -> level = ((db - 30f) / 50f).coerceIn(0f, 1f) },
                    onPhrase = { cut.incrementAndGet(); phrases.trySend(it) },
                    every = if (metered) 70 else 35,
                    onGrowing = if (live) ({ growing.trySend(cut.get() to it) }) else null,
                )
                listening = false
                rest?.let { phrases.trySend(it) }
                phrases.close()
                transcribing = true
                writer.join()
                partial = ""
                guess = 0
                if (said.isNotBlank()) onText(said.toString())
                // Tapped stop and nothing comes: say so, unless the server's own error does.
                else if (r.stopped && error == null) error = "Didn't hear anything"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            } finally {
                listening = false
                transcribing = false
                level = 0f
                guess = 0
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
