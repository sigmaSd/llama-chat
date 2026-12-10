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
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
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
) {
    val title get() = prompt.lineSequence().first().take(60)

    /** "Every day at 07:00", "Mon Fri at 18:30". */
    val whenText: String
        get() = (if (days.isEmpty() || days.size == 7) "Every day" else days.sorted().joinToString(" ") { DAY_NAMES[it - 1].replaceFirstChar(Char::uppercase) }) +
            " at %02d:%02d".format(hour, minute)

    fun next(after: LocalDateTime = LocalDateTime.now()): LocalDateTime {
        var t = after.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        if (!t.isAfter(after)) t = t.plusDays(1)
        while (days.isNotEmpty() && t.dayOfWeek.value !in days) t = t.plusDays(1)
        return t
    }
}

/** A note to show at a time (no calendar needed). */
data class Reminder(val id: String, val text: String, val at: Long)

val DAY_NAMES = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

/**
 * Scheduled tasks and reminders: kept in a JSON file, woken by the alarm manager (re-armed after a reboot
 * or an update), run by WorkManager, answered as notifications that open the chat.
 */
object Schedules {
    private lateinit var app: Context
    private lateinit var file: File
    val list = mutableStateListOf<Schedule>()
    val reminders = mutableStateListOf<Reminder>()

    const val CHANNEL_RESULTS = "scheduled"
    const val CHANNEL_REMINDERS = "reminders"
    const val CHANNEL_RUNNING = "running"

    fun init(context: Context) {
        app = context.applicationContext
        file = File(app.filesDir, "schedules.json")
        try {
            val j = JSONObject(file.readText())
            j.optJSONArray("schedules")?.let { a ->
                for (i in 0 until a.length()) {
                    val s = a.getJSONObject(i)
                    val d = s.optJSONArray("days") ?: JSONArray()
                    list += Schedule(s.getString("id"), s.getString("prompt"), s.getInt("hour"), s.getInt("minute"), (0 until d.length()).map { d.getInt(it) }.toSet(), s.optBoolean("enabled", true))
                }
            }
            j.optJSONArray("reminders")?.let { a ->
                for (i in 0 until a.length()) {
                    val r = a.getJSONObject(i)
                    reminders += Reminder(r.getString("id"), r.getString("text"), r.getLong("at"))
                }
            }
        } catch (_: Exception) {
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_RESULTS, "Scheduled tasks", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_REMINDERS, "Reminders", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_RUNNING, "Running a scheduled task", NotificationManager.IMPORTANCE_MIN))
    }

    private fun persist() {
        val j = JSONObject()
            .put("schedules", JSONArray().apply {
                list.forEach { s ->
                    put(JSONObject().put("id", s.id).put("prompt", s.prompt).put("hour", s.hour).put("minute", s.minute).put("days", JSONArray(s.days.sorted())).put("enabled", s.enabled))
                }
            })
            .put("reminders", JSONArray().apply { reminders.forEach { put(JSONObject().put("id", it.id).put("text", it.text).put("at", it.at)) } })
        val tmp = File(file.path + ".tmp")
        tmp.writeText(j.toString())
        tmp.renameTo(file)
    }

    fun put(s: Schedule) {
        val i = list.indexOfFirst { it.id == s.id }
        if (i >= 0) list[i] = s else list += s
        persist()
        arm(s)
    }

    fun remove(id: String) {
        list.removeAll { it.id == id }
        persist()
        alarms().cancel(pending(Alarms.ACTION_RUN, id))
    }

    fun remind(text: String, at: Long): Reminder {
        val r = Reminder(java.util.UUID.randomUUID().toString(), text, at)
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

    /** Exact when Android lets us (Settings → Alarms & reminders), else within a few minutes. */
    private fun at(time: Long, p: PendingIntent) {
        val am = alarms()
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, p)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, p)
    }

    private fun arm(s: Schedule) {
        val p = pending(Alarms.ACTION_RUN, s.id)
        if (!s.enabled) return alarms().cancel(p)
        at(s.next().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), p)
    }

    private fun arm(r: Reminder) = at(r.at, pending(Alarms.ACTION_REMIND, r.id))

    /** Runs a scheduled task now (its time came, or the user pressed Run now). */
    fun run(id: String) {
        WorkManager.getInstance(app).enqueueUniqueWork(
            "schedule-$id", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<ScheduledRun>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setInputData(workDataOf("id" to id))
                .build(),
        )
    }

    internal fun ran(id: String) = list.firstOrNull { it.id == id }?.let(::arm)

    fun fire(r: Reminder) {
        notify(CHANNEL_REMINDERS, r.id.hashCode(), "Reminder", r.text, Intent(app, MainActivity::class.java))
        reminders.removeAll { it.id == r.id }
        persist()
    }

    fun reminder(id: String) = reminders.firstOrNull { it.id == id }

    fun canNotify() = Build.VERSION.SDK_INT < 33 || app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun notify(channel: String, id: Int, title: String, text: String, open: Intent) {
        if (!canNotify()) return
        val tap = PendingIntent.getActivity(app, id, open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(app, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(4000)))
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
    }

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id")
        when (intent.action) {
            ACTION_RUN -> if (id != null) {
                Schedules.run(id)
                Schedules.ran(id)
            }
            ACTION_REMIND -> id?.let(Schedules::reminder)?.let(Schedules::fire)
            else -> Schedules.rearm()
        }
    }
}

/** One run of a scheduled task: a new chat with its prompt, answered with the tools, then a notification. */
class ScheduledRun(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val s = Schedules.list.firstOrNull { it.id == inputData.getString("id") } ?: return Result.success()
        val c = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            Conversation(Task.Chat).apply {
                persist = true
                unattended = true
                name = "⏰ " + s.title
                send(Msg(Role.User, s.prompt))
            }
        }
        c.awaitIdle()
        val answer = c.lastAnswer
        val text = answer?.error?.let { "Couldn't run: $it" } ?: answer?.content?.ifBlank { null } ?: "No answer."
        Schedules.notify(
            Schedules.CHANNEL_RESULTS, s.id.hashCode(), s.title, text,
            Intent(applicationContext, MainActivity::class.java).putExtra(MainActivity.EXTRA_CHAT, c.id),
        )
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { c.close() }
        return Result.success()
    }

    // Before Android 12, expedited work runs as a foreground service, which needs a notification.
    override suspend fun getForegroundInfo() = ForegroundInfo(
        1,
        NotificationCompat.Builder(applicationContext, Schedules.CHANNEL_RUNNING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Running a scheduled task")
            .build(),
    )
}
