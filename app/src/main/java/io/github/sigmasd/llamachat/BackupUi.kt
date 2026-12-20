package io.github.sigmasd.llamachat

import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.ui.draw.clip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Settings → Backup: back up now, every day into a folder, and restore. */
@Composable
fun BackupSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf(Backup.folder(context)) }
    var last by remember { mutableLongStateOf(Backup.last(context)) }
    var error by remember { mutableStateOf(Backup.lastError(context)) }
    val date = remember { SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()) }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)!!.use { Backup.write(context, it) }
                }.fold({ (info, bytes) -> "Backed up: ${info.text()} · ${Files.size(bytes)}" }, { "Couldn't back up: ${it.message}" })
            }
            busy = false
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        }
    }
    val pickFolder = backupFolderPicker(onStart = { folder = it; busy = true }) {
        last = Backup.last(context)
        error = Backup.lastError(context)
        busy = false
    }

    Text(
        "Everything you made, in one file: artifacts and what they saved, chats, files, skills, reminders and " +
            "settings. Server keys and the email password aren't in it: you enter them again after a restore. " +
            "It isn't encrypted and holds your chats, so keep it somewhere private.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.outline,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = !busy, onClick = {
            save.launch("llama-chat-" + SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date()) + ".zip")
        }) { Text("Back up now") }
        RestoreButton()
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Back up every day")
            Text(
                when {
                    folder == null -> "Into a folder you choose, keeping the last 7"
                    error != null -> "The last one failed: $error"
                    last > 0 -> "Into ${folderName(folder!!)} · last ${date.format(Date(last))}"
                    else -> "Into ${folderName(folder!!)}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (error != null && folder != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline,
            )
        }
        Switch(checked = folder != null, enabled = !busy, onCheckedChange = { on ->
            if (on) pickFolder() else {
                Backup.setDaily(context, null)
                folder = null
            }
        })
    }
}

/**
 * Picks the folder daily backups go to, and makes the first one now, so it's there from today: [onStart]
 * once the folder is set, [onDone] once that first backup is written (or failed: see [Backup.lastError]).
 */
@Composable
private fun backupFolderPicker(onStart: (Uri) -> Unit = {}, onDone: () -> Unit = {}): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { Backup.setDaily(context, uri) }.onFailure {
            Toast.makeText(context, "Couldn't use that folder: ${it.message}", Toast.LENGTH_LONG).show()
            return@rememberLauncherForActivityResult
        }
        onStart(uri)
        scope.launch {
            withContext(Dispatchers.IO) { Backup.toFolder(context) }
            Backup.lastError(context)?.let { Toast.makeText(context, "The first backup failed: $it", Toast.LENGTH_LONG).show() }
            onDone()
        }
    }
    return { pick.launch(null) }
}

/**
 * Asked once, on a new chat, when there's something to lose and no backup yet: a folder for daily backups,
 * so uninstalling, a reset or a new phone doesn't take the chats. "Not now" doesn't ask again (Settings still can).
 */
@Composable
fun BackupAsk(chats: Int, artifacts: Int) {
    val context = LocalContext.current
    var shown by remember { mutableStateOf(Backup.shouldAsk(context, chats, artifacts)) }
    if (!shown) return
    val pick = backupFolderPicker(onStart = { shown = false }) {
        if (Backup.lastError(context) == null) Toast.makeText(context, "Backed up: every day from now on", Toast.LENGTH_SHORT).show()
    }
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.padding(top = 24.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).border(1.dp, colors.outlineVariant, RoundedCornerShape(16.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Back up your chats?", style = MaterialTheme.typography.titleSmall)
        Text(
            "Uninstalling or a new phone loses them. Llama Chat can save a backup every day into a folder you choose, " +
                "keeping the last 7: pick one that's synced (Drive, Syncthing) to have them off the phone too.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.outline,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = { Backup.decline(context); shown = false }) { Text("Not now") }
            Button(onClick = pick) { Text("Choose folder") }
        }
    }
}

/** The folder's name as the user knows it (Download, a Drive folder). */
private fun folderName(uri: Uri) =
    runCatching { DocumentsContract.getTreeDocumentId(uri).substringAfterLast(':').substringAfterLast('/') }.getOrNull()?.ifBlank { null } ?: "your folder"

/**
 * Restore…: picks a backup, says what's in it, and restores it ([Backup.restore]) the way the user chooses.
 * Also on the empty first chat, for a new phone.
 */
@Composable
fun RestoreButton(text: String = "Restore…", outlined: Boolean = true) {
    val context = LocalContext.current
    var picked by remember { mutableStateOf<Pair<Uri, BackupInfo>?>(null) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { context.contentResolver.openInputStream(uri)!!.use(Backup::read) }
            .onSuccess { picked = uri to it }
            .onFailure { Toast.makeText(context, "Can't restore it: ${it.message}", Toast.LENGTH_LONG).show() }
    }
    val launch = { open.launch(arrayOf("application/zip", "application/octet-stream")) }
    if (outlined) OutlinedButton(onClick = launch) { Text(text) } else Button(onClick = launch) { Text(text) }

    picked?.let { (uri, info) ->
        val date = remember { SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()) }
        val here = remember { Backup.info(context) }
        AlertDialog(
            onDismissRequest = { picked = null },
            title = { Text("Restore this backup?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("From ${date.format(Date(info.created))}: ${info.text()}, and settings.")
                    Text(
                        "Replace: this phone ends up like the backup (here now: ${here.text()}). " +
                            "Add missing: what's here stays, and what's only in the backup is added. " +
                            "Llama Chat restarts either way.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            },
            confirmButton = {
                Row {
                    TextButton(onClick = { Backup.restore(context, uri, replace = false) }) { Text("Add missing") }
                    TextButton(onClick = { Backup.restore(context, uri, replace = true) }) { Text("Replace") }
                }
            },
            dismissButton = { TextButton(onClick = { picked = null }) { Text("Cancel") } },
        )
    }
}
