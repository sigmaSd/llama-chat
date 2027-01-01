package io.github.sigmasd.llamachat

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun translateRequest(text: String): String {
    val s = Prefs.current
    val elseLine = if (s.translateElse.isNotBlank()) "\nElse: ${s.translateElse}" else ""
    return "Into: ${s.translateTo}$elseLine\n\n$text"
}

class QuickModel : ViewModel() {
    var task by mutableStateOf(Task.Chat)
        private set
    var conversation by mutableStateOf(Conversation(Task.Chat))
        private set

    /** The selected text (the text-selection menu). */
    var source by mutableStateOf("")
        private set
    var editable by mutableStateOf(false)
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
            // An artifact picked in Android's share menu (what's shared to Llama Chat itself goes to the app: QuickActivity).
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                val app = context.applicationContext
                val a = Artifacts.ofShortcut(intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID)) ?: return
                opening = a
                viewModelScope.launch {
                    try {
                        val given = withContext(Dispatchers.IO) { Shares.of(app, intent) }
                        // (its new version may take less than what Android's menu remembers)
                        if (!withContext(Dispatchers.IO) { given.goesTo(Artifacts.accepts(a)) }) throw java.io.IOException("it doesn't take this")
                        Shares.hand(app, a, given)
                        Artifacts.shared(a)
                        openWith = a
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        shareError = "Couldn't share it to ${a.name}: ${e.message ?: e}"
                    }
                }
            }
            // The quick-settings tile and the widget: a quick question, nothing shared.
            else -> use(Task.Chat)
        }
    }

    /** What was shared is being copied for this one. */
    var opening by mutableStateOf<Artifact?>(null)
        private set

    /** It's ready: this one opens. */
    var openWith by mutableStateOf<Artifact?>(null)
        private set
    var shareError by mutableStateOf<String?>(null)
        private set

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

    /** Sends a request: one about the screen carries it, once; the others are plain. */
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
        if (task != Task.Assist || !withScreen || screenSent) {
            if (r.isNotEmpty() || images.isNotEmpty()) conversation.send(Msg(Role.User, r, images))
            return
        }
        screenSent = true
        withScreen = false
        viewModelScope.launch {
            val m = assistMessage(r)
            conversation.send(if (images.isEmpty()) m else Msg(m.role, m.content, m.images + images, m.shown))
        }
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
        // A sheet that wasn't moved to the chat is gone, and so are its files.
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
        if (Incoming.isShare(intent) && Artifacts.ofShortcut(intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID)) == null) return shareToApp()
        vm.start(this, intent)
        setContent {
            AppTheme {
                vm.openWith?.let { a -> LaunchedEffect(a) { Artifacts.open(this@QuickActivity, a); finish() } }
                vm.shareError?.let { e ->
                    LaunchedEffect(e) {
                        android.widget.Toast.makeText(this@QuickActivity, e, android.widget.Toast.LENGTH_LONG).show()
                        shareToApp()
                    }
                }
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

    /** What another app shared goes to the app, which asks for the chat ([ShareScreen]): with its files, which the app may read only if they're passed on. */
    private fun shareToApp() {
        val on = Intent(intent).setClass(this, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        on.removeExtra(Intent.EXTRA_SHORTCUT_ID)
        try {
            startActivity(on)
        } catch (_: SecurityException) {
            android.widget.Toast.makeText(this, "The other app didn't let Llama Chat read it", android.widget.Toast.LENGTH_LONG).show()
        }
        finish()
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

/**
 * A card floating at the bottom, like the phone's own assistant: the selected text (if any), the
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
                    ToEnd(listState, shown.size, shown.lastOrNull()?.asks == true)
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (vm.task == Task.Assist) ScreenChips(vm, s.translateTo)
                        if (c.messages.isEmpty()) Starters(vm) else Actions(vm, activity)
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

/** The selected text (the assistant and a quick question have nothing here). */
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
private fun Starters(vm: QuickModel) {
    when (vm.task) {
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
