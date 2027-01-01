package io.github.sigmasd.llamachat

import android.Manifest
import android.app.role.RoleManager
import android.content.pm.PackageManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.FileProvider
import java.io.File
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.Color
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.rememberDrawerState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.size
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch

class ChatModel : ViewModel() {
    var conversation by mutableStateOf(newChat())
        private set

    init {
        Live.current = conversation
    }

    /** The artifact the next message asks to change (from Artifacts' "Change with Llama Chat"). */
    var changing by mutableStateOf<Artifact?>(null)

    /** What another app shared, for the next message; the user picks its chat first ([choosing]). */
    var incoming by mutableStateOf<Incoming?>(null)
        private set
    var choosing by mutableStateOf(false)
        private set

    fun receive(context: android.content.Context, intent: Intent) {
        dropIncoming()
        changing = null
        incoming = Incoming.of(context, intent, viewModelScope)
        choosing = true
    }

    fun dropIncoming() {
        incoming?.drop()
        incoming = null
        choosing = false
    }

    /** It's for chat [id] (null: a new one), which opens with it. False when that chat can't be read. */
    fun shareInto(id: String?): Boolean {
        if (id == null) startNew() else open(id)
        if (id != null && conversation.id != id) return false
        choosing = false
        return true
    }

    /** Sends it to the open chat with what was typed; when it can't be, it stays, and [back] puts that in the box again. */
    fun sendIncoming(text: String, images: List<String>, back: () -> Unit) {
        val shared = incoming?.takeIf { !it.reading } ?: return back()
        val c = conversation
        incoming = null
        viewModelScope.launch {
            val m = try {
                shared.message(c, text, images)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                shared.error = "Couldn't send it: ${e.message ?: e}"
                incoming = shared
                return@launch back()
            }
            shared.drop()
            c.queue(m)
        }
    }

    /** Hands it to an artifact that takes it, which opens. */
    fun give(context: android.content.Context, a: Artifact) {
        val shared = incoming ?: return
        viewModelScope.launch {
            try {
                Shares.hand(context, a, shared.given ?: return@launch)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                shared.error = "Couldn't share it to ${a.name}: ${e.message ?: e}"
                return@launch
            }
            Artifacts.shared(a)
            if (incoming === shared) dropIncoming()
            Artifacts.open(context, a)
        }
    }

    /** A chat shared as a file: in the history, and opened. */
    fun openShared(chat: org.json.JSONObject) {
        Export.open(chat).onSuccess { c ->
            dropIncoming()
            c.persist = true
            c.save()
            take(c)
        }.onFailure { incoming?.error = "Couldn't open it: ${it.message}" }
    }

    fun take(c: Conversation) {
        if (c === conversation) return
        changing = null
        // A scheduled run's chat goes on when the user leaves it, and so does any chat still answering.
        if (conversation !in Schedules.live.values) conversation.leave()
        c.onScreen = true
        // It goes on with the model that answered it ([Conversation.model]), one the user can now change.
        c.pinned = null
        c.effort = null
        conversation = c
        Live.current = c
        c.takeWork()
    }

    fun startNew() = take(newChat())

    /** A new chat about changing [a], its files ready in its folder. */
    fun change(a: Artifact) {
        Artifacts.prepareChange(a)
        startNew()
        changing = a
    }

    /** A new chat where the model gets [a] ready for the gallery. */
    fun publish(a: Artifact) {
        startNew()
        conversation.send(Msg(Role.User, "Publish my artifact “${a.name}” (id ${a.id}) in the gallery. Start with artifacts, action publish.", shown = "Publish “${a.name}” in the gallery"))
    }

    /** A new chat that uses the gallery's [s], without adding it ([Main] takes it from [Handoff], from any screen). */
    fun use(s: ShownSkill) {
        viewModelScope.launch { Handoff.conversation = SkillGallery.chat(s) }
    }

    /** A new chat where the model gets [s] ready for the gallery. */
    fun publish(s: Skill) {
        startNew()
        conversation.send(Msg(Role.User, "Publish my skill “${s.name}” in the gallery. Start with publish_skill, action copy.", shown = "Publish the skill “${s.name}” in the gallery"))
    }

    fun open(id: String) {
        if (id != conversation.id) (Live.find(id) ?: Schedules.live.values.firstOrNull { it.id == id } ?: History.load(id))?.let(::take)
    }

    fun delete(id: String) {
        Background.forget(id)
        Live.find(id)?.takeIf { it !== conversation }?.let { it.persist = false; it.stop(); it.close() }
        History.delete(id)
        if (conversation.id == id) startNew()
    }

    private fun live(id: String) = conversation.takeIf { it.id == id } ?: Live.find(id) ?: Schedules.live.values.firstOrNull { it.id == id }

    /** A chat to export: the one in memory, else as its file has it. */
    fun find(id: String): Conversation? = live(id) ?: History.load(id)

    /** The user's name for a chat: the open one, one a schedule runs, or one read from its file and saved again. */
    fun rename(id: String, name: String) {
        val live = live(id)
        if (live != null) live.rename(name) else History.load(id)?.let { it.rename(name); it.close() }
    }

    override fun onCleared() {
        incoming?.drop()
        if (Live.current === conversation) Live.current = null
        if (conversation !in Schedules.live.values) conversation.leave()
    }
}

private fun newChat() = Conversation(Task.Chat).apply { persist = true }

class MainActivity : ComponentActivity() {
    companion object {
        /** A chat to open (a scheduled task's notification). */
        const val EXTRA_CHAT = "chat"

        /** A screen to open ([Handoff.screen]). */
        const val EXTRA_SCREEN = "screen"

        private const val SHARING = "sharing"
    }

    private val vm: ChatModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        takeHandoff()
        openChat()
        // (again after Android ended the app, if what was shared wasn't sent yet; not for a turn of the phone)
        if (savedInstanceState == null || vm.incoming == null && savedInstanceState.getBoolean(SHARING)) takeShare()
        setContent { AppTheme { Main(vm); AskLocalNetwork(); BrowserView(); PublishView(); InstallView(); SkillPublishView(); SkillInstallView(vm::use) } }
    }

    override fun onResume() {
        super.onResume()
        // Checked each time the chat shows: the server or the phone's network may have come or gone meanwhile.
        Models.load()
        Background.resume()
        GalleryUpdates.look()
        Live.current?.takeWork()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeHandoff()
        openChat()
        takeShare()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(SHARING, vm.incoming != null)
    }

    /** Something another app shared ([QuickActivity] passes it on): the user picks its chat ([ShareScreen]). */
    private fun takeShare() {
        // Opened again from the recent apps, it has the intent it started with.
        if (!Incoming.isShare(intent) || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        Browser.shown = false
        vm.receive(this, intent)
    }

    private fun openChat() {
        // The gallery's Install button (once: a turn of the phone gives the same intent again).
        if (intent.data?.let { Gallery.open(it) } == true) intent.data = null
        intent.getStringExtra(EXTRA_CHAT)?.let {
            intent.removeExtra(EXTRA_CHAT)
            vm.open(it)
        }
        intent.getStringExtra(EXTRA_SCREEN)?.let {
            intent.removeExtra(EXTRA_SCREEN)
            Handoff.screen = it.takeIf { s -> s == "artifacts" || s == "skills" }
        }
    }

    private fun takeHandoff() {
        Handoff.conversation?.let {
            Handoff.conversation = null
            it.persist = true
            it.save()
            vm.take(it)
        }
    }
}

/** Asks for Android 17's local network permission when one of the servers is on the user's network, which needs it. */
@Composable
private fun AskLocalNetwork() {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) Models.load() }
    val servers = Prefs.current.servers.map { it.baseUrl }
    LaunchedEffect(servers) {
        if (servers.any { LocalNetwork.missing(context, android.net.Uri.parse(it.trim()).host.orEmpty()) }) ask.launch(LocalNetwork.PERMISSION)
    }
}

@Composable
private fun Main(vm: ChatModel) {
    // "chat", "settings", "tools", "reminders", "files", "skills" or "artifacts"
    var screen by rememberSaveable { mutableStateOf(if (Prefs.current.servers.isEmpty()) "settings" else "chat") }
    BackHandler(screen != "chat") { screen = if (screen == "tools") "settings" else "chat" }
    // A chat that went on in a new one (new_chat) hands it over here.
    Handoff.conversation?.let { c ->
        LaunchedEffect(c) {
            Handoff.conversation = null
            c.persist = true
            c.save()
            vm.take(c)
            screen = "chat"
        }
    }
    Handoff.screen?.let { s ->
        LaunchedEffect(s) {
            Handoff.screen = null
            screen = s
        }
    }
    val context = LocalContext.current
    vm.incoming?.takeIf { vm.choosing }?.let { shared ->
        ShareScreen(
            shared, vm.conversation,
            pick = { if (vm.shareInto(it)) screen = "chat" else shared.error = "That chat can't be opened" },
            openChat = { vm.openShared(it); if (!vm.choosing) screen = "chat" },
            give = { vm.give(context, it) },
            // back to the app it came from
            cancel = { vm.dropIncoming(); (context as? ComponentActivity)?.moveTaskToBack(true) },
        )
    }
    Surface(color = MaterialTheme.colorScheme.background) {
        when (screen) {
            "settings" -> SettingsScreen(vm, openTools = { screen = "tools" }) { screen = "chat" }
            "tools" -> ToolsScreen { screen = "settings" }
            "reminders" -> RemindersScreen { screen = "chat" }
            "files" -> FilesScreen { screen = "chat" }
            "skills" -> SkillsScreen(close = { screen = "chat" }, publish = { vm.publish(it); screen = "chat" }) { s ->
                // Run: a new chat that starts with the skill, as if "/name" was typed.
                vm.startNew()
                Skills.message("/${s.name}")?.let { vm.conversation.send(Msg(Role.User, it, shown = "/${s.name}")) }
                screen = "chat"
            }
            "artifacts" -> ArtifactsScreen(close = { screen = "chat" }, change = { vm.change(it); screen = "chat" }, publish = { vm.publish(it); screen = "chat" })
            else -> ChatScreen(vm, openSettings = { screen = "settings" }, openReminders = { screen = "reminders" }, openNotes = { screen = "files" }, openArtifacts = { screen = "artifacts" }, openSkills = { screen = "skills" })
        }
    }
}

/** What the model is told along with a request to change an artifact: where its files are. */
private fun changeNote(a: Artifact): String {
    val page = if (a.source == a.entry) a.source else "${a.source}/${a.entry}"
    return "[The user wants to change their artifact “${a.name}” (it opens $page; its files are in ${a.source}). " +
        "Change the files, check the page with open_page, then save it again with save_artifact (page $page) for a new version.]\n"
}

private fun greeting(): String {
    val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
    return when {
        hour < 5 -> "Up late? How can I help?"
        hour < 12 -> "How can I help this morning?"
        hour < 18 -> "How can I help this afternoon?"
        else -> "How can I help this evening?"
    }
}

@Composable
private fun ChatScreen(vm: ChatModel, openSettings: () -> Unit, openReminders: () -> Unit, openNotes: () -> Unit, openArtifacts: () -> Unit, openSkills: () -> Unit) {
    val c = vm.conversation
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val drawer = rememberDrawerState(DrawerValue.Closed)
    var text by rememberSaveable { mutableStateOf("") }
    val attach = remember { Attachments() }
    val voice = rememberVoice()
    // One of the user's messages being changed: sending replaces it and drops what came after it.
    var editing by remember(c) { mutableStateOf<Msg?>(null) }
    fun send() {
        val shared = vm.incoming
        if (text.isBlank() && attach.images.isEmpty() && shared == null) return
        val old = editing
        // "/compact" is the app's own: nothing is sent (while an answer is written, it stays in the box).
        val compact = Compact.command(text)
        if (compact != null && old == null) {
            if (!c.busy) text = ""
            c.compact(compact)
            return
        }
        if (shared != null) {
            if (shared.reading) return
            val typed = text
            val images = attach.take()
            text = ""
            vm.sendIncoming(typed.trim(), images) { text = typed; attach.images += images }
            return
        }
        val changing = vm.changing
        if (old != null && c.rewind(old) != null) c.send(c.replacing(old, text.trim(), attach.take()))
        else c.queue(
            if (changing != null) Msg(Role.User, changeNote(changing) + text.trim(), attach.take(), shown = text.trim())
            // "/name …" runs one of the user's skills: the model gets its SKILL.md, the chat shows what was typed.
            else Skills.message(text)?.let { Msg(Role.User, it, attach.take(), shown = text.trim()) } ?: Msg(Role.User, text.trim(), attach.take()),
        )
        vm.changing = null
        editing = null
        text = ""
    }
    // Something shared starts a message of its own: what was being edited stays as it was sent.
    LaunchedEffect(vm.incoming) {
        if (vm.incoming == null) return@LaunchedEffect
        if (editing != null) {
            editing = null
            text = ""
            attach.images.clear()
        }
        drawer.close()
    }
    fun closeDrawer() = scope.launch { drawer.close() }
    var exporting by remember { mutableStateOf<Conversation?>(null) }
    exporting?.let { ExportDialog(it) { exporting = null } }

    /** Queued messages back in the box, before what's typed there (to edit, or after Stop). */
    fun takeBack(taken: List<Msg>) {
        if (taken.isEmpty()) return
        text = (taken.map { it.shown ?: it.content } + text).filter { it.isNotBlank() }.joinToString("\n\n")
        attach.images += taken.flatMap { it.images }
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            HistoryDrawer(
                current = c.id,
                onNew = { vm.startNew(); closeDrawer() },
                onOpen = { vm.open(it); closeDrawer() },
                onDelete = vm::delete,
                onRename = vm::rename,
                onExport = { id -> exporting = vm.find(id) },
                onSettings = { closeDrawer(); openSettings() },
                onReminders = { closeDrawer(); openReminders() },
                onNotes = { closeDrawer(); openNotes() },
                onArtifacts = { closeDrawer(); openArtifacts() },
                onSkills = { closeDrawer(); openSkills() },
            )
        },
    ) {
        Column(Modifier.fillMaxSize().background(colors.background).statusBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                // A dot: another chat is still answering (the drawer shows which).
                val elsewhere = Live.answering.any { it !== c && it.persist }
                IconButton(onClick = { scope.launch { drawer.open() } }) {
                    Box {
                        Ic(R.drawable.ic_menu, if (elsewhere) "Chats, one still answering" else "Chats")
                        if (elsewhere) Box(Modifier.align(Alignment.TopEnd).size(8.dp).clip(CircleShape).background(colors.primary))
                    }
                }
                Text(
                    if (c.messages.isEmpty()) "" else c.title,
                    Modifier.weight(1f).padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                ContextRing(c)
                IconButton(onClick = { Browser.start(colors.surface.toArgb()); Browser.shown = true }) { Ic(R.drawable.ic_web, "Browser") }
                IconButton(onClick = { vm.startNew() }) { Ic(R.drawable.ic_edit, "New chat") }
            }
            if (c.messages.isEmpty()) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        greeting(),
                        style = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily.Serif),
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        "Select text in any app and pick Ask Llama Chat, share things here, or make " +
                            "Llama Chat your assistant in Settings.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.outline,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                    // A new phone, or a reinstall: nothing here yet.
                    if (History.chats.isEmpty() && Artifacts.list.isEmpty()) {
                        Text(
                            "Had Llama Chat before?",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 32.dp, bottom = 8.dp),
                        )
                        RestoreButton("Restore from a backup", outlined = false)
                    } else {
                        BackupAsk(History.chats.size, Artifacts.list.size)
                    }
                }
            } else {
                val list = c.messages.filter { it.role != Role.Tool && (!it.auto || it.shown != null) }
                val listState = androidx.compose.foundation.lazy.rememberLazyListState()
                FollowsYou(listState, list.size, list.count { it.role == Role.User && !it.compact }, c)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    Modifier.fillMaxSize().dropsKeyboard(),
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    items(list) { m ->
                        val last = m === list.last()
                        if (m.compact) CompactedHere(c, m)
                        else MessageView(
                            m, c.busy && last,
                            onRetry = if (last && m.role == Role.Assistant) c::retry else null,
                            onEdit = if (m.role == Role.User && !c.busy && editing == null && vm.incoming == null) {
                                {
                                    editing = m
                                    text = m.shown ?: m.content
                                    attach.images.clear()
                                    attach.images += m.images
                                }
                            } else null,
                        )
                    }
                }
                ToEnd(listState, list.size, list.lastOrNull()?.asks == true)
                }
            }
            // Other chats answering on the same server: they share its computer, so this answer comes slower.
            val others = Live.sharing(c)
            if (others > 0) {
                Text(
                    if (others == 1) "Another chat is answering on this server too, so both are slower until one is done."
                    else "$others other chats are answering on this server too, so each is slower until they're done.",
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.outline,
                )
            }
            vm.changing?.let { a ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    ArtifactIcon(a, 24.dp)
                    Text(
                        "Changing “${a.name}”: say what to change.",
                        Modifier.weight(1f).padding(start = 8.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.primary,
                    )
                    Pill("Cancel") { vm.changing = null }
                }
            }
            editing?.let { m ->
                val after = c.messages.size - c.messages.indexOf(m) - 1
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Editing your message" + if (after > 0) ": sending it drops what came after it." else ".",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.primary,
                    )
                    Pill("Cancel") { editing = null; text = ""; attach.images.clear() }
                }
            }
            // Typing "/" lists the skills to run: tapping one puts "/name " in the box.
            val skills = remember(Files.list.toList()) { Skills.list() }
            if (text.startsWith("/") && text.none { it.isWhitespace() }) {
                val matching = skills.filter { it.name.startsWith(text.drop(1), ignoreCase = true) }
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    val compacts = c.messages.isNotEmpty() && "compact".startsWith(text.drop(1), ignoreCase = true)
                    if (compacts) {
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { text = "/compact " }.padding(horizontal = 8.dp, vertical = 6.dp)) {
                            Text("/compact", style = MaterialTheme.typography.titleSmall, color = colors.primary)
                            Text("Summarise the older messages to make room. You can add what to keep.", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = colors.outline)
                        }
                    }
                    if (matching.isEmpty() && !compacts) {
                        Text(
                            if (skills.isEmpty()) "No skills yet: ask Llama Chat to make one." else "No skill starts with “${text.drop(1)}”.",
                            Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.outline,
                        )
                    }
                    matching.take(6).forEach { s ->
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { text = "/${s.name} " }.padding(horizontal = 8.dp, vertical = 6.dp)) {
                            Text("/${s.name}", style = MaterialTheme.typography.titleSmall, color = colors.primary)
                            Text(s.description, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = colors.outline)
                        }
                    }
                }
            }
            TailscaleNotice(c, Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp))
            CloudNotice(c, Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp))
            PausedNotice(c, Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp))
            CompactNotice(c, Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp))
            BackgroundWork(c, Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp))
            QueuedMessages(c, onEdit = { takeBack(c.unqueue(it)) }, Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp))
            vm.incoming?.let { shared ->
                IncomingCard(
                    shared, quick = text.isBlank(),
                    ask = { request -> attach.take().let { images -> vm.sendIncoming(request, images) { attach.images += images } } },
                    remove = vm::dropIncoming,
                    Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp),
                )
            }
            Composer(
                text = text,
                onText = { text = it },
                busy = c.busy,
                onSend = ::send,
                // What waited goes back in the box, so nothing is sent that wasn't meant to be, and nothing is lost.
                onStop = { c.stop(); takeBack(c.unqueue()) },
                voice = voice,
                modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 8.dp).navigationBarsPadding(),
                placeholder = if (vm.incoming != null) "Ask about it, or just send" else if (c.messages.isEmpty()) "Chat with Llama Chat" else "Reply to Llama Chat",
                canSendEmpty = attach.images.isNotEmpty() || vm.incoming?.reading == false,
                waits = vm.incoming?.reading == true,
                notice = contextWarning(c, text, attach.images.size + (vm.incoming?.images?.size ?: 0), vm.incoming?.weight(Models.picked(c.settings())?.context ?: 0) ?: 0),
                onCompact = if (c.busy || c.messages.isEmpty()) null else ({ c.compact() }),
                server = c.settings().server,
                attachments = { AttachmentRow(attach) },
                tools = {
                    AddButton(attach)
                    ModelChip(c)
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryDrawer(current: String, onNew: () -> Unit, onOpen: (String) -> Unit, onDelete: (String) -> Unit, onRename: (String, String) -> Unit, onExport: (String) -> Unit, onSettings: () -> Unit, onReminders: () -> Unit, onNotes: () -> Unit, onArtifacts: () -> Unit, onSkills: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    ModalDrawerSheet(drawerContainerColor = colors.surfaceContainerLow, drawerShape = RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Text(
                "Llama Chat",
                style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                modifier = Modifier.padding(start = 24.dp, top = 20.dp, bottom = 12.dp),
            )
            NavigationDrawerItem(
                label = { Text("New chat") },
                icon = { Ic(R.drawable.ic_edit, null, tint = colors.primary) },
                selected = false,
                onClick = onNew,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            var query by rememberSaveable { mutableStateOf("") }
            var found by remember { mutableStateOf<List<ChatInfo>?>(null) }
            LaunchedEffect(query, History.chats.size) {
                found = if (query.isBlank()) null else {
                    kotlinx.coroutines.delay(250)
                    History.search(query)
                }
            }
            if (History.chats.isNotEmpty()) {
                OutlinedTextField(
                    query, { query = it }, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
                    placeholder = { Text("Search chats") }, singleLine = true, shape = RoundedCornerShape(16.dp),
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Ic(R.drawable.ic_close, "Clear") } },
                )
            }
            ChatList(found, current, onOpen, onDelete, onRename, onExport, Modifier.weight(1f))
            HorizontalDivider(color = colors.outlineVariant)
            // The other screens, one row of icons: the chats keep the drawer's height.
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp)) {
                DrawerLink("Reminders", R.drawable.ic_alarm, Schedules.reminders.size, onReminders)
                DrawerLink("Artifacts", R.drawable.ic_apps, Artifacts.list.size, onArtifacts)
                DrawerLink("Skills", R.drawable.ic_skill, 0, onSkills)
                DrawerLink("Files", R.drawable.ic_note, 0, onNotes)
                DrawerLink("Settings", R.drawable.ic_settings, 0, onSettings)
            }
        }
    }
}

/** One of the drawer's links: its icon over its name, and how many there are (none shown at 0). */
@Composable
private fun androidx.compose.foundation.layout.RowScope.DrawerLink(label: String, icon: Int, count: Int, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = label, onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            Ic(icon, null)
            if (count > 0) {
                Text(
                    if (count > 99) "99+" else count.toString(),
                    Modifier.align(Alignment.TopEnd).offset(x = 14.dp, y = (-6).dp).clip(CircleShape).background(colors.primaryContainer).padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onPrimaryContainer,
                )
            }
        }
        Text(label, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1)
    }
}

/**
 * The chats in the drawer: the pinned ones under "Pinned", then "Recents", in the user's order ([History]). A tap
 * opens one; a long-press opens its menu (Rename, Pin or Unpin, Export, Delete), or, moved, drags it: dropped on another
 * place in its group, into Pinned (onto the Recents heading while none is pinned) or out of it. [found]: a search's
 * results, listed as they are (no dragging).
 */
@Composable
private fun ChatList(found: List<ChatInfo>?, current: String, onOpen: (String) -> Unit, onDelete: (String) -> Unit, onRename: (String, String) -> Unit, onExport: (String) -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val all = History.chats.toList()
    val shown = found ?: all
    if (shown.isEmpty()) {
        Text(if (found == null) "No chats yet" else "Nothing found", color = colors.outline, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 28.dp, top = 8.dp))
    }
    var renaming by remember { mutableStateOf<ChatInfo?>(null) }
    renaming?.let { chat -> RenameDialog(chat.title, close = { renaming = null }) { onRename(chat.id, it) } }
    // The chat being dragged, how far, and where it would land (ChatOrder.dropAt).
    var dragged by remember { mutableStateOf<String?>(null) }
    var dragY by remember { mutableStateOf(0f) }
    var drop by remember { mutableStateOf<Pair<Boolean, String?>?>(null) }
    // A new chat goes on top of the rest; a list keeps its place by item, so it would leave it above the view.
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(all.count { it.pinned }, all.firstOrNull { !it.pinned }?.id) { if (dragged == null) listState.scrollToItem(0) }

    fun aim() {
        val id = dragged ?: return
        val items = listState.layoutInfo.visibleItemsInfo
        val me = items.firstOrNull { it.key == id } ?: return
        val center = me.offset + me.size / 2 + dragY
        val over = items.firstOrNull { it.key != id && center >= it.offset && center < it.offset + it.size }?.key as? String
        drop = over?.let { ChatOrder.dropAt(History.chats, id, it, down = dragY > 0) }
    }

    fun endDrag() {
        dragged = null
        dragY = 0f
        drop = null
    }

    // Pinned, once some chats are; Recents above the rest. With none pinned, a chat dragged onto Recents is pinned:
    // the heading says so meanwhile (in place, so nothing moves under the finger).
    val pinnedCount = if (found == null) all.count { it.pinned } else -1
    LazyColumn(modifier, state = listState) {
        fun recents() = item(key = ChatOrder.RECENTS) {
            val pinning = dragged != null && pinnedCount == 0
            Text(
                if (pinning) "Drop here to pin" else "Recents",
                style = MaterialTheme.typography.labelMedium,
                color = if (pinning && drop?.first == true) colors.primary else colors.outline,
                modifier = Modifier.fillMaxWidth().padding(start = 28.dp, top = 12.dp, bottom = 6.dp),
            )
        }
        if (pinnedCount > 0) {
            item(key = ChatOrder.PINNED) {
                Text("Pinned", style = MaterialTheme.typography.labelMedium, color = colors.outline, modifier = Modifier.fillMaxWidth().padding(start = 28.dp, top = 12.dp, bottom = 6.dp))
            }
        }
        shown.forEachIndexed { i, chat ->
            if (i == pinnedCount) recents()
            item(key = chat.id) {
                var menu by remember { mutableStateOf(false) }
                val moving = chat.id == dragged
                // the line where the dragged chat would land: above the chat it goes before, or below its group's last
                val d = drop
                val above = d != null && d.second == chat.id
                val below = d != null && d.second == null && all.lastOrNull { it.pinned == d.first && it.id != dragged }?.id == chat.id
                Box(
                    Modifier
                        .zIndex(if (moving) 1f else 0f)
                        .graphicsLayer { translationY = if (moving) dragY else 0f }
                        .padding(horizontal = 12.dp),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                when {
                                    moving -> colors.surfaceContainerHighest.copy(alpha = 0.95f)
                                    chat.id == current -> colors.surfaceContainerHighest
                                    else -> Color.Transparent
                                },
                            )
                            .pointerInput(chat.id) { detectTapGestures(onTap = { onOpen(chat.id) }) }
                            .pointerInput(chat.id, found == null) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                        // search results aren't the list's order: held, they only open the menu
                                        if (found == null) dragged = chat.id
                                        dragY = 0f
                                        drop = null
                                    },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        dragY += amount.y
                                        aim()
                                    },
                                    onDragEnd = {
                                        val to = drop
                                        // held without moving: the chat's menu
                                        if (kotlin.math.abs(dragY) < 12f) menu = true
                                        else if (to != null) History.move(chat.id, to.first, to.second)
                                        endDrag()
                                    },
                                    onDragCancel = ::endDrag,
                                )
                            }
                            .semantics {
                                onClick("Open") { onOpen(chat.id); true }
                                onLongClick("Rename, pin, export or delete") { menu = true; true }
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(chat.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        if (Live.find(chat.id)?.busy == true) {
                            androidx.compose.material3.CircularProgressIndicator(Modifier.padding(start = 8.dp).size(14.dp).semantics { contentDescription = "Answering" }, strokeWidth = 2.dp, color = colors.primary)
                        }
                        else if (Background.list.any { it.chat == chat.id }) {
                            val ready = Background.ended(chat.id).isNotEmpty()
                            Text(if (ready) "Result ready" else "Working", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelSmall, color = if (ready) colors.primary else colors.outline)
                        }
                        if (chat.pinned && found != null) Ic(R.drawable.ic_pin, "Pinned", Modifier.padding(start = 8.dp).size(16.dp), colors.outline)
                    }
                    if (above) HorizontalDivider(Modifier.align(Alignment.TopCenter), thickness = 2.dp, color = colors.primary)
                    if (below) HorizontalDivider(Modifier.align(Alignment.BottomCenter), thickness = 2.dp, color = colors.primary)
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            leadingIcon = { Ic(R.drawable.ic_edit, null) },
                            onClick = { menu = false; renaming = chat },
                        )
                        DropdownMenuItem(
                            text = { Text(if (chat.pinned) "Unpin" else "Pin") },
                            leadingIcon = { Ic(R.drawable.ic_pin, null) },
                            // Pin: the end of Pinned; Unpin: the top of the rest
                            onClick = { menu = false; History.move(chat.id, !chat.pinned, if (chat.pinned) History.chats.firstOrNull { !it.pinned }?.id else null) },
                        )
                        DropdownMenuItem(
                            text = { Text("Export") },
                            leadingIcon = { Ic(R.drawable.ic_share, null) },
                            onClick = { menu = false; onExport(chat.id) },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete") },
                            leadingIcon = { Ic(R.drawable.ic_delete, null) },
                            onClick = { menu = false; onDelete(chat.id) },
                        )
                    }
                }
            }
        }
        // all pinned: Recents still takes a chat dropped out of Pinned
        if (shown.isNotEmpty() && pinnedCount == shown.size) recents()
    }
}

/** A setting for the model of one use: [picked], or [none] (null). */
@Composable
fun UseModel(title: String, about: String, picked: ModelRef?, none: String, models: List<Model>, pick: (ModelRef?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val listed = picked?.let { r -> models.firstOrNull { it.id == r.model && it.server == r.server } }
    Box {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { open = true; Models.load() }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    when {
                        picked == null -> none
                        listed != null -> "${listed.id} · ${listed.where}"
                        else -> "${picked.model} (not listed now)"
                    },
                )
                Text(about, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            }
            Ic(R.drawable.ic_expand, "Change it", tint = MaterialTheme.colorScheme.outline)
        }
        ModelMenu(open, models, listed, none, noneIs = picked == null, pick = { m -> pick(m?.let { ModelRef(it.server, it.id) }) }) { open = false }
    }
}

/** Asks for a chat's new name, the old one selected; an empty name changes nothing. */
@Composable
private fun RenameDialog(old: String, close: () -> Unit, rename: (String) -> Unit) {
    var name by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(old, androidx.compose.ui.text.TextRange(0, old.length))) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun done() {
        if (name.text.isNotBlank()) rename(name.text)
        close()
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Rename the chat") },
        text = {
            OutlinedTextField(
                name, { name = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { done() }),
            )
        },
        confirmButton = { TextButton(onClick = ::done, enabled = name.text.isNotBlank()) { Text("Rename") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SettingsScreen(vm: ChatModel, openTools: () -> Unit, close: () -> Unit) {
    val s by Prefs.state.collectAsState()
    val context = LocalContext.current
    // The form under the servers: adds one, or changes the one at [editing] (its address).
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var url by rememberSaveable { mutableStateOf("") }
    var key by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var serverError by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<Server?>(null) }
    var lang by rememberSaveable { mutableStateOf(s.translateTo) }
    var langElse by rememberSaveable { mutableStateOf(s.translateElse) }
    val roles = context.getSystemService(RoleManager::class.java)
    var isAssistant by remember { mutableStateOf(roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)) }
    LaunchedEffect(Unit) { isAssistant = roles.isRoleHeld(RoleManager.ROLE_ASSISTANT) }
    fun save() = Prefs.update { it.copy(translateTo = lang.trim().ifEmpty { "English" }, translateElse = langElse.trim()) }

    // Setting up by scanning QR codes (llamatop shows two, under Settings → Gateway → Show QR codes): one for
    // the address, one for the key. A code starting with http(s):// is the address, anything else the key.
    var scanning by remember { mutableStateOf(false) }
    var scannedUrl by rememberSaveable { mutableStateOf(false) }
    var scannedKey by rememberSaveable { mutableStateOf(false) }
    var scanNote by rememberSaveable { mutableStateOf<String?>(null) }
    var cameraDenied by remember { mutableStateOf(false) }
    fun clearForm() {
        editing = null
        url = ""
        key = ""
        name = ""
        scannedUrl = false
        scannedKey = false
        scanNote = null
        serverError = null
    }
    /** Saves the form's server (the form stays on it), and lists the models again; false if it can't. */
    fun saveServer(): Boolean {
        val address = url.trim().trimEnd('/')
        if (address.isBlank()) return false
        if (!Regex("(?i)^https?://[^/\\s]").containsMatchIn(address)) {
            serverError = "The address starts with http:// or https://, like $EXAMPLE_URL"
            return false
        }
        serverError = Prefs.saveServer(Server(name, address, key.trim()), was = editing)
        if (serverError != null) return false
        editing = address
        url = address
        Models.load()
        return true
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraDenied = !granted
        scanning = granted
    }
    fun scan() {
        cameraDenied = false
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scanning = true
        else camera.launch(Manifest.permission.CAMERA)
    }
    fun scanned(value: String) {
        scanning = false
        val isUrl = value.startsWith("http://", ignoreCase = true) || value.startsWith("https://", ignoreCase = true)
        if (isUrl) {
            url = value
            scannedUrl = true
        } else {
            key = value
            scannedKey = true
        }
        // Saved at once (a key scanned first waits for its address); a key scanned next goes to the same server.
        saveServer()
        scanNote = if (isUrl) "Address filled from the QR code." else "API key filled from the QR code."
    }
    // Choosing a provider to add (""), or changing the one at this address.
    var provider by rememberSaveable { mutableStateOf<String?>(null) }
    var licenses by rememberSaveable { mutableStateOf(false) }
    if (licenses) {
        LicensesScreen { licenses = false }
        return
    }
    provider?.let { at ->
        ProvidersScreen(s.servers.firstOrNull { it.baseUrl == at }) { provider = null }
        return
    }
    BackHandler(scanning) { scanning = false }
    if (scanning) {
        QrScanner(
            hint = "Point at a QR code with the address or the key (llamatop: Settings → Gateway → Show QR codes)",
            onResult = ::scanned,
            onClose = { scanning = false },
        )
        return
    }
    removing?.let { server ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${server.name}?") },
            text = { Text((if (Providers.idOf(server.baseUrl) != null) "" else "${server.baseUrl}\n") + "Its models leave the list" + if (server.apiKey.isNotBlank() || server.settings.isNotEmpty()) ", and its key is forgotten." else ".") },
            confirmButton = {
                TextButton(onClick = {
                    Prefs.removeServer(server.baseUrl)
                    if (editing == server.baseUrl) clearForm()
                    removing = null
                    Models.load()
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                // an address typed and not saved yet is saved on the way out
                navigationIcon = { IconButton(onClick = { saveServer(); save(); close() }) { Ic(R.drawable.ic_back, "Back") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Servers", style = MaterialTheme.typography.titleMedium)
            if (s.servers.isEmpty()) {
                TryFree(done = close)
                Text(
                    "Or use your own: an AI provider you have a key for, or any OpenAI-compatible server: llamatop's gateway, acp-chat's gateway (Claude, Codex, opencode), " +
                        "llama-server, Ollama or vLLM. For a server, enter its address and key, or scan them from QR codes.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Text(
                    "Their models are all in one list, each with where it runs.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            s.servers.forEach { server ->
                val count = Models.chat.count { it.server == server.baseUrl }
                val error = Models.errors[server.baseUrl]
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(server.name, style = MaterialTheme.typography.bodyLarge)
                        Text(if (Providers.unkeyed(server)) "Its key is missing" else if (Providers.keyless(server)) "No key: free models only" else if (Providers.idOf(server.baseUrl) != null) "AI provider" else server.baseUrl, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        when {
                            error != null -> Text(error, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                            count > 0 -> Text("$count model${if (count == 1) "" else "s"}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    TextButton(onClick = {
                        if (Providers.idOf(server.baseUrl) != null) {
                            provider = server.baseUrl
                            return@TextButton
                        }
                        clearForm()
                        editing = server.baseUrl
                        url = server.baseUrl
                        key = server.apiKey
                        name = server.name
                    }) { Text("Change") }
                    TextButton(onClick = { removing = server }) { Text("Remove") }
                }
                if (Providers.idOf(server.baseUrl) != null) return@forEach // always cloud: nothing to say
                // Whether its models run at home: worked out when nothing was said, and the user has the last word.
                val listed = Models.list.firstOrNull { it.server == server.baseUrl && it.isChat }
                val local = Local.of(server, listed?.id.orEmpty(), listed)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Ic(if (local) R.drawable.ic_home else R.drawable.ic_cloud, null, Modifier.padding(end = 8.dp).size(18.dp), if (local) homeColor else MaterialTheme.colorScheme.outline)
                    Column(Modifier.weight(1f)) {
                        Text("Local", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            when {
                                server.local == true -> "You said its models run on your own computer."
                                server.local == false -> "You said its models run in the cloud."
                                local -> "Its models run on your own computer (it's ${listed?.owner?.ifBlank { null } ?: server.owner}, on your network)."
                                (listed?.owner ?: server.owner) == "acp-chat" -> "acp-chat hands what you say to its agents' providers."
                                else -> "Counted as cloud. Turn it on if its models run on your own computer."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline,
                        )
                    }
                    Switch(checked = local, onCheckedChange = { Prefs.setLocal(server.baseUrl, it) }, modifier = Modifier.semantics { contentDescription = "${server.name} is local" })
                }
            }
            OutlinedButton(onClick = { provider = "" }) { Text("Add an AI provider") }
            Text(
                if (editing != null) "Change ${s.servers.firstOrNull { it.baseUrl == editing }?.name ?: "the server"}" else "Add a server",
                style = MaterialTheme.typography.titleSmall,
            )
            OutlinedTextField(
                url, { url = it }, Modifier.fillMaxWidth(), label = { Text("Address") }, singleLine = true,
                placeholder = { Text(EXAMPLE_URL) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            OutlinedTextField(
                key, { key = it }, Modifier.fillMaxWidth(), label = { Text("API key") }, singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = { TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") } },
                supportingText = { Text("Leave it empty if the server needs none") },
            )
            OutlinedTextField(
                name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true,
                placeholder = { Text(if (url.isNotBlank()) serverName(url) else "pc") },
                supportingText = { Text("Shown after its models: “Qwen4-35B-A3B · pc”. Empty: the host's name") },
            )
            OutlinedButton(onClick = ::scan) { Text("Scan QR code") }
            scanNote?.let { note ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(note, Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
                    when {
                        scannedUrl && !scannedKey -> TextButton(onClick = ::scan) { Text("Scan the key") }
                        scannedKey && !scannedUrl -> TextButton(onClick = ::scan) { Text("Scan the address") }
                    }
                }
            }
            if (cameraDenied) Text("Scanning needs the camera: allow it in the app's settings, or type the values.", color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { if (saveServer()) clearForm() }) { Text(if (editing != null) "Save" else "Add and connect") }
                if (editing != null || url.isNotBlank()) TextButton(onClick = ::clearForm) { Text(if (editing != null) "Done" else "Clear") }
                if (Models.loading) Text("Connecting…")
            }
            serverError?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            if (Models.chat.isNotEmpty()) {
                HorizontalDivider()
                Text("Model", style = MaterialTheme.typography.titleMedium)
                Text(
                    "For new chats and what else asks a model: each chat keeps the one it was used with. A run that isn't running starts when picked; the first answer then waits while it loads.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
                // the one in use, opening the chat's own picker: the list of every server's models grows too long here
                val picked = Models.picked(s)
                var picking by remember { mutableStateOf(false) }
                Box {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { picking = true; Models.load() }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(picked?.let { "${it.id} · ${it.where}" } ?: "None picked")
                            if (picked != null) Text(
                                (if (picked.ready) "running" else "not running") + if (picked.context > 0) " · ${picked.context / 1024}k context" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline,
                            )
                        }
                        Ic(R.drawable.ic_expand, "Change model", tint = MaterialTheme.colorScheme.outline)
                    }
                    ModelMenu(picking) { picking = false }
                }
                UseModel(
                    "Model for pages", "What your artifacts ask (llamachat.ask), when they don't ask for a local one.",
                    s.pageModel, "Same as new chats", Models.chat,
                ) { r -> Prefs.update { it.copy(pageModel = r) } }
                UseModel(
                    "Local model", "What answers when only a local model may: a page, an agent or a scheduled task set to it. Automatic: the chat's when it's local, else the one you used last.",
                    s.onlyLocal, "Automatic", Models.chat.filter(Local::of),
                ) { r -> Prefs.update { it.copy(onlyLocal = r) } }
            }

            HorizontalDivider()
            Text("Instructions", style = MaterialTheme.typography.titleMedium)
            var instructions by rememberSaveable { mutableStateOf(s.instructions) }
            OutlinedTextField(
                instructions, { instructions = it; Prefs.update { p -> p.copy(instructions = it) } }, Modifier.fillMaxWidth(),
                label = { Text("Your instructions") }, minLines = 3, maxLines = 10,
                placeholder = { Text("e.g. I live in Tunis. Answer in Tunisian Arabic.") },
                supportingText = { Text("Put on top of the system prompt in chats, the assistant and scheduled tasks. ≈ ${estimateTokens(instructions)} tokens") },
            )
            var showSystem by rememberSaveable { mutableStateOf(false) }
            OutlinedButton(onClick = { showSystem = !showSystem }) { Text(if (showSystem) "Hide the system prompt" else "Show the system prompt") }
            if (showSystem) {
                val tools = remember { estimateTokens(Tools.definitions(agent = true, newChat = true, local = true).toString()) }
                OutlinedTextField(
                    // The source's line breaks joined, its paragraphs kept: the model gets the same text.
                    Task.Chat.system.replace(Regex("(?<!\n)\n(?!\n)"), " ") + if (Local.picked(s)?.let(Local::of) == true) "\n\n" + Local.PRIVATE + Local.OUTSIDE else "", {}, Modifier.fillMaxWidth(), readOnly = true,
                    label = { Text("System prompt (read only)") }, textStyle = MaterialTheme.typography.bodySmall,
                    supportingText = { Text("≈ ${estimateTokens(Task.Chat.system)} tokens, and ≈ $tools for the tools' descriptions sent with it") },
                )
            }

            HorizontalDivider()
            Text("Tools", style = MaterialTheme.typography.titleMedium)
            Text(
                "What the model can do on your phone: ${ToolList.summary(s)}. Turn tools off, or keep some for local or cloud models.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedButton(onClick = { saveServer(); save(); openTools() }) { Text("Choose tools") }

            HorizontalDivider()
            Text("Long chats", style = MaterialTheme.typography.titleMedium)
            Text(
                "Compacting puts a summary in place of a chat's older messages, for the model. You can still read them, and undo it. " +
                    "A chat is always compacted when it no longer fits in the model's context. It can also be done earlier, after an answer, once the chat takes:",
                style = MaterialTheme.typography.bodyMedium,
            )
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                COMPACT_AT.forEach { p ->
                    FilterChip(s.compactAt == p, { Prefs.update { it.copy(compactAt = p) } }, label = { Text(if (p == 0) "Only when full" else "$p%") })
                }
            }

            HorizontalDivider()
            Text("Text tasks", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                lang, { lang = it; save() }, Modifier.fillMaxWidth(), label = { Text("Translate into") }, singleLine = true,
            )
            OutlinedTextField(
                langElse, { langElse = it; save() }, Modifier.fillMaxWidth(), label = { Text("Text already in it goes into") }, singleLine = true,
                placeholder = { Text("e.g. French (empty: leave it as it is)") },
            )

            HorizontalDivider()
            Text("Assistant", style = MaterialTheme.typography.titleMedium)
            Text(
                if (isAssistant) {
                    "Llama Chat is your assistant: long-press home (or the power button, depending on the phone) to ask about what's on screen."
                } else {
                    "Make Llama Chat the default digital assistant app to open it with a long-press, with what's on screen as context. " +
                        "Turn on “Use text from screen” and “Use screenshot” there too."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedButton(onClick = {
                try {
                    context.startActivity(Intent(AndroidSettings.ACTION_VOICE_INPUT_SETTINGS))
                } catch (_: ActivityNotFoundException) {
                    context.startActivity(Intent(AndroidSettings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                }
            }) { Text(if (isAssistant) "Assistant settings" else "Choose the assistant app") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Listen as soon as it opens", Modifier.weight(1f))
                Switch(checked = s.listenOnAssist, onCheckedChange = { v -> Prefs.update { it.copy(listenOnAssist = v) } })
            }

            HorizontalDivider()
            Text("Voice", style = MaterialTheme.typography.titleMedium)
            listOf(
                "pc" to ("On the server" to (Models.transcriber?.let { "${it.id}: your voice goes only to your server" }
                    ?: if (Models.loaded) "The server lists no speech model (llamatop has one)" else "The server's speech model")),
                "phone" to ("The phone's recognizer" to "Google's (or your phone maker's), live as you speak"),
            ).forEach { (key, label) ->
                Row(
                    Modifier.fillMaxWidth().clickable { Prefs.update { it.copy(voice = key) } },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = s.voice == key, onClick = { Prefs.update { it.copy(voice = key) } })
                    Column {
                        Text(label.first)
                        Text(label.second, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
            run {
                var langSheet by remember { mutableStateOf(false) }
                OutlinedButton(onClick = { langSheet = true }) { Text("Language: " + languageName(s.dictationLanguage, s.voice)) }
                if (langSheet) LanguageSheet { langSheet = false }
                Text(
                    (if (s.voice == "pc") "Detecting works well for English; for short clips in other languages, pick yours. " else "") +
                        "Long-press the mic to change it from a chat.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }

            HorizontalDivider()
            Text("Reading aloud", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Read answers aloud")
                    Text(
                        "As they're written, in the chat that's open. The speaker button under an answer reads that one.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
                Switch(checked = s.speakAnswers, onCheckedChange = { v -> Prefs.update { it.copy(speakAnswers = v) } })
            }
            listOf(
                "phone" to ("The phone's voice" to "The one chosen in Android's settings"),
                "server" to ("A voice on your computer" to (Models.speaker?.let { "${it.id}: answers go only to your server. The phone's voice reads what it can't" }
                    ?: if (Models.loaded) "Your servers list no voice model (llamatop can run one): the phone's voice reads" else "Your server's voice model")),
            ).forEach { (key, label) ->
                Row(
                    Modifier.fillMaxWidth().clickable { Prefs.update { it.copy(speakWith = key) } },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = s.speakWith == key, onClick = { Prefs.update { it.copy(speakWith = key) } })
                    Column {
                        Text(label.first)
                        Text(label.second, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }

            HorizontalDivider()
            Text("Web search", style = MaterialTheme.typography.titleMedium)
            var searx by rememberSaveable { mutableStateOf(s.searxng) }
            OutlinedTextField(
                searx, { searx = it; Prefs.update { p -> p.copy(searxng = it.trim()) } }, Modifier.fillMaxWidth(),
                label = { Text("SearXNG address (optional)") }, singleLine = true,
                placeholder = { Text("https://searx.example.org") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                supportingText = { Text("Empty: DuckDuckGo, or Bing when it gives nothing. Your own SearXNG needs “json” in its search formats.") },
            )

            HorizontalDivider()
            Text("Email", style = MaterialTheme.typography.titleMedium)
            MailSettings()

            HorizontalDivider()
            Text("Backup", style = MaterialTheme.typography.titleMedium)
            BackupSettings()

            HorizontalDivider()
            Text("Advanced", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("“Allow all” on notifications")
                    Text(
                        "When a Termux command waits for your OK, its notification can also let that chat run all its next commands without asking. Off: only the chat itself offers it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
                Switch(
                    checked = s.allowAllNotified, onCheckedChange = { v -> Prefs.update { it.copy(allowAllNotified = v) } },
                    modifier = Modifier.semantics { contentDescription = "Allow all on notifications" },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Gallery updates")
                    Text(
                        "Looks once a day, and tells you when an artifact or a skill you got from the gallery has a newer version. Nothing updates by itself.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
                Switch(
                    checked = s.galleryUpdates, onCheckedChange = { v -> Prefs.update { it.copy(galleryUpdates = v) }; GalleryUpdates.changed() },
                    modifier = Modifier.semantics { contentDescription = "Gallery updates" },
                )
            }

            HorizontalDivider()
            Text("About", style = MaterialTheme.typography.titleMedium)
            Text("Llama Chat ${BuildConfig.VERSION_NAME} · GPL-3.0-or-later", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL))) }) { Text("Source code") }
                OutlinedButton(onClick = { Browser.show(Gallery.SITE) }) { Text("Artifacts gallery") }
            }
            TextButton(onClick = { licenses = true }) { Text("Licenses of the code it includes") }
            Spacer(Modifier.height(24.dp))
        }
    }
}
