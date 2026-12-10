package io.github.sigmasd.llamachat

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The notes the model keeps (and the user can read, change or delete). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesScreen(close: () -> Unit) {
    // The note being edited: a new one is ("", "").
    var editing by remember { mutableStateOf<Note?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Notes") },
                navigationIcon = { IconButton(onClick = close) { Ic(R.drawable.ic_back, "Back") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (Notes.list.isEmpty()) {
                Text(
                    "No notes yet. Ask Llama Chat to remember something, or to keep a timetable for its scheduled tasks.",
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            val date = remember { SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()) }
            Notes.list.forEach { n ->
                Column(
                    Modifier.fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                        .clickable { editing = n }
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(n.name, style = MaterialTheme.typography.titleMedium)
                    Text(n.text, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "${n.text.lines().size} lines · ${date.format(Date(n.updated))}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }
            OutlinedButton(onClick = { editing = Note("", "", 0) }) { Text("New note") }
        }
    }
    editing?.let { n -> NoteEditor(n) { editing = null } }
}

@Composable
private fun NoteEditor(note: Note, done: () -> Unit) {
    var name by remember { mutableStateOf(note.name) }
    var text by remember { mutableStateOf(note.text) }
    var deleting by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = done,
        modifier = Modifier.imePadding(),
        title = { Text(if (note.name.isEmpty()) "New note" else "Note") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(text, { text = it }, label = { Text("Text") }, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 360.dp))
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && text.isNotBlank(), onClick = {
                if (note.name.isNotEmpty() && !note.name.equals(name.trim(), ignoreCase = true)) Notes.delete(note.name)
                Notes.put(name, text)
                done()
            }) { Text("Save") }
        },
        dismissButton = {
            if (note.name.isNotEmpty()) TextButton(onClick = { deleting = true }) { Text("Delete") } else TextButton(onClick = done) { Text("Cancel") }
        },
    )
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete “${note.name}”?") },
            confirmButton = { TextButton(onClick = { Notes.delete(note.name); deleting = false; done() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        )
    }
}
