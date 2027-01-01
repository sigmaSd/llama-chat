package io.github.sigmasd.llamachat

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.content.pm.PackageManager
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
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
    /** The artifact as it was when its page was loaded: all its files come from that version ([refresh]). */
    private lateinit var loaded: Artifact
    private val scope = MainScope()

    /** A tool call waiting for the user's OK: its answer is no (null), once (false), or always (true). */
    private class Asking(val call: ToolCall, val answer: CompletableDeferred<Boolean?>)

    private var asking by mutableStateOf<Asking?>(null)
    /** The page asked for these ([MICROPHONE], [CAMERA]): the answer is no (null), once (false), or always (true). */
    private var askingFor by mutableStateOf<Pair<List<String>, CompletableDeferred<Boolean?>>?>(null)
    /** A page from someone else wants something ([title] and why), with an "Allow"; [always] offers not to ask again. */
    private class Wanting(val title: String, val text: String, val always: Boolean, val answer: CompletableDeferred<Boolean?>)

    private var wanting by mutableStateOf<Wanting?>(null)

    /** Said yes to its model since it was opened. */
    private var modelOk = false

    /** Said yes to the cloud models it names since it was opened. */
    private var cloudOk = false

    /** Websites asked about since it was opened: once each, and not without end. */
    private val asked = HashSet<String>()

    /** Addresses it asked to ping since it was opened, and those the user said yes to. */
    private val pingsAsked = HashSet<String>()
    private val pings = HashSet<String>()

    /** The same for the devices and addresses it asked to reach (`llamachat.fetch`). */
    private val reachAsked = HashSet<String>()
    private val reached = HashSet<String>()
    private var linkOpen = false

    private suspend fun want(title: String, text: String, always: Boolean = false): Boolean? {
        val d = CompletableDeferred<Boolean?>()
        wanting = Wanting(title, text, always, d)
        return try {
            d.await()
        } finally {
            wanting = null
        }
    }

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
            if (call.name !in a.allowed || p != null || (a.limited && call.name in Outside.EACH_TIME)) {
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

        override suspend fun model(): Boolean = oneAtATime.withLock {
            val a = Artifacts.get(id) ?: return false
            if (modelOk || Outside.MODEL in a.allowed) return true
            val always = want("Use your model?", "“${a.name}” wants to ask the model you use here. What it asks goes to your server, and counts there.", always = true) ?: return false
            modelOk = true
            if (always) Artifacts.allow(a, Outside.MODEL)
            true
        }

        override suspend fun cloud(model: String): Boolean = oneAtATime.withLock {
            val a = Artifacts.get(id) ?: return false
            if (cloudOk || Outside.CLOUD in a.allowed) return true
            val always = want("Use a cloud model?", "“${a.name}” wants to ask $model, which runs in the cloud. Your artifacts ask a local model otherwise: what this one asks would leave your computer.", always = true) ?: return false
            cloudOk = true
            if (always) Artifacts.allow(a, Outside.CLOUD)
            true
        }

        override suspend fun ping(host: String): Boolean = oneAtATime.withLock {
            val a = Artifacts.get(id) ?: return false
            if (host in pings || Outside.ping(host) in a.allowed) return true
            // (a no holds until it's opened again: a graph asks every second)
            if (host in pingsAsked || pingsAsked.size >= MAX_SITES) return false
            pingsAsked += host
            val always = want("Ping $host?", "“${a.name}” is from someone else, and wants to ping this address as often as it likes while it's open.", always = true) ?: return false
            pings += host
            if (always) Artifacts.allow(a, Outside.ping(host))
            true
        }

        override suspend fun reach(place: String, home: Boolean): Boolean = oneAtATime.withLock {
            val a = Artifacts.get(id) ?: return false
            if (place !in reached && Outside.reach(place) !in a.allowed) {
                // (a no holds until it's opened again: a remote's buttons all ask)
                if (place in reachAsked || reachAsked.size >= MAX_SITES) return false
                reachAsked += place
                val who = if (a.limited) "“${a.name}” is from someone else, and wants" else "“${a.name}” wants"
                val always = want(
                    "Reach $place?",
                    if (home) "$who to talk to this device of yours, as often as it likes while it's open: read what it says, and send it commands."
                    else "$who to reach this address. It could send there anything it knows or you type in it.",
                    always = true,
                ) ?: return false
                reached += place
                if (always) Artifacts.allow(a, Outside.reach(place))
            }
            !home || !LocalNetwork.missing(this@ArtifactActivity, android.net.Uri.parse("http://$place").host.orEmpty()) || granted(LocalNetwork.PERMISSION, "local network")
        }

        override fun blocked(site: String) {
            if (site in asked || asked.size >= MAX_SITES) return
            asked += site
            scope.launch {
                oneAtATime.withLock {
                    val a = Artifacts.get(id)?.takeIf { it.limited && site !in it.sites } ?: return@launch
                    want("Contact $site?", "“${a.name}” is from someone else, and wants to reach this website. It could send there anything it knows or you type in it.\n\nThe page loads again if you allow it.") ?: return@launch
                    Artifacts.allowSite(a, site)
                }
                network()
                web?.reload()
            }
        }

        override fun tapped(share: Boolean): Boolean {
            val yes = android.os.SystemClock.elapsedRealtime() - touched < TAP
            if (share) touched = -TAP // one menu for a tap
            return yes
        }

        override fun share(items: List<Outbox.Item>, title: String, text: String) =
            startActivity(Outbox.chooser(this@ArtifactActivity, items, title, text))

        override suspend fun save(item: Outbox.Item) = oneAtATime.withLock {
            val d = CompletableDeferred<Unit>().also { saved = it }
            saving = item.file
            try {
                saveAs.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(Outbox.typeOf(item.name)).putExtra(Intent.EXTRA_TITLE, item.name))
            } catch (_: ActivityNotFoundException) {
                saving = null
                throw IllegalStateException("this phone has no Save as screen")
            }
            d.await()
        }

        override fun notify(title: String, text: String) {
            val a = Artifacts.get(id) ?: return
            if (Schedules.canNotify() || Build.VERSION.SDK_INT < 33) return Artifacts.notify(a, title, text)
            scope.launch { if (oneAtATime.withLock { permitted(android.Manifest.permission.POST_NOTIFICATIONS) }) Artifacts.notify(a, title, text) }
        }
    }

    /** When the user last touched the page: only then may it open the share menu or Save as. */
    @Volatile
    private var touched = -TAP

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        touched = android.os.SystemClock.elapsedRealtime()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        touched = android.os.SystemClock.elapsedRealtime()
        return super.dispatchKeyEvent(event)
    }

    /** The page's file Save as is open for (kept if Android ends the app meanwhile), and who waits for it. */
    private var saving: java.io.File? = null
    private var saved: CompletableDeferred<Unit>? = null
    private val saveAs = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val from = saving
        val to = r.data?.data?.takeIf { r.resultCode == RESULT_OK }
        saving = null
        saved?.complete(Unit)
        if (to == null || from == null) return@registerForActivityResult
        val app = applicationContext
        // (on its own: it goes on when the page is closed meanwhile)
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            val text = try {
                (app.contentResolver.openOutputStream(to, "wt") ?: throw java.io.IOException("the file can't be written")).use { o -> from.inputStream().use { it.copyTo(o) } }
                from.delete()
                "Saved ${from.name}"
            } catch (e: Exception) {
                runCatching { android.provider.DocumentsContract.deleteDocument(app.contentResolver, to) }
                "Couldn't save ${from.name}: ${e.message ?: e}"
            }
            launch(kotlinx.coroutines.Dispatchers.Main) { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }
        }
    }

    /** One from someone else that may contact nobody has no network at all. */
    private fun network() {
        web?.settings?.blockNetworkLoads = Artifacts.get(id)?.let { it.limited && it.sites.isEmpty() } == true
    }

    /** A link of a page from someone else: its address can carry something out, so the user sees it whole first. */
    private fun openLink(url: Uri) {
        if (linkOpen) return
        linkOpen = true
        scope.launch {
            try {
                val u = url.toString()
                val shown = if (u.length > 400) u.take(400) + "… (${u.length} characters)" else u
                oneAtATime.withLock { want("Open this link?", shown) } ?: return@launch
                open(url)
            } finally {
                linkOpen = false
            }
        }
    }

    private fun open(url: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
        }
    }

    /** The user's OK for the page to use the microphone or the camera (getUserMedia), unless they said not to ask again; then Android's. */
    private suspend fun allowed(devices: List<String>): Boolean = oneAtATime.withLock {
        val ask = devices.filter { it !in (Artifacts.get(id) ?: return false).allowed }
        if (ask.isNotEmpty()) {
            val d = CompletableDeferred<Boolean?>()
            askingFor = ask to d
            val always = try {
                d.await()
            } finally {
                askingFor = null
            } ?: return false
            if (always) ask.forEach { Artifacts.get(id)?.let { a -> Artifacts.allow(a, it) } }
        }
        devices.all { granted(if (it == CAMERA) android.Manifest.permission.CAMERA else android.Manifest.permission.RECORD_AUDIO, it) }
    }

    /** Android's own permission, asked for when missing; refused, it says where to change that (Android may not ask again). */
    private suspend fun granted(permission: String, device: String): Boolean {
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED || permitted(permission)) return true
        Toast.makeText(this, "Allow the $device for Llama Chat in the phone's settings", Toast.LENGTH_LONG).show()
        return false
    }

    /** Where the files the user picks for the page go (<input type="file">): WebView waits for an answer, null for none. */
    private var picked: ValueCallback<Array<Uri>>? = null
    private var photo: Uri? = null
    private val pickFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val clip = r.data?.clipData
        give(
            when {
                r.resultCode != RESULT_OK -> null
                clip != null -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }.toTypedArray()
                else -> r.data?.data?.let { arrayOf(it) }
            },
        )
    }
    private val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok -> give(photo?.takeIf { ok }?.let { arrayOf(it) }) }

    private fun give(files: Array<Uri>?) {
        picked?.onReceiveValue(files)
        picked = null
    }

    /** The page's file button: the phone's picker, or its camera app when the page asks for a photo (`capture`). */
    private fun choose(params: WebChromeClient.FileChooserParams) {
        scope.launch {
            try {
                if (params.isCaptureEnabled && params.acceptTypes.any { it.startsWith("image/") }) {
                    // (Android wants the camera's permission for the camera app too, as this app declares it)
                    if (!oneAtATime.withLock { granted(android.Manifest.permission.CAMERA, CAMERA) }) return@launch give(null)
                    val dir = java.io.File(cacheDir, "photos").apply { mkdirs() }
                    dir.listFiles { f -> f.name.startsWith("page-") }?.forEach { it.delete() }
                    val uri = FileProvider.getUriForFile(this@ArtifactActivity, "$packageName.files", java.io.File(dir, "page-${System.currentTimeMillis()}.jpg"))
                    photo = uri
                    takePhoto.launch(uri)
                } else {
                    pickFiles.launch(params.createIntent().putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE))
                }
            } catch (_: ActivityNotFoundException) {
                give(null)
            }
        }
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
        saving = savedInstanceState?.getString(SAVING)?.let { java.io.File(it) }
        loaded = a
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
                Artifacts.answer(loaded, request.url)

            // Android took the pages' process back: unhandled, it closes the whole app.
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                if (web === view) web = null
                frame.removeAllViews()
                view.destroy()
                Toast.makeText(this@ArtifactActivity, "Android closed this page (too little memory?). Open it again.", Toast.LENGTH_LONG).show()
                finish()
                return true
            }

            // Its own pages open here; links to the web open in the phone's browser.
            override fun onPageFinished(view: WebView, url: String) {
                if (fresh) view.clearHistory() // back doesn't go to the version before
                fresh = false
                view.evaluateJavascript(PAGE_COLORS) { json ->
                    val colors = runCatching { org.json.JSONArray(org.json.JSONTokener(json).nextValue() as String) }.getOrNull() ?: return@evaluateJavascript
                    val top = parse(colors.optString(0)) ?: return@evaluateJavascript
                    bars(frame, top, parse(colors.optString(1)) ?: top)
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == Artifacts.host(a)) return false
                if (Artifacts.get(a.id)?.limited == true) openLink(request.url) else open(request.url)
                return true
            }
        }
        // A download its scripts didn't catch (the page opened a file of its own, say): back to them.
        w.setDownloadListener { url, _, disposition, mime, _ ->
            val name = if (url.startsWith("http")) android.webkit.URLUtil.guessFileName(url, disposition, mime) else ""
            w.evaluateJavascript("window.__llamachatSave&&__llamachatSave(${org.json.JSONObject.quote(url)},${org.json.JSONObject.quote(name)})", null)
        }
        // The user is looking: alerts, confirms and prompts show as usual. The microphone and the camera ask them
        // first, for the artifact's own page only (not a site in a frame); the rest stays off.
        w.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                val wanted = request.resources.filter { it in DEVICES }
                if (wanted.isEmpty() || request.origin.host != Artifacts.host(a)) return request.deny()
                scope.launch { if (allowed(wanted.map(DEVICES::getValue))) request.grant(wanted.toTypedArray()) else request.deny() }
            }

            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                give(null) // one still waiting gets its answer first
                picked = callback
                choose(params)
                return true
            }
        }
        frame.addView(w, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(frame)
        frame.addView(ComposeView(this).apply { setContent { AppTheme { Ask(); AskFor(); AskWake(); Want() } } })
        web = w
        network()
        if (savedInstanceState == null || w.restoreState(savedInstanceState) == null) w.loadUrl(Artifacts.url(a))
        onBackPressedDispatcher.addCallback(this) {
            if (w.canGoBack()) w.goBack() else finish()
        }
        // Changed while it shows (the screen split with the chat).
        scope.launch { snapshotFlow { Artifacts.get(id)?.version }.collect { if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) refresh() } }
    }

    /** Its page was just loaded again, for another version. */
    private var fresh = false

    /**
     * The model saved a new version since the page was loaded (or the user went back to an earlier one): it starts
     * again with that one. Deleted since, it closes.
     */
    private fun refresh() {
        if (id.isEmpty()) return
        val now = Artifacts.get(id) ?: return finish()
        if (now.version == loaded.version) return
        val newer = now.version > loaded.version
        loaded = now
        describe(now)
        network()
        fresh = true
        web?.loadUrl(Artifacts.url(now))
        Toast.makeText(this, if (newer) "Updated to version ${now.version}" else "Back to version ${now.version}", Toast.LENGTH_SHORT).show()
    }

    /** The OK a tool call waits for, with the page's name: once, or from now on for this tool. */
    @androidx.compose.runtime.Composable
    private fun Ask() {
        val q = asking ?: return
        var always by remember(q) { mutableStateOf(false) }
        val a = Artifacts.get(id)
        val limited = a?.limited == true
        val private = Outside.PRIVATE[q.call.name]?.takeIf { limited }
        AlertDialog(
            onDismissRequest = { q.answer.complete(null) },
            title = { Text(Artifacts.get(id)?.name.orEmpty()) },
            text = {
                Column {
                    Text(private ?: Tools.describe(q.call))
                    // (the line above shortens an address)
                    q.call.args.optString("url").takeIf { limited && it.isNotBlank() && it.substringAfter("://") !in Tools.describe(q.call) }?.let { Text(if (it.length > 400) it.take(400) + "… (${it.length} characters)" else it, Modifier.padding(top = 8.dp)) }
                    if (limited) {
                        val sites = a.sites.sorted().joinToString(", ")
                        Text(
                            "It's from someone else." + (if (private == null) "" else if (sites.isEmpty()) " It can't contact any website." else " It could send this to: $sites"),
                            Modifier.padding(top = 8.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (!limited || q.call.name !in Outside.EACH_TIME) {
                        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(always, { always = it })
                            Text("Don't ask again for “${Tools.title(q.call.name)}” in this page")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { q.answer.complete(always) }) { Text(if (private != null) "Allow" else Tools.verb(q.call)) } },
            dismissButton = { TextButton(onClick = { q.answer.complete(null) }) { Text("Cancel") } },
        )
    }

    @androidx.compose.runtime.Composable
    private fun Want() {
        val q = wanting ?: return
        var always by remember(q) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { q.answer.complete(null) },
            title = { Text(q.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(q.text)
                    if (q.always) {
                        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(always, { always = it })
                            Text("Don't ask again in this page")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { q.answer.complete(always) }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { q.answer.complete(null) }) { Text("Don't allow") } },
        )
    }

    @androidx.compose.runtime.Composable
    private fun AskFor() {
        val (devices, d) = askingFor ?: return
        var always by remember(d) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { d.complete(null) },
            title = { Text(Artifacts.get(id)?.name.orEmpty()) },
            text = {
                Column {
                    Text("Use the ${devices.joinToString(" and the ")}?")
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

    override fun onStart() {
        super.onStart()
        bridge?.back()
        refresh()
    }

    override fun onPause() {
        super.onPause()
        if (isFinishing) bridge?.leave() // closed: quiet at once, as Android may destroy it later
    }

    /** Out of sight (another app, the screen off): the page waits, unless its menu says to keep it running. */
    override fun onStop() {
        super.onStop()
        if (Artifacts.get(id)?.background != true) bridge?.leave()
    }

    override fun onResume() {
        super.onResume()
        // Something shared to it while it was open (a page still loading asks by itself).
        if (!fresh) web?.evaluateJavascript("window.__llamachatShare&&window.__llamachatShare()", null)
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
        saving?.let { outState.putString(SAVING, it.path) }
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

/** How long after a tap a page may open the share menu or Save as, in ms: it may have a file to make first. */
private const val TAP = 15_000L

private const val SAVING = "saving"

/** The most websites one page asks about each time it's opened. */
private const val MAX_SITES = 6

/** What [Artifacts.allow] keeps for a page that may record or see without asking (and what the dialog calls them). */
private const val MICROPHONE = "microphone"
private const val CAMERA = "camera"

/** What a page can be given of the phone's devices, by WebView's name for each. */
private val DEVICES = mapOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE to CAMERA, PermissionRequest.RESOURCE_AUDIO_CAPTURE to MICROPHONE)
