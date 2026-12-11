package io.github.sigmasd.llamachat

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener

/**
 * The `calculate` tool: the model's JavaScript, for exact sums and dates instead of working them out in its
 * head. It runs in a Web Worker of a hidden WebView with no network: no web, no files, no phone, and a worker
 * that runs too long is stopped (so a loop that never ends can't freeze the app's other pages).
 */
object Calc {
    private var web: WebView? = null
    private var ready = CompletableDeferred<Unit>()
    private var next = 0

    // The worker evaluates the code as a script: the last expression's value comes back, with console.log lines.
    private const val PAGE = """<!DOCTYPE html><script>
var results = {};
var worker = `
self.fetch = self.XMLHttpRequest = self.WebSocket = self.EventSource = self.importScripts = undefined;
var out = [];
function show(x) { if (typeof x === 'string') return x; try { var j = JSON.stringify(x); return j === undefined ? String(x) : j } catch (e) { return String(x) } }
console.log = console.info = console.warn = console.error = function () { out.push(Array.prototype.map.call(arguments, show).join(' ')) };
onmessage = function (e) {
  try { var r = (0, eval)(e.data); postMessage({ value: r === undefined ? null : show(r), out: out }) }
  catch (err) { postMessage({ error: String(err), out: out }) }
};`;
function run(id, code) {
  var w = new Worker(URL.createObjectURL(new Blob([worker], { type: 'text/javascript' })));
  var t = setTimeout(function () { w.terminate(); results[id] = { error: 'it ran longer than 5 seconds' } }, 5000);
  w.onmessage = function (e) { clearTimeout(t); w.terminate(); results[id] = e.data };
  w.onerror = function (e) { clearTimeout(t); w.terminate(); results[id] = { error: e.message || 'it failed' } };
  w.postMessage(code);
}
</script>"""

    suspend fun run(context: Context, code: String): String = withContext(Dispatchers.Main) {
        val w = view(context.applicationContext)
        ready.await()
        val id = "r${next++}"
        w.evaluateJavascript("run('$id', ${JSONObject.quote(code)})", null)
        val result = withTimeoutOrNull(8_000) {
            var found: JSONObject? = null
            while (found == null) {
                delay(50)
                val r = CompletableDeferred<String?>()
                w.evaluateJavascript("results['$id'] || null") { r.complete(it) }
                found = r.await()?.takeIf { it != "null" }?.let { JSONTokener(it).nextValue() as? JSONObject }
            }
            w.evaluateJavascript("delete results['$id']", null)
            found
        }
        if (result == null) {
            // The page itself stopped answering: start over with a new one next time.
            web?.destroy()
            web = null
            throw IllegalStateException("it ran too long")
        }
        val out = result.optJSONArray("out")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        result.optString("error").takeIf { it.isNotEmpty() && !result.isNull("error") }?.let { e ->
            throw IllegalStateException(e + if (out.isEmpty()) "" else "\nPrinted before:\n" + out.joinToString("\n"))
        }
        val value = if (result.isNull("value")) null else result.optString("value")
        (out + listOfNotNull(value?.let { if (out.isEmpty()) it else "→ $it" })).joinToString("\n").ifEmpty { "(no value: end with the expression to return, or console.log it)" }.take(12_000)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun view(app: Context): WebView = web ?: WebView(app).apply {
        settings.javaScriptEnabled = true
        settings.blockNetworkLoads = true
        val loaded = CompletableDeferred<Unit>()
        ready = loaded
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                loaded.complete(Unit)
            }
        }
        loadDataWithBaseURL("https://calc.invalid/", PAGE, "text/html", "utf-8", null)
    }.also { web = it }
}
