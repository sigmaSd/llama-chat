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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch

class ChatModel : ViewModel() {
    var conversation by mutableStateOf(Conversation(Task.Chat))
    var models by mutableStateOf<List<Model>>(emptyList())
    var modelsError by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)

    fun loadModels() {
        loading = true
        modelsError = null
        viewModelScope.launch {
            try {
                models = Gateway.models()
                if (Prefs.current.model.isBlank() || models.none { it.id == Prefs.current.model }) {
                    (models.firstOrNull { it.ready } ?: models.firstOrNull())?.let { m -> Prefs.update { it.copy(model = m.id) } }
                }
            } catch (e: Exception) {
                modelsError = e.message ?: e.toString()
            } finally {
                loading = false
            }
        }
    }

    fun take(c: Conversation) {
        conversation.close()
        conversation = c
    }

    fun newChat() = take(Conversation(Task.Chat))

    override fun onCleared() = conversation.close()
}

class MainActivity : ComponentActivity() {
    private val vm: ChatModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        takeHandoff()
        vm.loadModels()
        setContent { AppTheme { Main(vm) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeHandoff()
    }

    private fun takeHandoff() {
        Handoff.conversation?.let {
            Handoff.conversation = null
            vm.take(it)
        }
    }
}

@Composable
private fun Main(vm: ChatModel) {
    var settings by rememberSaveable { mutableStateOf(Prefs.current.apiKey.isBlank()) }
    BackHandler(settings) { settings = false }
    if (settings) SettingsScreen(vm) { settings = false } else ChatScreen(vm) { settings = true }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatScreen(vm: ChatModel, openSettings: () -> Unit) {
    val c = vm.conversation
    val s by Prefs.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    val images = remember { mutableStateListOf<String>() }
    var attachError by remember { mutableStateOf<String?>(null) }
    val voice = rememberVoice()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris ->
        scope.launch {
            for (u in uris) {
                try {
                    images += Attach.image(context, u)
                } catch (e: Exception) {
                    attachError = e.message
                }
            }
        }
    }
    // A photo from the phone's camera app, written to our cache and read back like a picked image.
    var photo by rememberSaveable { mutableStateOf<Uri?>(null) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = photo ?: return@rememberLauncherForActivityResult
        photo = null
        scope.launch {
            try {
                if (ok) images += Attach.image(context, uri)
            } catch (e: Exception) {
                attachError = e.message
            } finally {
                context.contentResolver.delete(uri, null, null)
            }
        }
    }
    fun openCamera() {
        val dir = File(context.cacheDir, "photos").apply { mkdirs() }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", File(dir, "photo-${System.currentTimeMillis()}.jpg"))
        photo = uri
        try {
            takePhoto.launch(uri)
        } catch (_: ActivityNotFoundException) {
            attachError = "No camera app"
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openCamera() else attachError = "Taking photos needs the camera permission"
    }
    fun send() {
        if (text.isBlank() && images.isEmpty()) return
        c.send(Msg(Role.User, text.trim(), images.toList()))
        text = ""
        images.clear()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { ModelPicker(vm, s.model) },
                actions = {
                    FilterChip(selected = c.thinking, onClick = { c.thinking = !c.thinking }, label = { Text("Think") })
                    IconButton(onClick = { vm.newChat() }) { Ic(R.drawable.ic_add, "New chat") }
                    IconButton(onClick = openSettings) { Ic(R.drawable.ic_settings, "Settings") }
                },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding()) {
            if (c.messages.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "Ask anything.\n\nIn any app, select text for Rewrite, Translate or Explain; share text, " +
                            "links, images and PDFs to Llama Chat; or make it your assistant (Settings) and " +
                            "long-press to ask about what's on screen.",
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            } else {
                if (c.task != Task.Chat) {
                    Text(
                        "Continued from ${c.task.title}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    reverseLayout = true,
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val list = c.messages.toList()
                    items(list.asReversed()) { m -> MessageView(m, c.busy && m === list.last()) }
                }
            }
            if (images.isNotEmpty() || attachError != null) {
                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    images.toList().forEach { url ->
                        Box(Modifier.padding(end = 6.dp).clickable { images.remove(url) }) {
                            Thumbnail(url, 64.dp)
                            Text(
                                "✕",
                                Modifier.align(Alignment.TopEnd).background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f), CircleShape).padding(horizontal = 6.dp),
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    attachError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
            InputBar(
                text = text,
                onText = { text = it },
                busy = c.busy,
                onSend = ::send,
                onStop = c::stop,
                voice = voice,
                modifier = Modifier.padding(8.dp).navigationBarsPadding(),
                canSendEmpty = images.isNotEmpty(),
                leading = {
                    IconButton(onClick = {
                        attachError = null
                        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera()
                        else cameraPermission.launch(Manifest.permission.CAMERA)
                    }) { Ic(R.drawable.ic_camera, "Take a photo") }
                    IconButton(onClick = {
                        attachError = null
                        pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }) { Ic(R.drawable.ic_image, "Add images") }
                },
            )
        }
    }
}

@Composable
private fun ModelPicker(vm: ChatModel, current: String) {
    var open by remember { mutableStateOf(false) }
    Box {
        Column(Modifier.clickable { open = true; vm.loadModels() }) {
            Text(current.ifBlank { "Pick a model" }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            val m = vm.models.firstOrNull { it.id == current }
            Text(
                when {
                    vm.modelsError != null -> "can't reach llamatop"
                    m == null -> "llamatop"
                    m.ready -> "running"
                    else -> "starts on first message"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (vm.modelsError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline,
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            vm.modelsError?.let { DropdownMenuItem(text = { Text(it, color = MaterialTheme.colorScheme.error) }, onClick = { vm.loadModels() }) }
            vm.models.forEach { m ->
                DropdownMenuItem(
                    text = { Text((if (m.ready) "● " else "○ ") + m.id) },
                    onClick = {
                        Prefs.update { it.copy(model = m.id) }
                        open = false
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(vm: ChatModel, close: () -> Unit) {
    val s by Prefs.state.collectAsState()
    val context = LocalContext.current
    var url by rememberSaveable { mutableStateOf(s.baseUrl) }
    var key by rememberSaveable { mutableStateOf(s.apiKey) }
    var showKey by remember { mutableStateOf(false) }
    var lang by rememberSaveable { mutableStateOf(s.translateTo) }
    var langElse by rememberSaveable { mutableStateOf(s.translateElse) }
    val roles = context.getSystemService(RoleManager::class.java)
    var isAssistant by remember { mutableStateOf(roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)) }
    LaunchedEffect(Unit) { isAssistant = roles.isRoleHeld(RoleManager.ROLE_ASSISTANT) }
    fun save() = Prefs.update { it.copy(baseUrl = url.trim(), apiKey = key.trim(), translateTo = lang.trim().ifEmpty { "English" }, translateElse = langElse.trim()) }

    // Setting up by scanning llamatop's QR codes (Settings → Gateway → Show QR codes): one for the address,
    // one for the key. A code starting with http(s):// is the address, anything else the key.
    var scanning by remember { mutableStateOf(false) }
    var scannedUrl by rememberSaveable { mutableStateOf(false) }
    var scannedKey by rememberSaveable { mutableStateOf(false) }
    var scanNote by rememberSaveable { mutableStateOf<String?>(null) }
    var cameraDenied by remember { mutableStateOf(false) }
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
        save()
        scanNote = if (isUrl) "Address filled from the QR code." else "API key filled from the QR code."
        if (url.isNotBlank() && key.isNotBlank()) vm.loadModels()
    }
    BackHandler(scanning) { scanning = false }
    if (scanning) {
        QrScanner(
            hint = "Point at a QR code in llamatop → Settings → Gateway → Show QR codes",
            onResult = ::scanned,
            onClose = { scanning = false },
        )
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = { save(); close() }) { Ic(R.drawable.ic_back, "Back") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("llamatop gateway", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                url, { url = it }, Modifier.fillMaxWidth(), label = { Text("Address") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            OutlinedTextField(
                key, { key = it }, Modifier.fillMaxWidth(), label = { Text("API key") }, singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = { TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") } },
                supportingText = { Text("llamatop → Settings → Gateway, with “Reachable from your tailnet” on") },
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
                Button(onClick = { save(); vm.loadModels() }) { Text("Save and connect") }
                if (vm.loading) Text("Connecting…")
                else if (vm.modelsError == null && vm.models.isNotEmpty()) Text("Connected", color = MaterialTheme.colorScheme.primary)
            }
            vm.modelsError?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            if (vm.models.isNotEmpty()) {
                HorizontalDivider()
                Text("Model", style = MaterialTheme.typography.titleMedium)
                Text(
                    "A run that isn't running starts when picked; the first answer then waits while it loads.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
                vm.models.forEach { m ->
                    Row(
                        Modifier.fillMaxWidth().clickable { Prefs.update { it.copy(model = m.id) } },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = s.model == m.id, onClick = { Prefs.update { it.copy(model = m.id) } })
                        Column {
                            Text(m.id)
                            Text(
                                (if (m.ready) "running" else "not running") + if (m.context > 0) " · ${m.context / 1024}k context" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline,
                            )
                        }
                    }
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
            Spacer(Modifier.height(24.dp))
        }
    }
}
