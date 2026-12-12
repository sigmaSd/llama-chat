package io.github.sigmasd.llamachat

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The files the model keeps: notes, data and pages (the user can read, change, open or delete them). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(close: () -> Unit) {
    // The file being edited: a new note has an empty path.
    var editing by remember { mutableStateOf<StoredFile?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Files") },
                navigationIcon = { IconButton(onClick = close) { Ic(R.drawable.ic_back, "Back") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (Files.list.isEmpty()) {
                Text(
                    "No files yet. Ask Llama Chat to remember something, to keep a timetable for its scheduled tasks, or to make a chart or a small app.",
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            val date = remember { SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()) }
            Files.list.forEach { f ->
                // A preview of a text file's start, read once per change.
                val start = remember(f.path, f.updated) { if (f.page || f.size > 2_000_000) null else Files.text(f.path)?.take(400) }
                Column(
                    Modifier.fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                        .clickable { if (f.page) Browser.show(f.path) else editing = f }
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(f.path, style = MaterialTheme.typography.titleMedium)
                    if (start != null) Text(start, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            (if (f.page) "Page · " else "") + "${Files.size(f.size)} · ${date.format(Date(f.updated))}",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline,
                        )
                        if (f.page) Pill("Edit") { editing = f }
                    }
                }
            }
            OutlinedButton(onClick = { editing = StoredFile("", 0, 0) }) { Text("New note") }
        }
    }
    editing?.let { f -> FileEditor(f) { editing = null } }
}

@Composable
internal fun FileEditor(file: StoredFile, done: () -> Unit) {
    val new = file.path.isEmpty()
    var path by remember { mutableStateOf(if (new) "notes/" else file.path) }
    // A long file would make the text field crawl: it's shown cut, and can't be saved from here.
    val whole = remember(file.path) { if (new) "" else Files.text(file.path).orEmpty() }
    val tooLong = whole.length > 100_000
    var text by remember { mutableStateOf(if (tooLong) whole.take(100_000) else whole) }
    var deleting by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = done,
        modifier = Modifier.imePadding(),
        title = { Text(if (new) "New note" else "File") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(path, { path = it }, label = { Text("Path") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(text, { text = it }, label = { Text("Text") }, readOnly = tooLong, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 360.dp))
                if (tooLong) Text("Too long to change here: ask Llama Chat to.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
        },
        confirmButton = {
            TextButton(enabled = !tooLong && path.trim().trimEnd('/').contains(Regex("[^/]$")) && text.isNotBlank(), onClick = {
                runCatching {
                    val p = Files.clean(path).let { if (new && !it.contains('.')) "$it.md" else it }
                    Files.write(p, text)
                    if (!new && p != Files.clean(file.path)) Files.delete(file.path)
                }
                done()
            }) { Text("Save") }
        },
        dismissButton = {
            if (!new) TextButton(onClick = { deleting = true }) { Text("Delete") } else TextButton(onClick = done) { Text("Cancel") }
        },
    )
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete “${file.path}”?") },
            confirmButton = { TextButton(onClick = { Files.delete(file.path); deleting = false; done() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        )
    }
}
