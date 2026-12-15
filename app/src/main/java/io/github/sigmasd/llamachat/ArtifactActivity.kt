package io.github.sigmasd.llamachat

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.content.pm.PackageManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * An artifact, full screen: its page in a WebView of its own, at the artifact's own address. Each artifact
 * is a task of its own (with its name and icon in the recent apps), opened from Artifacts or its icon.
 */
class ArtifactActivity : ComponentActivity() {
    private var web: WebView? = null
    private var bridge: Files.Bridge? = null
    private var id = ""
    private val scope = MainScope()

    /** A tool call waiting for the user's OK: its answer is no (null), once (false), or always (true). */
    private class Asking(val call: ToolCall, val answer: CompletableDeferred<Boolean?>)

    private var asking by mutableStateOf<Asking?>(null)
    /** The page asked for the microphone: the answer is no (null), once (false), or always (true). */
    private var askingMic by mutableStateOf<CompletableDeferred<Boolean?>?>(null)
    /** The page asked to wake on a schedule: when (as said), and the answer. */
    private var askingWake by mutableStateOf<Pair<String, CompletableDeferred<Boolean>>?>(null)
    private val oneAtATime = Mutex()
    private var permission: CompletableDeferred<Boolean>? = null
    private val permit = registerForActivityResult(ActivityResultContracts.RequestPermission()) { permission?.complete(it) }

    private suspend fun permitted(name: String): Boolean {
        val d = CompletableDeferred<Boolean>().also { permission = it }
        permit.launch(name)
        return d.await()
    }

    /**
     * The page's tool calls ask the user here, as in a chat, unless they told it not to ask again for that
     * tool; Android's permissions (the calendar, the location) are asked for each time they're missing.
     */
    private val host = object : Files.Bridge.Host {
        override suspend fun ask(call: ToolCall): Context? = oneAtATime.withLock {
            val a = Artifacts.get(id) ?: return null
            val p = Tools.permission(call)
            if (call.name !in a.allowed || p != null) {
                val d = CompletableDeferred<Boolean?>()
                asking = Asking(call, d)
                val always = try {
                    d.await()
                } finally {
                    asking = null
                } ?: return null
                if (always) Artifacts.allow(a, call.name)
            }
            if (p != null && !permitted(p.first) && p.second) return null
            this@ArtifactActivity
        }

        /**
         * Asks once: after a yes, a new time is just taken; after a no (or the menu's switch turned off),
         * the page gets false without asking again, until the switch is turned on.
         */
        override suspend fun wake(days: Set<Int>, hour: Int, minute: Int): Boolean = oneAtATime.withLock {
            val old = Schedules.wakeOf(id)
            if (old != null && !old.enabled) return false
            if (old == null) {
                val d = CompletableDeferred<Boolean>()
                askingWake = wakeText(days, hour, minute) to d
                val yes = try {
                    d.await()
                } finally {
                    askingWake = null
                }
                Schedules.put(Schedule("page-$id", "", hour, minute, days, enabled = yes, artifact = id))
                return yes
            }
            if (old.days != days || old.hour != hour || old.minute != minute) Schedules.put(old.copy(hour = hour, minute = minute, days = days))
            true
        }

        override fun notify(title: String, text: String) {
            val a = Artifacts.get(id) ?: return
            if (Schedules.canNotify() || Build.VERSION.SDK_INT < 33) return Artifacts.notify(a, title, text)
            scope.launch { if (oneAtATime.withLock { permitted(android.Manifest.permission.POST_NOTIFICATIONS) }) Artifacts.notify(a, title, text) }
        }
    }

    /** The user's OK for the page to record (getUserMedia), unless they said not to ask again; then Android's. */
    private suspend fun microphone(): Boolean = oneAtATime.withLock {
        val a = Artifacts.get(id) ?: return false
        if (MICROPHONE !in a.allowed) {
            val d = CompletableDeferred<Boolean?>()
            askingMic = d
            val always = try {
                d.await()
            } finally {
                askingMic = null
            } ?: return false
            if (always) Artifacts.allow(a, MICROPHONE)
        }
        checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED || permitted(android.Manifest.permission.RECORD_AUDIO)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val a = intent.data?.host?.let(Artifacts::get)
        if (a == null) {
            Toast.makeText(this, "This artifact was deleted", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        describe(a)
        id = a.id
        val frame = FrameLayout(this)
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val plain = if (night) 0xFF121212.toInt() else 0xFFFFFFFF.toInt()
        bars(frame, plain, plain)
        // The page sits between the status bar and the navigation bar, and above the keyboard.
        ViewCompat.setOnApplyWindowInsetsListener(frame) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsetsCompat.CONSUMED
        }
        val w = WebView(this)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        bridge = Files.Bridge({ true }, host, a.id).also { it.web = w }
        w.addJavascriptInterface(bridge!!, "llamachatNative")
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                Artifacts.serve(a, request.url) ?: if (request.url.host == Files.HOST) Files.serve(request.url.toString()) else null

            // Its own pages open here; links to the web open in the phone's browser.
            override fun onPageFinished(view: WebView, url: String) {
                view.evaluateJavascript(PAGE_COLORS) { json ->
                    val colors = runCatching { org.json.JSONArray(org.json.JSONTokener(json).nextValue() as String) }.getOrNull() ?: return@evaluateJavascript
                    val top = parse(colors.optString(0)) ?: return@evaluateJavascript
                    bars(frame, top, parse(colors.optString(1)) ?: top)
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == Artifacts.host(a)) return false
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, request.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: ActivityNotFoundException) {
                }
                return true
            }
        }
        // The user is looking: alerts, confirms and prompts show as usual. The microphone asks them first;
        // the camera and the rest stay off.
        w.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE !in request.resources) return request.deny()
                scope.launch { if (microphone()) request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) else request.deny() }
            }
        }
        frame.addView(w, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(frame)
        frame.addView(ComposeView(this).apply { setContent { AppTheme { Ask(); AskMic(); AskWake() } } })
        web = w
        if (savedInstanceState == null || w.restoreState(savedInstanceState) == null) w.loadUrl(Artifacts.url(a))
        onBackPressedDispatcher.addCallback(this) {
            if (w.canGoBack()) w.goBack() else finish()
        }
    }

    /** The OK a tool call waits for, with the page's name: once, or from now on for this tool. */
    @androidx.compose.runtime.Composable
    private fun Ask() {
        val q = asking ?: return
        var always by remember(q) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { q.answer.complete(null) },
            title = { Text(Artifacts.get(id)?.name.orEmpty()) },
            text = {
                Column {
                    Text(Tools.describe(q.call))
                    Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(always, { always = it })
                        Text("Don't ask again for “${Tools.title(q.call.name)}” in this page")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { q.answer.complete(always) }) { Text(Tools.verb(q.call)) } },
            dismissButton = { TextButton(onClick = { q.answer.complete(null) }) { Text("Cancel") } },
        )
    }

    @androidx.compose.runtime.Composable
    private fun AskMic() {
        val d = askingMic ?: return
        var always by remember(d) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { d.complete(null) },
            title = { Text(Artifacts.get(id)?.name.orEmpty()) },
            text = {
                Column {
                    Text("Use the microphone?")
                    Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(always, { always = it })
                        Text("Don't ask again in this page")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { d.complete(always) }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { d.complete(null) }) { Text("Don't allow") } },
        )
    }

    @androidx.compose.runtime.Composable
    private fun AskWake() {
        val (time, d) = askingWake ?: return
        AlertDialog(
            onDismissRequest = { d.complete(false) },
            title = { Text("Wake up $time?") },
            text = {
                Text(
                    "“${Artifacts.get(id)?.name.orEmpty()}” wants to run by itself $time, without opening, to plan its reminders.\n\n" +
                        "While it runs hidden it can only set and clear its own reminders, show notifications, and use its files. " +
                        "You can turn it off in its menu on the Artifacts screen.",
                )
            },
            confirmButton = { TextButton(onClick = { d.complete(true) }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { d.complete(false) }) { Text("Don't allow") } },
        )
    }

    /**
     * The bars around the page take its colors ([top] by the status bar, [bottom] by the navigation bar),
     * with icons that show on them.
     */
    private fun bars(frame: FrameLayout, top: Int, bottom: Int) {
        frame.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom))
        WindowCompat.getInsetsController(window, frame).apply {
            isAppearanceLightStatusBars = ColorUtils.calculateLuminance(top) > 0.5
            isAppearanceLightNavigationBars = ColorUtils.calculateLuminance(bottom) > 0.5
        }
    }

    /** A CSS color ("rgb(26, 26, 46)", "rgba(…, 1)") as a color, or null for none or a see-through one. */
    private fun parse(css: String): Int? {
        val n = Regex("[\\d.]+").findAll(css).map { it.value.toFloat() }.toList()
        if (n.size < 3 || (n.size >= 4 && n[3] < 0.5f)) return null
        return 0xFF000000.toInt() or (n[0].toInt() shl 16) or (n[1].toInt() shl 8) or n[2].toInt()
    }

    /** Its name and icon in the recent apps. */
    private fun describe(a: Artifact) {
        // The builder takes only an icon resource: a drawn icon needs the older constructor.
        @Suppress("DEPRECATION")
        setTaskDescription(ActivityManager.TaskDescription(a.name, Artifacts.icon(a, 192)))
    }

    override fun onResume() {
        super.onResume()
        // Read each time: the switch may have changed while it was in the background.
        val full = Artifacts.get(id)?.fullScreen == true
        WindowCompat.getInsetsController(window, window.decorView).apply {
            if (full) {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            } else {
                show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web?.saveState(outState)
    }

    override fun onDestroy() {
        bridge?.close()
        scope.cancel()
        web?.destroy()
        super.onDestroy()
    }
}

/**
 * The page's colors at its top and bottom, as a JSON array: the body's (or else the page's) background
 * color, or the first and last colors of its background gradient.
 */
private const val PAGE_COLORS = """(function(){
function of(e){if(!e)return null;var s=getComputedStyle(e);
var c=s.backgroundColor;if(c&&c!=='transparent'&&!/rgba\(.*,\s*0\)$/.test(c))return [c,c];
var g=(s.backgroundImage||'').match(/rgba?\([^)]*\)/g);return g?[g[0],g[g.length-1]]:null}
return JSON.stringify(of(document.body)||of(document.documentElement)||[])})()"""

/** "every Sunday at 01:00", "every day at 06:00", "on Mon Thu at 18:30". */
fun wakeText(days: Set<Int>, hour: Int, minute: Int): String {
    val at = "at %02d:%02d".format(hour, minute)
    val names = java.time.DayOfWeek.entries
    return when {
        days.isEmpty() || days.size == 7 -> "every day $at"
        days.size == 1 -> "every " + names[days.first() - 1].getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) + " $at"
        else -> "on " + days.sorted().joinToString(" ") { names[it - 1].getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH) } + " $at"
    }
}

/** What [Artifacts.allow] keeps for a page that may record without asking. */
private const val MICROPHONE = "microphone"
