package io.github.sigmasd.llamachat

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Patterns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.delay
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.core.content.IntentCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the sheet was opened with. */
class Shared {
    var subject: String? = null
    var text: String? = null
    var url: String? = null
    var page: Pair<String, String>? = null
    val images = mutableListOf<String>()
    val docs = mutableListOf<Doc>()
    val files = mutableListOf<Pair<String, String>>()
    /** Files kept in the chat's own folder (any type): the name, and what the model is told about it. */
    val stored = mutableListOf<Pair<String, String>>()

    /** A chat exported from Llama Chat ([Export.chatIn]), to open here. */
    var chat by mutableStateOf<org.json.JSONObject?>(null)

    val label: String
        get() = buildList {
            subject?.let { add(it) } ?: page?.first?.takeIf { it.isNotBlank() }?.let { add(it) } ?: url?.let { add(it) }
            if (url == null || text?.trim() != url) text?.let { add(it.take(200)) }
            if (images.isNotEmpty()) add(if (images.size == 1) "1 image" else "${images.size} images")
            docs.forEach { add("${it.name} (${it.pageCount} pages${if (it.text.isEmpty()) ", read as images" else ""})") }
            files.forEach { add(it.first) }
            stored.filter { s -> files.none { it.first == s.first } }.forEach { add(it.first) }
        }.joinToString(" · ")
}

fun translateRequest(text: String): String {
    val s = Prefs.current
    val elseLine = if (s.translateElse.isNotBlank()) "\nElse: ${s.translateElse}" else ""
    return "Into: ${s.translateTo}$elseLine\n\n$text"
}

class QuickModel : ViewModel() {
    var task by mutableStateOf(Task.Share)
        private set
    var conversation by mutableStateOf(Conversation(Task.Share))
        private set

    /** The selected text (the text-selection menu). */
    var source by mutableStateOf("")
        private set
    var editable by mutableStateOf(false)
        private set
    val shared = Shared()
    var preparing by mutableStateOf(false)
        private set
    var prepareError by mutableStateOf<String?>(null)
        private set
    private var handedOff = false

    /** The assistant: the screen goes with the next message only when the user adds it ("Ask about screen"). */
    var withScreen by mutableStateOf(false)
    var screenSent by mutableStateOf(false)
        private set
    private var started = false

    fun start(context: Context, intent: Intent) {
        if (started) return
        started = true
        when (intent.action) {
            Intent.ACTION_PROCESS_TEXT -> {
                // "Ask Llama Chat": the sheet shows the text and offers what to do with it.
                use(Task.Ask)
                source = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
                editable = !intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)
            }
            // A new chat each time: a long-press while the sheet is up listens instead (AssistKey).
            QuickActivity.ACTION_ASSIST -> use(Task.Assist)
            // The quick-settings tile and the widget: a quick question, nothing shared.
            QuickActivity.ACTION_QUICK -> use(Task.Chat)
            else -> {
                use(Task.Share)
                val app = context.applicationContext
                val picked = Artifacts.ofShortcut(intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID))
                if (picked == null) prepareShare(app, intent) else opening = picked
                viewModelScope.launch {
                    val g = withContext(Dispatchers.IO) { Shares.of(app, intent).also { g -> takers = Artifacts.list.toList().filter { g.goesTo(Artifacts.accepts(it)) } } }
                    given = g
                    if (picked == null) return@launch
                    // (its new version may take less than what Android's menu remembers)
                    if (picked !in takers) shareError = "${picked.name} doesn't take this" else openIn(app, picked)
                    if (openWith == null) {
                        opening = null
                        prepareShare(app, intent)
                    }
                }
            }
        }
    }

    /** What was shared, as an artifact gets it, and the artifacts that take it. */
    private var given: Given? = null
    var takers by mutableStateOf<List<Artifact>>(emptyList())
        private set

    /** It's being copied for this one. */
    var opening by mutableStateOf<Artifact?>(null)
        private set

    /** It's ready: the sheet closes, and this one opens. */
    var openWith by mutableStateOf<Artifact?>(null)
        private set
    var shareError by mutableStateOf<String?>(null)
        private set

    fun shareTo(context: Context, a: Artifact) {
        if (opening != null) return
        opening = a
        viewModelScope.launch {
            openIn(context.applicationContext, a)
            if (openWith == null) opening = null
        }
    }

    private suspend fun openIn(context: Context, a: Artifact) {
        try {
            Shares.hand(context, a, given ?: return)
            Artifacts.shared(a)
            openWith = a
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            shareError = "Couldn't share it to ${a.name}: ${e.message ?: e}"
        }
    }

    private fun prepareShare(context: Context, intent: Intent) {
        shared.subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() }
        shared.text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
        val streams = if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        }
        preparing = true
        viewModelScope.launch {
            try {
                // A shared link: read the page, since the model can't.
                shared.text?.let { t ->
                    val m = Patterns.WEB_URL.matcher(t)
                    if (m.find()) {
                        val url = m.group()
                        if (url.startsWith("http") && t.length - url.length < 300) {
                            shared.url = url
                            shared.page = Gateway.pageText(url)
                        }
                    }
                }
                for (uri in streams) {
                    val type = context.contentResolver.getType(uri) ?: intent.type.orEmpty()
                    when {
                        type == "application/pdf" -> shared.docs += Attach.pdf(context, uri, MAX_PAGE)
                        type.startsWith("image/") -> shared.images += Attach.image(context, uri)
                        // Text is read into the message, and kept in the chat's folder too (a SKILL.md to install);
                        // any other file is only kept there, and a zip unpacked, for the model's file tools.
                        else -> withContext(Dispatchers.IO) {
                            val name = Attach.name(context, uri)
                            val bytes = context.contentResolver.openInputStream(uri)?.use { s ->
                                val out = java.io.ByteArrayOutputStream()
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = s.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    if (out.size() > Files.MAX_SHARED) throw IllegalStateException("$name is over ${Files.size(Files.MAX_SHARED.toLong())}")
                                }
                                out.toByteArray()
                            } ?: return@withContext
                            // (what comes with it can hide its type: a chat's file says what it is itself)
                            if (!Files.isZip(bytes)) Export.chatIn(bytes.decodeToString())?.let { shared.chat = it }
                            if (type.startsWith("text/")) shared.files += name to bytes.decodeToString()
                            shared.stored += name to Files.saveShared(conversation.id, name, bytes)
                        }
                    }
                }
            } catch (e: Exception) {
                prepareError = e.message ?: e.toString()
            } finally {
                preparing = false
            }
        }
    }

    private fun use(t: Task) {
        if (t == task && started && conversation.task == t) return
        conversation.close()
        task = t
        conversation = Conversation(t)
    }

    /**
     * Explain, Translate or Rewrite the selected text: each has its own fixed prompt (so it's cached, and
     * Rewrite and Translate answer with nothing but the text, ready to replace the selection).
     */
    fun runOnSelection(t: Task) {
        if (conversation.messages.isNotEmpty() || source.isBlank()) return
        use(t)
        conversation.send(Msg(Role.User, if (t == Task.Translate) translateRequest(source) else source, shown = source))
    }

    val onlyImages get() = shared.text == null && shared.docs.isEmpty() && shared.files.isEmpty() && shared.images.isNotEmpty()

    /** Sends a request: the first one carries what was shared (or the screen), later ones are plain. */
    fun ask(request: String, images: List<String> = emptyList()) {
        val r = request.trim()
        // A follow-up while the answer is written waits for the model's next step.
        if (conversation.busy && conversation.messages.isNotEmpty()) {
            if (r.isNotEmpty() || images.isNotEmpty()) conversation.queue(Msg(Role.User, r, images))
            return
        }
        if (conversation.messages.isEmpty() && task == Task.Ask) {
            val q = r.ifEmpty { "Explain it." }
            conversation.send(Msg(Role.User, "<text>\n$source\n</text>\n\n$q", images, shown = q))
            return
        }
        val withShared = when (task) {
            Task.Share -> conversation.messages.isEmpty()
            Task.Assist -> withScreen && !screenSent
            else -> false
        }
        if (!withShared) {
            if (r.isNotEmpty() || images.isNotEmpty()) conversation.send(Msg(Role.User, r, images))
            return
        }
        if (task == Task.Assist) {
            screenSent = true
            withScreen = false
        }
        viewModelScope.launch {
            val m = if (task == Task.Share) shareMessage(r) else assistMessage(r)
            conversation.send(if (images.isEmpty()) m else Msg(m.role, m.content, m.images + images, m.shown))
        }
    }

    private suspend fun shareMessage(request: String): Msg {
        val s = shared
        val p = Prefs.current
        val reads = "read_file" !in Tools.withheld(p, Local.picked(p)?.let(Local::of) == true)
        // A long text would stay in the chat for good: its start goes, and the model reads on in the file.
        fun fits(text: String) = text.length <= if (reads) Reading.inMessage(Models.picked(p)?.context ?: 0) else MAX_DOC
        fun given(text: String, path: String?) = if (fits(text)) text else if (reads && path != null) Reading.start(text, path) else text.take(MAX_DOC) + "\n[cut here]"
        val b = StringBuilder()
        s.subject?.let { b.append("Title: ").append(it).append('\n') }
        s.url?.let { b.append("Link: ").append(it).append('\n') }
        s.page?.let { (title, body) ->
            if (title.isNotBlank() && title != s.subject) b.append("Page title: ").append(title).append('\n')
            if (body.isNotBlank()) b.append("\n<page>\n").append(body).append("\n</page>\n")
        }
        s.text?.takeIf { it.trim() != s.url }?.let { b.append("\n<text>\n").append(it).append("\n</text>\n") }
        s.files.forEach { (name, text) -> b.append("\n<file name=\"").append(name).append("\">\n").append(given(text, Files.sharedPath(conversation.id, name))).append("\n</file>\n") }
        if (s.stored.isNotEmpty()) {
            b.append("\nShared files, kept in this chat's folder (read_file reads them, install_skill adds a skill from one):\n")
            s.stored.forEach { (name, about) -> b.append("- ").append(name).append(": ").append(about).append('\n') }
        }
        s.docs.forEach { d ->
            b.append("\n<document name=\"").append(d.name).append("\" pages=\"").append(d.pageCount).append("\">\n")
            // (a PDF itself isn't kept: its text is, when it doesn't go whole)
            val path = Files.sharedPath(conversation.id, "${d.name}.txt").takeIf { path ->
                reads && !fits(d.text) && withContext(Dispatchers.IO) { runCatching { Files.write(path, d.text) }.isSuccess }
            }
            b.append(given(d.text, path).ifEmpty { "(its first ${d.pages.size} pages are attached as images)" }).append("\n</document>\n")
        }
        val asked = request.ifEmpty { if (s.stored.isNotEmpty() && s.files.isEmpty() && s.text == null) "What's in it?" else "Summarize it." }
        b.append('\n').append(asked)
        val clips = s.stored.joinToString("") { "\n📎 " + it.first }
        return Msg(Role.User, b.toString().trim(), s.images + s.docs.flatMap { it.pages }, shown = asked + clips)
    }

    private suspend fun assistMessage(request: String): Msg {
        val sc = ScreenContext.state.value
        val image = sc.screenshot?.let { withContext(Dispatchers.Default) { Attach.dataUrl(it) } }
        val b = StringBuilder("Screen")
        if (sc.app.isNotEmpty()) b.append(" (app: ").append(sc.app).append(')')
        if (sc.url.isNotEmpty()) b.append(" (page: ").append(sc.url).append(')')
        b.append(":\n").append(sc.text.ifEmpty { if (image != null) "(see the screenshot)" else "(nothing shared: screen context is off)" })
        b.append("\n\nRequest: ").append(request.ifEmpty { "(none)" })
        return Msg(Role.User, b.toString(), listOfNotNull(image), shown = request.ifEmpty { "What's on my screen?" })
    }

    /** The assistant's New: a fresh chat in place of the one it went on with. */
    fun startOver() {
        if (conversation.messages.isEmpty()) return
        conversation.close()
        Files.deleteChat(conversation.id)
        conversation = Conversation(Task.Assist)
        withScreen = false
        screenSent = false
    }

    fun handOff() {
        handedOff = true
        Handoff.conversation = conversation
    }

    override fun onCleared() {
        // A sheet that wasn't moved to the chat is gone, and so are the files shared into it.
        if (!handedOff) {
            conversation.close()
            Files.deleteChat(conversation.id)
        }
    }
}

class QuickActivity : ComponentActivity() {
    companion object {
        const val ACTION_ASSIST = "io.github.sigmasd.llamachat.ASSIST"
        const val ACTION_QUICK = "io.github.sigmasd.llamachat.QUICK"
        /** With ACTION_QUICK: start listening at once (the widget's mic). */
        const val EXTRA_LISTEN = "listen"
    }

    private val vm: QuickModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        vm.start(this, intent)
        setContent {
            AppTheme {
                vm.openWith?.let { a -> LaunchedEffect(a) { Artifacts.open(this@QuickActivity, a); finish() } }
                val picked = vm.opening
                if (picked != null) Opening(picked) else Sheet(vm, this)
                BrowserView(); PublishView(); InstallView(); SkillPublishView(); SkillInstallView()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // For the dot on the model chip: does the server answer?
        Models.load()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && vm.task == Task.Assist) ScreenContext.session?.hide()
    }

    fun replace(text: String) {
        setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, text))
        finish()
    }

    fun copy(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Llama Chat", text))
    }

    /** A chat shared as a file, put in the history and opened. */
    fun openShared(chat: org.json.JSONObject) {
        Export.open(chat).onSuccess { c ->
            Handoff.conversation = c
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        }.onFailure { android.widget.Toast.makeText(this, "Couldn't open it: ${it.message}", android.widget.Toast.LENGTH_LONG).show() }
    }

    /** The full app: with this chat when there is one. */
    fun openInChat() {
        if (vm.conversation.messages.isNotEmpty()) vm.handOff()
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}

/** What was shared is being copied for [a], which opens next. */
@Composable
private fun Opening(a: Artifact) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.25f)).navigationBarsPadding(), contentAlignment = Alignment.BottomCenter) {
        Surface(Modifier.padding(8.dp).fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.background, shadowElevation = 8.dp) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                ArtifactIcon(a, 36.dp)
                Text("Opening ${a.name}…", Modifier.weight(1f))
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
    }
}

/** The user's artifacts that take what was shared: a tap opens one with it, instead of asking the model. */
@Composable
private fun Takers(vm: QuickModel, activity: QuickActivity) {
    if (vm.task != Task.Share || vm.conversation.messages.isNotEmpty()) return
    vm.shareError?.let { Text(it, Modifier.padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    if (vm.takers.isEmpty()) return
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Open in", Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.outline)
        vm.takers.forEach { a ->
            Row(
                Modifier.clip(RoundedCornerShape(20.dp)).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp))
                    .clickable { vm.shareTo(activity, a) }.padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ArtifactIcon(a, 24.dp)
                Text(a.name, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/**
 * A card floating at the bottom, like the phone's own assistant: the selected or shared text (if any), the
 * answers, one-tap requests, and the message box. A tap outside closes it; the corner button opens the app.
 */
@Composable
private fun Sheet(vm: QuickModel, activity: QuickActivity) {
    val c = vm.conversation
    val s by Prefs.state.collectAsState()
    val voice = rememberVoice()
    val attach = remember { Attachments() }
    var text by rememberSaveable { mutableStateOf("") }
    val maxHeight = LocalConfiguration.current.screenHeightDp.dp * 0.85f

    val listenNow = (vm.task == Task.Assist && s.listenOnAssist) || activity.intent.getBooleanExtra(QuickActivity.EXTRA_LISTEN, false)
    if (listenNow) {
        LaunchedEffect(Unit) {
            if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                voice.start { vm.ask(it) }
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.25f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { activity.finish() }
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            Modifier.padding(8.dp).fillMaxWidth().heightIn(max = maxHeight),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.background,
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Source(vm)
                Takers(vm, activity)

                val list = c.messages.filter { it.role != Role.Tool && !it.auto }
                // The selected text is shown above; its message would only repeat it.
                val shown = if (vm.task in listOf(Task.Rewrite, Task.Translate, Task.Explain)) list.drop(1) else list
                if (shown.isNotEmpty()) {
                    val listState = rememberLazyListState()
                    FollowsYou(listState, shown.size, list.count { it.role == Role.User }, c)
                    Box(Modifier.weight(1f, fill = false)) {
                    LazyColumn(
                        Modifier.padding(horizontal = 4.dp).dropsKeyboard(),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Rewrite and Translate show exactly what Replace and Copy will give.
                        val plain = vm.task == Task.Rewrite || vm.task == Task.Translate
                        items(shown) { m ->
                            val last = m === list.last()
                            MessageView(
                                m,
                                c.busy && last,
                                markdown = !plain || m !== shown.firstOrNull(),
                                onRetry = if (last && m.role == Role.Assistant) c::retry else null,
                            )
                        }
                    }
                    ToEnd(listState, shown.size)
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (vm.task == Task.Assist) ScreenChips(vm, s.translateTo)
                        if (c.messages.isEmpty()) Starters(vm, s.translateTo, activity) else Actions(vm, activity)
                    }
                    if (vm.task == Task.Assist && c.messages.isNotEmpty()) {
                        IconButton(onClick = vm::startOver) { Ic(R.drawable.ic_edit, "New chat") }
                    }
                    IconButton(onClick = activity::openInChat) { Ic(R.drawable.ic_open_in_full, "Open in Llama Chat") }
                }

                fun takeBack(taken: List<Msg>) {
                    if (taken.isEmpty()) return
                    text = (taken.map { it.shown ?: it.content } + text).filter { it.isNotBlank() }.joinToString("\n\n")
                    attach.images += taken.flatMap { it.images }
                }
                TailscaleNotice(c, Modifier.padding(bottom = 6.dp))
                CloudNotice(c)
                PausedNotice(c)
                CompactNotice(c)
                QueuedMessages(c, onEdit = { takeBack(c.unqueue(it)) }, Modifier.padding(bottom = 6.dp))
                Composer(
                    text = text,
                    onText = { text = it },
                    busy = c.busy,
                    onSend = { vm.ask(text, attach.take()); text = "" },
                    canSendEmpty = attach.images.isNotEmpty() || vm.withScreen,
                    notice = contextWarning(c, text, attach.images.size),
                    onCompact = if (c.busy || c.messages.isEmpty()) null else ({ c.compact() }),
                    server = c.settings().server,
                    attachments = {
                        ScreenAttachment(vm)
                        AttachmentRow(attach)
                    },
                    onStop = { c.stop(); takeBack(c.unqueue()) },
                    voice = voice,
                    placeholder = when {
                        c.messages.isNotEmpty() -> "Ask a follow-up"
                        vm.task == Task.Assist && vm.withScreen -> "Ask about the screen"
                        vm.task == Task.Assist || vm.task == Task.Chat -> "Ask Llama Chat"
                        else -> "Ask about it"
                    },
                    tools = {
                        AddButton(attach)
                        ModelChip(c)
                    },
                )
            }
        }
    }
}

/** The selected text, or what was shared (the assistant and a quick question have nothing here). */
@Composable
private fun Source(vm: QuickModel) {
    val muted = MaterialTheme.colorScheme.outline
    when (vm.task) {
        Task.Ask, Task.Rewrite, Task.Translate, Task.Explain -> Row(Modifier.height(IntrinsicSize.Min).padding(horizontal = 4.dp)) {
            Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.outlineVariant))
            Text(
                vm.source, Modifier.padding(start = 10.dp),
                maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = muted,
            )
        }
        Task.Share -> Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (vm.preparing) CircularProgressIndicator(Modifier.heightIn(max = 16.dp), strokeWidth = 2.dp)
            Text(
                if (vm.preparing) "Reading…" else vm.shared.label,
                maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = muted,
            )
            vm.prepareError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
        else -> {}
    }
}

/**
 * The assistant's screen: "Ask about screen" adds it to the next message (nothing from the screen is sent
 * before that); once added, quick requests about it.
 */
@Composable
private fun ScreenChips(vm: QuickModel, lang: String) {
    if (vm.screenSent || vm.conversation.busy) return
    val sc by ScreenContext.state.collectAsState()
    if (!vm.withScreen) {
        if (sc.complete && sc.text.isEmpty() && sc.screenshot == null) {
            Text(
                "To ask about the screen, turn on screen context in the assistant settings",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
            )
        } else {
            Pill("Ask about screen") { vm.withScreen = true }
        }
        return
    }
    listOf(
        "What's this?" to "",
        "Summarize" to "Summarize what's on the screen.",
        "Translate" to "Translate what's on the screen into $lang.",
        "Draft a reply" to "Draft a reply to the latest message on the screen.",
    ).forEach { (label, request) -> Pill(label) { vm.ask(request) } }
}

/** The screen, once added: its screenshot (or a note when there's only its text); a tap shows it whole, its ✕ takes it off. */
@Composable
private fun ScreenAttachment(vm: QuickModel) {
    if (vm.task != Task.Assist || !vm.withScreen) return
    val sc by ScreenContext.state.collectAsState()
    val shot = remember(sc.screenshot) { sc.screenshot?.asImageBitmap() }
    var big by remember { mutableStateOf(false) }
    if (big && shot != null) Pictures(1, 0, { big = false }) { shot }
    Box(Modifier.padding(start = 6.dp, top = 6.dp)) {
        if (shot != null) {
            Image(shot, "The screen", Modifier.height(72.dp).clip(RoundedCornerShape(10.dp)).clickable { big = true }.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)))
        } else {
            Text(
                if (sc.complete) "Screen text" else "Reading the screen…",
                Modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(start = 12.dp, end = 28.dp, top = 10.dp, bottom = 10.dp),
                style = MaterialTheme.typography.labelLarge,
            )
        }
        Text(
            "✕",
            Modifier.align(Alignment.TopEnd).clickable(onClickLabel = "Remove it") { vm.withScreen = false }.padding(start = 10.dp, bottom = 10.dp, top = 3.dp, end = 3.dp).background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.6f), CircleShape).padding(horizontal = 5.dp),
            color = androidx.compose.ui.graphics.Color.White,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

/** One-tap requests before anything is asked. */
@Composable
private fun Starters(vm: QuickModel, lang: String, activity: QuickActivity) {
    if (vm.task == Task.Share) vm.shared.chat?.let { chat -> Pill("Open this chat", filled = true) { activity.openShared(chat) } }
    when (vm.task) {
        Task.Share -> listOf(
            (if (vm.onlyImages) "Describe" else "Summarize") to "",
            "Explain" to "Explain it.",
            "Translate" to "Translate it into $lang.",
            "Key points" to "List the key points.",
        ).forEach { (label, request) -> Pill(label, enabled = !vm.preparing) { vm.ask(request) } }
        Task.Ask -> {
            Pill("Explain") { vm.runOnSelection(Task.Explain) }
            Pill("Translate") { vm.runOnSelection(Task.Translate) }
            Pill("Rewrite") { vm.runOnSelection(Task.Rewrite) }
            if (vm.source.length > 400) Pill("Summarize") { vm.ask("Summarize it.") }
        }
        else -> {}
    }
}

/** What to do with the answer: replace the selection, copy it (with a tick when done). */
@Composable
private fun Actions(vm: QuickModel, activity: QuickActivity) {
    val c = vm.conversation
    val answer = c.lastAnswer ?: return
    if (c.busy || answer.content.isEmpty()) return
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    val canReplace = vm.editable && vm.task in listOf(Task.Rewrite, Task.Translate)
    if (canReplace) Pill("Replace", filled = true) { activity.replace(answer.content) }
    Pill(if (copied) "✓ Copied" else "Copy", filled = !canReplace) {
        activity.copy(answer.content)
        copied = true
    }
}
