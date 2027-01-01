package io.github.sigmasd.llamachat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** From this many chats on, they can be searched. */
private const val SEARCHED_FROM = 8

/**
 * Something was shared to Llama Chat: which chat is it for? The one to go on with first, a new one, any other, or one of
 * the artifacts that take it. [pick] gets the chat's id, null for a new one; [cancel] goes back to the app it's from.
 */
@Composable
fun ShareScreen(shared: Incoming, current: Conversation, pick: (String?) -> Unit, openChat: (org.json.JSONObject) -> Unit, give: (Artifact) -> Unit, cancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // (a Surface: it sets the theme's text colour, which a dialog opened outside one doesn't have: black, in the dark too)
        Surface(Modifier.fillMaxSize(), color = colors.background) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = cancel) { Ic(R.drawable.ic_close, "Cancel") }
                    Text("Share to Llama Chat", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.titleMedium)
                }
                What(shared, Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainer).padding(12.dp))
                if (shared.takers.isNotEmpty() || shared.chat != null) {
                    Row(
                        Modifier.padding(top = 12.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        shared.chat?.let { chat -> Pill("Open this chat", filled = true) { openChat(chat) } }
                        if (shared.takers.isNotEmpty()) Text("Open in", Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelLarge, color = colors.outline)
                        shared.takers.forEach { a ->
                            Row(
                                Modifier.clip(RoundedCornerShape(20.dp)).border(1.dp, colors.outlineVariant, RoundedCornerShape(20.dp)).clickable { give(a) }
                                    .padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ArtifactIcon(a, 24.dp)
                                Text(a.name, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
                val all = History.chats.toList()
                val open = current.messages.isNotEmpty()
                val (first, others) = remember(all, open, current.id) { shareTargets(current.id.takeIf { open }, all) }
                var query by remember { mutableStateOf("") }
                var found by remember { mutableStateOf<List<ChatInfo>?>(null) }
                LaunchedEffect(query) {
                    found = if (query.isBlank()) null else {
                        kotlinx.coroutines.delay(250)
                        History.search(query)
                    }
                }
                LazyColumn(Modifier.weight(1f).padding(top = 12.dp)) {
                    if (found == null) {
                        if (first != null || open) item(key = "#first") {
                            Choice(if (open) "Current chat" else "Last chat", if (open) current.title else first!!.title, R.drawable.ic_arrow_up, main = true) { pick(if (open) current.id else first!!.id) }
                        }
                        item(key = "#new") { Choice("New chat", null, R.drawable.ic_edit, main = first == null && !open) { pick(null) } }
                    }
                    if (others.isNotEmpty()) item(key = "#others") {
                        Column {
                            if (all.size >= SEARCHED_FROM) {
                                OutlinedTextField(
                                    query, { query = it }, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
                                    placeholder = { Text("Search chats") }, singleLine = true, shape = RoundedCornerShape(16.dp),
                                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Ic(R.drawable.ic_close, "Clear") } },
                                )
                            }
                            Text(
                                if (found?.isEmpty() == true) "Nothing found" else if (found != null) "Found" else "Other chats",
                                Modifier.padding(start = 28.dp, top = 16.dp, bottom = 6.dp), style = MaterialTheme.typography.labelMedium, color = colors.outline,
                            )
                        }
                    }
                    items(found ?: others, key = { it.id }) { chat ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(12.dp)).clickable { pick(chat.id) }.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(chat.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                            if (chat.pinned) Ic(R.drawable.ic_pin, "Pinned", Modifier.padding(start = 8.dp).size(16.dp), colors.outline)
                        }
                    }
                }
            }
        }
    }
}

/** One of the two choices on top: what it is, and the chat's title. */
@Composable
private fun Choice(label: String, title: String?, icon: Int, main: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(shape)
            .then(if (main) Modifier.background(colors.primaryContainer) else Modifier.border(1.dp, colors.outlineVariant, shape))
            .clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val on = if (main) colors.onPrimaryContainer else colors.onSurface
        Ic(icon, null, tint = if (main) on else colors.primary)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall, color = on)
            title?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = on) }
        }
    }
}

/** What was shared, in a few lines, its pictures small, and whether it's still being read; [end]: a button. */
@Composable
private fun What(shared: Incoming, modifier: Modifier, end: @Composable RowScope.() -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    var big by remember { mutableStateOf<Int?>(null) }
    big?.let { Pictures(shared.images.toList(), it) { big = null } }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (shared.reading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(shared.label.ifEmpty { if (shared.reading) "Reading…" else "Nothing came with it" }, Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            end()
        }
        if (shared.images.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                shared.images.toList().forEachIndexed { i, url -> Thumbnail(url, 56.dp) { big = i } }
            }
        }
        shared.error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }
    }
}

/** What was shared, over the message box: it goes with the next message, or with one of the quick requests ([ask]). */
@Composable
fun IncomingCard(shared: Incoming, quick: Boolean, ask: (String) -> Unit, remove: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        What(shared, Modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(start = 14.dp, top = 4.dp, bottom = 8.dp, end = 4.dp)) {
            IconButton(onClick = remove) { Ic(R.drawable.ic_close, "Take it off", Modifier.size(18.dp), MaterialTheme.colorScheme.outline) }
        }
        if (quick && !shared.reading) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    if (shared.onlyPictures) "Describe" to "Describe it." else "Summarize" to "Summarize it.",
                    "Explain" to "Explain it.",
                    "Translate" to "Translate it into ${Prefs.current.translateTo}.",
                    "Key points" to "List the key points.",
                ).forEach { (label, request) -> Pill(label) { ask(request) } }
            }
        }
    }
}
