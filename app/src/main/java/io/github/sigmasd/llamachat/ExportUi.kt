package io.github.sigmasd.llamachat

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Exports the chat [c]: as text to read, or whole, as a file Llama Chat opens again. */
@Composable
fun ExportDialog(c: Conversation, close: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var file by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    val read = remember(c) { Export.read(c) }

    @Composable
    fun Choice(selected: Boolean, title: String, about: String, pick: () -> Unit) {
        Row(Modifier.fillMaxWidth().clickable(onClick = pick).padding(vertical = 6.dp)) {
            RadioButton(selected = selected, onClick = pick)
            Column(Modifier.weight(1f).padding(top = 12.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(about, style = MaterialTheme.typography.bodySmall, color = colors.outline)
            }
        }
    }

    AlertDialog(
        onDismissRequest = close,
        title = { Text("Export the chat") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Choice(!file, "As text", "To read or send to someone. Its pictures are left out.") { file = false }
                if (!file) {
                    Row(Modifier.fillMaxWidth().clickable { details = !details }.padding(start = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = details, onCheckedChange = { details = it })
                        Text("With the thinking and what each step gave", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Choice(file, "As a Llama Chat file", "The whole chat with its pictures, the model and the settings it ran with. Share it into Llama Chat to go on with it there, or send it to find out what went wrong.") { file = true }
                if (read != null && (file || details)) {
                    Text(
                        "This chat read $read: what it read is in the export.",
                        Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                runCatching { if (file) Export.shareChat(context, c) else Export.shareText(context, c, details) }
                    .onFailure { Toast.makeText(context, "Couldn't export it: ${it.message}", Toast.LENGTH_LONG).show() }
                close()
            }) { Text("Share") }
        },
        dismissButton = {
            Row {
                if (!file) {
                    TextButton(onClick = {
                        runCatching { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(c.title, Export.markdown(c, details))) }
                            .onFailure { Toast.makeText(context, "Too long to copy: share it instead.", Toast.LENGTH_LONG).show() }
                        close()
                    }) { Text("Copy") }
                }
                TextButton(onClick = close) { Text("Cancel") }
            }
        },
    )
}
