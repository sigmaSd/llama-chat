package io.github.sigmasd.llamachat

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Calendar

/** A tool the model called: what it asked for, and (once run) what happened. */
class ToolCall(id: String, name: String, arguments: String = "") {
    enum class State { Streaming, Running, Confirm, Done, Declined, Failed }

    var id by mutableStateOf(id)
    var name by mutableStateOf(name)
    var arguments by mutableStateOf(arguments)
    var state by mutableStateOf(State.Streaming)
    /** What the model is told. */
    var result by mutableStateOf("")
    private var decision = CompletableDeferred<Context?>()

    val args: JSONObject get() = try { JSONObject(arguments.ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }

    /** The user said yes: run it with this (an activity, to open other apps from). */
    fun confirm(context: Context) {
        decision.complete(context)
    }

    fun decline() {
        decision.complete(null)
    }

    internal suspend fun awaitDecision() = decision.await()
}

object Tools {
    private lateinit var app: Context

    fun init(context: Context) {
        app = context.applicationContext
    }

    private fun fn(name: String, description: String, properties: JSONObject, required: List<String>) =
        JSONObject().put("type", "function").put(
            "function",
            JSONObject()
                .put("name", name)
                .put("description", description)
                .put("parameters", JSONObject().put("type", "object").put("properties", properties).put("required", JSONArray(required))),
        )

    private fun p(type: String, description: String) = JSONObject().put("type", type).put("description", description)

    /** The same every time, so llama-server's prompt cache keeps it. */
    val definitions: JSONArray = JSONArray().apply {
        put(fn("web_search", "Search the web. Returns titles, links and snippets.", JSONObject().put("query", p("string", "What to search for")), listOf("query")))
        put(fn("read_page", "Read a web page's text.", JSONObject().put("url", p("string", "The page's address")), listOf("url")))
        put(
            fn(
                "set_alarm", "Set an alarm in the phone's clock.",
                JSONObject()
                    .put("hour", p("integer", "0-23"))
                    .put("minute", p("integer", "0-59"))
                    .put("label", p("string", "Optional name"))
                    .put("days", JSONObject().put("type", "array").put("description", "Optional: repeat on these days").put("items", JSONObject().put("type", "string").put("enum", JSONArray(listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun"))))),
                listOf("hour", "minute"),
            ),
        )
        put(fn("set_timer", "Start a countdown timer.", JSONObject().put("seconds", p("integer", "Length in seconds")).put("label", p("string", "Optional name")), listOf("seconds")))
        put(
            fn(
                "add_calendar_event", "Add an event to the calendar (the user reviews and saves it).",
                JSONObject()
                    .put("title", p("string", "What"))
                    .put("start", p("string", "Local start, YYYY-MM-DDTHH:MM (or YYYY-MM-DD for all day)"))
                    .put("end", p("string", "Optional local end, same format"))
                    .put("location", p("string", "Optional"))
                    .put("notes", p("string", "Optional")),
                listOf("title", "start"),
            ),
        )
        put(
            fn(
                "draft_message", "Write a text message for the user to send: opens the messaging app with it.",
                JSONObject()
                    .put("to", p("string", "A contact's name or a phone number; empty if unknown"))
                    .put("text", p("string", "The message"))
                    .put("app", JSONObject().put("type", "string").put("enum", JSONArray(listOf("sms", "whatsapp"))).put("description", "Default sms")),
                listOf("text"),
            ),
        )
        put(fn("call", "Open the dialer with a number (the user presses call).", JSONObject().put("to", p("string", "A contact's name or a phone number")), listOf("to")))
        put(
            fn(
                "directions", "Open directions in the maps app.",
                JSONObject()
                    .put("destination", p("string", "Place or address"))
                    .put("mode", JSONObject().put("type", "string").put("enum", JSONArray(listOf("driving", "walking", "transit", "bicycling")))),
                listOf("destination"),
            ),
        )
        put(fn("open_app", "Open an app on the phone by its name.", JSONObject().put("name", p("string", "The app's name")), listOf("name")))
        put(
            fn(
                "get_location",
                "The phone's approximate location: coordinates, place name and time zone. Use it for anything that depends on where the user is (prayer times, weather, places nearby).",
                JSONObject(), emptyList(),
            ),
        )
        put(fn("flashlight", "Turn the flashlight on or off.", JSONObject().put("on", p("boolean", "true for on")), listOf("on")))
        put(fn("copy_text", "Copy text to the clipboard.", JSONObject().put("text", p("string", "The text")), listOf("text")))
    }

    /** Things that leave the app or change the phone wait for a tap; reading and harmless ones run at once. */
    private fun needsConfirm(call: ToolCall) =
        call.name in setOf("set_alarm", "set_timer", "add_calendar_event", "draft_message", "call", "directions") ||
            // The location is asked for once, with Android's own prompt; after that it's just read (unless
            // the phone's location switch is off: then the card offers to turn it on).
            (call.name == "get_location" && (!granted(Manifest.permission.ACCESS_COARSE_LOCATION) || !locationOn()))

    private fun locationOn() = app.getSystemService(LocationManager::class.java).isLocationEnabled

    private fun granted(permission: String) = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /**
     * The permission to ask for when the user taps the card's button, if any: contacts for a message or call
     * to a name (it still goes ahead without, with no number), the location for the location (it can't).
     */
    fun permission(call: ToolCall): Pair<String, Boolean>? = when {
        call.name in setOf("draft_message", "call") && call.args.optString("to").let { it.isNotBlank() && it.none(Char::isDigit) } &&
            !granted(Manifest.permission.READ_CONTACTS) -> Manifest.permission.READ_CONTACTS to false
        call.name == "get_location" && !granted(Manifest.permission.ACCESS_COARSE_LOCATION) -> Manifest.permission.ACCESS_COARSE_LOCATION to true
        else -> null
    }

    /** One line for the card. */
    fun describe(call: ToolCall): String {
        val a = call.args
        return when (call.name) {
            "web_search" -> "Search: ${a.optString("query")}"
            "read_page" -> "Read ${a.optString("url").removePrefix("https://").removePrefix("http://").take(60)}"
            "set_alarm" -> buildString {
                append("Alarm at %02d:%02d".format(a.optInt("hour"), a.optInt("minute")))
                a.optString("label").takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                a.optJSONArray("days")?.takeIf { it.length() > 0 }?.let { d -> append(" · ").append((0 until d.length()).joinToString(" ") { d.getString(it) }) }
            }
            "set_timer" -> buildString {
                val s = a.optInt("seconds")
                append("Timer for ")
                append(if (s >= 3600) "%dh %02dm".format(s / 3600, s % 3600 / 60) else if (s >= 60) "%dm %02ds".format(s / 60, s % 60) else "${s}s")
                a.optString("label").takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
            }
            "add_calendar_event" -> "${a.optString("title")} · ${a.optString("start").replace('T', ' ')}" +
                (a.optString("location").takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
            "draft_message" -> (if (a.optString("app") == "whatsapp") "WhatsApp" else "Message") +
                (a.optString("to").takeIf { it.isNotBlank() }?.let { " to $it" } ?: "") + ": “${a.optString("text")}”"
            "call" -> "Call ${a.optString("to")}"
            "directions" -> "Directions to ${a.optString("destination")}" + (a.optString("mode").takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
            "open_app" -> "Open ${a.optString("name")}"
            "get_location" -> if (call.state == ToolCall.State.Confirm) "Share your approximate location" else "Location"
            "flashlight" -> "Flashlight " + if (a.optBoolean("on")) "on" else "off"
            "copy_text" -> "Copy “${a.optString("text").take(60)}”"
            else -> call.name
        }
    }

    /** The confirm button's word. */
    fun verb(call: ToolCall) = when (call.name) {
        "set_alarm" -> "Set alarm"
        "set_timer" -> "Start timer"
        "add_calendar_event" -> "Add to calendar"
        "draft_message" -> "Open draft"
        "call" -> "Open dialer"
        "directions" -> "Open maps"
        "get_location" -> if (granted(Manifest.permission.ACCESS_COARSE_LOCATION)) "Turn on location" else "Allow location"
        else -> "Do it"
    }

    /** Runs a call (asking first when [needsConfirm]) and returns what to tell the model. */
    suspend fun run(call: ToolCall): String {
        val context: Context
        if (needsConfirm(call)) {
            call.state = ToolCall.State.Confirm
            context = call.awaitDecision() ?: run {
                call.state = ToolCall.State.Declined
                return "The user cancelled this."
            }
        } else {
            context = app
        }
        call.state = ToolCall.State.Running
        return try {
            val result = execute(context, call)
            call.state = ToolCall.State.Done
            result
        } catch (e: Exception) {
            call.state = ToolCall.State.Failed
            "Failed: ${e.message ?: e}"
        }
    }

    private suspend fun execute(context: Context, call: ToolCall): String {
        val a = call.args
        fun start(intent: Intent) {
            if (context === app) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                throw IllegalStateException("no app on this phone handles it")
            }
        }
        return when (call.name) {
            "web_search" -> Gateway.search(a.optString("query"))
            "read_page" -> {
                val url = a.optString("url")
                val (title, text) = Gateway.pageText(url) ?: throw IllegalStateException("couldn't read $url")
                "Title: $title\n\n${text.take(12_000)}"
            }
            "set_alarm" -> {
                val i = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, a.optInt("hour"))
                    .putExtra(AlarmClock.EXTRA_MINUTES, a.optInt("minute"))
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                a.optString("label").takeIf { it.isNotBlank() }?.let { i.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
                a.optJSONArray("days")?.takeIf { it.length() > 0 }?.let { d ->
                    val map = mapOf(
                        "mon" to Calendar.MONDAY, "tue" to Calendar.TUESDAY, "wed" to Calendar.WEDNESDAY, "thu" to Calendar.THURSDAY,
                        "fri" to Calendar.FRIDAY, "sat" to Calendar.SATURDAY, "sun" to Calendar.SUNDAY,
                    )
                    i.putExtra(AlarmClock.EXTRA_DAYS, ArrayList((0 until d.length()).mapNotNull { map[d.getString(it).take(3).lowercase()] }))
                }
                start(i)
                "Alarm set: ${describe(call)}."
            }
            "set_timer" -> {
                val i = Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, a.optInt("seconds"))
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                a.optString("label").takeIf { it.isNotBlank() }?.let { i.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
                start(i)
                "Timer started: ${describe(call)}."
            }
            "add_calendar_event" -> {
                val (begin, allDay) = time(a.optString("start"))
                val end = a.optString("end").takeIf { it.isNotBlank() }?.let { time(it).first } ?: (begin + if (allDay) 86_400_000 else 3_600_000)
                val i = Intent(Intent.ACTION_INSERT)
                    .setData(CalendarContract.Events.CONTENT_URI)
                    .putExtra(CalendarContract.Events.TITLE, a.optString("title"))
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
                    .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, allDay)
                a.optString("location").takeIf { it.isNotBlank() }?.let { i.putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
                a.optString("notes").takeIf { it.isNotBlank() }?.let { i.putExtra(CalendarContract.Events.DESCRIPTION, it) }
                start(i)
                "Opened the calendar with the event filled in; the user saves it there."
            }
            "draft_message" -> {
                val text = a.optString("text")
                val (who, number) = contact(context, a.optString("to"))
                if (a.optString("app") == "whatsapp") {
                    if (number != null) {
                        start(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/${number.filter(Char::isDigit)}?text=${Uri.encode(text)}")))
                    } else {
                        start(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).setPackage("com.whatsapp"))
                    }
                } else {
                    start(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + (number ?: ""))).putExtra("sms_body", text))
                }
                "Opened the draft" + (who?.let { " to $it" } ?: " (the user picks who it goes to)") + "; the user sends it."
            }
            "call" -> {
                val (who, number) = contact(context, a.optString("to"))
                start(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number ?: ""))))
                if (number != null) "Opened the dialer with ${who ?: number}; the user presses call." else "No number found for “${a.optString("to")}”; opened the dialer."
            }
            "directions" -> {
                val mode = a.optString("mode").ifBlank { "driving" }
                start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(a.optString("destination"))}&travelmode=$mode")))
                "Opened directions to ${a.optString("destination")}."
            }
            "open_app" -> {
                val want = a.optString("name").trim().lowercase()
                val pm = context.packageManager
                val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                val match = apps.firstOrNull { it.loadLabel(pm).toString().lowercase() == want }
                    ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase().contains(want) }
                    ?: throw IllegalStateException("no app called “${a.optString("name")}”")
                start(pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: throw IllegalStateException("it can't be opened"))
                "Opened ${match.loadLabel(pm)}."
            }
            "get_location" -> location(context)
            "flashlight" -> {
                val cm = context.getSystemService(CameraManager::class.java)
                val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                    ?: throw IllegalStateException("this phone has no flashlight")
                cm.setTorchMode(id, a.optBoolean("on"))
                "Flashlight " + (if (a.optBoolean("on")) "on." else "off.")
            }
            "copy_text" -> {
                withContext(Dispatchers.Main) {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Llama Chat", a.optString("text")))
                }
                "Copied."
            }
            else -> throw IllegalStateException("unknown tool ${call.name}")
        }
    }

    /** The last known location if recent, else a fresh network fix; then its place name (Android's geocoder). */
    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun location(context: Context): String {
        if (!granted(Manifest.permission.ACCESS_COARSE_LOCATION)) throw IllegalStateException("the user didn't allow the location")
        val lm = app.getSystemService(LocationManager::class.java)
        if (!lm.isLocationEnabled) {
            // The user tapped "Turn on location": open the switch, and go on once it's on and they're back
            // (a location is only given to an app on screen).
            if (context === app) throw IllegalStateException("location is off on the phone")
            context.startActivity(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            withTimeoutOrNull(3 * 60_000) {
                while (!(lm.isLocationEnabled && onScreen())) kotlinx.coroutines.delay(500)
            } ?: throw IllegalStateException("location is still off on the phone")
        }
        val providers = lm.getProviders(true)
        val recent = providers.mapNotNull { lm.getLastKnownLocation(it) }
            .filter { System.currentTimeMillis() - it.time < 15 * 60_000 }
            .minByOrNull { it.accuracy }
        val loc = recent ?: run {
            val provider = when {
                Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in providers -> LocationManager.FUSED_PROVIDER
                LocationManager.NETWORK_PROVIDER in providers -> LocationManager.NETWORK_PROVIDER
                else -> providers.firstOrNull() ?: throw IllegalStateException("no location provider")
            }
            if (Build.VERSION.SDK_INT >= 30) {
                withTimeoutOrNull(15_000) {
                    suspendCancellableCoroutine<Location?> { cont ->
                        val cancel = CancellationSignal()
                        cont.invokeOnCancellation { cancel.cancel() }
                        lm.getCurrentLocation(provider, cancel, app.mainExecutor) { cont.resume(it) }
                    }
                }
            } else {
                null
            } ?: providers.mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
                ?: throw IllegalStateException("couldn't get a location fix")
        }
        val place = withContext(Dispatchers.IO) {
            runCatching {
                @Suppress("DEPRECATION")
                Geocoder(app, java.util.Locale.ENGLISH).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()?.let { a ->
                    listOfNotNull(a.subLocality, a.locality ?: a.subAdminArea, a.adminArea, a.countryName).distinct().joinToString(", ")
                }
            }.getOrNull()
        }
        return "Latitude %.3f, longitude %.3f (within about %d m)".format(java.util.Locale.ROOT, loc.latitude, loc.longitude, loc.accuracy.toInt()) +
            (place?.takeIf { it.isNotBlank() }?.let { ". Place: $it" } ?: "") +
            ". Time zone: ${java.util.TimeZone.getDefault().id}."
    }

    private fun onScreen() = android.app.ActivityManager.RunningAppProcessInfo().also {
        android.app.ActivityManager.getMyMemoryState(it)
    }.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

    /** "2026-12-10T07:30" or "2026-12-10" → epoch millis, and whether it's a whole day. */
    private fun time(s: String): Pair<Long, Boolean> {
        val zone = ZoneId.systemDefault()
        return if (s.length <= 10) {
            LocalDate.parse(s).atStartOfDay(zone).toInstant().toEpochMilli() to true
        } else {
            LocalDateTime.parse(s.take(16)).atZone(zone).toInstant().toEpochMilli() to false
        }
    }

    /** A number as given, or a contact's (name, number) when allowed to look it up. */
    private fun contact(context: Context, to: String): Pair<String?, String?> {
        if (to.isBlank()) return null to null
        if (to.any(Char::isDigit)) return null to to
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return to to null
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(to))
        context.contentResolver.query(
            uri,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null,
        )?.use { if (it.moveToFirst()) return it.getString(0) to it.getString(1) }
        return to to null
    }
}
