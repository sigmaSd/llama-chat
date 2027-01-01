package io.github.sigmasd.llamachat

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The artifacts the user kept: open one full screen, put it on the home screen, have Llama Chat change it
 * ([change]), go back to an earlier version, or delete it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtifactsScreen(close: () -> Unit, change: (Artifact) -> Unit, publish: (Artifact) -> Unit) {
    val context = LocalContext.current
    val pin = rememberPin()
    var deleting by remember { mutableStateOf<Artifact?>(null) }
    var allowedOf by remember { mutableStateOf<String?>(null) }
    var runsOf by remember { mutableStateOf<String?>(null) }
    var sharing by remember { mutableStateOf<String?>(null) }
    var publishing by remember { mutableStateOf<Artifact?>(null) }
    var limitsOf by remember { mutableStateOf<String?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Artifacts") },
                navigationIcon = { IconButton(onClick = close) { Ic(R.drawable.ic_back, "Back") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (Artifacts.list.isEmpty()) {
                Text(
                    "No artifacts yet. Ask Llama Chat for a small app (a tasbih counter, a habit tracker, a quiz) and to save it: it shows here, opens full screen, and can go on your home screen.",
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            Row { Pill("Browse the gallery") { Browser.show(Gallery.SITE) } }
            if (!Artifacts.hasExample) Example()
            val date = remember { SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()) }
            Artifacts.list.forEach { a ->
                var menu by remember { mutableStateOf(false) }
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                        .clickable { Artifacts.open(context, a) }
                        .padding(start = 12.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ArtifactIcon(a, 48.dp)
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(a.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Version ${a.version}" + (if (a.version < a.latest) " of ${a.latest}" else "") + " · ${date.format(Date(a.updated))}" +
                                (if (a.outside) " · from someone else" else "") +
                                (Schedules.wakeOf(a.id)?.takeIf { it.enabled }?.let { " · wakes " + wakeText(it.days, it.hour, it.minute) } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline,
                        )
                    }
                    if (GalleryUpdates.newer(a)) Pill("Update", filled = true) { Gallery.open(a.gallery) }
                    Box {
                        IconButton(onClick = { menu = true }) { Ic(R.drawable.ic_more, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Add to home screen") }, onClick = {
                                menu = false
                                pin(a)
                            })
                            DropdownMenuItem(text = { Text("Change with Llama Chat") }, onClick = { menu = false; change(a) })
                            DropdownMenuItem(text = { Text("Share") }, onClick = { menu = false; sharing = a.id })
                            if (!a.outside) DropdownMenuItem(text = { Text("Publish in the gallery") }, onClick = { menu = false; publishing = a })
                            if (a.gallery.isNotEmpty()) DropdownMenuItem(text = { Text("Update from the gallery") }, onClick = { menu = false; Gallery.open(a.gallery) })
                            DropdownMenuItem(
                                text = { Text("Full screen") },
                                trailingIcon = { Checkbox(checked = a.fullScreen, onCheckedChange = null) },
                                onClick = { menu = false; Artifacts.setFullScreen(a, !a.fullScreen) },
                            )
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text("Keep running in the background")
                                        Text(
                                            if (a.background) "Goes on when you leave it" else "Paused when you leave it",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.outline,
                                        )
                                    }
                                },
                                trailingIcon = { Checkbox(checked = a.background, onCheckedChange = null) },
                                onClick = { menu = false; Artifacts.setBackground(a, !a.background) },
                            )
                            if (a.outside) {
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text("Limits")
                                            Text(
                                                if (a.trusted) "Lifted" else "It's from someone else",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.outline,
                                            )
                                        }
                                    },
                                    onClick = { menu = false; limitsOf = a.id },
                                )
                            }
                            if (a.allowed.isNotEmpty()) {
                                DropdownMenuItem(text = { Text("Allowed without asking") }, onClick = { menu = false; allowedOf = a.id })
                            }
                            Schedules.wakeOf(a.id)?.let { w ->
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text("Wakes up")
                                            Text(wakeText(w.days, w.hour, w.minute), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                                        }
                                    },
                                    trailingIcon = { Checkbox(checked = w.enabled, onCheckedChange = null) },
                                    onClick = { menu = false; Schedules.put(w.copy(enabled = !w.enabled)) },
                                )
                                DropdownMenuItem(text = { Text("Run now") }, onClick = { menu = false; Schedules.runHere(w.id); runsOf = a.id })
                                DropdownMenuItem(text = { Text("Last runs") }, onClick = { menu = false; runsOf = a.id })
                                HorizontalDivider()
                            }
                            val versions = Artifacts.versions(a).filter { it != a.version }
                            if (versions.isNotEmpty()) {
                                HorizontalDivider()
                                versions.forEach { v ->
                                    DropdownMenuItem(
                                        text = { Text("Use version $v" + if (v == a.latest) " (latest)" else "") },
                                        onClick = { menu = false; Artifacts.use(a, v) },
                                    )
                                }
                                HorizontalDivider()
                            }
                            DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Ic(R.drawable.ic_delete, null) }, onClick = { menu = false; deleting = a })
                        }
                    }
                }
            }
        }
    }
    runsOf?.let(Artifacts::get)?.let { a -> Runs(a) { runsOf = null } }
    sharing?.let(Artifacts::get)?.let { a -> Share(a) { sharing = null } }
    publishing?.let { a ->
        AlertDialog(
            onDismissRequest = { publishing = null },
            title = { Text("Publish “${a.name}”?") },
            text = {
                Text(
                    "Your model gets it ready in a clean copy, without your data: it writes the description and takes screenshots with made-up data.\n\n" +
                        "Then you go over it. Nothing is public until you send it on GitHub, where you need an account.",
                )
            },
            confirmButton = { TextButton(onClick = { publishing = null; publish(a) }) { Text("Get it ready") } },
            dismissButton = { TextButton(onClick = { publishing = null }) { Text("Cancel") } },
        )
    }
    limitsOf?.let(Artifacts::get)?.let { a -> Limits(a) { limitsOf = null } }
    allowedOf?.let(Artifacts::get)?.let { a ->
        AlertDialog(
            onDismissRequest = { allowedOf = null },
            title = { Text("“${a.name}” may, without asking") },
            text = {
                Column {
                    if (a.allowed.isEmpty()) Text("Nothing: it asks each time.")
                    a.allowed.sorted().forEach { tool ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (tool == Outside.MODEL) "Use your model" else if (tool == Outside.CLOUD) "Use a cloud model" else if (tool.startsWith("reach ")) "Reach ${tool.substringAfter(' ')}" else if (tool.startsWith("ping ")) "Ping ${tool.substringAfter(' ')}" else Tools.title(tool), Modifier.weight(1f))
                            TextButton(onClick = { Artifacts.allow(a, tool, false) }) { Text("Ask again") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { allowedOf = null }) { Text("Close") } },
        )
    }
    deleting?.let { a ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${a.name}”?") },
            text = { Text("Its versions and what it kept in its own storage go, and its home-screen icon stops working. Its files (${a.source}) stay in Files.") },
            confirmButton = { TextButton(onClick = { Artifacts.delete(a); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

/** The example that comes with the app, to add: an artifact that asks the model. */
/**
 * Shares an artifact as a .zip: its files, each ticked or not. What its page wrote is unticked at first,
 * since it's the user's own (a water tracker's history), and what it keeps elsewhere never goes.
 */
@Composable
private fun Share(a: Artifact, close: () -> Unit) {
    val context = LocalContext.current
    val files = remember(a.id, a.version) { Artifacts.shareFiles(a) }
    var chosen by remember(a.id, a.version) { mutableStateOf(files.filter { !it.second }.map { it.first }.toSet()) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Share “${a.name}”") },
        text = {
            Column {
                Text(
                    "Sends it as a .zip, to share into Llama Chat on another phone and install it there, or to keep. " +
                        "What it keeps in its own storage, its reminders and its wake stay here.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Column(Modifier.padding(top = 8.dp).heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                    files.forEach { (path, data) ->
                        Row(
                            Modifier.fillMaxWidth().clickable { chosen = if (path in chosen) chosen - path else chosen + path },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = path in chosen, onCheckedChange = null, Modifier.padding(8.dp))
                            Column {
                                Text(path, style = MaterialTheme.typography.bodyMedium)
                                if (data) Text("Your data: it wrote this", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = a.entry in chosen,
                onClick = {
                    runCatching { Artifacts.share(context, a, chosen) }
                        .onFailure { Toast.makeText(context, "Couldn't share it: ${it.message}", Toast.LENGTH_LONG).show() }
                    close()
                },
            ) { Text("Share") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

/** What an artifact from someone else is held to, the websites it may contact, and lifting it all. */
@Composable
private fun Limits(a: Artifact, close: () -> Unit) {
    var lifting by remember(a.id) { mutableStateOf(false) }
    if (lifting) {
        AlertDialog(
            onDismissRequest = { lifting = false },
            title = { Text("Lift the limits of “${a.name}”?") },
            text = {
                Text(
                    "It's then treated like one your model made: it can read and change all your files here, contact any website, " +
                        "and use your model and some tools without asking.\n\nOnly do this if you trust who made it.",
                )
            },
            confirmButton = { TextButton(onClick = { Artifacts.trust(a, true); close() }) { Text("Lift limits") } },
            dismissButton = { TextButton(onClick = { lifting = false }) { Text("Cancel") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("“${a.name}” is from someone else") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (a.trusted) {
                    Text("You lifted its limits: it's treated like one your model made.")
                } else {
                    Text("It sees only its own files, and asks before it uses your model, calendar, contacts, location, notifications or other tools.")
                    Text(if (a.sites.isEmpty()) "It can't contact any website." else "It can contact:", Modifier.padding(top = 12.dp))
                    a.sites.sorted().forEach { site ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(site, Modifier.weight(1f))
                            TextButton(onClick = { Artifacts.allowSite(a, site, false) }) { Text("Remove") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
        dismissButton = {
            if (a.trusted) TextButton(onClick = { Artifacts.trust(a, false) }) { Text("Put limits back") }
            else TextButton(onClick = { lifting = true }) { Text("Lift limits") }
        },
    )
}

/** The page's last runs on its schedule: when, how long, and what it did (or why it failed). */
@Composable
private fun Runs(a: Artifact, close: () -> Unit) {
    val f = remember { SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("“${a.name}” · last runs") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (a.id in PageRuns.running) Text("Running now…", color = MaterialTheme.colorScheme.primary)
                if (a.runs.isEmpty() && a.id !in PageRuns.running) Text("It hasn't run by itself yet.", color = MaterialTheme.colorScheme.outline)
                a.runs.forEach { r ->
                    Column {
                        Text(
                            (if (r.ok) "✓ " else "! ") + f.format(Date(r.at)) + " · " + (if (r.ms < 1000) "${r.ms} ms" else "%.1f s".format(r.ms / 1000.0)),
                            style = MaterialTheme.typography.titleSmall,
                            color = if (r.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                        )
                        Text(r.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

@Composable
private fun Example() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Example: Flashcards", style = MaterialTheme.typography.titleMedium)
        Text(
            "Name a topic and your model writes the cards, then you study them. It shows what an artifact can do: ask your model, and keep its data.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Pill(if (adding) "Adding…" else "Add and open", filled = true, enabled = !adding) {
            adding = true
            scope.launch {
                try {
                    Artifacts.open(context, Artifacts.addExample())
                } catch (e: Exception) {
                    Toast.makeText(context, "Couldn't add it: ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    adding = false
                }
            }
        }
    }
}

/** An artifact's icon, as on the home screen. */
@Composable
fun ArtifactIcon(a: Artifact, size: Dp) {
    val bitmap = remember(a.icon, a.color, a.name) { Artifacts.icon(a, 144).asImageBitmap() }
    Image(bitmap, null, Modifier.size(size).clip(RoundedCornerShape(size / 4)))
}

/**
 * "Add to home screen": says when the icon is there, and when the phone dropped the request (Xiaomi
 * phones do without their permission for home-screen icons), where to allow it.
 */
@Composable
fun rememberPin(): (Artifact) -> Unit {
    val context = LocalContext.current
    var dropped by remember { mutableStateOf<Artifact?>(null) }
    dropped?.let { a ->
        AlertDialog(
            onDismissRequest = { dropped = null },
            title = { Text("Not on your home screen?") },
            text = {
                Text(
                    "Your phone may not let Llama Chat add icons. Allow it (on Xiaomi phones: Other permissions, " +
                        "Home screen shortcuts), then add “${a.name}” again.",
                )
            },
            confirmButton = { TextButton(onClick = { dropped = null; Artifacts.openShortcutSettings(context) }) { Text("Open settings") } },
            dismissButton = { TextButton(onClick = { dropped = null }) { Text("Close") } },
        )
    }
    return remember(context) {
        { a: Artifact ->
            Artifacts.pin(
                context, a,
                added = {
                    dropped = null
                    Toast.makeText(context, "“${a.name}” is on your home screen", Toast.LENGTH_SHORT).show()
                },
                noAnswer = { dropped = a },
            )
        }
    }
}
