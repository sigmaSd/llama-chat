package io.github.sigmasd.llamachat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** The tools for people, by what they touch: each one's name and what it lets the model do. */
object ToolList {
    val groups: List<Pair<String, List<Pair<String, String>>>> = listOf(
        "Your private things" to listOf(
            "search_email" to "Search your Gmail",
            "read_email" to "Read an email, and save its attachments",
            "read_notifications" to "Read the notifications the phone got",
            "read_calendar" to "Read your calendar",
            "read_contacts" to "Look up your contacts",
            "get_location" to "Get your approximate location",
        ),
        "Files" to listOf(
            "read_file" to "Read its files and notes",
            "write_file" to "Write files, notes and pages",
            "edit_file" to "Change part of a file",
            "delete_file" to "Delete a file (you confirm)",
        ),
        "Web" to listOf(
            "web_search" to "Search the web",
            "read_page" to "Read a web page",
            "browse" to "Open a page in its browser",
            "browser_click" to "Click on the browser's page",
            "browser_type" to "Type on the browser's page",
            "browser_screenshot" to "See the browser's page as a picture",
            "open_page" to "Open a site or one of its own pages in the app",
            "open_url" to "Open a link in your browser app (you confirm)",
            "ping" to "Ping a computer or a site",
        ),
        "Messages and calls" to listOf(
            "draft_message" to "Prepare a text or WhatsApp message (you send it)",
            "draft_email" to "Prepare an email (you send it)",
            "call" to "Open the dialer with a number",
        ),
        "Reminders and scheduled tasks" to listOf(
            "remind" to "Set reminders (you confirm)",
            "delete_reminders" to "Delete reminders (you confirm)",
            "set_alarm" to "Set an alarm in the Clock app (you confirm)",
            "set_timer" to "Start a timer (you confirm)",
            "add_calendar_event" to "Prepare a calendar event (you save it)",
            "schedule_task" to "Schedule a request to run by itself (you confirm)",
            "list_scheduled_tasks" to "List the scheduled tasks and reminders",
            "delete_scheduled_task" to "Delete a scheduled task (you confirm)",
        ),
        "The phone" to listOf(
            "open_app" to "Open an app",
            "directions" to "Show a place in the maps app (you confirm)",
            "media" to "Play, pause and skip what's playing",
            "do_not_disturb" to "Turn Do Not Disturb on or off (you confirm)",
            "flashlight" to "Turn the flashlight on or off",
            "copy_text" to "Copy text to the clipboard",
        ),
        "Terminal" to listOf(
            "termux" to "Run commands in the Termux app, a Linux terminal (you confirm)",
        ),
        "Artifacts, skills and agents" to listOf(
            "save_artifact" to "Keep a page it made as an artifact",
            "artifacts" to "List your artifacts, change or publish one, and look in the gallery",
            "publish_artifact" to "Get an artifact ready for the gallery (you publish it)",
            "publish_skill" to "Get a skill ready for the gallery (you publish it)",
            "install_skill" to "Add a skill (you confirm)",
            "agent" to "Hand a task to an agent",
            "list_models" to "See which models there are, to hand work to one",
            "wait" to "Wait a moment, or for background work",
            "new_chat" to "Go on in a new chat",
            "calculate" to "Run a calculation",
        ),
    )

    /** What's off and what's kept for local models, for Settings: "39 on, 2 off, 5 for local models only". */
    fun summary(p: Settings): String {
        val all = groups.flatMap { it.second }.map { it.first }
        val off = all.count { !p.has(it) }
        val local = all.count { it in p.toolsLocal && p.has(it) }
        return "${all.size - off} on" + (if (off > 0) ", $off off" else "") + if (local > 0) ", $local for local models only" else ""
    }
}

/** Each tool, to turn off or keep for local models. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsScreen(close: () -> Unit) {
    val s by Prefs.state.collectAsState()
    val colors = MaterialTheme.colorScheme
    fun keep(names: List<String>, on: Boolean) = Prefs.update { it.copy(toolsLocal = if (on) it.toolsLocal + names else it.toolsLocal - names.toSet()) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Tools") },
                navigationIcon = { IconButton(onClick = close) { Ic(R.drawable.ic_back, "Back") } },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(
                    "What the model can do on your phone. A tool marked “Local only” is given only to models running on your own computers (Settings → Servers says which). " +
                        "What a local chat saves to a file can still be read by a cloud model.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.outline,
                )
            }
            ToolList.groups.forEach { (title, tools) ->
                val names = tools.map { it.first }
                item(key = title) {
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        val all = names.all { it in s.toolsLocal }
                        Pill(if (all) "None local only" else "All local only") { keep(names, !all) }
                    }
                }
                items(tools.size, key = { names[it] }) { i ->
                    val (name, about) = tools[i]
                    val on = s.has(name)
                    Column(Modifier.fillMaxWidth().border(1.dp, colors.outlineVariant, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(Tools.title(name), style = MaterialTheme.typography.bodyLarge, color = if (on) colors.onSurface else colors.outline)
                                Text(about, style = MaterialTheme.typography.bodySmall, color = colors.outline)
                            }
                            Switch(
                                checked = on,
                                onCheckedChange = { v -> Prefs.update { it.with(name, v) } },
                                modifier = Modifier.semantics { contentDescription = Tools.title(name) },
                            )
                        }
                        if (on) {
                            val local = name in s.toolsLocal
                            FilterChip(
                                selected = local,
                                onClick = { keep(listOf(name), !local) },
                                label = { Text("Local only") },
                                leadingIcon = if (local) ({ Ic(R.drawable.ic_check, null) }) else null,
                            )
                            if (name == "termux") TermuxSetup()
                        }
                    }
                }
            }
            item { Text("", Modifier.padding(bottom = 24.dp)) }
        }
    }
}
