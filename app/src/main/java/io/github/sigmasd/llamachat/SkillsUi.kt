package io.github.sigmasd.llamachat

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The user's skills (Skills.kt): read or change one, export it as a .zip, import one, delete one. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SkillsScreen(close: () -> Unit, publish: (Skill) -> Unit = {}, run: (Skill) -> Unit) {
    val context = LocalContext.current
    // Read again whenever the files change (the model writes a skill, an import adds one).
    val skills = remember(Files.list.toList()) { Skills.list() }
    var editing by remember { mutableStateOf<StoredFile?>(null) }
    var publishing by remember { mutableStateOf<Skill?>(null) }
    var deleting by remember { mutableStateOf<Skill?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val said = try {
            "Added the skill “${Skills.import(context, uri).name}”"
        } catch (e: Exception) {
            "Couldn't import it: ${e.message ?: e}"
        }
        Toast.makeText(context, said, Toast.LENGTH_LONG).show()
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Skills") },
                navigationIcon = { IconButton(onClick = close) { Ic(R.drawable.ic_back, "Back") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (skills.isEmpty()) {
                Text(
                    "No skills yet. When a chat has set something up the way you like it, ask Llama Chat to make it a skill: it can then do it again from one sentence, or when you type /its-name, on this phone or another one (Export, then Import there).",
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            Row { Pill("Browse the gallery") { Browser.show(Gallery.SITE + "skills/") } }
            skills.forEach { s ->
                Column(
                    Modifier.fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                        .clickable { editing = stored(s) }
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(s.name, style = MaterialTheme.typography.titleMedium)
                    s.author?.let { Text("From the gallery, by $it · version ${s.version}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline) }
                    Text(s.description, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Only when I run it", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = s.manual, onCheckedChange = { Skills.setManual(s, it) })
                    }
                    FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("Run", filled = true) { run(s) }
                        Pill("Export") {
                            try {
                                Skills.export(context, s)
                            } catch (e: Exception) {
                                Toast.makeText(context, "Couldn't export it: ${e.message ?: e}", Toast.LENGTH_LONG).show()
                            }
                        }
                        if (s.author == null) Pill("Publish") { publishing = s } else Pill("Update", filled = GalleryUpdates.newer(s)) { SkillGallery.open(s.name) }
                        Pill("Delete") { deleting = s }
                    }
                }
            }
            OutlinedButton(onClick = { pick.launch(arrayOf("application/zip", "text/markdown", "text/plain", "application/octet-stream")) }) { Text("Import a skill") }
        }
    }
    editing?.let { f -> FileEditor(f) { editing = null } }
    publishing?.let { s ->
        AlertDialog(
            onDismissRequest = { publishing = null },
            title = { Text("Publish “${s.name}”?") },
            text = {
                Text(
                    "Your model gets it ready in a copy: it takes out what is only yours (places, times, names) and has the skill ask for it instead.\n\n" +
                        "Then you read it over. Nothing is public until you send it on GitHub, where you need an account.",
                )
            },
            confirmButton = { TextButton(onClick = { publishing = null; publish(s) }) { Text("Get it ready") } },
            dismissButton = { TextButton(onClick = { publishing = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { s ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${s.name}”?") },
            text = { Text("Export it first if you may want it back.") },
            confirmButton = { TextButton(onClick = { Files.delete(s.folder); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

private fun stored(s: Skill): StoredFile = Files.local(s.path).let { StoredFile(s.path, it.length(), it.lastModified()) }
