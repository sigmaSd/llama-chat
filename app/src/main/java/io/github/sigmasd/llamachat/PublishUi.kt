package io.github.sigmasd.llamachat

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Whether this is the screen in front: the app's others show nothing over themselves meanwhile. */
@Composable
internal fun inFront() = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.STARTED)

/**
 * What the user goes over before an artifact is published ([Publish]): every word, picture and file of it, each
 * changed or left out as they like. Publish saves the .zip in Downloads, then opens GitHub to send it.
 */
@Composable
fun PublishView() {
    val id = Publish.reviewing ?: return
    if (!inFront()) return
    val a = Artifacts.get(id)
    val draft = remember(id) { Publish.draft(id) }
    if (a == null || draft == null) {
        Publish.reviewing = null
        return
    }
    Dialog(onDismissRequest = { Publish.reviewing = null }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { Publish.reviewing = null }) { Ic(R.drawable.ic_close, "Close") }
                    Text("Publish “${a.name}”", style = MaterialTheme.typography.titleLarge)
                }
                Review(a, draft) { Publish.reviewing = null }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Review(a: Artifact, first: Draft, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var draft by remember { mutableStateOf(first) }
    // What they change is kept if they leave and come back.
    fun change(d: Draft) { draft = d; Publish.store(d) }
    val files = remember { Publish.files(a) }
    var chosen by remember { mutableStateOf(files.filter { it.second }.map { it.first }.toSet()) }
    val sites = remember { Publish.sites(a) }
    val sample = remember { runCatching { Publish.sample(a) }.getOrNull() }
    val tried = if (draft.tried == "sample" && sample == null) "empty" else draft.tried
    // Those taken and not chosen come after, to choose instead.
    var pictures by remember { mutableStateOf(first.shots + Publish.taken(a.id).filter { it !in first.shots }) }
    var mine by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<String?>(null) }
    val add = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            runCatching { Publish.add(a.id, Attach.image(context, uri)) }
                .onSuccess { n -> pictures = pictures + n; if (draft.shots.size < Publish.MAX_SHOTS) change(draft.copy(shots = draft.shots + n)) }
                .onFailure { Toast.makeText(context, "Couldn't add it: ${it.message}", Toast.LENGTH_LONG).show() }
        }
    }
    saved?.let { return Sent(it, Publish.issue(draft.name), close) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Your model wrote this, and anyone will see it. Check that nothing private is in the text, the pictures or the files.", color = colors.outline)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            pictures.forEach { n ->
                val on = n in draft.shots
                val bitmap = remember(n) { runCatching { BitmapFactory.decodeFile(Publish.shot(a.id, n).path)?.asImageBitmap() }.getOrNull() } ?: return@forEach
                var big by remember(n) { mutableStateOf(false) }
                if (big) Pictures(1, 0, { big = false }) { bitmap }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.clip(RoundedCornerShape(12.dp)).border(if (on) 3.dp else 1.dp, if (on) colors.primary else colors.outlineVariant, RoundedCornerShape(12.dp))) {
                        Image(bitmap, "Screenshot $n", Modifier.height(340.dp).clickable { big = true }, contentScale = ContentScale.FillHeight)
                    }
                    Row(
                        Modifier.clickable(enabled = on || draft.shots.size < Publish.MAX_SHOTS) { change(draft.copy(shots = if (on) draft.shots - n else draft.shots + n)) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = on, onCheckedChange = null, Modifier.padding(8.dp))
                        Text(if (n == draft.shots.firstOrNull()) "First" else if (on) "Shown" else "Left out")
                    }
                }
            }
        }
        Pill("Add a picture") { add.launch("image/*") }
        OutlinedTextField(draft.name, { change(draft.copy(name = it.take(40))) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
        OutlinedTextField(
            draft.description, { change(draft.copy(description = it.take(Publish.MAX_ABOUT))) }, Modifier.fillMaxWidth(), label = { Text("Description") }, minLines = 3,
            supportingText = { if (draft.description.trim().length < Publish.MIN_ABOUT) Text("A sentence or more") },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Publish.CATEGORIES.forEach { c -> Pill(c, filled = c == draft.category) { change(draft.copy(category = c)) } }
        }
        OutlinedTextField(draft.changes, { change(draft.copy(changes = it.take(400))) }, Modifier.fillMaxWidth(), label = { Text("What's new (for an update)") })
        Column {
            Text("Files", style = MaterialTheme.typography.titleMedium)
            files.forEach { (path, made) ->
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = path != draft.page) { chosen = if (path in chosen) chosen - path else chosen + path },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = path in chosen, onCheckedChange = null, Modifier.padding(8.dp), enabled = path != draft.page)
                    Column {
                        Text(path)
                        if (!made) Text("Made up for the pictures", style = MaterialTheme.typography.bodySmall, color = colors.outline)
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("On the website, people can try it", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOfNotNull("With this data".takeIf { sample != null } to "sample", "Empty" to "empty", "Not at all" to "off").forEach { (label, to) ->
                    if (label != null) Pill(label, filled = to == tried) { change(draft.copy(tried = to)) }
                }
            }
            when (tried) {
                "sample" -> {
                    Text("Your model made this up, and anyone can read it. Check that nothing in it is yours.", style = MaterialTheme.typography.bodySmall, color = colors.outline)
                    Text(
                        remember { sampleText(sample!!) },
                        Modifier.fillMaxWidth().heightIn(max = 240.dp).border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp)).verticalScroll(rememberScrollState()).padding(12.dp),
                        style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                    )
                }
                "empty" -> Text("It opens as when it's new, and forgets what they do.", style = MaterialTheme.typography.bodySmall, color = colors.outline)
                else -> Text("Its page shows the pictures only.", style = MaterialTheme.typography.bodySmall, color = colors.outline)
            }
        }
        Column {
            Text("Websites in its code", style = MaterialTheme.typography.titleMedium)
            Text(sites.joinToString(", ").ifEmpty { "None" })
        }
        Row(Modifier.fillMaxWidth().clickable { mine = !mine }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = mine, onCheckedChange = null, Modifier.padding(8.dp))
            Text("I made this with my model, and share it under the MIT license: anyone may use and change it.")
        }
        val ready = mine && !saving && draft.name.isNotBlank() && draft.description.trim().length >= Publish.MIN_ABOUT && draft.category.isNotEmpty() && draft.shots.isNotEmpty()
        if (draft.shots.isEmpty()) Text("It needs a picture.", color = colors.error)
        Pill(if (saving) "Saving…" else "Publish", filled = true, enabled = ready) {
            saving = true
            scope.launch {
                try {
                    saved = Publish.save(context, a, draft, chosen)
                } catch (e: Exception) {
                    Toast.makeText(context, "Couldn't save it: ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    saving = false
                }
            }
        }
    }
}

/** The .zip [name] is in Downloads: what's left to do, on GitHub's page [issue]. */
@Composable
internal fun Sent(name: String, issue: Uri, close: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("$name is in your Downloads", style = MaterialTheme.typography.headlineSmall)
        Text("Last step, on GitHub:")
        Text("1. Sign in if it asks.\n2. Tap the box “The .zip”, attach $name from your Downloads, and wait until its link appears.\n3. Tick that it's yours, and create the issue.")
        Text("It's checked within minutes, and the answer comes there. Once a person has read it, it's in the gallery.", color = colors.outline)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Open GitHub", filled = true) {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, issue)) }
                    .onFailure { Toast.makeText(context, "No browser app opened it", Toast.LENGTH_LONG).show() }
            }
            Pill("Done", onClick = close)
        }
    }
}

/** The made-up data, to read over: each thing's name, then its text. */
fun sampleText(sample: JSONObject): String = listOf("storage", "files").flatMap { of ->
    val o = sample.getJSONObject(of)
    o.keys().asSequence().map { "$it\n${o.getString(it)}" }.toList()
}.joinToString("\n\n")

/** The gallery's artifacts and skills a model suggests, on its step's card: each opens what it is, to install it ([InstallView], [SkillInstallView]). */
@Composable
fun Offers(names: List<String>) {
    val context = LocalContext.current
    // In a chat opened again later, the list isn't read yet.
    LaunchedEffect(Unit) { runCatching { Gallery.load() } }
    Column(Modifier.padding(start = 28.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        names.mapNotNull { meant(Gallery.catalog, it) }.distinct().forEach { a ->
            if (a.skill) {
                val have = remember(a, Files.list.toList()) { SkillGallery.installed(a.slug)?.takeIf { it.author != null } }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(a.name, style = MaterialTheme.typography.titleSmall)
                        Text("Skill · by ${a.author}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                    when {
                        have == null -> Pill("See it", filled = true) { SkillGallery.open(a.slug) }
                        have.version < a.version -> Pill("Update", filled = true) { SkillGallery.open(a.slug) }
                        else -> Text("Added", color = MaterialTheme.colorScheme.outline)
                    }
                }
                return@forEach
            }
            val have = Gallery.installed(a.slug)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                ArtifactIcon(remember(a) { Artifacts.preview(a.name, a.icon, a.color) }, 40.dp)
                Column(Modifier.weight(1f)) {
                    Text(a.name, style = MaterialTheme.typography.titleSmall)
                    Text("${a.category} · by ${a.author}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                }
                when {
                    have == null -> Pill("Install", filled = true) { Gallery.open(a.slug) }
                    have.galleryVersion < a.version -> Pill("Update", filled = true) { Gallery.open(a.slug) }
                    else -> Pill("Open") { Artifacts.open(context, have) }
                }
            }
        }
    }
}

/** An artifact of the gallery, before it's installed: who made it, what it is, and what it may reach ([Gallery]). */
@Composable
fun InstallView() {
    val pin = rememberPin() // first: what it says when the phone allows no icon comes after this is closed
    val o = Gallery.opening ?: return
    if (!inFront()) return
    val context = LocalContext.current
    val look = remember(o.name, o.icon, o.color) { Artifacts.preview(o.name, o.icon, o.color) }
    val install = o.install
    val done = o.done
    AlertDialog(
        onDismissRequest = { Gallery.close() },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (install != null) ArtifactIcon(look, 48.dp)
                Column {
                    Text(if (install != null) o.name else if (o.error != null) "Not installed" else "From the gallery…")
                    if (install != null) Text("by ${o.author} · version ${o.version}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                }
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    o.error != null -> Text(o.error!!)
                    done != null -> {
                        // Read again on the way back from the phone's own question.
                        var pinned by remember(done.id) { mutableStateOf(Artifacts.pinned(context, done)) }
                        LifecycleResumeEffect(done.id) {
                            pinned = Artifacts.pinned(context, done)
                            onPauseOrDispose { }
                        }
                        Text(if (pinned) "It's in your artifacts and on your home screen." else "It's in your artifacts.")
                        if (!pinned) Pill("Add to home screen") { pin(done) }
                    }
                    install == null -> Text("Getting it…")
                    else -> {
                        Text(o.description)
                        if (o.latest) Text("You have this version already.")
                        else Text(install.reach, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = {
            when {
                done != null -> TextButton(onClick = { Gallery.close(); Artifacts.open(context, done) }) { Text("Open") }
                install != null && o.error == null && !o.latest ->
                    TextButton(enabled = !o.busy, onClick = { Gallery.install(o) }) { Text(if (o.busy) "Installing…" else if (o.have != null) "Update" else "Install") }
            }
        },
        dismissButton = { TextButton(onClick = { Gallery.close() }) { Text(if (done != null || o.error != null || o.latest) "Close" else "Cancel") } },
    )
}
