package io.github.sigmasd.llamachat

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One time an artifact's page ran hidden: when, how long it took, and what came of it. */
data class PageRun(val at: Long, val ms: Long, val ok: Boolean, val text: String)

/**
 * An artifact's page run on its schedule, where nobody sees it: loaded in a WebView of its own, its
 * `llamachat.onWake` called, then closed. Hidden, it has its files, its own reminders and notifications;
 * the model and the tools (which may ask the user) stay out of reach.
 */
object PageRuns {
    /** The artifacts running now. */
    val running = mutableStateListOf<String>()

    /** The longest a run may take. */
    private const val LIMIT = 30_000L

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun run(context: Context, a: Artifact) = withContext(Dispatchers.Main) {
        if (a.id in running) return@withContext
        running += a.id
        val started = System.currentTimeMillis()
        val done = CompletableDeferred<Pair<Boolean, String>>()
        var error: String? = null
        val w = WebView(context.applicationContext)
        val bridge = Files.Bridge({ true }, null, a.id, hidden = true).also {
            it.web = w
            it.onWoke = { ok, message -> done.complete(ok to message) }
        }
        try {
            w.settings.javaScriptEnabled = true
            w.settings.domStorageEnabled = true // its localStorage, as when it's open (its settings)
            Artifacts.limits(a)?.let { w.settings.blockNetworkLoads = !it.trusted && it.sites.isEmpty() }
            w.addJavascriptInterface(bridge, "llamachatNative")
            var woken = false
            w.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    Artifacts.answer(a, request.url)

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.host != Artifacts.host(a)

                override fun onPageFinished(view: WebView, url: String) {
                    if (woken) return
                    woken = true
                    view.evaluateJavascript("window.__llamachatWake?window.__llamachatWake():'none'") { if (it == "\"none\"") done.complete(false to "The page didn't load") }
                }
            }
            w.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) error = "${m.message()} (line ${m.lineNumber()})"
                    return true
                }

                // Nobody to answer its dialogs.
                override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult) = true.also { result.cancel() }
                override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult) = true.also { result.cancel() }
                override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult) = true.also { result.cancel() }
            }
            // Laid out as a phone screen, so the page's layout and scripts run as they do when it's open.
            val m = context.resources.displayMetrics
            w.measure(View.MeasureSpec.makeMeasureSpec(minOf(m.widthPixels, m.heightPixels), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(maxOf(m.widthPixels, m.heightPixels), View.MeasureSpec.EXACTLY))
            w.layout(0, 0, w.measuredWidth, w.measuredHeight)
            w.loadUrl(Artifacts.url(a))
            val (ok, message) = withTimeoutOrNull(LIMIT) { done.await() } ?: (false to "It didn't finish in ${LIMIT / 1000} seconds")
            val text = if (ok) {
                listOfNotNull(bridge.set?.let { n -> "Set $n reminder" + (if (n == 1) "" else "s") + until(a.id) }, message.trim().take(200).ifEmpty { null })
                    .joinToString(" · ").ifEmpty { "Done" }
            } else {
                message.take(200) + (error?.takeIf { it !in message }?.let { " · $it" } ?: "")
            }
            Artifacts.logRun(a.id, PageRun(started, System.currentTimeMillis() - started, ok, text))
        } finally {
            bridge.close()
            w.destroy()
            running -= a.id
        }
    }

    /** ", until Thu 25 Dec": the page's last reminder. */
    private fun until(page: String): String {
        val last = Schedules.reminders.filter { it.page == page }.maxOfOrNull { it.at } ?: return ""
        return ", until " + java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault()).format(last)
    }
}
