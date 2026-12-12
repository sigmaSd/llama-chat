package io.github.sigmasd.llamachat

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.os.SystemClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds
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

    /**
     * read_contacts: the contacts whose name, number or email has [query] in it, or whose birthday is in
     * [month] (1-12), each with all they hold: numbers, emails, birthday, address, company, notes.
     */
    fun contacts(context: Context, query: String, month: Int): String {
        val cr = context.contentResolver
        val data = ContactsContract.Data.CONTENT_URI
        val ids = linkedSetOf<Long>()
        val q = query.trim()
        if (month in 1..12) {
            cr.query(
                data, arrayOf(ContactsContract.Data.CONTACT_ID, CommonDataKinds.Event.START_DATE),
                "${ContactsContract.Data.MIMETYPE} = ? AND ${CommonDataKinds.Event.TYPE} = ?",
                arrayOf(CommonDataKinds.Event.CONTENT_ITEM_TYPE, CommonDataKinds.Event.TYPE_BIRTHDAY.toString()), null,
            )?.use { c ->
                // 1990-12-05, or --12-05 without a year.
                while (c.moveToNext()) if (birthdayMonth(c.getString(1)) == month) ids += c.getLong(0)
            }
        } else if (q.isNotEmpty()) {
            val like = "%$q%"
            cr.query(
                data, arrayOf(ContactsContract.Data.CONTACT_ID),
                "${ContactsContract.Data.DISPLAY_NAME} LIKE ? OR (${ContactsContract.Data.MIMETYPE} = ? AND ${CommonDataKinds.Email.ADDRESS} LIKE ?) " +
                    "OR (${ContactsContract.Data.MIMETYPE} = ? AND ${CommonDataKinds.Nickname.NAME} LIKE ?) " +
                    "OR (${ContactsContract.Data.MIMETYPE} = ? AND ${CommonDataKinds.Organization.COMPANY} LIKE ?)",
                arrayOf(like, CommonDataKinds.Email.CONTENT_ITEM_TYPE, like, CommonDataKinds.Nickname.CONTENT_ITEM_TYPE, like, CommonDataKinds.Organization.CONTENT_ITEM_TYPE, like),
                ContactsContract.Data.DISPLAY_NAME,
            )?.use { c -> while (c.moveToNext()) ids += c.getLong(0) }
            // Numbers are written many ways (+216 20…, 20 …): Android's own matching finds them.
            if (q.count(Char::isDigit) >= 3) {
                cr.query(
                    android.net.Uri.withAppendedPath(CommonDataKinds.Phone.CONTENT_FILTER_URI, android.net.Uri.encode(q)),
                    arrayOf(CommonDataKinds.Phone.CONTACT_ID), null, null, null,
                )?.use { c -> while (c.moveToNext()) ids += c.getLong(0) }
            }
        } else {
            throw IllegalArgumentException("give a name, number or email to look for, or a birthday month")
        }
        val what = if (month in 1..12) "with a birthday in ${java.time.Month.of(month).getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)}" else "for “$q”"
        if (ids.isEmpty()) return "No contact $what."
        val shown = ids.take(MAX_CONTACTS)
        class Card(val name: String) { val lines = linkedSetOf<String>() }
        val cards = linkedMapOf<Long, Card>()
        val res = context.resources
        cr.query(
            data,
            arrayOf(ContactsContract.Data.CONTACT_ID, ContactsContract.Data.DISPLAY_NAME, ContactsContract.Data.MIMETYPE, "data1", "data2", "data3", "data4"),
            "${ContactsContract.Data.CONTACT_ID} IN (${shown.joinToString(",")})", null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val card = cards.getOrPut(c.getLong(0)) { Card(c.getString(1) ?: "(no name)") }
                val d1 = c.getString(3)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val type = c.getInt(4)
                val label = c.getString(5)
                when (c.getString(2)) {
                    CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> card.lines += "${CommonDataKinds.Phone.getTypeLabel(res, type, label)}: $d1"
                    CommonDataKinds.Email.CONTENT_ITEM_TYPE -> card.lines += "email: $d1"
                    CommonDataKinds.Event.CONTENT_ITEM_TYPE -> card.lines += (if (type == CommonDataKinds.Event.TYPE_BIRTHDAY) "birthday" else CommonDataKinds.Event.getTypeLabel(res, type, label).toString().lowercase()) + ": " + d1.removePrefix("--")
                    CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE -> card.lines += "address: " + d1.replace('\n', ',').replace(Regex(",\\s*,"), ",")
                    CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> card.lines += "works at: $d1" + (c.getString(6)?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
                    CommonDataKinds.Nickname.CONTENT_ITEM_TYPE -> card.lines += "nickname: $d1"
                    CommonDataKinds.Website.CONTENT_ITEM_TYPE -> card.lines += "website: $d1"
                    CommonDataKinds.Note.CONTENT_ITEM_TYPE -> card.lines += "note: " + d1.replace('\n', ' ').take(300)
                }
            }
        }
        // The same number saved twice (+216 20 123 456 and 20123456, by two apps) shows once.
        val list = shown.mapNotNull { cards[it] }.joinToString("\n") { card ->
            val seen = mutableSetOf<String>()
            val lines = card.lines.filter { l ->
                val v = l.substringAfter(": ")
                val digits = v.filter(Char::isDigit)
                seen.add(l.substringBefore(':') + if ('@' !in v && digits.length >= 6) digits.takeLast(8) else v.lowercase())
            }
            "- ${card.name}" + if (lines.isEmpty()) "" else ": " + lines.joinToString("; ")
        }
        return "${ids.size} contact${if (ids.size == 1) "" else "s"} $what" + (if (ids.size > shown.size) ", the first ${shown.size}" else "") + ":\n" + list
    }

    private const val MAX_CONTACTS = 25

    /** A contact birthday's month: from 1990-12-05, --12-05, or 19901205. */
    private fun birthdayMonth(date: String?): Int? {
        val d = date?.trim() ?: return null
        Regex("^(?:\\d{4}|-)-(\\d{1,2})-\\d{1,2}").find(d)?.let { return it.groupValues[1].toIntOrNull() }
        Regex("^\\d{4}(\\d{2})\\d{2}$").find(d)?.let { return it.groupValues[1].toIntOrNull() }
        return null
    }
}
