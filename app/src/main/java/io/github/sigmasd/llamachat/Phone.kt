package io.github.sigmasd.llamachat

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.os.SystemClock
import android.provider.CalendarContract
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.KeyEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the notifications that came in lately, once the user gives the app notification access (Android
 * settings), so the model can read and summarize them when asked. Nothing leaves the phone otherwise.
 */
class NotificationReader : NotificationListenerService() {
    class Item(val key: String, val app: String, val title: String, val text: String, val time: Long)

    companion object {
        private val recent = ArrayDeque<Item>()
        var instance: NotificationReader? = null
            private set

        fun granted(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java)
                .isNotificationListenerAccessGranted(ComponentName(context, NotificationReader::class.java))

        /** What came in over the last [hours] (still shown or not), newest first. */
        fun since(hours: Int): List<Item> {
            val from = System.currentTimeMillis() - hours * 3_600_000L
            val shown = instance?.let { s -> runCatching { s.activeNotifications.mapNotNull { s.item(it) } }.getOrNull() }.orEmpty()
            val all = synchronized(recent) { recent.toList() } + shown
            return all.filter { it.time >= from }.distinctBy { it.key + it.text }.sortedByDescending { it.time }
        }
    }

    override fun onListenerConnected() {
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val item = item(sbn) ?: return
        synchronized(recent) {
            recent.removeAll { it.key == item.key && it.text == item.text }
            recent.addFirst(item)
            while (recent.size > 200) recent.removeLast()
        }
    }

    private fun item(sbn: StatusBarNotification): Item? {
        val n = sbn.notification
        // Ongoing ones (music, downloads, navigation) and group summaries say nothing new; ours neither.
        if (sbn.isOngoing || n.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0 || sbn.packageName == packageName) return null
        val e = n.extras
        val title = e.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (e.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(android.app.Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return null
        val app = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrDefault(sbn.packageName)
        return Item(sbn.key, app, title, text.take(600), sbn.postTime)
    }
}

/** The phone tools that need more than an intent. */
object Phone {
    /** Notifications for the model, grouped by app. */
    fun notifications(hours: Int): String {
        val items = NotificationReader.since(hours)
        if (items.isEmpty()) return "No notifications in the last $hours hours (only those since notification access was given are known)."
        val fmt = SimpleDateFormat("EEE HH:mm", Locale.ENGLISH)
        return items.take(120).groupBy { it.app }.entries.joinToString("\n\n") { (app, list) ->
            "## $app\n" + list.joinToString("\n") { "- ${fmt.format(Date(it.time))} ${it.title}: ${it.text.replace('\n', ' ')}" }
        }
    }

    /** Presses a media key, as headphones would: whatever is playing answers. */
    fun media(context: Context, action: String): String {
        val code = when (action) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        val am = context.getSystemService(AudioManager::class.java)
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
        return "Pressed $action." + (nowPlaying(context)?.let { " Now playing: $it." } ?: "")
    }

    /** The playing track, when notification access lets us see media sessions. */
    private fun nowPlaying(context: Context): String? = runCatching {
        if (!NotificationReader.granted(context)) return null
        val sessions = context.getSystemService(MediaSessionManager::class.java)
            .getActiveSessions(ComponentName(context, NotificationReader::class.java))
        val m = sessions.firstOrNull()?.metadata ?: return null
        listOfNotNull(
            m.getString(android.media.MediaMetadata.METADATA_KEY_TITLE),
            m.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST),
        ).joinToString(" — ").ifBlank { null }
    }.getOrNull()

    fun dndGranted(context: Context) = context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted

    fun dnd(context: Context, on: Boolean): String {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        return "Do Not Disturb " + if (on) "on (priority only)." else "off."
    }

    /** The most events one call lists. */
    private const val MAX_EVENTS = 100

    /** The calendar's events from the start of [first] to the end of [last], in the phone's time zone. */
    fun calendar(context: Context, first: java.time.LocalDate, last: java.time.LocalDate): String {
        val zone = java.time.ZoneId.systemDefault()
        val from = first.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = last.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            android.content.ContentUris.appendId(it, from)
            android.content.ContentUris.appendId(it, to)
        }.build()
        val range = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH).let { "from ${first.format(it)} to ${last.format(it)}" }
        var more = false
        val fmt = SimpleDateFormat("EEE d MMM HH:mm", Locale.ENGLISH)
        // An all-day event starts at midnight UTC: read in the phone's zone, it would be the day before west of UTC.
        val day = SimpleDateFormat("EEE d MMM", Locale.ENGLISH).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        val lines = mutableListOf<String>()
        context.contentResolver.query(
            uri,
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION),
            null, null, CalendarContract.Instances.BEGIN + " ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                if (lines.size == MAX_EVENTS) {
                    more = true
                    break
                }
                val allDay = c.getInt(3) == 1
                val begin = c.getLong(1)
                val where = c.getString(4)?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
                lines += if (allDay) "- ${day.format(Date(begin))}, all day: ${c.getString(0)}$where"
                else "- ${fmt.format(Date(begin))}–${SimpleDateFormat("HH:mm", Locale.ENGLISH).format(Date(c.getLong(2)))}: ${c.getString(0)}$where"
            }
        }
        val found = when {
            lines.isEmpty() -> "Nothing in the calendar $range."
            more -> "The first $MAX_EVENTS events $range (there are more: ask for a shorter range for the rest):\n" + lines.joinToString("\n")
            else -> "Events $range:\n" + lines.joinToString("\n")
        }
        val unsynced = unsyncedCalendars(context)
        return if (unsynced.isEmpty()) found
        else "$found\nNot synced to this phone, so not read: ${unsynced.joinToString(", ")}. Their events are missing here; the user can turn on their sync in their calendar app."
    }

    /** The calendars of the phone's accounts whose events aren't synced to it (turned off in the calendar app). */
    private fun unsyncedCalendars(context: Context): List<String> {
        val names = sortedSetOf<String>()
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME),
            "${CalendarContract.Calendars.SYNC_EVENTS} = 0",
            null, null,
        )?.use { c -> while (c.moveToNext()) c.getString(0)?.takeIf { it.isNotBlank() }?.let(names::add) }
        return names.toList()
    }

    /**
     * Opens a settings page where the user gives the app an access, and waits (up to 3 minutes) until they
     * have and are back in the app.
     */
    suspend fun awaitAccess(context: Context, page: Intent, granted: () -> Boolean): Boolean {
        if (granted()) return true
        context.startActivity(page)
        return withTimeoutOrNull(3 * 60_000) {
            while (!(granted() && Tools.onScreen())) delay(500)
            true
        } ?: false
    }
}
