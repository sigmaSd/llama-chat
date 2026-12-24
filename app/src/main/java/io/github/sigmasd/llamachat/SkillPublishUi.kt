package io.github.sigmasd.llamachat

import android.widget.Toast
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

/** What the user reads over before a skill is published ([SkillPublish]): all of its text, to change as they like. */
@Composable
fun SkillPublishView() {
    val skill = SkillPublish.reviewing ?: return
    if (!inFront()) return
    if (!remember(skill) { SkillPublish.waiting(skill) }) {
        SkillPublish.reviewing = null
        return
    }
    val close = { SkillPublish.reviewing = null }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = close) { Ic(R.drawable.ic_close, "Close") }
                    Text("Publish “$skill”", style = MaterialTheme.typography.titleLarge)
                }
                ReviewSkill(skill, close)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewSkill(skill: String, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var main by remember { mutableStateOf(SkillPublish.text(skill)) }
    var category by remember { mutableStateOf(SkillPublish.said(skill).first) }
    var changes by remember { mutableStateOf(SkillPublish.said(skill).second) }
    val files = remember { SkillPublish.files(skill).filter { it != "SKILL.md" } }
    var chosen by remember { mutableStateOf(files.toSet()) }
    var mine by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<String?>(null) }
    saved?.let { return Sent(it, SkillPublish.issue(Skills.header(main).first.orEmpty()), close) }
    val problems = remember(main, chosen) { SkillPublish.problems(main, chosen.sorted()) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Your model got this ready, and anyone will see it. Read all of it, and check that nothing private is left. You can change it here; your own skill stays as it is.", color = colors.outline)
        OutlinedTextField(
            // What they change is kept if they leave and come back.
            main, { main = it; Files.write("${SkillPublish.home(skill)}/SKILL.md", it) }, Modifier.fillMaxWidth(), label = { Text("SKILL.md") },
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        )
        if (files.isNotEmpty()) Column {
            Text("Its other files", style = MaterialTheme.typography.titleMedium)
            files.forEach { path ->
                var open by remember(path) { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = path in chosen, onCheckedChange = { chosen = if (it) chosen + path else chosen - path })
                    Text(path, Modifier.weight(1f).clickable { open = !open }.padding(vertical = 12.dp))
                    if (SkillPublish.isText(path)) TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Read") }
                }
                if (open && SkillPublish.isText(path)) SkillText(remember(path) { SkillPublish.text(skill, path) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Publish.CATEGORIES.forEach { c -> Pill(c, filled = c == category) { category = c; SkillPublish.store(skill, category, changes) } }
        }
        OutlinedTextField(changes, { changes = it.take(400); SkillPublish.store(skill, category, changes) }, Modifier.fillMaxWidth(), label = { Text("What's new (for an update)") })
        Row(Modifier.fillMaxWidth().clickable { mine = !mine }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = mine, onCheckedChange = null, Modifier.padding(8.dp))
            Text("I made this, or my model did for me, and I share it under the MIT license: anyone may use and change it.")
        }
        problems.forEach { Text(it, color = colors.error) }
        Pill(if (saving) "Saving…" else "Publish", filled = true, enabled = mine && !saving && category.isNotEmpty() && problems.isEmpty()) {
            saving = true
            scope.launch {
                try {
                    saved = SkillPublish.save(context, skill, chosen + "SKILL.md")
                } catch (e: Exception) {
                    Toast.makeText(context, "Couldn't save it: ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    saving = false
                }
            }
        }
    }
}

/** A skill's file, as the model reads it. */
@Composable
private fun SkillText(text: String) = SelectionContainer {
    Text(
        text,
        Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)).heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(12.dp),
        style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
    )
}

/** All a skill of the gallery says, to read before it's added or used. */
@Composable
fun SkillFiles(s: ShownSkill) = s.files.entries.sortedWith(compareBy({ it.key != "SKILL.md" }, { it.key })).forEach { (path, bytes) ->
    Text(path, style = MaterialTheme.typography.titleSmall)
    if (SkillPublish.isText(path)) SkillText(remember(s, path) { bytes.decodeToString() })
    else Text("${Files.size(bytes.size.toLong())}, not text", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
}

/** A skill of the gallery, before it's added: who wrote it, and all it says ([SkillGallery]). [use]: starts a chat with it, without adding it. */
@Composable
fun SkillInstallView(use: ((ShownSkill) -> Unit)? = null) {
    val o = SkillGallery.opening ?: return
    if (!inFront()) return
    val colors = MaterialTheme.colorScheme
    val s = o.skill
    val offered = s != null && o.error == null && !o.latest && !o.done
    AlertDialog(
        onDismissRequest = { SkillGallery.close() },
        title = {
            Column {
                Text(if (o.error != null) "Not added" else o.name)
                if (s != null) Text("skill by ${s.author} · version ${s.version}", style = MaterialTheme.typography.bodySmall, color = colors.outline)
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    o.error != null -> Text(o.error!!)
                    s == null -> Text("Getting it…")
                    o.done -> Text("It's in your skills. Ask for what it does, or type /${o.name}.")
                    o.latest -> Text("You have this version already.")
                    else -> {
                        Text(s.description)
                        Text(SkillGallery.WARNING, color = Color(0xFFE0A030))
                        o.have?.let {
                            Text(
                                if (it.author == null) "You have a skill of this name already: this replaces it. Export yours first if you want to keep it."
                                else "This replaces version ${it.version}, and any change you made to it.",
                                color = colors.error,
                            )
                        }
                        SkillFiles(s)
                    }
                }
            }
        },
        confirmButton = {
            if (offered && use != null) TextButton(enabled = !o.busy, onClick = { SkillGallery.close(); use(s!!) }) { Text("Use once") }
            if (offered) TextButton(enabled = !o.busy, onClick = { SkillGallery.install(o) }) { Text(if (o.busy) "Adding…" else if (o.have != null) "Replace" else "Add skill") }
        },
        dismissButton = { TextButton(onClick = { SkillGallery.close() }) { Text(if (offered || s == null && o.error == null) "Cancel" else "Close") } },
    )
}
