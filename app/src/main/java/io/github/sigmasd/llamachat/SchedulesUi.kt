package io.github.sigmasd.llamachat

import android.Manifest
import android.app.AlarmManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Settings → Scheduled tasks: the list, each with Run now, a switch and its editor; reminders below. */
@Composable
fun SchedulesSection() {
    val context = LocalContext.current
    var editing by remember { mutableStateOf<Schedule?>(null) }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun askNotifications() {
        if (!Schedules.canNotify() && Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    Text("Scheduled tasks", style = MaterialTheme.typography.titleMedium)
    Text(
        "Requests that run by themselves, answered as a notification: “every morning, the weather and my calendar”. " +
            "Ask for one in a chat, or add it here. Phone actions are never done on a schedule.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.outline,
    )
    Schedules.list.forEach { s ->
        Column(
            Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.whenText, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(s.prompt, style = MaterialTheme.typography.bodyMedium, maxLines = 3)
                }
                Switch(checked = s.enabled, onCheckedChange = { Schedules.put(s.copy(enabled = it)) })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Run now") { askNotifications(); Schedules.run(s.id) }
                Pill("Edit") { editing = s }
                Pill("Delete") { Schedules.remove(s.id) }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { editing = Schedule(java.util.UUID.randomUUID().toString(), "", 7, 30) }) { Text("Add a scheduled task") }
    }
    if (Build.VERSION.SDK_INT >= 31 && !context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() && (Schedules.list.isNotEmpty() || Schedules.reminders.isNotEmpty())) {
        TextButton(onClick = {
            runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))) }
        }) { Text("Run them on the minute (allow alarms)") }
    }
    if (Schedules.reminders.isNotEmpty()) {
        Text("Reminders", style = MaterialTheme.typography.labelLarge)
        val fmt = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())
        Schedules.reminders.sortedBy { it.at }.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.text, style = MaterialTheme.typography.bodyMedium)
                    Text(fmt.format(Date(r.at)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                }
                TextButton(onClick = { Schedules.dismissReminder(r.id) }) { Text("Remove") }
            }
        }
    }
    editing?.let { s ->
        ScheduleEditor(s, onDone = { done ->
            editing = null
            if (done != null) {
                askNotifications()
                Schedules.put(done)
            }
        })
    }
}

/** Ready-made requests for the editor. */
private val EXAMPLES = listOf(
    "Morning brief" to "Good morning: give me today's weather where I am and what's in my calendar today.",
    "Notification digest" to "Summarize the notifications I got today, grouped by app; skip the unimportant ones.",
    "News" to "Search the news and give me the five most important stories of the day, with links.",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleEditor(start: Schedule, onDone: (Schedule?) -> Unit) {
    var prompt by remember { mutableStateOf(start.prompt) }
    var days by remember { mutableStateOf(start.days) }
    val time = rememberTimePickerState(start.hour, start.minute, is24Hour = true)
    AlertDialog(
        onDismissRequest = { onDone(null) },
        confirmButton = {
            TextButton(enabled = prompt.isNotBlank(), onClick = {
                onDone(start.copy(prompt = prompt.trim(), hour = time.hour, minute = time.minute, days = days, enabled = true))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel") } },
        title = { Text(if (start.prompt.isEmpty()) "New scheduled task" else "Scheduled task") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    prompt, { prompt = it }, Modifier.fillMaxWidth(), label = { Text("Request") },
                    placeholder = { Text("The weather today and my calendar") }, minLines = 2,
                )
                if (prompt.isEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        EXAMPLES.forEach { (label, text) -> Pill(label) { prompt = text } }
                    }
                }
                TimeInput(time)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DAY_NAMES.forEachIndexed { i, d ->
                        val day = i + 1
                        FilterChip(
                            selected = days.isEmpty() || day in days,
                            onClick = {
                                val all = if (days.isEmpty()) (1..7).toSet() else days
                                val next = if (day in all) all - day else all + day
                                days = if (next.size == 7 || next.isEmpty()) emptySet() else next
                            },
                            label = { Text(d.replaceFirstChar(Char::uppercase)) },
                        )
                    }
                }
            }
        },
    )
}
