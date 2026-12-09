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

/**
 * The phone's own speech recognizer (Google's, Samsung's...), never ours: once this app is the assistant,
 * Android makes our [ProxyRecognitionService] the default recognizer, and it only passes requests on to this.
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

/** Dictation for the app's own text fields. Must be used on the main thread. */
class Voice(private val context: Context) {
    var listening by mutableStateOf(false)
        private set
    var partial by mutableStateOf("")
        private set
    var error by mutableStateOf<String?>(null)
    private var recognizer: SpeechRecognizer? = null

    fun start(onText: (String) -> Unit) {
        stop()
        error = null
        val r = phoneRecognizer(context) ?: run {
            error = "No speech recognizer on this phone"
            return
        }
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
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
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
        )
    }

    fun stop() {
        recognizer?.destroy()
        recognizer = null
        listening = false
        partial = ""
    }
}

/** Passes every recognition request on to the phone's own recognizer (see [phoneRecognizer]). */
class ProxyRecognitionService : RecognitionService() {
    private var inner: SpeechRecognizer? = null

    override fun onStartListening(intent: Intent, callback: Callback) {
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

    override fun onStopListening(callback: Callback) {
        inner?.stopListening()
    }

    override fun onCancel(callback: Callback) {
        inner?.cancel()
    }

    override fun onDestroy() {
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
