package io.github.sigmasd.llamachat

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.mutableStateListOf
import androidx.core.app.NotificationCompat
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.os.PersistableBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId

/** A prompt that runs by itself at a time of day, on some days (none: every day). */
data class Schedule(
    val id: String,
    val prompt: String,
    val hour: Int,
    val minute: Int,
    /** ISO days, 1 (Monday) to 7; empty for every day. */
    val days: Set<Int> = emptySet(),
    val enabled: Boolean = true,
    /** When it last ran to its end (or was set up): a time missed since then still runs that day. */
    val lastRun: Long = 0,
    /** Once a month on this day (1 to 28) instead of on [days]; 0 for not monthly. */
    val monthDay: Int = 0,
    /** An artifact's id: its page runs hidden ([PageRuns]) instead of a prompt; empty for a prompt. */
    val artifact: String = "",
    /** Only a local model runs it ([Local.pick]), whatever is picked by then. */
    val local: Boolean = false,
    /** The model that runs it, whatever is picked by then, and how hard it thinks; null: the picked one, as picked. */
    val model: ModelRef? = null,
    val effort: String? = null,
) {
    /** "Opus (Claude), high", or null when it has none of its own. */
    val modelText: String?
        get() = model?.let { r -> (Local.of(r, Prefs.current)?.let { Local.name(it) } ?: shortModel(r.model)) + (effort?.takeIf { it.isNotEmpty() }?.let { ", " + Thinking.name(it).lowercase().let { e -> if (e == "off") "no thinking" else e } }.orEmpty()) }

    val isPage get() = artifact.isNotEmpty()

    /** The request's start, cut at a word (a page's: its name). */
    val title: String
        get() = if (isPage) Artifacts.get(artifact)?.name ?: "A page" else prompt.lineSequence().first().let { if (it.length <= 60) it else it.take(60).substringBeforeLast(' ').trimEnd(',', '.', ';', ':') + "…" }

    /** "Every day at 07:00", "Mon Fri at 18:30". */
    val whenText: String
        get() = if (monthDay > 0) "Every month on the ${ordinal(monthDay)} at %02d:%02d".format(hour, minute) else (if (days.isEmpty() || days.size == 7) "Every day" else days.sorted().joinToString(" ") { DAY_NAMES[it - 1].replaceFirstChar(Char::uppercase) }) +
            " at %02d:%02d".format(hour, minute)

    fun next(after: LocalDateTime = LocalDateTime.now()): LocalDateTime {
        if (monthDay > 0) {
            val t = due(after)
            return if (t.isAfter(after)) t else due(after.plusMonths(1))
        }
        var t = after.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        if (!t.isAfter(after)) t = t.plusDays(1)
        while (days.isNotEmpty() && t.dayOfWeek.value !in days) t = t.plusDays(1)
        return t
    }

    /** Today's time if it has passed without a run (the phone was off, or Android didn't let it run). */
    fun missed(now: LocalDateTime = LocalDateTime.now()): Boolean {
        if (!enabled) return false
        // A page plans days ahead: its last time, whenever it was in the past week, still runs.
        if (isPage) return lastRun < previous(now).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        // A monthly run still counts for a week (it prepares the month); a daily one for its day.
        val due = if (monthDay > 0) due(now).takeIf { !now.isAfter(it.plusDays(7)) } ?: return false
        else if (days.isNotEmpty() && now.dayOfWeek.value !in days) return false
        else now.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        return !due.isAfter(now) && lastRun < due.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    /** The last time it was due, up to now (a week back at most, for a page). */
    private fun previous(now: LocalDateTime): LocalDateTime {
        var t = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        if (t.isAfter(now)) t = t.minusDays(1)
        repeat(7) { if (days.isEmpty() || t.dayOfWeek.value in days) return t; t = t.minusDays(1) }
        return t
    }

    /** This month's time, for a monthly task. */
    private fun due(month: LocalDateTime): LocalDateTime =
        month.withDayOfMonth(monthDay.coerceAtMost(month.toLocalDate().lengthOfMonth())).withHour(hour).withMinute(minute).withSecond(0).withNano(0)
}

/** 1st, 2nd, 3rd, 4th… */
fun ordinal(n: Int) = "$n" + if (n % 100 in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }

/** A note to show at a time (no calendar needed). */
data class Reminder(
    val id: String,
    val text: String,
    val at: Long,
    /** Rings like an alarm until dismissed. */
    val alarm: Boolean = false,
    /** The label of the batch it was set in ("Fajr, December"), shown as one group; empty for none. */
    val group: String = "",
    /** The artifact whose page set it (its own, which it replaces), or empty. */
    val page: String = "",
)

val DAY_NAMES = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

/**
 * Scheduled tasks and reminders: kept in a JSON file, woken by the alarm manager (re-armed after a reboot
 * or an update), run as system jobs, answered as notifications that open the chat.
 */
object Schedules {
    private lateinit var app: Context
    private lateinit var file: File
    val list = mutableStateListOf<Schedule>()
    val reminders = mutableStateListOf<Reminder>()

    const val CHANNEL_RESULTS = "scheduled"
    const val CHANNEL_REMINDERS = "reminders"
    const val CHANNEL_ALARMS = "alarms"

    fun init(context: Context) {
        app = context.applicationContext
        file = File(app.filesDir, "schedules.json")
        try {
            val j = JSONObject(file.readText())
            j.optJSONArray("schedules")?.let { a ->
                for (i in 0 until a.length()) {
                    val s = a.getJSONObject(i)
                    val d = s.optJSONArray("days") ?: JSONArray()
                    list += Schedule(s.getString("id"), s.getString("prompt"), s.getInt("hour"), s.getInt("minute"), (0 until d.length()).map { d.getInt(it) }.toSet(), s.optBoolean("enabled", true), s.optLong("lastRun", System.currentTimeMillis()), s.optInt("monthDay"), s.optString("artifact"), s.optBoolean("local"), s.optString("model").takeIf { it.isNotEmpty() }?.let { ModelRef(s.optString("server"), it) }, s.opt("effort") as? String)
                }
            }
            j.optJSONArray("reminders")?.let { a ->
                for (i in 0 until a.length()) {
                    val r = a.getJSONObject(i)
                    reminders += Reminder(r.getString("id"), r.getString("text"), r.getLong("at"), r.optBoolean("alarm"), r.optString("group"), r.optString("page"))
                }
            }
        } catch (_: Exception) {
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_RESULTS, "Scheduled tasks", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_REMINDERS, "Reminders", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALARMS, "Reminders that ring", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(
                    android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM),
                    android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build(),
                )
                enableVibration(true)
            },
        )
        nm.deleteNotificationChannel("running") // WorkManager's, before 0.2.0
        // Some phones (Xiaomi's "autostart") never deliver the boot and update broadcasts to apps the user
        // hasn't let start on their own, which leaves the alarms gone: set them again whenever the app starts.
        rearm()
    }

    private fun persist() {
        val j = JSONObject()
            .put("schedules", JSONArray().apply {
                list.forEach { s ->
                    put(JSONObject().put("id", s.id).put("prompt", s.prompt).put("hour", s.hour).put("minute", s.minute).put("days", JSONArray(s.days.sorted())).put("enabled", s.enabled).put("lastRun", s.lastRun).put("monthDay", s.monthDay).put("artifact", s.artifact).put("local", s.local).put("server", s.model?.server).put("model", s.model?.model).put("effort", s.effort))
                }
            })
            .put("reminders", JSONArray().apply { reminders.forEach { put(JSONObject().put("id", it.id).put("text", it.text).put("at", it.at).put("alarm", it.alarm).put("group", it.group).put("page", it.page)) } })
        val tmp = File(file.path + ".tmp")
        tmp.writeText(j.toString())
        tmp.renameTo(file)
    }

    /** Adds or changes a schedule; a time that passed earlier today doesn't count as missed. */
    fun put(schedule: Schedule) {
        val s = schedule.copy(lastRun = System.currentTimeMillis())
        val i = list.indexOfFirst { it.id == s.id }
        if (i >= 0) list[i] = s else list += s
        persist()
        arm(s)
    }

    private fun ranToTheEnd(id: String) {
        val i = list.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        list[i] = list[i].copy(lastRun = System.currentTimeMillis())
        persist()
    }

    /** The chats of the runs going on now, by schedule: opening one shows it as it's written. */
    val live = mutableMapOf<String, Conversation>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * One run: a new chat with the prompt, answered with the tools, then a notification that opens it. A
     * run stopped halfway leaves no chat (the next try makes its own) and throws the cancellation on.
     */
    suspend fun execute(s: Schedule) {
        if (s.isPage) {
            val a = Artifacts.get(s.artifact) ?: return remove(s.id)
            PageRuns.run(app, a)
            ranToTheEnd(s.id)
            return
        }
        val own = s.model?.let { Local.of(it, Prefs.current) }
        if (s.model != null && own == null) {
            ranToTheEnd(s.id)
            return notify(CHANNEL_RESULTS, s.id.hashCode(), s.title, "Couldn't run: the server of its model, ${shortModel(s.model.model)}, isn't in the settings any more. Edit the task to pick another.", Intent(app, MainActivity::class.java))
        }
        val c = Conversation(Task.Chat).apply {
            persist = true
            unattended = true
            pinned = own
            effort = s.effort
            localOnly = s.local
            name = "⏰ " + s.title
        }
        live[s.id] = c
        try {
            c.send(Msg(Role.User, s.prompt))
            try {
                c.awaitIdle()
            } catch (e: kotlinx.coroutines.CancellationException) {
                c.persist = false // its last save would bring it back
                History.delete(c.id)
                throw e
            }
            ranToTheEnd(s.id)
            val answer = c.lastAnswer
            val text = answer?.error?.let { "Couldn't run: $it" } ?: answer?.content?.ifBlank { null } ?: "No answer."
            notify(CHANNEL_RESULTS, s.id.hashCode(), s.title, text, Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_CHAT, c.id))
        } finally {
            live.remove(s.id)
            c.close()
        }
    }

    /** Run now, pressed in the app: it runs here, kept going by the answering notification like any chat. */
    fun runHere(id: String) {
        val s = list.firstOrNull { it.id == id } ?: return
        if (id in live || s.artifact in PageRuns.running) return
        scope.launch { execute(s) }
    }

    /** The schedule that wakes an artifact's page, if it asked for one. */
    fun wakeOf(artifact: String) = list.firstOrNull { it.artifact == artifact }

    /**
     * Replaces the reminders an artifact's page set with [list] (text, time, rings), shown as a group with
     * the artifact's [name]. Times past are left out; the alarms are set in one go.
     */
    fun setPageReminders(page: String, name: String, list: List<Triple<String, Long, Boolean>>): Int {
        val now = System.currentTimeMillis()
        reminders.filter { it.page == page }.forEach { alarms().cancel(pending(Alarms.ACTION_REMIND, it.id)) }
        reminders.removeAll { it.page == page }
        val added = list.filter { it.second > now }.sortedBy { it.second }
            .map { (text, at, ring) -> Reminder(java.util.UUID.randomUUID().toString(), text, at, ring, name, page) }
        reminders += added
        persist()
        added.forEach(::arm)
        return added.size
    }

    /** An artifact was deleted: its wake and its reminders go with it. */
    fun forgetPage(page: String) {
        wakeOf(page)?.let { remove(it.id) }
        setPageReminders(page, "", emptyList())
    }

    /** Android stopped a run: try again in a couple of minutes, a few times. */
    fun retry(id: String, tries: Int) {
        if (tries >= 3) return
        at(System.currentTimeMillis() + 2 * 60_000, PendingIntent.getBroadcast(
            app, id.hashCode() + 1,
            Intent(app, Alarms::class.java).setAction(Alarms.ACTION_RETRY).putExtra("id", id).putExtra("tries", tries + 1),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ))
    }

    fun remove(id: String) {
        list.removeAll { it.id == id }
        persist()
        alarms().cancel(pending(Alarms.ACTION_RUN, id))
    }

    fun remind(text: String, at: Long, alarm: Boolean = false, group: String = ""): Reminder {
        val r = Reminder(java.util.UUID.randomUUID().toString(), text, at, alarm, group)
        reminders += r
        persist()
        arm(r)
        return r
    }

    fun dismissReminder(id: String) {
        reminders.removeAll { it.id == id }
        persist()
        alarms().cancel(pending(Alarms.ACTION_REMIND, id))
    }

    /** After a reboot, an update or a clock change: alarms are gone or wrong, so set them all again. */
    fun rearm() {
        list.forEach(::arm)
        // A time that passed today with no run (the phone was off, or Android held the app back) runs now.
        list.filter { it.missed() }.forEach { run(it.id) }
        val now = System.currentTimeMillis()
        reminders.toList().forEach { if (it.at < now - 60_000) fire(it) else arm(it) }
    }

    private fun alarms() = app.getSystemService(AlarmManager::class.java)

    private fun pending(action: String, id: String): PendingIntent =
        PendingIntent.getBroadcast(
            app, id.hashCode(),
            Intent(app, Alarms::class.java).setAction(action).putExtra("id", id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** Exact when Android lets us (always, but on Android 12 where the user can turn it off), else within a few minutes. */
    private fun at(time: Long, p: PendingIntent) {
        val am = alarms()
        if (canAlarmExactly()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, p)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, p)
    }

    private fun arm(s: Schedule) {
        val p = pending(Alarms.ACTION_RUN, s.id)
        if (!s.enabled) return alarms().cancel(p)
        at(s.next().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), p)
    }

    private fun arm(r: Reminder) {
        val p = pending(Alarms.ACTION_REMIND, r.id)
        val am = alarms()
        // One that rings is a clock alarm to Android: on time even when the phone (Xiaomi's above all) has
        // frozen the app in the background, which holds back its other alarms until it's opened. So is a quiet one
        // where that can happen, though the status bar may then show an alarm.
        if ((r.alarm || freezes()) && canAlarmExactly()) {
            val show = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            am.setAlarmClock(AlarmManager.AlarmClockInfo(r.at, show), p)
        } else {
            at(r.at, p)
        }
    }

    /** Runs a scheduled task now (its time came, or the user pressed Run now). */
    fun run(id: String, tries: Int = 0) {
        val js = app.getSystemService(JobScheduler::class.java)
        val jobId = id.hashCode()
        if (id in live || js.getPendingJob(jobId) != null) return // already waiting or running
        val page = list.firstOrNull { it.id == id }?.isPage == true
        fun job(expedited: Boolean) = JobInfo.Builder(jobId, ComponentName(app, ScheduledRun::class.java))
            // A page plans on the phone: it doesn't wait for a network (the model does).
            .setRequiredNetworkType(if (page) JobInfo.NETWORK_TYPE_NONE else JobInfo.NETWORK_TYPE_ANY)
            .setExtras(PersistableBundle().apply { putString("id", id); putInt("tries", tries) })
            .apply { if (expedited && Build.VERSION.SDK_INT >= 31) setExpedited(true) }
            .build()
        // Expedited runs right away; when Android has none left for the app, a plain job runs soon after.
        if (runCatching { js.schedule(job(true)) }.getOrNull() != JobScheduler.RESULT_SUCCESS) js.schedule(job(false))
    }

    internal fun ran(id: String) = list.firstOrNull { it.id == id }?.let(::arm)

    fun fire(r: Reminder) {
        val page = r.page.takeIf { it.isNotEmpty() }?.let(Artifacts::get)
        if (r.alarm) ring(r) else if (page != null) notify(CHANNEL_REMINDERS, r.id.hashCode(), page.name, r.text, Artifacts.intent(app, page))
        else notify(CHANNEL_REMINDERS, r.id.hashCode(), "Reminder", r.text, Intent(app, MainActivity::class.java))
        reminders.removeAll { it.id == r.id }
        persist()
        wakePages()
    }

    fun reminder(id: String) = reminders.firstOrNull { it.id == id }

    /** Android lets the app run in the background (not "optimized" for the battery). */
    fun runsFreely() = app.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(app.packageName)

    /** Whether a ringing reminder may show full screen over the lock screen (Android 14 asks the user). */
    fun canRingFullScreen() = Build.VERSION.SDK_INT < 34 || app.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    /** Android lets the app set exact alarms: a ringing reminder is then a clock alarm, on time whatever else holds. */
    fun canAlarmExactly() = Build.VERSION.SDK_INT < 31 || alarms().canScheduleExactAlarms()

    /**
     * Whether what's set here needs the app let run in the background. Reminders that ring don't: they're clock
     * alarms. Nor do pages' wakes, which plan days ahead and catch up ([wakePages]). Quiet reminders do only where exact
     * alarms are off; scheduled prompts do, for the network.
     */
    fun needsBackground() = list.any { it.enabled && !it.isPage } || reminders.any { !it.alarm } && !canAlarmExactly()

    /** Whether this phone may freeze the app while it's out of sight, holding back all alarms but clock ones. */
    private fun freezes() = Build.MANUFACTURER.lowercase() in FREEZERS && !runsFreely()

    /** Makers whose phones freeze apps in the background, beyond what Android does (dontkillmyapp.com). */
    private val FREEZERS = setOf("xiaomi", "redmi", "poco", "oppo", "realme", "oneplus", "vivo", "huawei", "honor", "samsung")

    /**
     * Pages whose wake was missed run now: called when a reminder comes, as the phone runs the app for it then, even
     * one that holds back everything else.
     */
    private fun wakePages() = list.filter { it.isPage && it.missed() }.forEach { run(it.id) }

    /** A setting that keeps reminders or tasks from coming on time: said to the user, with its screen, and to the model. */
    class Hold(val user: String, val button: String, val model: String, private val action: String, private val fallback: String? = null) {
        fun open(context: Context) {
            fun intent(a: String) = Intent(a, android.net.Uri.parse("package:${context.packageName}"))
            runCatching { context.startActivity(intent(action)) }.onFailure { fallback?.let { f -> runCatching { context.startActivity(intent(f)) } } }
        }
    }

    /**
     * What Android still needs for these to come on time: reminders that ring need exact alarms (then nothing
     * holds them back) and may show full screen; scheduled [tasks] need to run in the background, and
     * quiet ones too where exact alarms are off ([needsBackground]).
     */
    fun holds(ringing: Boolean, quiet: Boolean, tasks: Boolean = false): List<Hold> = buildList {
        if (ringing && !canAlarmExactly()) add(
            Hold(
                "Reminders that ring may come late: Android hasn't let Llama Chat set exact alarms.", "Allow alarms",
                "Android hasn't let the app set exact alarms, so the ones that ring may come late",
                android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            ),
        )
        if (ringing && !canRingFullScreen()) add(
            Hold(
                "Reminders that ring show full screen on the lock screen only if Llama Chat may do so.", "Allow full screen",
                "the ones that ring show as a notification only, not full screen on the lock screen",
                android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            ),
        )
        if ((tasks || quiet && !canAlarmExactly()) && !runsFreely()) add(
            Hold(
                "Android may hold these back while Llama Chat is in the background, until you open it." +
                    if (Build.MANUFACTURER.equals("xiaomi", ignoreCase = true)) " On this phone, also turn on Autostart in the app's settings." else "",
                "Let it run in the background",
                "Android saves battery on the app, so it may hold them back until the user opens it",
                android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            ),
        )
    }

    /** A reminder that rings with the alarm sound until dismissed, full screen when the phone is locked. */
    private fun ring(r: Reminder) {
        if (!canNotify()) return
        val id = r.id.hashCode()
        val screen = Intent(app, AlarmActivity::class.java).putExtra("text", r.text).putExtra("notification", id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        val full = PendingIntent.getActivity(app, id, screen, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val dismiss = PendingIntent.getBroadcast(
            app, id, Intent(app, Alarms::class.java).setAction(Alarms.ACTION_DISMISS).putExtra("notification", id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(app, CHANNEL_ALARMS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(r.text)
            .setContentText("Reminder")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .addAction(0, "Dismiss", dismiss)
            .setOngoing(true)
            .build()
        n.flags = n.flags or android.app.Notification.FLAG_INSISTENT // the sound repeats until it's dismissed
        app.getSystemService(NotificationManager::class.java).notify(id, n)
    }

    fun canNotify() = Build.VERSION.SDK_INT < 33 || app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun notify(channel: String, id: Int, title: String, text: String, open: Intent) {
        if (!canNotify()) return
        val tap = PendingIntent.getActivity(app, id, open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(app, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text.lineSequence().filter { it.isNotBlank() }.joinToString(" ").replace(Regex("[*#`]+"), "").take(300))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text.replace("**", "").take(4000)))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        app.getSystemService(NotificationManager::class.java).notify(id, n)
    }
}

/** Alarms: a scheduled task's time, a reminder's, and the moments every alarm must be set again. */
class Alarms : BroadcastReceiver() {
    companion object {
        const val ACTION_RUN = "io.github.sigmasd.llamachat.RUN"
        const val ACTION_REMIND = "io.github.sigmasd.llamachat.REMIND"
        const val ACTION_RETRY = "io.github.sigmasd.llamachat.RETRY"
        const val ACTION_DISMISS = "io.github.sigmasd.llamachat.DISMISS"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id")
        when (intent.action) {
            ACTION_RUN -> if (id != null) {
                Schedules.run(id)
                Schedules.ran(id)
            }
            ACTION_REMIND -> id?.let(Schedules::reminder)?.let(Schedules::fire)
            ACTION_DISMISS -> context.getSystemService(android.app.NotificationManager::class.java).cancel(intent.getIntExtra("notification", 0))
            ACTION_RETRY -> if (id != null) Schedules.run(id, intent.getIntExtra("tries", 1))
            else -> Schedules.rearm()
        }
    }
}

/** One run of a scheduled task: a new chat with its prompt, answered with the tools, then a notification. */
/**
 * Runs a scheduled task as a system job: Android lets an app in the background use the network only from one
 * (WorkManager also ran work inside the app, where the network went away mid-request).
 */
class ScheduledRun : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val running = mutableMapOf<Int, kotlinx.coroutines.Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val s = Schedules.list.firstOrNull { it.id == params.extras.getString("id") } ?: return false
        running[params.jobId] = scope.launch {
            var stopped = false
            try {
                Schedules.execute(s)
            } catch (e: kotlinx.coroutines.CancellationException) {
                stopped = true
                throw e
            } finally {
                running.remove(params.jobId)
                if (!stopped) jobFinished(params, false)
            }
        }
        return true
    }

    /**
     * Android stopped the job (its time ran out, the network went, or it cancelled it): try again soon.
     * Android's own retry doesn't come after a cancel, so the app sets its own.
     */
    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        params.extras.getString("id")?.let { Schedules.retry(it, params.extras.getInt("tries")) }
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/** A reminder's text without its times and numbers: the same for each day of a batch. */
fun reminderKind(text: String) = text.replace(Regex("\\(.*?\\)|\\d+[:.h]?\\d*"), "").replace(Regex("\\s+"), " ").trim().lowercase()
