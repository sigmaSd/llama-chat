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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** The drawer's Reminders screen: reminders on top, scheduled tasks below. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemindersScreen(close: () -> Unit) {
    val context = LocalContext.current
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val askNotifications = {
        if (!Schedules.canNotify() && Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Reminders") },
                navigationIcon = { IconButton(onClick = close) { Ic(R.drawable.ic_back, "Back") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RemindersSection(askNotifications)
            HorizontalDivider()
            SchedulesSection(askNotifications)
            // Read again when the user comes back from the settings.
            var free by remember { mutableStateOf(Schedules.runsFreely()) }
            androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
                free = Schedules.runsFreely()
                onPauseOrDispose { }
            }
            if (!free && Schedules.needsBackground()) {
                HorizontalDivider()
                Text(
                    "Android may hold these back while Llama Chat is in the background, until you open it." +
                        if (Build.MANUFACTURER.equals("xiaomi", ignoreCase = true)) " On this phone, also turn on Autostart in the app's settings." else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
                OutlinedButton(onClick = {
                    runCatching {
                        context.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
                    }.onFailure {
                        runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }
                    }
                }) { Text("Let it run in the background") }
            }
            if (Build.VERSION.SDK_INT >= 31 && !context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() && (Schedules.list.isNotEmpty() || Schedules.reminders.isNotEmpty())) {
                HorizontalDivider()
                Text(
                    "Android may delay these by a few minutes unless Llama Chat may set alarms.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
                OutlinedButton(onClick = {
                    runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))) }
                }) { Text("Allow alarms") }
            }
        }
    }
}

@Composable
private fun ReminderRow(r: Reminder, fmt: SimpleDateFormat) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(r.text, style = MaterialTheme.typography.bodyLarge)
            Text(fmt.format(Date(r.at)) + if (r.alarm) " · rings" else "", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        IconButton(onClick = { Schedules.dismissReminder(r.id) }) { Ic(R.drawable.ic_delete, "Remove") }
    }
}

/** Reminders set together, as one row that opens to the list. */
@Composable
private fun ReminderGroup(g: List<Reminder>, fmt: SimpleDateFormat) {
    var open by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    val first = g.first()
    val title = first.group.ifBlank { first.text.replace(Regex("\\(.*?\\)"), "").trim() }
    Column(
        Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(
            "${g.size} reminders · next ${fmt.format(Date(first.at))}" + g.count { it.alarm }.let { n -> if (n == 0) "" else if (n == g.size) " · ring" else " · $n ring" },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        if (open) g.forEach { r -> ReminderRow(r, fmt) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (open) "Hide" else "Show all") { open = !open }
            Pill("Delete all") { clearing = true }
        }
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text("Delete the ${g.size} reminders of “$title”?") },
            confirmButton = { TextButton(onClick = { g.forEach { Schedules.dismissReminder(it.id) }; clearing = false }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RemindersSection(askNotifications: () -> Unit) {
    var adding by remember { mutableStateOf(false) }
    Text("Reminders", style = MaterialTheme.typography.titleMedium)
    if (Schedules.reminders.isEmpty()) {
        Text(
            "None yet. Ask in a chat (“remind me at 6 to call mom”) or add one here.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline,
        )
    }
    val fmt = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())
    // A batch (a month of prayer times) shows as one row, so the other reminders stay in sight: by the label
    // the model gave it, or by a text that repeats.
    val (groups, single) = Schedules.reminders.sortedBy { it.at }.groupBy { it.group.ifBlank { reminderKind(it.text) } }.values
        .partition { it.first().group.isNotBlank() || it.size >= 3 }
    single.flatten().sortedBy { it.at }.forEach { r -> ReminderRow(r, fmt) }
    groups.sortedBy { it.first().at }.forEach { g -> ReminderGroup(g, fmt) }
    OutlinedButton(onClick = { askNotifications(); adding = true }) { Text("Add a reminder") }
    if (adding) ReminderEditor { text, at, alarm ->
        adding = false
        if (text != null) Schedules.remind(text, at, alarm)
    }
    if (Schedules.reminders.any { it.alarm } && !Schedules.canRingFullScreen()) {
        val context = LocalContext.current
        Text(
            "Reminders that ring show full screen on the lock screen only if Llama Chat may do so.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline,
        )
        OutlinedButton(onClick = {
            runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}"))) }
        }) { Text("Allow full screen") }
    }
}

/** A reminder's text, day (today, tomorrow or a date) and time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderEditor(onDone: (String?, Long, Boolean) -> Unit) {
    val now = LocalDateTime.now()
    var text by remember { mutableStateOf("") }
    var alarm by remember { mutableStateOf(false) }
    var day by remember { mutableStateOf(LocalDate.now()) }
    var picking by remember { mutableStateOf(false) }
    val time = rememberTimePickerState((now.hour + 1) % 24, 0, is24Hour = true)
    if (now.hour == 23 && day == LocalDate.now()) day = day.plusDays(1)
    val at = LocalDateTime.of(day, LocalTime.of(time.hour, time.minute))
    val future = at.isAfter(LocalDateTime.now())
    AlertDialog(
        onDismissRequest = { onDone(null, 0, false) },
        confirmButton = {
            TextButton(enabled = text.isNotBlank() && future, onClick = {
                onDone(text.trim(), at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), alarm)
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = { onDone(null, 0, false) }) { Text("Cancel") } },
        title = { Text("New reminder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // The time input takes the focus otherwise; the text comes first.
                val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                OutlinedTextField(
                    text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text("Remind me to") }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences),
                )
                androidx.compose.runtime.LaunchedEffect(Unit) { kotlinx.coroutines.delay(150); focus.requestFocus() } // after the time input took it
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val today = LocalDate.now()
                    FilterChip(day == today, { day = today }, label = { Text("Today") })
                    FilterChip(day == today.plusDays(1), { day = today.plusDays(1) }, label = { Text("Tomorrow") })
                    val other = day != today && day != today.plusDays(1)
                    FilterChip(other, { picking = true }, label = {
                        Text(if (other) day.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM")) else "Another day")
                    })
                }
                TimeInput(time)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ring like an alarm", Modifier.weight(1f))
                    Switch(checked = alarm, onCheckedChange = { alarm = it })
                }
                if (!future) Text("That time has passed.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        },
    )
    if (picking) {
        val zone = java.time.ZoneOffset.UTC
        val state = rememberDatePickerState(
            initialSelectedDateMillis = day.atStartOfDay(zone).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) =
                    !java.time.Instant.ofEpochMilli(utcTimeMillis).atZone(zone).toLocalDate().isBefore(LocalDate.now())
            },
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { day = java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
                    picking = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}

/** Scheduled tasks: the list, each with Run now, a switch and its editor. */
@Composable
private fun SchedulesSection(askNotifications: () -> Unit) {
    var editing by remember { mutableStateOf<Schedule?>(null) }

    Text("Scheduled tasks", style = MaterialTheme.typography.titleMedium)
    Text(
        "Requests that run by themselves, answered as a notification: “every morning, the weather and my calendar”. " +
            "Ask for one in a chat, or add it here. Phone actions are never done on a schedule, except reminders and files.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.outline,
    )
    Schedules.list.filter { !it.isPage }.forEach { s ->
        Column(
            Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.whenText + (s.modelText?.let { " · $it" } ?: if (s.local) " · local models only" else ""), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(s.prompt, style = MaterialTheme.typography.bodyMedium, maxLines = 3)
                }
                Switch(checked = s.enabled, onCheckedChange = { Schedules.put(s.copy(enabled = it)) })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Run now") { askNotifications(); Schedules.runHere(s.id) }
                Pill("Edit") { editing = s }
                Pill("Delete") { Schedules.remove(s.id) }
            }
        }
    }
    OutlinedButton(onClick = { editing = Schedule(java.util.UUID.randomUUID().toString(), "", 7, 30) }) { Text("Add a scheduled task") }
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
    // Once a month on this day; 0 for the days of the week.
    var monthDay by remember { mutableStateOf(start.monthDay) }
    var local by remember { mutableStateOf(start.local) }
    var model by remember { mutableStateOf(start.model) }
    // (a cloud one can't run what's for local models)
    val kept = model?.takeUnless { r -> local && Local.of(r, Prefs.current)?.let(Local::of) != true }
    val time = rememberTimePickerState(start.hour, start.minute, is24Hour = true)
    AlertDialog(
        onDismissRequest = { onDone(null) },
        confirmButton = {
            TextButton(enabled = prompt.isNotBlank(), onClick = {
                onDone(start.copy(prompt = prompt.trim(), hour = time.hour, minute = time.minute, days = if (monthDay > 0) emptySet() else days, monthDay = monthDay, enabled = true, local = local, model = kept, effort = start.effort.takeIf { kept != null && kept == start.model }))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel") } },
        title = { Text(if (start.prompt.isEmpty()) "New scheduled task" else "Scheduled task") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    prompt, { prompt = it }, Modifier.fillMaxWidth(), label = { Text("Request") },
                    placeholder = { Text("The weather today and my calendar") }, minLines = 2, maxLines = 8,
                )
                if (prompt.isEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        EXAMPLES.forEach { (label, text) -> Pill(label) { prompt = text } }
                    }
                }
                TimeInput(time)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(monthDay == 0, { monthDay = 0 }, label = { Text("Weekly") })
                    FilterChip(monthDay > 0, { if (monthDay == 0) monthDay = 1 }, label = { Text("Monthly") })
                }
                if (monthDay > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IconButton(onClick = { monthDay = if (monthDay <= 1) 28 else monthDay - 1 }) { Text("−", style = MaterialTheme.typography.titleLarge) }
                        Text("On the ${ordinal(monthDay)}", style = MaterialTheme.typography.titleMedium)
                        IconButton(onClick = { monthDay = if (monthDay >= 28) 1 else monthDay + 1 }) { Text("+", style = MaterialTheme.typography.titleLarge) }
                    }
                } else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Local models only")
                        Text("It never goes to a cloud model, even when one is picked by then.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                    Switch(checked = local, onCheckedChange = { local = it })
                }
                UseModel("Model", "What runs it.", kept, if (local) "A local one" else "The one picked by then", if (local) Models.chat.filter(Local::of) else Models.chat) { model = it }
            }
        },
    )
}
