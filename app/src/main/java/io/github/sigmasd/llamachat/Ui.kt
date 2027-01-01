package io.github.sigmasd.llamachat

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.currentStateAsState
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Warm neutrals and a clay accent, light and dark.
// Blue like the app's icon, on cool grays.
private val Dark = darkColorScheme(
    primary = Color(0xFF8EB8E8),
    onPrimary = Color(0xFF0B2540),
    background = Color(0xFF1B1D21),
    onBackground = Color(0xFFECEFF4),
    surface = Color(0xFF1B1D21),
    onSurface = Color(0xFFECEFF4),
    surfaceVariant = Color(0xFF262A30),
    onSurfaceVariant = Color(0xFFBCC3CD),
    surfaceContainerLowest = Color(0xFF15171A),
    surfaceContainerLow = Color(0xFF15171A),
    surfaceContainer = Color(0xFF262A30),
    surfaceContainerHigh = Color(0xFF2F343B),
    surfaceContainerHighest = Color(0xFF393F47),
    secondaryContainer = Color(0xFF111316),
    onSecondaryContainer = Color(0xFFECEFF4),
    outline = Color(0xFF8A929C),
    outlineVariant = Color(0xFF3A4048),
    error = Color(0xFFFF8A7A),
)
private val Light = lightColorScheme(
    primary = Color(0xFF285C96),
    onPrimary = Color.White,
    background = Color(0xFFF7F9FC),
    onBackground = Color(0xFF14171B),
    surface = Color(0xFFF7F9FC),
    onSurface = Color(0xFF14171B),
    surfaceVariant = Color(0xFFEBEFF5),
    onSurfaceVariant = Color(0xFF3B424B),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF1F4F9),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFEBEFF5),
    surfaceContainerHighest = Color(0xFFE1E6EE),
    secondaryContainer = Color(0xFFEBEFF5),
    onSecondaryContainer = Color(0xFF14171B),
    outline = Color(0xFF6E7681),
    outlineVariant = Color(0xFFDDE2EA),
    error = Color(0xFFB3261E),
)

/** What runs on the user's own computer: a yellow of its own, told from the cloud's grey at a glance. */
val homeColor: Color
    @Composable get() = if (isSystemInDarkTheme()) Color(0xFFFFCA28) else Color(0xFFC98200)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}

/** Answers read like prose: a serif face with room between lines. */
@Composable
fun answerStyle() = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Serif, fontSize = 16.5.sp, lineHeight = 26.sp)

@Composable
fun Ic(id: Int, description: String?, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Icon(painterResource(id), description, modifier, tint = tint)

/**
 * One message: the user's in a soft bubble on the right; the model's as plain prose, its thinking folded
 * above it, and copy / again under it.
 */
@Composable
fun MessageView(msg: Msg, busy: Boolean, markdown: Boolean = true, onRetry: (() -> Unit)? = null, onEdit: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    // A tool's result shows on its call's card, not on its own.
    if (msg.role == Role.Tool || msg.auto && msg.shown == null) return
    if (msg.auto) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Ic(R.drawable.ic_check, null, Modifier.size(16.dp), colors.outline)
            Text(msg.shown.orEmpty(), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium, color = colors.outline, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    if (msg.role == Role.User) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            if (msg.images.isNotEmpty()) {
                var big by remember { mutableStateOf<Int?>(null) }
                Row(Modifier.padding(bottom = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    msg.images.forEachIndexed { i, url -> Thumbnail(url, 112.dp) { big = i } }
                }
                big?.let { Pictures(msg.images, it) { big = null } }
            }
            val text = msg.shown ?: msg.content
            var more by remember(text) { mutableStateOf(false) }
            if (text.isNotEmpty()) {
                Box(
                    Modifier
                        .widthIn(max = 300.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(colors.secondaryContainer)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    SelectionContainer {
                        val style = inlineStyle()
                        Text(remember(text, style) { plainWithLinks(text, style) }, color = colors.onSecondaryContainer, style = MaterialTheme.typography.bodyLarge, maxLines = 14, overflow = TextOverflow.Ellipsis, onTextLayout = { more = it.hasVisualOverflow })
                    }
                }
            }
            if (more) Box(Modifier.padding(top = 6.dp)) { ShowAll("Your message") { listOf(Part("Your message", text)) } }
            if (onEdit != null) {
                Row {
                    if (text.isNotEmpty()) CopyButton(text)
                    IconButton(onClick = onEdit, Modifier.size(36.dp)) { Ic(R.drawable.ic_edit, "Edit", Modifier.size(18.dp), colors.outline) }
                }
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        if (msg.reasoning.isNotEmpty()) Reasoning(msg.reasoning, thinking = busy && msg.content.isEmpty())
        if (msg.content.isNotEmpty()) {
            ProvideTextStyle(answerStyle()) {
                SelectionContainer { if (markdown) Markdown(msg.content) else Text(msg.content) }
            }
        }
        if (msg.toolCalls.isNotEmpty()) {
            Column(Modifier.padding(top = if (msg.content.isNotEmpty()) 8.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                msg.toolCalls.forEach { ToolCard(it) }
            }
        } else if (busy && msg.error == null && (msg.status != null || msg.reasoning.isEmpty() || msg.content.isNotEmpty())) {
            // Still coming: a spinner under the answer, with what the model is doing when the server says (an
            // agent writing a long tool call says nothing else for minutes). Not under "Thinking…", which says it.
            Row(
                Modifier.padding(top = if (msg.content.isNotEmpty()) 6.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(Modifier.padding(vertical = 6.dp).size(18.dp), strokeWidth = 2.dp, color = colors.primary)
                msg.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.outline) }
            }
        }
        msg.error?.let {
            Text(
                it,
                color = colors.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(12.dp)).background(colors.error.copy(alpha = 0.08f)).padding(12.dp),
            )
        }
        if (!busy && msg.toolCalls.isEmpty() && (msg.content.isNotEmpty() || msg.error != null)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (msg.content.isNotEmpty()) {
                    CopyButton(msg.content)
                    SpeakButton(msg)
                }
                if (onRetry != null) {
                    IconButton(onClick = onRetry, Modifier.size(36.dp)) { Ic(R.drawable.ic_refresh, "Again", Modifier.size(18.dp), colors.outline) }
                }
                msg.stats?.let {
                    Text(
                        (if (it.perSecond > 0) String.format(Locale.ROOT, "%.0f t/s · ", it.perSecond) else "") + "${it.cached} cached",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.outline.copy(alpha = 0.8f),
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun Reasoning(text: String, thinking: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
            .clickable { open = !open }
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (thinking) "Thinking…" else "Thought process",
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Ic(R.drawable.ic_expand, if (open) "Fold" else "Unfold", Modifier.size(18.dp).rotate(if (open) 180f else 0f), colors.outline)
        }
        val shown = if (open) text.trim() else text.trim().lines().lastOrNull().orEmpty().takeIf { thinking }
        if (!shown.isNullOrEmpty()) {
            Text(
                shown,
                style = MaterialTheme.typography.bodySmall,
                color = colors.outline,
                maxLines = if (open) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/**
 * The message box: a rounded card with the text on top and a row of tools under it (attachments, model),
 * the microphone and the send button on the right.
 */
@Composable
fun Composer(
    text: String,
    onText: (String) -> Unit,
    busy: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    voice: Voice,
    modifier: Modifier = Modifier,
    placeholder: String = "Message",
    /** Send is allowed with no text (an image says enough). */
    canSendEmpty: Boolean = false,
    /** Not yet: something that goes with the message is still being read. */
    waits: Boolean = false,
    attachments: @Composable () -> Unit = {},
    /** A warning over the tools (the context is nearly full). */
    notice: String? = null,
    /** What the warning offers to do about it: to compact the chat. */
    onCompact: (() -> Unit)? = null,
    /** The server of the chat's model: whether it can't be reached. */
    server: String = Prefs.current.server,
    tools: @Composable RowScope.() -> Unit = {},
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) voice.start { onText(if (text.isBlank()) it else "$text $it") }
    }
    DisposableEffect(voice) { onDispose { voice.cancel() } }
    val tapMic = {
        if (voice.listening) voice.stop()
        else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            voice.start { onText(if (text.isBlank()) it else "$text $it") }
        } else mic.launch(Manifest.permission.RECORD_AUDIO)
    }
    // The assistant's long-press while this box's screen is in front taps its mic (AssistKey).
    val key = remember { Any() }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val watch = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) AssistKey.front = key
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP && AssistKey.front === key) AssistKey.front = null
        }
        lifecycle.addObserver(watch)
        onDispose {
            lifecycle.removeObserver(watch)
            if (AssistKey.front === key) AssistKey.front = null
        }
    }
    val tap by androidx.compose.runtime.rememberUpdatedState(tapMic)
    LaunchedEffect(key) { AssistKey.presses.collect { if (it === key) tap() } }
    // The box lets go of focus when the keyboard closes (back, leaving the app): Compose shows the keyboard
    // again for a focused field whenever the window comes back, so it popped up on return and moved the screen.
    val focusManager = LocalFocusManager.current
    val keyboardCtl = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    @OptIn(ExperimentalLayoutApi::class) val keyboard = WindowInsets.isImeVisible
    var hadKeyboard by remember { mutableStateOf(false) }
    LaunchedEffect(keyboard) {
        if (keyboard) hadKeyboard = true else if (hadKeyboard) { hadKeyboard = false; focusManager.clearFocus() }
    }
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(colors.surfaceContainer)
            .border(1.dp, colors.outlineVariant, RoundedCornerShape(24.dp))
            .padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 8.dp),
    ) {
        attachments()
        val speaking = (voice.listening || voice.transcribing) && voice.partial.isNotEmpty()
        val shown = if (speaking) (if (text.isBlank()) voice.partial else "$text ${voice.partial}") else text
        Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp)) {
            if (shown.isEmpty()) {
                Text(
                    when {
                        voice.transcribing -> "Writing it down…"
                        voice.listening -> "Listening…"
                        else -> placeholder
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.outline,
                )
            }
            // Text the app puts in the box (a skill picked after "/", a transcript) gets the cursor at its end.
            var field by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(shown, androidx.compose.ui.text.TextRange(shown.length))) }
            if (field.text != shown) field = androidx.compose.ui.text.input.TextFieldValue(shown, androidx.compose.ui.text.TextRange(shown.length))
            BasicTextField(
                value = field,
                onValueChange = {
                    // Not while words are coming in: what's typed over them would be said twice.
                    if (!speaking || it.text == shown) {
                        field = it
                        if (it.text != shown) onText(it.text)
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp),
                // The words that may still change, paler.
                visualTransformation = if (speaking && voice.guess > 0) VisualTransformation { t ->
                    val from = (t.length - voice.guess).coerceAtLeast(0)
                    TransformedText(buildAnnotatedString { append(t); addStyle(SpanStyle(color = colors.outline), from, t.length) }, OffsetMapping.Identity)
                } else VisualTransformation.None,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
            )
        }
        voice.error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp)) }
        notice?.let {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(it, Modifier.weight(1f), color = Color(0xFFE0A030), style = MaterialTheme.typography.labelSmall)
                if (onCompact != null) Pill("Compact", onClick = onCompact)
            }
        }
        if (Models.statusOf(server) == Models.Status.Unreachable) {
            Text(
                "${Models.error} · Tap to try again",
                color = colors.error,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { Models.load() }.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            // No scrolling: what's here fits, the model's name giving way first, so nothing hides past the edge.
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, content = tools)
            // The mic, when something can write speech down: the server's speech model, or the phone's own.
            val canListen = Prefs.current.voice == "phone" || !Models.loaded || Models.transcriber != null
            if (voice.transcribing) {
                CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp, color = colors.primary)
            } else if (canListen) {
                // A tap listens; a long-press changes the language it listens in (Settings' Language), shown on the mic.
                var langSheet by remember { mutableStateOf(false) }
                val language = Prefs.current.dictationLanguage
                @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(colors.primary.copy(alpha = if (voice.listening) 0.15f + 0.45f * voice.level else 0f))
                        .combinedClickable(
                            onClick = tapMic,
                            onLongClick = { if (!voice.listening) langSheet = true },
                            onLongClickLabel = "Change the language",
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Ic(
                        if (voice.listening) R.drawable.ic_stop else R.drawable.ic_mic,
                        if (voice.listening) "Stop listening" else "Speak" + if (language.isNotBlank()) " (${languageName(language, Prefs.current.voice)})" else "",
                        tint = if (voice.listening) colors.primary else colors.onSurfaceVariant,
                    )
                    if (language.isNotBlank() && !voice.listening) {
                        Text(
                            language.uppercase(),
                            Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 4.dp, bottom = 6.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.primary)
                                .padding(horizontal = 2.dp),
                            color = colors.onPrimary,
                            fontSize = 8.sp,
                            lineHeight = 9.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                if (langSheet) LanguageSheet { langSheet = false }
            }
            // While an answer is written, something typed is sent to wait for the model's next step; an empty box stops it.
            val stops = busy && text.isBlank() && !canSendEmpty
            val enabled = stops || !waits && (text.isNotBlank() || canSendEmpty)
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (enabled) colors.onBackground else colors.surfaceContainerHighest)
                    // sending puts the keyboard away, so the answer has the screen (the box lets go of focus with it)
                    .clickable(enabled = enabled, onClick = if (stops) onStop else ({ onSend(); keyboardCtl?.hide(); Unit })),
                contentAlignment = Alignment.Center,
            ) {
                Ic(
                    if (stops) R.drawable.ic_stop else R.drawable.ic_arrow_up,
                    if (stops) "Stop" else "Send",
                    Modifier.size(20.dp),
                    if (enabled) colors.background else colors.outline,
                )
            }
        }
    }
}

/**
 * Messages sent while the model was busy, over the message box: each waits for its next step, and can be
 * taken back to edit (a tap) or removed until then.
 */
@Composable
fun QueuedMessages(c: Conversation, onEdit: (Msg) -> Unit, modifier: Modifier = Modifier) {
    if (c.queued.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        c.queued.forEach { m ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainerHigh).clickable { onEdit(m) }
                    .padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(if (c.busy) "Waiting for the next step" else "Not sent", style = MaterialTheme.typography.labelSmall, color = colors.outline)
                    Text(m.shown ?: m.content, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                }
                IconButton(onClick = { onEdit(m) }) { Ic(R.drawable.ic_edit, "Edit", Modifier.size(18.dp), colors.outline) }
                IconButton(onClick = { c.unqueue(m) }) { Ic(R.drawable.ic_close, "Remove", Modifier.size(18.dp), colors.outline) }
            }
        }
    }
}

/**
 * What runs beside the chat, over the message box: each with how long it has run and a Stop, an agent's step that waits
 * for a tap, and what ended while the model couldn't go on by itself (it failed, or did so many times in a row).
 */
@Composable
fun BackgroundWork(c: Conversation, modifier: Modifier = Modifier) {
    val works = Background.list.filter { it.chat == c.id && (it.running || !c.busy) }
    if (works.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000)
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        works.forEach { w ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainerHigh).padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        val name = when (w.kind) { Work.Kind.Agent -> "Agent"; Work.Kind.Termux -> "Termux"; Work.Kind.Page -> "Page test" }
                        Text(
                            if (w.running) "$name in the background · ${Work.span((now - w.at).coerceAtLeast(0))}" else "$name: done, not read yet",
                            style = MaterialTheme.typography.labelSmall, color = colors.outline,
                        )
                        Text(w.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (w.running) Pill("Stop") { Background.stop(w) } else if (!c.held) Pill("Go on", filled = true) { c.takeWork(asked = true) }
                }
                w.agent?.messages?.flatMap { it.toolCalls }?.filter { it.state == ToolCall.State.Confirm }?.forEach { Box(Modifier.padding(top = 6.dp)) { ToolCard(it) } }
            }
        }
    }
}

/** Reads [msg] aloud ([Aloud]), or stops. */
@Composable
private fun SpeakButton(msg: Msg) {
    val on = Aloud.reading === msg
    IconButton(onClick = { Aloud.toggle(msg) }, Modifier.size(36.dp)) {
        Ic(
            if (on) R.drawable.ic_stop else R.drawable.ic_volume,
            if (on) "Stop reading" else "Read aloud",
            Modifier.size(18.dp),
            if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        )
    }
}

/** Copies [text], with a tick for a moment so the tap shows (Android's own notice doesn't show everywhere). */
@Composable
fun CopyButton(text: String, label: String = "Copy") {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    IconButton(onClick = { clipboard.setText(AnnotatedString(text)); copied = true }, Modifier.size(36.dp)) {
        Ic(
            if (copied) R.drawable.ic_check else R.drawable.ic_copy,
            if (copied) "Copied" else label,
            Modifier.size(18.dp),
            if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        )
    }
}

/**
 * A chat follows only you: sending shows the end once (your message), then the answer grows below without
 * moving what you read, and this ↓ shows while there's more below; tapping it goes to the end.
 */
@Composable
fun FollowsYou(state: androidx.compose.foundation.lazy.LazyListState, count: Int, sent: Int, key: Any?) {
    // a chat opened, or a message sent: its end
    LaunchedEffect(key, sent) { if (count > 0) state.scrollToItem(count - 1, Int.MAX_VALUE) }
}

/** The ↓ over a chat's bottom while there's more below what's on screen; it says so when what's below waits for a tap ([asks]). */
@Composable
fun androidx.compose.foundation.layout.BoxScope.ToEnd(state: androidx.compose.foundation.lazy.LazyListState, count: Int, asks: Boolean = false) {
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    androidx.compose.animation.AnimatedVisibility(
        state.canScrollForward && count > 0,
        Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
        enter = androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.fadeOut(),
    ) {
        Row(
            Modifier
                .height(40.dp)
                .widthIn(min = 40.dp)
                .clip(CircleShape)
                .background(if (asks) colors.primary else colors.surfaceContainerHighest)
                .border(1.dp, if (asks) colors.primary else colors.outlineVariant, CircleShape)
                .clickable { scope.launch { state.animateScrollToItem(count - 1, Int.MAX_VALUE) } }
                .padding(horizontal = if (asks) 16.dp else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (asks) Text("Needs your OK", color = colors.onPrimary, style = MaterialTheme.typography.labelLarge)
            Ic(R.drawable.ic_arrow_up, "To the end", Modifier.size(20.dp).rotate(180f), if (asks) colors.onPrimary else colors.onSurface)
        }
    }
}

/**
 * A chat that a finger drags puts the keyboard away, and the box lets go of focus: you scroll back to read.
 * Only a drag counts: the chat following an answer as it's written leaves the keyboard open.
 */
@Composable
fun Modifier.dropsKeyboard(): Modifier {
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val drags = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (source == androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput && available.y != 0f) {
                    keyboard?.hide()
                    focus.clearFocus()
                }
                return androidx.compose.ui.geometry.Offset.Zero
            }
        }
    }
    return nestedScroll(drags)
}

/** A rounded button: filled (dark on light, light on dark) for the main action, outlined for the rest. */
@Composable
fun Pill(label: String, filled: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = when {
            !enabled -> colors.outline
            filled -> colors.background
            else -> colors.onSurface
        },
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .then(if (filled) Modifier.background(colors.onBackground) else Modifier.border(1.dp, colors.outlineVariant, RoundedCornerShape(20.dp)))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

/** The voice language, picked from pills in each language's own name; it is Settings' Language. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LanguageSheet(close: () -> Unit) {
    val current = Prefs.current.dictationLanguage
    val phone = Prefs.current.voice == "phone"
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text("Voice language", style = MaterialTheme.typography.titleMedium)
            Text(
                "What the mic listens for, until you change it again.",
                Modifier.padding(top = 2.dp, bottom = 14.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (listOf("") + DICTATION_LANGUAGES).forEach { code ->
                    val label = if (code.isBlank()) (if (phone) "Phone's language" else "Detect it")
                        else java.util.Locale(code).let { it.getDisplayLanguage(it) }.replaceFirstChar { it.titlecase() }
                    Pill(label, filled = code == current) {
                        Prefs.update { it.copy(dictationLanguage = code) }
                        close()
                    }
                }
            }
        }
    }
}

/**
 * A tool the model called: what it does and how it went; phone actions wait here for the user's tap
 * (asking for a permission first when it needs one: contacts for a name, the location).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolCard(call: ToolCall) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var all by remember { mutableStateOf(false) }
    fun yes() {
        if (all) call.session?.free = true
        call.confirm(context)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok || Tools.permission(call)?.second == false) yes() else call.decline()
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, colors.outlineVariant, RoundedCornerShape(14.dp))
            .clickable(enabled = call.result.isNotEmpty()) { open = !open }
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (call.state) {
                ToolCall.State.Streaming, ToolCall.State.Running ->
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.primary)
                ToolCall.State.Waiting -> Box(Modifier.size(16.dp).border(2.dp, colors.outlineVariant, CircleShape))
                ToolCall.State.Done -> Ic(R.drawable.ic_check, "Done", Modifier.size(18.dp), colors.primary)
                ToolCall.State.Confirm -> Ic(R.drawable.ic_expand, null, Modifier.size(18.dp).rotate(-90f), colors.primary)
                ToolCall.State.Declined, ToolCall.State.Failed -> Ic(R.drawable.ic_close, "Not done", Modifier.size(18.dp), colors.outline)
            }
            Text(
                Tools.describe(call),
                Modifier.padding(start = 10.dp).weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = if (call.state == ToolCall.State.Declined) colors.outline else colors.onSurface,
                // A card waiting for a tap shows all of what it would do (and why it asks).
                maxLines = if (open || call.state == ToolCall.State.Confirm) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (call.state == ToolCall.State.Confirm) {
            call.skill?.let { Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { SkillFiles(it) } }
            val go = { every: Boolean ->
                all = every
                val p = Tools.permission(call)
                if (p != null) ask.launch(p.first) else yes()
            }
            androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(Tools.verb(call), filled = true) { go(false) }
                call.session?.let { Pill(if (it.agent) "Run all for this agent" else "Run all in this chat") { go(true) } }
                Pill("Cancel") { call.decline() }
            }
        }
        // The user may see before the model that what it waits for is done.
        if (call.name in Tools.pausing && Tools.pause(call.args) > 0 && call.state == ToolCall.State.Running) {
            Row(Modifier.padding(start = 28.dp, top = 8.dp)) { Pill(if (call.skipped) "Skipping…" else "Skip the ${Tools.pause(call.args)} s", enabled = !call.skipped) { call.skipped = true } }
        }
        // Reminders and tasks that Android may hold back: what's missing, with its settings screen, read again
        // when the user comes back from there (once it's fixed, the line goes).
        if (call.name in setOf("remind", "schedule_task") && call.state in setOf(ToolCall.State.Confirm, ToolCall.State.Done)) {
            var holds by remember { mutableStateOf(Tools.holds(call)) }
            androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
                holds = Tools.holds(call)
                onPauseOrDispose { }
            }
            holds.forEach { h ->
                Column(Modifier.padding(start = 28.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(h.user, style = MaterialTheme.typography.bodySmall, color = colors.outline)
                    Pill(h.button) { h.open(context) }
                }
            }
        }
        // Each step's button opens its own page (the browser may have moved on since); older chats kept none.
        if (call.images.isNotEmpty() || call.browser && (call.state == ToolCall.State.Done || call.state == ToolCall.State.Failed)) {
            var big by remember { mutableStateOf(false) }
            val page = call.page ?: Tools.page(call)
            Row(Modifier.padding(start = 28.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                call.images.firstOrNull()?.let { Thumbnail(it, 96.dp) { big = true } }
                when {
                    page != null -> Tools.shows(call).let { its -> Pill(if (its) "Open page" else "View page", filled = its) { Browser.show(page) } }
                    Browser.url.isNotBlank() -> Pill("View page") { Browser.shown = true }
                }
            }
            if (big) Pictures(call.images) { big = false }
        }
        // A saved artifact: open it, or put it on the home screen.
        if (call.name == "save_artifact" && call.state == ToolCall.State.Done) {
            val pin = rememberPin()
            Artifacts.forPage(call.args.optString("page"))?.let { art ->
                Row(Modifier.padding(start = 28.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ArtifactIcon(art, 36.dp)
                    Pill("Open", filled = true) { Artifacts.open(context, art) }
                    Pill("Add to home screen") { pin(art) }
                }
            }
        }
        if (call.name == "artifacts" && call.state == ToolCall.State.Done && call.args.optString("action") == "offer") Offers(remember(call.arguments) { Tools.offered(call.args) })
        // A skill used in this chat only: to keep it, if it's not among theirs.
        if (call.name == "artifacts" && call.state == ToolCall.State.Done && call.args.optString("action") == "use") {
            val name = call.args.optString("name").trim().removeSuffix("/").substringAfterLast('/').lowercase()
            val mine = remember(name, Files.list.toList()) { SkillGallery.installed(name)?.author != null }
            if (!mine && Gallery.isSlug(name)) Row(Modifier.padding(start = 28.dp, top = 8.dp)) { Pill("Add to my skills") { SkillGallery.open(name) } }
        }
        if (call.name == "publish_skill" && call.state == ToolCall.State.Done && call.args.optString("action") == "ready") {
            val skill = remember(call.arguments) { runCatching { SkillPublish.find(call.args.optString("skill")).name }.getOrNull()?.takeIf(SkillPublish::waiting) }
            if (skill != null) Row(Modifier.padding(start = 28.dp, top = 8.dp)) { Pill("Review and publish", filled = true) { SkillPublish.reviewing = skill } }
        }
        if (call.name == "publish_artifact" && call.state == ToolCall.State.Done) {
            val art = remember(call.arguments) { runCatching { Artifacts.find(call.args.optString("artifact")) }.getOrNull() }
            art?.takeIf { Publish.draft(it.id) != null }?.let { a ->
                Row(Modifier.padding(start = 28.dp, top = 8.dp)) { Pill("Review and publish", filled = true) { Publish.reviewing = a.id } }
            }
        }
        call.agent?.let { AgentSteps(it, call.state == ToolCall.State.Running) }
        if (call.state == ToolCall.State.Waiting) Text("Waiting", style = MaterialTheme.typography.labelSmall, color = colors.outline, modifier = Modifier.padding(start = 28.dp, top = 2.dp))
        if (call.state == ToolCall.State.Declined) Text("Not done", style = MaterialTheme.typography.labelSmall, color = colors.outline, modifier = Modifier.padding(start = 28.dp, top = 2.dp))
        if (open && call.result.isNotEmpty()) {
            // A preview: the whole of it, often long, opens over the screen.
            val lines = call.result.lines()
            val short = lines.take(6).joinToString("\n").let { if (it.length > 500) it.take(500) else it }
            Text(short + if (short.length < call.result.length) "\n…" else "", style = MaterialTheme.typography.bodySmall, color = colors.outline, modifier = Modifier.padding(start = 28.dp, top = 6.dp))
            Row(Modifier.padding(start = 28.dp, top = 8.dp)) {
                ShowAll(Tools.describe(call).lineSequence().first()) {
                    listOfNotNull(
                        given(call.arguments).takeIf { it.isNotBlank() }?.let { Part("What it was given", it, mono = true) },
                        Part("What came back", call.result, mono = true),
                    )
                }
            }
        } else if (call.state == ToolCall.State.Failed) {
            Text(call.result, style = MaterialTheme.typography.bodySmall, color = colors.error, modifier = Modifier.padding(start = 28.dp, top = 4.dp))
        }
    }
}

/**
 * An agent's tool calls, under its card: the latest few while it works (and any waiting for a tap), all of
 * them on request once it's done.
 */
@Composable
private fun AgentSteps(agent: Conversation, running: Boolean) {
    val steps = agent.messages.flatMap { it.toolCalls }
    var all by remember { mutableStateOf(false) }
    if (steps.isEmpty()) return
    Column(Modifier.padding(start = 16.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val shown = when {
            all -> steps
            running -> steps.takeLast(3).let { last -> steps.filter { it.state == ToolCall.State.Confirm && it !in last } + last }
            else -> emptyList()
        }
        if (!running || steps.size > shown.size) {
            Pill(if (all) "Hide steps" else "${steps.size} steps") { all = !all }
        }
        shown.forEach { ToolCard(it) }
    }
}

/**
 * How much of the model's context the conversation fills, as a ring that fills up (like Claude's); a tap
 * shows the numbers. Hidden until the first answer, or when the server doesn't say the context size.
 */
@Composable
fun ContextRing(c: Conversation) {
    val prefs by Prefs.state.collectAsState()
    val size = Models.picked(c.settings(prefs))?.context ?: 0
    val used = c.tokens
    if (size <= 0 || used <= 0) return
    val colors = MaterialTheme.colorScheme
    val share = (used.toFloat() / size).coerceIn(0f, 1f)
    val color = when {
        share >= 0.9f -> colors.error
        share >= 0.7f -> Color(0xFFE0A030)
        else -> colors.primary
    }
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    progress = { share },
                    modifier = Modifier.size(22.dp),
                    color = color,
                    trackColor = colors.outlineVariant,
                    strokeWidth = 3.dp,
                    gapSize = 0.dp,
                )
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 260.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Context", style = MaterialTheme.typography.titleSmall)
                Text(
                    "%,d of %,d tokens (%d%%)".format(used, size, (share * 100).roundToInt()),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    if (share >= 0.7f) "Getting full. Compacting puts a summary in place of the older messages, for the model. You can still read them."
                    else "Everything in this chat (messages, pages read, images) the model reads each time.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.outline,
                )
                if (!c.busy) Box(Modifier.padding(vertical = 4.dp)) { Pill("Compact this chat", filled = share >= 0.7f) { open = false; c.compact() } }
            }
        }
    }
}

/** A round outlined icon button, for the composer's tools. */
@Composable
fun ToolButton(icon: Int, description: String, onClick: () -> Unit) {
    Box(
        Modifier
            .padding(end = 6.dp)
            .size(36.dp)
            .clip(CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Ic(icon, description, Modifier.size(20.dp)) }
}

/** Whether the server answers: green when it does, red when it can't be reached, grey (pulsing) while checking. */
@Composable
fun ServerDot(server: String) {
    val colors = MaterialTheme.colorScheme
    val status = Models.statusOf(server)
    val pulse by rememberInfiniteTransition().animateFloat(
        0.3f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse),
    )
    Box(
        Modifier
            .padding(end = 8.dp)
            .size(8.dp)
            .alpha(if (status == Models.Status.Checking) pulse else 1f)
            .clip(CircleShape)
            .background(
                when (status) {
                    Models.Status.Connected -> Color(0xFF4CAF50)
                    Models.Status.Unreachable -> colors.error
                    Models.Status.Checking -> colors.outline
                },
            )
            .semantics {
                contentDescription = when (status) {
                    Models.Status.Connected -> "Server connected"
                    Models.Status.Unreachable -> "Server unreachable"
                    Models.Status.Checking -> "Checking the server"
                }
            },
    )
}

/**
 * The model, as a chip that opens the servers' list of models ([Picker]: a section per server and per agent, each
 * model by its name), and beside it the Thinking chip, when the model has a choice. It's [c]'s model: one picked here
 * is what it goes on with.
 */
@Composable
fun RowScope.ModelChip(c: Conversation) {
    val prefs by Prefs.state.collectAsState()
    val s = c.settings(prefs)
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val picked = Models.picked(s)
    // the one that gives way when the row is narrow (a phone upright): its name shortens, the Thinking chip stays whole
    Box(Modifier.weight(1f, fill = false)) {
        Row(
            Modifier
                .clip(RoundedCornerShape(18.dp))
                .clickable { open = true; Models.load() }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ServerDot(s.server)
            // where what's said goes: the user's own computer, or a provider
            // (also while its server can't be reached, from what was last known of it)
            Local.picked(s)?.let { to -> Local.of(to).let { Ic(if (it) R.drawable.ic_home else R.drawable.ic_cloud, if (it) "Local model" else "Cloud model", Modifier.padding(end = 6.dp).size(16.dp), if (it) homeColor else colors.outline) } }
            val label = if (picked != null && Picker.isAgent(picked)) {
                Picker.label(picked, Models.list).let { (name, agent) -> "$name · $agent" }
            } else {
                // where it runs, once there are several servers to tell apart
                val where = if (s.servers.size > 1) s.servers.firstOrNull { it.baseUrl == s.server }?.name else null
                shortModel(s.model) + if (s.model.isNotBlank() && where != null) " · $where" else ""
            }
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // never less than a few letters of the name ("Qwen4-…"), however long the Thinking chip
                modifier = Modifier.weight(1f, fill = false).widthIn(min = 56.dp, max = 180.dp),
            )
            Ic(R.drawable.ic_expand, null, Modifier.size(18.dp), colors.outline)
        }
        ModelMenu(open, picked = picked, pick = { it?.let(c::pick) }) { open = false }
    }
    ThinkingChip(s, picked)
}

private fun kind(local: Boolean) = if (local) "local" else "cloud"

/**
 * Over the message box, when the chat ran on a local model and the one picked now is in the cloud: that sending gives
 * it the whole chat; and, once something was sent, the choice, with nothing sent until it's made ([Conversation.held]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CloudNotice(c: Conversation, modifier: Modifier = Modifier) {
    val prefs by Prefs.state.collectAsState()
    val s = c.settings(prefs)
    val colors = MaterialTheme.colorScheme
    if (c.busy) return
    val picked = Local.picked(s) ?: return
    val leaving = c.goesToCloud(s)
    if (!leaving && !c.held) return
    val name = Local.name(picked)
    val read = Export.read(c)?.let { ", with what it read in $it" }.orEmpty()
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(1.dp, if (leaving) colors.error else colors.outlineVariant, RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Ic(if (leaving) R.drawable.ic_cloud else R.drawable.ic_home, null, Modifier.size(20.dp), if (leaving) colors.error else homeColor)
            Text(
                when {
                    !leaving -> "Your message wasn't sent yet. $name is the model picked now."
                    c.held -> "Not sent yet: this chat ran on a local model, and $name runs in the cloud. Sending gives it the whole chat$read."
                    else -> "This chat ran on a local model, and $name runs in the cloud: it would get the whole chat$read."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        val home = if (leaving) Local.choose(Models.chat, s) else null
        if (c.held || home != null) {
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                home?.let { to ->
                    Pill("Use ${shortModel(to.second)} (local)", filled = true) {
                        Local.listed(to)?.let(c::pick)
                        if (c.held) c.answerNow()
                    }
                }
                if (c.held) Pill(if (leaving) "Send to the cloud" else "Answer", filled = !leaving) { if (leaving) c.sendToCloud() else c.answerNow() }
            }
        }
    }
}

/** The chat is being compacted ([Conversation.compact]), or couldn't be. */
@Composable
fun CompactNotice(c: Conversation, modifier: Modifier = Modifier) {
    val error = c.compactError
    val done = c.compacted?.takeIf { !c.busy }
    if (!c.compacting && error == null && done == null) return
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(1.dp, colors.outlineVariant, RoundedCornerShape(14.dp)).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (c.compacting) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.primary)
            var now by remember { mutableStateOf(System.currentTimeMillis()) }
            LaunchedEffect(Unit) {
                while (true) {
                    now = System.currentTimeMillis()
                    delay(1000)
                }
            }
            Column(Modifier.weight(1f)) {
                Text("Compacting the older messages", style = MaterialTheme.typography.bodyMedium)
                c.compactingAs?.let { Text(Compact.doing(it, now), style = MaterialTheme.typography.bodySmall, color = colors.outline) }
            }
        } else {
            Text(
                error ?: done?.let { (before, after) -> "Compacted, from about %,d tokens to %,d. The summary is above your last messages.".format(before, after) }.orEmpty(),
                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            )
            Pill("OK") { c.compactError = null; c.compacted = null }
        }
    }
}

/** Where the chat was compacted: the messages above it are the user's to read, and the model has [m], their summary. */
@Composable
fun CompactedHere(c: Conversation, m: Msg) {
    val colors = MaterialTheme.colorScheme
    var read by remember { mutableStateOf(false) }
    if (read) FullText("Summary", listOf(Part("Summary", m.shown.orEmpty()))) { read = false }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider()
        Text(
            "Compacted: the model has a summary of what's above.",
            style = MaterialTheme.typography.labelMedium, color = colors.outline, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Read the summary") { read = true }
            // (an older summary is itself in the newer one)
            if (!c.busy && c.messages.none { it.compact && it.at > m.at }) Pill("Undo") { c.undoCompact(m) }
        }
        HorizontalDivider()
    }
}

/** The answer took many steps and waits ([Conversation.paused]): how many, and the button that lets it go on. */
@Composable
fun PausedNotice(c: Conversation, modifier: Modifier = Modifier) {
    if (c.busy || !c.paused || c.held) return
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(1.dp, colors.outlineVariant, RoundedCornerShape(14.dp)).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Paused after ${Steps.taken(c.messages)} steps. It isn't done yet.", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Pill("Continue", filled = true, onClick = c::goOn)
    }
}

/**
 * The models to pick from, by section and folder: the chat's model chip and Settings both open it. For a use of its own
 * (pages, local only): its [models], the one [picked], [none] as the first choice (null given to [pick]; [noneIs]: it's the one chosen).
 */
@Composable
fun ModelMenu(
    open: Boolean,
    models: List<Model> = Models.chat,
    picked: Model? = Models.picked(Prefs.state.collectAsState().value),
    none: String? = null,
    noneIs: Boolean = false,
    pick: (Model?) -> Unit = { m -> if (m != null) Prefs.update { it.picking(m) } },
    close: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    DropdownMenu(expanded = open, onDismissRequest = close, modifier = Modifier.widthIn(max = 320.dp)) {
        Models.error?.takeUnless { Tailscale.waiting }?.let {
            DropdownMenuItem(text = { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }, onClick = { Models.load() })
        }
        if (Models.loading && models.isEmpty()) DropdownMenuItem(text = { Text("Loading…") }, onClick = {})
        if (none != null) {
            DropdownMenuItem(
                text = { Text(none, style = MaterialTheme.typography.bodyMedium) },
                trailingIcon = { if (noneIs) Ic(R.drawable.ic_check, "Selected", tint = colors.primary) },
                onClick = { pick(null); close() },
            )
        }
        // only what's free, offered where that leaves some out
        val some = remember(models) { models.any { it.free }.let { any -> if (any) Picker.free(models, Local::of) else models } }
        val freeOnly = Prefs.state.collectAsState().value.freeOnly && some.size < models.size
        if (some.size < models.size) {
            FilterChip(
                freeOnly, { Prefs.update { it.copy(freeOnly = !freeOnly) } }, label = { Text("Free only") },
                leadingIcon = if (freeOnly) ({ Ic(R.drawable.ic_check, null, Modifier.size(18.dp)) }) else null,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }
        val shown = if (freeOnly) some else models
        // the folder open, by its section and title (the picked model's opens with the list)
        var folder by remember(open) {
            mutableStateOf(picked?.let { m -> Picker.sections(models).firstNotNullOfOrNull { sec -> sec.folders.firstOrNull { f -> f.rows.any { it.model == m } }?.let { sec.key to it.title } } })
        }
        @Composable
        fun ModelRow(row: Picker.Row, indent: Boolean, tag: String?) {
            DropdownMenuItem(
                text = {
                    Column(Modifier.padding(start = if (indent) 12.dp else 0.dp)) {
                        Text(row.name, style = MaterialTheme.typography.bodyMedium)
                        val under = listOfNotNull(tag, row.description.ifBlank { null }, "loaded".takeIf { row.loaded }).joinToString(" · ")
                        if (under.isNotEmpty()) Text(under, style = MaterialTheme.typography.labelSmall, color = colors.outline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                },
                trailingIcon = { if (row.model == picked) Ic(R.drawable.ic_check, "Selected", tint = colors.primary) },
                onClick = {
                    pick(row.model)
                    close()
                },
            )
        }
        Picker.sections(shown).forEachIndexed { i, sec ->
            if (i > 0) HorizontalDivider()
            // the section's tag; a server with both kinds (Ollama's hosted models) has it on each row
            val kinds = (sec.rows + sec.folders.flatMap { it.rows }).associate { it.model to Local.of(it.model) }
            val one = kinds.values.distinct().singleOrNull()
            Row(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 2.dp), verticalAlignment = Alignment.Bottom) {
                Text(sec.title, style = MaterialTheme.typography.labelLarge, color = colors.primary)
                val note = listOfNotNull(sec.note.ifBlank { null }, one?.let(::kind)).joinToString(" · ")
                if (note.isNotEmpty()) Text("  $note", style = MaterialTheme.typography.labelSmall, color = colors.outline)
            }
            // free ones are marked beside others that aren't
            val mixed = kinds.keys.any { it.free } && kinds.keys.any { !it.free }
            val tag = { row: Picker.Row -> listOfNotNull("free".takeIf { mixed && row.model.free }, if (one == null) kinds[row.model]?.let(::kind) else null).joinToString(" · ").ifEmpty { null } }
            sec.rows.forEach { ModelRow(it, indent = false, tag(it)) }
            sec.folders.forEach { f ->
                val opened = folder == sec.key to f.title
                DropdownMenuItem(
                    text = { Text(f.title, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) },
                    trailingIcon = { Ic(R.drawable.ic_expand, if (opened) "Close" else "Open", Modifier.rotate(if (opened) 180f else 0f), colors.outline) },
                    onClick = { folder = if (opened) null else sec.key to f.title },
                )
                if (opened) f.rows.forEach { ModelRow(it, indent = true, tag(it)) }
            }
        }
    }
}

/**
 * How the picked model thinks, the app's one thinking control: a chip (a bulb, then "High" or "Off" once chosen) opening a
 * short menu of only what that model really does ([Thinking.choices]), remembered per model. None when it has no
 * choice (most agents can't stop thinking and list no levels; many models don't think).
 */
@Composable
private fun ThinkingChip(s: Settings, m: Model?) {
    if (m == null) return
    val offered = Thinking.choices(m)
    if (offered.isEmpty()) return
    val current = Thinking.choiceFor(m, s.efforts[m.id], s.thinking)
    val onOff = Thinking.onOff(m)
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box {
        Row(
            Modifier
                .clip(RoundedCornerShape(18.dp))
                .clickable { open = true }
                .semantics { contentDescription = "Thinking: ${Thinking.name(current, onOff)}. Whether and how hard the model thinks before it answers" }
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // small enough to fit beside the model on a phone upright: a bulb, and the level once one is chosen
            val asModelLikes = current == "" && !onOff
            val tint = if (asModelLikes || current == "off") colors.outline else colors.primary
            Ic(R.drawable.ic_thinking, null, Modifier.size(18.dp), tint)
            if (!asModelLikes) {
                Text(
                    Thinking.shortName(current, onOff),
                    style = MaterialTheme.typography.labelLarge,
                    color = tint,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text("Thinking", style = MaterialTheme.typography.labelLarge, color = colors.primary, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            offered.forEach { c ->
                DropdownMenuItem(
                    text = { Text(Thinking.name(c, onOff)) },
                    trailingIcon = { if (c == current) Ic(R.drawable.ic_check, "Selected", tint = colors.primary) },
                    onClick = {
                        Prefs.setThinking(m.id, c)
                        open = false
                    },
                )
            }
        }
    }
}

/** "Qwen4-35B-A3B-ISTA-IQ3_XXS-Q8BF-fork" → "Qwen4-35B-A3B": the family, not the file. */
fun shortModel(id: String): String {
    if (id.isBlank()) return "Model"
    val parts = id.split('-')
    return if (parts.size > 3) parts.take(3).joinToString("-") else id
}

/**
 * The model's browser, live, over the screen: to see what it read, or to pass a site's check for a human
 * (the model can't). Closing it puts the page back off screen, where the model goes on using it.
 */
@Composable
fun BrowserView() {
    // Only on the screen in front: the app's other screens (a quick sheet left in the background) would open
    // theirs too, unseen, and take the one WebView from the visible one, leaving it blank.
    val state by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (!Browser.shown || !state.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
    val context = LocalContext.current
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { if (!Browser.back()) Browser.shown = false }, // back goes back a page first
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val dialogView = androidx.compose.ui.platform.LocalView.current
        DisposableEffect(dialogView) {
            val window = (dialogView.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
            Browser.window = window
            // The keyboard shrinks the page instead of pushing the address bar off the top.
            @Suppress("DEPRECATION")
            window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            onDispose { if (Browser.window === window) Browser.window = null }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { Browser.shown = false }) { Ic(R.drawable.ic_close, "Close") }
                    AddressField(Modifier.weight(1f))
                    if (Browser.url.startsWith("http") && Files.pathOf(Browser.url) == null) {
                        IconButton(onClick = {
                            runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(Browser.url))) }
                        }) { Ic(R.drawable.ic_open_in_new, "Open in your browser") }
                    }
                }
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { Browser.attach(context) },
                    onRelease = { Browser.detach(context) },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/**
 * The browser's address: the page's title and address while it's not being edited; tap to type an address
 * or a search. Focused when no page is open yet.
 */
@Composable
private fun AddressField(modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    var editing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue("")) }
    LaunchedEffect(Unit) { if (Browser.url.isBlank()) { delay(150); focus.requestFocus() } }
    // Ready before the field gets the focus: the page's address, all selected, so typing replaces it.
    LaunchedEffect(Browser.url, editing) {
        if (!editing) text = androidx.compose.ui.text.input.TextFieldValue(Browser.url, androidx.compose.ui.text.TextRange(0, Browser.url.length))
    }
    val scope = rememberCoroutineScope()
    Box(
        modifier.padding(horizontal = 4.dp).clip(RoundedCornerShape(20.dp)).background(colors.surfaceContainerHighest)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        androidx.compose.foundation.text.BasicTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = androidx.compose.ui.text.input.ImeAction.Go),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = {
                Browser.go(text.text)
                keyboard?.hide()
                focusManager.clearFocus() // shows the page's title again
            }),
            modifier = Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged {
                editing = it.isFocused
                // The tap that focused the field places the cursor: select it all again just after.
                if (it.isFocused) scope.launch { delay(60); text = text.copy(selection = androidx.compose.ui.text.TextRange(0, text.text.length)) }
            },
            decorationBox = { inner ->
                // The text field is always laid out (its selection must match its text), hidden while the
                // title shows in its place.
                Box {
                    if (editing && text.text.isEmpty()) Text("Search or type an address", style = MaterialTheme.typography.bodyMedium, color = colors.outline)
                    Box(Modifier.alpha(if (editing) 1f else 0f)) { inner() }
                    if (!editing) Column {
                        Text(Browser.title.ifBlank { Browser.url.ifBlank { "Search or type an address" } }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (Browser.title.isNotBlank()) Text(Files.pathOf(Browser.url)?.let { "Llama Chat’s files › $it" } ?: Browser.url, style = MaterialTheme.typography.labelSmall, color = colors.outline, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            },
        )
    }
}

/** A small preview of a data-URL image; [onClick] opens it. */
@Composable
fun Thumbnail(dataUrl: String, size: Dp, onClick: (() -> Unit)? = null) {
    val bitmap = remember(dataUrl) {
        try {
            val bytes = Base64.decode(dataUrl.substringAfter(","), Base64.DEFAULT)
            val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
        } catch (_: Exception) {
            null
        }
    } ?: return
    Image(
        bitmap, "Picture",
        Modifier.size(size).clip(RoundedCornerShape(12.dp)).then(if (onClick != null) Modifier.clickable(onClickLabel = "See it whole", onClick = onClick) else Modifier),
        contentScale = ContentScale.Crop,
    )
}

@Composable
fun rememberVoice(): Voice {
    val context = LocalContext.current
    return remember { Voice(context) }
}
