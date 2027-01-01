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
    enum class State { Streaming, Waiting, Running, Confirm, Done, Declined, Failed }

    var id by mutableStateOf(id)
    var name by mutableStateOf(name)
    var arguments by mutableStateOf(arguments)
    var state by mutableStateOf(State.Streaming)
    /** What the model is told. */
    var result by mutableStateOf("")
    /** Images for the model (a page's screenshot), sent after the results. */
    var images by mutableStateOf<List<String>>(emptyList())
    /** For the `agent` tool: the agent's conversation, whose steps its card shows. */
    var agent by mutableStateOf<Conversation?>(null)
    /** It went through the in-app browser: the card offers to show the page. */
    var browser by mutableStateOf(false)
    /** A write_file whose content is left out of what the model is sent (an older version, or a full context). */
    var cut by mutableStateOf(false)
    /** It waits for a tap only because the chat read this ("your email", "your notifications"; see [Tools.outward]): its card says so. */
    var guarded by mutableStateOf<String?>(null)
    /** The browser's page when it was done, which its card's button opens (the browser may be elsewhere by then). */
    var page by mutableStateOf<String?>(null)
    /** A save_artifact of a page from someone else: what the user is asked first. */
    var install by mutableStateOf<Install?>(null)
    /** The gallery's skill it would use: all of it is on the card, for the user to read before they say yes. */
    var skill by mutableStateOf<ShownSkill?>(null)
    /** A termux command the user may answer with "run all in this chat" (or "for this agent"): what that yes is kept in. */
    var session by mutableStateOf<Termux.Session?>(null)
    /** A `wait` the user ended: they saw that what it's for is done, or don't want to wait. */
    var skipped by mutableStateOf(false)
    /** The model it names (an agent's, a new chat's, a scheduled task's), once found. */
    var chosen by mutableStateOf<Chosen?>(null)
    /** It would give a cloud model something from a chat on a local one: its card says so, and asks. */
    var leaving by mutableStateOf(false)
    private var decision = CompletableDeferred<Context?>()

    /** Its arguments; while they're still coming, as much as has come (so a file's card shows its name and size). */
    val args: JSONObject get() = try {
        JSONObject(arguments.ifBlank { "{}" })
    } catch (_: Exception) {
        (if (state == State.Streaming) closeJson(arguments) else null) ?: JSONObject()
    }

    /** What it was given can't be read (it was cut, or badly written). */
    val broken get() = arguments.isNotBlank() && runCatching { JSONObject(arguments) }.isFailure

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

    /**
     * The tools for a conversation: with `agent` for the user's chats, without it for agents themselves;
     * with `newChat` for a chat of the main screen, which can go on in a new one. Those turned off in Settings are
     * left out, and those for local models only unless [local], or for cloud ones only when it's [onPc] ([withheld]).
     * The same every time while the settings are, so llama-server's prompt cache keeps it.
     */
    fun definitions(agent: Boolean, newChat: Boolean = false, local: Boolean, onPc: Boolean = local, settings: Settings = Prefs.current): JSONArray {
        val all = if (newChat) withNewChat else if (agent) withAgent else forAgent
        val without = withheld(settings, local, onPc)
        if (without.isEmpty()) return all
        return JSONArray().apply { for (i in 0 until all.length()) if (nameAt(all, i) !in without) put(all.get(i)) }
    }

    private fun nameAt(list: JSONArray, i: Int): String = list.getJSONObject(i).getJSONObject("function").getString("name")

    /** Off until the user turns them on: they reach further than the others, and need setting up. */
    val OPT_IN = setOf("termux")

    /**
     * The tools a model doesn't get: those turned off, those for local models only unless it's [local], and those for
     * cloud models only when it runs on the user's computer ([onPc]). The two differ for an agent on a local model that
     * reports to a cloud one: what's private isn't for it, and it's as slow to read as any.
     */
    fun withheld(p: Settings, local: Boolean, onPc: Boolean = local): Set<String> =
        OPT_IN.filterNot(p::has).toSet() + p.toolsOff + (if (local) emptySet() else p.toolsLocal) + if (onPc) p.toolsCloud else emptySet()

    /**
     * About how many tokens [name]'s description takes at the start of every chat. Models count differently: Qwen's
     * tokenizer gives one for 3.7 characters of these.
     */
    fun tokens(name: String): Int = sizes[name] ?: 0

    private val sizes: Map<String, Int> by lazy {
        (0 until withNewChat.length()).associate { nameAt(withNewChat, it) to (withNewChat.getJSONObject(it).toString().replace("\\/", "/").length / 3.7).toInt() }
    }

    /** What the tools a model gets come to ([tokens]), on the user's computer or in the cloud. */
    fun tokens(p: Settings, local: Boolean): Int = withheld(p, local).let { w -> all.filter { it !in w }.sumOf(::tokens) }

    /** Every tool, by name, in the order the model gets them: Settings → Tools lists them. */
    val all: List<String> by lazy { (0 until withNewChat.length()).map { nameAt(withNewChat, it) } }

    /**
     * What the system prompt ends with when tools are withheld, so the model says why it can't rather than
     * looking for a way around; null when it has them all.
     */
    fun withheldNote(p: Settings, local: Boolean, onPc: Boolean = local): String? {
        val off = all.filter { it in p.toolsOff }
        val kept = if (local) emptyList() else all.filter { it in p.toolsLocal && p.has(it) }
        val cloud = if (onPc) all.filter { it in p.toolsCloud && p.has(it) } else emptyList()
        return listOfNotNull(
            off.takeIf { it.isNotEmpty() }?.let { "The user turned these tools off, so you don't have them: ${it.joinToString(", ")}." },
            kept.takeIf { it.isNotEmpty() }?.let { "The user keeps these tools for models running on their own computer, and you aren't one, so you don't have them: ${it.joinToString(", ")}." },
            cloud.takeIf { it.isNotEmpty() }?.let { "The user keeps these tools for cloud models, so you don't have them: ${it.joinToString(", ")}." },
        ).takeIf { it.isNotEmpty() }?.joinToString(" ", postfix = " When a request needs one, tell the user so instead of working around it.")
    }

    /** Why a call to [name] isn't run, or null: the model may name a tool it wasn't given. */
    fun refusal(name: String, local: Boolean, onPc: Boolean = false): String? = when (name) {
        in Prefs.current.toolsOff -> "Not done: the user turned $name off (Settings → Tools)."
        in OPT_IN.filterNot(Prefs.current::has) -> "Not done: $name is off until the user turns it on in Settings → Tools."
        in (if (onPc) Prefs.current.toolsCloud else emptySet()) -> "Not done: the user keeps $name for cloud models (Settings → Tools). Tell the user."
        in withheld(Prefs.current, local, onPc) -> "Not done: the user keeps $name for models running on their own computer (Settings → Tools), and what it gives would leave it here. Tell the user."
        else -> null
    }

    private val withNewChat: JSONArray by lazy {
        JSONArray().apply {
            // Kept in the history, it can also leave an agent or a command to work, and get what came of it later.
            for (i in 0 until definitions.length()) put(if (nameAt(definitions, i) == "open_page") openPage(jobs = true) else definitions.get(i))
            handing(background = true).forEach { put(it) }
            put(
                fn(
                    "new_chat",
                    "Go on in a new chat, when the user asks for one (this one is long, or its context is filling up). It starts from your brief and opens in place of this chat, which stays in the history.",
                    choosing(JSONObject(), "Optional: the model the new chat goes on with, when the user asks for one: it's picked in the app from then on").put("brief", p("string", "All the new chat needs, as it sees nothing of this one: the goal, what was decided and the user's answers, what's done (files, tasks, reminders), and what's left to do next.")),
                    listOf("brief"),
                ),
            )
        }
    }

    private val withAgent: JSONArray by lazy {
        JSONArray().apply {
            for (i in 0 until definitions.length()) put(definitions.get(i))
            handing(background = false).forEach { put(it) }
        }
    }

    /** An agent's own: no agents of its own, but Termux, its commands waiting for the user's tap on the agent's card. */
    private val forAgent: JSONArray by lazy {
        JSONArray().apply {
            for (i in 0 until definitions.length()) put(definitions.get(i))
            put(handing(background = false).last())
        }
    }

    /** The model and effort a call may name. */
    private fun choosing(o: JSONObject, model: String) = o.put("model", p("string", "$model. A name is enough (\"opus\", \"qwen\"); list_models gives them"))
        .put("effort", p("string", "Optional: how hard it thinks, when the user asks: low, medium, high, max, off… (list_models says what each takes)"))

    /** What to do with a call left to work beside the chat, said on both tools that can be. */
    private const val LATER = "true: don't wait for it. You get a job number at once and go on, or end your answer; what came of it is given to you in this chat when it's done, even after your answer ended. "

    /** The tools beside [definitions]: `agent`, for a user's chats, then `termux`, for their agents too. */
    private fun handing(background: Boolean): List<JSONObject> = listOf(
        fn(
            "agent",
            "Hand a task to an agent with the same tools (termux too, when you have it) and a context of its own; it reports back when done. For research and other work that takes many pages, files or steps.",
            JSONObject().put("task", p("string", "The whole task: what to find or do, and what to report back. The agent sees nothing of this conversation: give it the addresses and the full paths of the files it needs."))
                .let { choosing(it, "Optional: the model that does it, when the user asks for one. Default: the model you are") }
                .put("local", p("boolean", "true: only a model running on the user's own computer does it, when they ask for that (it fails when there is none)"))
                .apply { if (background) put("background", p("boolean", LATER + "For long work, so the user can go on talking to you. It shares the browser with you, so leave browse to it meanwhile. Default false")) },
            listOf("task"),
        ),
        fn(
            "termux",
            "Run a command in Termux, a Linux terminal on the user's phone (bash, no root), and get its output once it ends. For what no other tool does: network checks, scripts, git, ssh, converting files. " +
                "Install what's missing with pkg install -y (nmap, python, git…); without root, nmap needs -sT, or -sn --unprivileged. Nothing can be typed in while it runs, so pass flags that answer questions. " +
                "A cd holds for the next command. Its files are its own: write_file and read_file don't reach them, nor it the app's. " +
                "The user reads each command before it runs: keep them short and clear, and never delete or change what they didn't ask about.",
            JSONObject().put("command", p("string", "The command, for bash"))
                .put("seconds", p("integer", "Its time limit (default ${Termux.SECONDS}, at most ${Termux.MAX_SECONDS}" + (if (background) "; in the background ${Background.SECONDS}, at most ${Background.MAX_SECONDS}" else "") + ")"))
                .apply { if (background) put("background", p("boolean", LATER + "For what takes more than a minute or two (a download, a build, a long scan). Default false")) },
            listOf("command"),
        ),
    )

    /** The longest a browser tool waits before it looks at the page, in seconds. */
    private const val PAUSE = 60

    /** What a browser tool can be told, for a page that needs time. */
    private fun pausing(o: JSONObject) = o.put("seconds", p("integer", "Optional: wait this long first (at most $PAUSE), for a page that needs time to load, play or answer"))

    /** `open_page`: with [jobs] (a chat in the history), a long test goes on as a background job. */
    private fun openPage(jobs: Boolean) = fn(
        "open_page",
        "Open a page in the app's browser and read its text back like browse (scripts run, links numbered; for your own pages, with any script errors and files that didn't load). " +
            "A site comes up on the user's screen. An HTML file you wrote opens out of their sight, for you to check, unless you set show: " +
            "set it when they asked for something to look at (a drawing, a game, a chart); otherwise tell them to tap View page on the step. To see how it looks, call browser_screenshot after.",
        JSONObject().put("page", p("string", "A web address (reddit.com/r/LocalLLaMA), or your file's path (fajr/index.html)"))
            .put("show", p("boolean", "For your own page: bring it up on the user's screen, when they asked for something to see (a drawing, a game) or to see it now"))
            .put("test", p("boolean", "true: the page is a test you wrote: it does its checks by itself, waits for what it needs (your app in an iframe, a model's answer), then calls llamachat.done(result) with a text. It runs out of sight in a browser of its own. " +
                if (jobs) "You get the result at once if it ends within seconds; else a job number, and the result in this chat when it ends, even after your answer ended: go on with something else, or end your answer." else "You get the result when it ends."))
            .put("seconds", p("integer", "With test: its time limit (default ${PageTests.SECONDS}, at most ${PageTests.MAX})")),
        listOf("page"),
    )

    private val definitions: JSONArray = JSONArray().apply {
        put(fn("web_search", "Search the web. Returns titles, links and snippets.", JSONObject().put("query", p("string", "What to search for")), listOf("query")))
        put(
            fn(
                "read_page",
                "Read a web page's main text (menus left out), or an API's JSON as it is, in parts of 12000 characters: to read on, call again with the offset it gives. " +
                    "For a big JSON answer, name the keys you need in keep. Pages that need a browser open in the browser by themselves.",
                JSONObject().put("url", p("string", "The page's address")).put("offset", p("integer", "Where to start reading (default 0)"))
                    .put("keep", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")).put("description", "For JSON: only these keys, as path: value lines, e.g. [\"Fajr\", \"Sunrise\", \"readable\"]")),
                listOf("url"),
            ),
        )
        put(
            fn(
                "browse",
                "Open a page in the phone's browser, which runs its scripts: for shops and sites that build pages with JavaScript, block plain reading, or need clicking through (search boxes, filters, next pages). Its links, buttons and fields come numbered, as [12]: to follow a link, click its number rather than typing an address you guess.",
                JSONObject().put("url", p("string", "The page's address")),
                listOf("url"),
            ),
        )
        put(fn("browser_click", "Click a numbered link or button on the browser's page, and read the page that follows. A link's number from a page read before opens it too.", pausing(JSONObject().put("number", p("integer", "The [number] from the page"))), listOf("number")))
        put(
            fn(
                "browser_type",
                "Type into a numbered field on the browser's page (a search box), press Enter, and read the page that follows.",
                pausing(JSONObject().put("number", p("integer", "The field's [number]")).put("text", p("string", "What to type")).put("submit", p("boolean", "Press Enter after (default true)"))),
                listOf("number", "text"),
            ),
        )
        put(fn("browser_screenshot", "See the browser's page as an image (for pictures, charts, layouts). The user sees nothing of it but the picture.", pausing(JSONObject()), emptyList()))
        put(
            fn(
                "open_url",
                "Open a link in the user's own browser app, outside Llama Chat: for sites they sign in to or buy on. To show a page in the app, use open_page " +
                    "(a link in your reply opens there too when they tap it).",
                JSONObject().put("url", p("string", "The address")), listOf("url"),
            ),
        )
        put(
            fn(
                "set_alarm", "Set an alarm in the phone's Clock app: only when the user asks for one there, or for a time that repeats every week. You can't see, change or remove it afterward: say so. " +
                    "To wake the user once, for prayer times and other reminders, use remind (alarm: true to ring).",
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
        put(
            fn(
                "draft_email", "Write an email for the user to send: opens their email app with it filled in.",
                JSONObject()
                    .put("to", p("string", "Email addresses or contacts' names, separated by commas; empty if unknown"))
                    .put("subject", p("string", "The subject (to answer a mail: Re: and its subject)"))
                    .put("body", p("string", "The text"))
                    .put("cc", p("string", "Optional: addresses or names to copy")),
                listOf("body"),
            ),
        )
        put(fn("call", "Open the dialer with a number (the user presses call).", JSONObject().put("to", p("string", "A contact's name or a phone number")), listOf("to")))
        put(
            fn(
                "directions", "Show a place in the maps app, to get directions there.",
                JSONObject().put("destination", p("string", "Place or address")),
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
        put(
            fn(
                "schedule_task",
                "Schedule a request to run by itself at a time of day, every day or on some days (\"every morning: the weather\"). Its answer arrives as a notification. It can use the tools that need no confirmation, set reminders, and read and write files. If a task like it exists (list_scheduled_tasks), change that one.",
                JSONObject()
                    .put("prompt", p("string", "The request, written to stand on its own"))
                    .put("time", p("string", "HH:MM, 24-hour"))
                    .put("days", JSONObject().put("type", "array").put("description", "Optional: only on these days").put("items", JSONObject().put("type", "string").put("enum", JSONArray(DAY_NAMES))))
                    .put("day_of_month", p("integer", "Optional: run once a month, on this day (1 to 28), instead of every day"))
                    .let { choosing(it, "Optional: the model that runs it, whatever they use by then, when the user asks for one (\"default\" goes back to the one they use)") }
                    .put("local", p("boolean", "true: only a model running on the user's own computer runs it, whatever model they use by then: for a task that reads private things (notifications, calendar, email), or when they ask. Default false"))
                    .put("id", p("string", "Only to change a task that exists: its id, from list_scheduled_tasks. Leave it out for a new task")),
                listOf("prompt", "time"),
            ),
        )
        put(fn("list_scheduled_tasks", "The scheduled tasks (their ids, times and requests) and the reminders set.", JSONObject(), emptyList()))
        put(fn("delete_scheduled_task", "Delete a scheduled task (the user confirms).", JSONObject().put("id", p("string", "Its id, from list_scheduled_tasks")), listOf("id")))
        put(
            fn(
                "delete_reminders", "Delete reminders set before: a batch by its name, or one reminder by its text, as list_scheduled_tasks gives them (the user confirms).",
                JSONObject().put("name", p("string", "The batch's name or the reminder's text")).put("from", p("string", "YYYY-MM-DD: only those from this day on (default all)")),
                listOf("name"),
            ),
        )
        put(
            fn(
                "remind", "Show the user reminder notifications at times (no calendar event); with alarm, they ring like the clock's alarm: use that to wake the user, " +
                    "rather than set_alarm, since you can list and delete reminders. Several at once (a month of prayer times): list them all in reminders, in one call, " +
                    "each with its own alarm when some ring and some don't. For every day: set them to the month's end, and have a monthly scheduled task set the next month's " +
                    "(add it to one that exists, by its id). Reminders already set stay: to change them, delete_reminders first.",
                JSONObject().put("text", p("string", "What to remind")).put("at", p("string", "Local time, YYYY-MM-DDTHH:MM"))
                    .put("alarm", p("boolean", "Ring like an alarm until dismissed: only to wake up or for a prayer time; default false. In reminders, each one's own alarm comes first"))
                    .put("label", p("string", "For several reminders: a short name for the batch, e.g. “Fajr, January”; the user sees them as one group"))
                    .put(
                        "reminders",
                        JSONObject().put("type", "array").put("description", "Instead of text and at: many reminders, up to 100")
                            .put("items", JSONObject().put("type", "object").put("properties", JSONObject().put("text", p("string", "What to remind")).put("at", p("string", "Local time, YYYY-MM-DDTHH:MM")).put("alarm", p("boolean", "Ring like an alarm (default: the call's alarm)"))).put("required", JSONArray(listOf("text", "at")))),
                    ),
                emptyList(),
            ),
        )
        put(fn(
            "read_calendar",
            "The user's calendar events between two days, past or future (last month, next Tuesday). With no dates: today and the 6 days after.",
            JSONObject()
                .put("from", p("string", "First day, YYYY-MM-DD (default today)"))
                .put("to", p("string", "Last day, YYYY-MM-DD, included (default 6 days after from). At most a year after from.")),
            emptyList(),
        ))
        put(fn(
            "read_contacts",
            "Look up the user's contacts: by a name, number, email or company, or everyone with a birthday in a month. Gives each one's numbers, emails, birthday, address, company and notes.",
            JSONObject()
                .put("query", p("string", "Part of a name, a number, an email or a company"))
                .put("birthday_month", p("integer", "Instead of query: 1-12, for the contacts born that month")),
            emptyList(),
        ))
        put(fn("read_notifications", "The notifications the phone received lately (app, title, text), to summarize or answer about them.", JSONObject().put("hours", p("integer", "How far back (default 24)")), emptyList()))
        put(
            fn(
                "search_email",
                "Search the user's Gmail (read only). Gives the newest matches: id, date, sender, subject, labels, attachments. Read one with read_email.",
                JSONObject()
                    .put("query", p("string", "As in Gmail's search box: words, from:bank, subject:invoice, after:2026/11/01, is:unread, in:inbox, has:attachment (default in:inbox)"))
                    .put("max", p("integer", "How many, newest first (default 20, at most 50)")),
                emptyList(),
            ),
        )
        put(
            fn(
                "read_email",
                "Read one email by its id from search_email: its senders, subject, labels, attachments and text, in parts of 12000 characters. With attachment: save that file to your files instead (a PDF's text comes with it), to read with read_file.",
                JSONObject()
                    .put("id", p("integer", "The id from search_email"))
                    .put("offset", p("integer", "Where to start reading (default 0)"))
                    .put("attachment", p("string", "Optional: an attachment's name, as read_email lists it")),
                listOf("id"),
            ),
        )
        put(
            fn(
                "media", "Control what is playing (music, podcasts, videos).",
                JSONObject().put("action", JSONObject().put("type", "string").put("enum", JSONArray(listOf("play_pause", "play", "pause", "next", "previous")))),
                listOf("action"),
            ),
        )
        put(fn("do_not_disturb", "Turn Do Not Disturb on (priority only) or off.", JSONObject().put("on", p("boolean", "true for on")), listOf("on")))
        put(fn("flashlight", "Turn the flashlight on or off.", JSONObject().put("on", p("boolean", "true for on")), listOf("on")))
        put(
            fn(
                "ping",
                "Ping a computer, a router or a site from the phone: how many answered, and each time in ms.",
                JSONObject().put("host", p("string", "A name or an IP address: example.com, 192.168.1.1")).put("count", p("integer", "How many pings (default 4, at most ${Ping.MAX_COUNT})")),
                listOf("host"),
            ),
        )
        put(
            fn(
                "list_models",
                "The models of the user's servers: their ids, which run on the user's own computer or in the cloud, and the efforts each takes. For when they ask, or to name one (in agent, schedule_task, or a page's llamachat.ask).",
                JSONObject().put("search", p("string", "Optional: only those with this in their name")),
                emptyList(),
            ),
        )
        put(
            fn(
                "calculate",
                "Run JavaScript to work something out exactly (sums, dates, a list of times): the last expression's value comes back, with what console.log printed. No web or files; stopped after 5 seconds. Use it rather than counting in your head.",
                JSONObject().put("code", p("string", "The script, e.g. times.map(t => …)")),
                listOf("code"),
            ),
        )
        put(fn("copy_text", "Copy text to the clipboard.", JSONObject().put("text", p("string", "The text")), listOf("text")))
        put(
            fn(
                "write_file",
                "Write a file in the app's storage, which lasts between chats and scheduled runs: notes (notes/list.md), data (a timetable as CSV or JSON), and web pages (HTML, JS, CSS) to show with open_page. It replaces the file of that path. " +
                    "A page's relative links load its other files, and its scripts can use llamachat.read(path), llamachat.write(path, text), llamachat.list() and llamachat.remove(path) to keep data in the files, " +
                    "and await llamachat.ask(prompt, {system, images, local, model, effort}) to have you answer something for it (your reply's text), with images a list of pictures you'll see (data URLs, URLs, Files or Blobs, canvases, <img> or <video> elements), " +
                    "and local: true for private data, so that only a model on the user's own computer answers (it fails when there is none). " +
                    "Leave model out, so the user's choice in Settings answers, unless they asked for a given one: model takes a name or an id, effort how hard it thinks (it doesn't by default, for speed), and an ask fails when the model isn't there. " +
                    "await llamachat.models({local}) lists what model can be, for a page that lets them choose: [{id, name, local, ready, efforts}]. " +
                    "await llamachat.model({local, model}) gives the model an ask would go to now, to show in the page: {name, id, local} (local: true when it runs on the user's own computer), or null when there is none; " +
                    "the user can switch models, so get it again before each ask. A page can also fetch the web. " +
                    "Its scripts can use your tools too: await llamachat.tool(name, {arguments}) gives your result's text (remind, set_alarm, read_calendar, web_search, get_location…; " +
                    "it fails when not done), and what needs the user's OK asks them in the artifact. llamachat.notify(title, text) shows a notification now: " +
                    "the web's Notification doesn't exist here, and an artifact is paused, its sound too, when the user leaves it or the screen turns off (unless they tick Keep running in the background in its menu on the Artifacts screen); an ask already sent is still answered. For later use the remind tool. " +
                    "await llamachat.ping(host, {timeout}) pings a name or an IP address once: the time in ms, or null when nothing answered in time (timeout in seconds, default 2); " +
                    "it fails when the name has no address or there's no network. For a live graph, call it again about a second after the last one ended. " +
                    "await llamachat.fetch(url, {method, headers, body, timeout}) is the web's fetch, made by the app and answered with a Response (status, ok, text(), json(), blob()): for what a page's own fetch can't reach, " +
                    "a device on the user's network or any http:// address (a TV, a lamp, a router), and sites that refuse other pages (CORS). The user is asked about each device, in the saved artifact: " +
                    "while you check the page here a device can't be reached, so say so instead of looking for a way around (pages can't use termux). It fails when nothing answers (timeout in seconds, default 15). " +
                    "The camera and the microphone (navigator.mediaDevices.getUserMedia) and <input type=file> work only once the page is saved as an artifact, where the user is asked. " +
                    "For a page's lock, await llamachat.unlock(reason) shows the phone's fingerprint (or screen lock) prompt: true once passed, false if cancelled (the web's passkeys don't work here). " +
                    "A saved artifact can also run by itself, hidden, to plan reminders whose times change (prayer times, a medicine course): " +
                    "llamachat.onWake(async () => {…}) is what runs then (return a short summary). await llamachat.wake.weekly('sun', '01:00') (or wake.daily('01:00')), called as the page opens, " +
                    "asks the user once to let it wake at that time, and is true while it's on. await llamachat.reminders.replace([{at: a Date or 'YYYY-MM-DDTHH:MM', text, ring}]) sets the page's own reminders, " +
                    "replacing every one it set before, with no tap from the user (ring: true rings like an alarm); llamachat.reminders.list() gives them. " +
                    "Take times from an API when there's one (prayer times: api.aladhan.com, a month per request), keep its last answer (localStorage) and plan from that, so a run without internet still works. " +
                    "Plan about 10 days ahead, and plan again on wake, each time the page opens, and when its settings change. " +
                    "llamachat.hidden is true while it runs hidden: then only its files, localStorage, its reminders and notify work. " +
                    "An artifact can also receive what the user shares from other apps: put <meta name=\"llamachat-share\" content=\"text, link, image/*\"> in its first page's head " +
                    "(needed: it's what the phone offers it for; any of text, link, and file types such as image/*, audio/*, video/*, application/pdf, or */* for all files), and call llamachat.onShare?.(async ({title, text, url, files}) => {…}) as the page loads: " +
                    "files are File objects, and text, url and title are '' when there are none. It's then in the phone's share menu, and in the sheet Llama Chat opens for a share. " +
                    "To check it, llamachat.testShare({text, url, files}) calls it as a share would. " +
                    "Going out, in an artifact: await navigator.share({files, text, url}) opens the phone's share menu (WhatsApp…), and a link with download (<a download>, its href a Blob's address or a file) asks where to save; both only right after a tap. " +
                    "To pass data to another phone, share a file and read it back there with an <input type=file> button. " +
                    "While you check a page, its notifications and the tools that ask the user don't run: the page's reading says what it did, so don't check with read_notifications.",
                JSONObject().put("path", p("string", "Like notes/shopping.md or fajr/index.html")).put("content", p("string", "The whole file")),
                listOf("path", "content"),
            ),
        )
        put(
            fn(
                "edit_file",
                "Change part of a file without writing it all again: replaces the exact text find, which must be in the file once, with replace.",
                JSONObject().put("path", p("string", "The file")).put("find", p("string", "The exact text to change, with enough around it to be found once")).put("replace", p("string", "What to put instead")),
                listOf("path", "find", "replace"),
            ),
        )
        put(
            fn(
                "read_file",
                "Read a file, in parts of 12000 characters. With no path (or a folder): the list of files. With find: only its lines that contain it (a date, a word), numbered, with those around them. In a long file, find first, then read there with line.",
                JSONObject().put("path", p("string", "The file, or a folder")).put("find", p("string", "Optional: text the lines must contain"))
                    .put("line", p("integer", "The line to start from (default 1)")).put("lines", p("integer", "Optional: how many lines"))
                    .put("offset", p("integer", "Only inside a line too long for one part: the character to start from")),
                emptyList(),
            ),
        )
        put(fn("delete_file", "Delete a file, or a folder with its files. The user confirms.", JSONObject().put("path", p("string", "The file or folder")), listOf("path")))
        put(fn(
            "install_skill",
            "Add a skill from your files: a .zip, a SKILL.md, or a folder with one (a skill the user shared into the chat, one you downloaded). One of the same name is replaced. The user confirms.",
            JSONObject().put("path", p("string", "The .zip, SKILL.md or folder, e.g. .chats/…/tea-timer.zip")),
            listOf("path"),
        ))
        put(
            fn(
                "save_artifact",
                "Keep a page you made as an artifact: a small app the user opens again from Artifacts in the menu, full screen, and can put on their home screen. " +
                    "It saves the page's folder as it is now (all its files: keep each app in a folder of its own, like tasbih/index.html); saving from the same folder again makes a new version. " +
                    "Its scripts keep data with llamachat.write/read (in the files, so you can read it too) or localStorage (its own for each artifact), and can use your tools (llamachat.tool). Check the page with open_page first.",
                JSONObject().put("page", p("string", "The page that opens first, like tasbih/index.html"))
                    .put("name", p("string", "Its short name, for the home screen (Tasbih)"))
                    .put("icon", p("string", "One emoji for its icon"))
                    .put("color", p("string", "Optional: the icon's background color, as #rrggbb"))
                    .put("update", p("string", "Optional: an artifact the user has (its name or id, as artifacts list gives it) that this page is a new version of, from another folder: one shared into the chat, say. Its data, home-screen icon, wake and reminders stay.")),
                listOf("page", "name", "icon"),
            ),
        )
        put(
            fn(
                "artifacts",
                "The artifacts the user kept (their small apps), and the public gallery of artifacts and skills people made. list: each one's name, icon, version and page. change: puts the files of the one named back in its folder, " +
                    "as the user has it now, so you can change them (read_file, edit_file), check the page with open_page, and save it again with save_artifact from the same page: a new version of it, never a second artifact. " +
                    "Use it when the user asks to change, fix or improve one of their apps. publish: when they ask to share one in the public gallery, makes a clean copy of it, without their data, " +
                    "and says how to write its description and take its screenshots there. " +
                    "gallery: what's in the gallery, for when the user wants an app or a skill to install, something new, or a ready one rather than one you'd make. offer: shows the user an Install button for those you suggest from it (apps). " +
                    "use: when the user wants a skill of the gallery used now, without adding it to theirs: they read it and say yes, then you're given it to follow in this chat.",
                JSONObject().put("action", JSONObject().put("type", "string").put("enum", JSONArray(listOf("list", "change", "publish", "gallery", "offer", "use"))).put("description", "What to do"))
                    .put("name", p("string", "For change and publish: the artifact's name (or id), as list gives it. For use: the skill's name in the gallery (skills/tea-timer)"))
                    .put("search", p("string", "For gallery, optional: English words to look for (kids game). Without them, everything there"))
                    .put("apps", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")).put("description", "For offer: their names in the gallery (pop-games, skills/tea-timer), the best 1 to 4")),
                listOf("action"),
            ),
        )
        put(
            fn(
                "publish_skill",
                "Gets one of the user's skills ready for the public gallery, when they ask to share or publish it. copy: makes a copy to work in, and says what to change there. " +
                    "ready: once that's done, the user reads the copy over and publishes it.",
                JSONObject().put("action", JSONObject().put("type", "string").put("enum", JSONArray(listOf("copy", "ready"))).put("description", "What to do"))
                    .put("skill", p("string", "The skill's name"))
                    .put("category", JSONObject().put("type", "string").put("enum", JSONArray(Publish.CATEGORIES)).put("description", "For ready: the closest one"))
                    .put("changes", p("string", "For ready, optional: what's new, when it was published before")),
                listOf("action", "skill"),
            ),
        )
        put(
            fn(
                "publish_artifact",
                "The last step of publishing an artifact in the gallery, once artifacts with action publish made its clean copy and you took screenshots there: its text and screenshots, which the user goes over, changes and publishes. " +
                    "Write for people who don't know it, in English unless the user says otherwise, with nothing about the user.",
                JSONObject().put("artifact", p("string", "The artifact's name (or id)"))
                    .put("name", p("string", "Its name in the gallery: short, says what it is (Water tracker)"))
                    .put("description", p("string", "One to three plain sentences: what it does, and what one sees in it"))
                    .put("category", JSONObject().put("type", "string").put("enum", JSONArray(Publish.CATEGORIES)).put("description", "The closest one"))
                    .put("changes", p("string", "Optional: what's new, when it was published before"))
                    .put("screenshots", JSONObject().put("type", "array").put("items", JSONObject().put("type", "integer")).put("description", "The numbers of the best 1 to 4, the first one for the gallery's list"))
                    .put("try", JSONObject().put("type", "string").put("enum", JSONArray(Publish.TRIES)).put("description", "How it opens on the gallery's website, where people try it without the app: sample, with the data you made up (it shows nothing worth seeing without: a diary, a tracker); empty, as when it's new (a game, a tool); off, when it does nothing without the phone or the model")),
                listOf("artifact", "name", "description", "category", "screenshots", "try"),
            ),
        )
        put(openPage(jobs = false))
    }

    /** Things that leave the app or change the phone wait for a tap; reading and harmless ones run at once. */
    private fun needsConfirm(call: ToolCall) =
        call.name in setOf("set_alarm", "set_timer", "add_calendar_event", "draft_message", "draft_email", "call", "directions", "open_url", "schedule_task", "delete_scheduled_task", "delete_reminders", "delete_file", "install_skill", "remind", "do_not_disturb") ||
            (call.name == "read_calendar" && !granted(Manifest.permission.READ_CALENDAR)) ||
            (call.name == "read_contacts" && !granted(Manifest.permission.READ_CONTACTS)) ||
            (call.name == "read_notifications" && !NotificationReader.granted(app)) ||
            // (not installed or not set up, it fails at once, saying what the user has to do)
            (call.name == "termux" && Termux.installed(app)) ||
            // The location is asked for once, with Android's own prompt; after that it's just read (unless
            // the phone's location switch is off: then the card offers to turn it on).
            (call.name == "get_location" && (!granted(Manifest.permission.ACCESS_COARSE_LOCATION) || !locationOn()))

    /** What a tap on the notification can let through: it runs without opening another app. */
    private val quiet = setOf("termux", "remind", "schedule_task", "delete_scheduled_task", "delete_reminders", "delete_file", "do_not_disturb")

    /**
     * Whether [call] can be decided from its notification, with the app off screen. Not when it needs a permission or a
     * setting first, nor when its card has more to read: a warning, a skill, or more than a notification shows.
     */
    fun offScreen(call: ToolCall) = call.name in quiet && call.guarded == null && !call.leaving && call.install == null && call.skill == null &&
        permission(call) == null && (call.name != "do_not_disturb" || Phone.dndGranted(app)) &&
        (call.name !in setOf("remind", "schedule_task") || holds(call).isEmpty()) && fitsNotification(describe(call))

    /** Short enough to be read whole in a notification: nobody approves the part of a command they weren't shown. */
    internal fun fitsNotification(text: String) = text.length <= 240 && text.lines().size <= 5

    private fun locationOn() = app.getSystemService(LocationManager::class.java).isLocationEnabled

    private fun granted(permission: String) = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /**
     * The permission to ask for when the user taps the card's button, if any: contacts for a message or call
     * to a name (it still goes ahead without, with no number), the location for the location (it can't).
     */
    fun permission(call: ToolCall): Pair<String, Boolean>? = when {
        call.name in setOf("draft_message", "call") && call.args.optString("to").let { it.isNotBlank() && it.none(Char::isDigit) } &&
            !granted(Manifest.permission.READ_CONTACTS) -> Manifest.permission.READ_CONTACTS to false
        call.name == "draft_email" && (call.args.optString("to") + "," + call.args.optString("cc")).split(',').any { it.isNotBlank() && '@' !in it } &&
            !granted(Manifest.permission.READ_CONTACTS) -> Manifest.permission.READ_CONTACTS to false
        call.name == "get_location" && !granted(Manifest.permission.ACCESS_COARSE_LOCATION) -> Manifest.permission.ACCESS_COARSE_LOCATION to true
        call.name == "termux" && !Termux.granted(app) -> Termux.PERMISSION to true
        call.name == "read_calendar" && !granted(Manifest.permission.READ_CALENDAR) -> Manifest.permission.READ_CALENDAR to true
        call.name == "read_contacts" && !granted(Manifest.permission.READ_CONTACTS) -> Manifest.permission.READ_CONTACTS to true
        call.name in setOf("schedule_task", "remind") && !Schedules.canNotify() && Build.VERSION.SDK_INT >= 33 -> Manifest.permission.POST_NOTIFICATIONS to false
        else -> null
    }

    /**
     * A call's arguments as sent back to the model. A written file's content stays, so the model changes the
     * file from what it sees instead of reading it again; once [ToolCall.cut] (a newer version was written,
     * or the context fills up), it's left out. Arguments that can't be read go as none: servers refuse them.
     */
    fun sent(call: ToolCall): String {
        if (call.broken) return "{}"
        if (call.name != "write_file" || !call.cut || call.arguments.length < 1500) return call.arguments
        return runCatching {
            val a = JSONObject(call.arguments)
            a.put("content", leftOut(a.optString("content").length)).toString()
        }.getOrDefault(call.arguments)
    }


    /** Whether a read_file call asks for less than the file from its start: some lines, or from further on. */
    fun partOf(a: JSONObject) = a.optString("find").isNotBlank() || a.optInt("offset") > 0 || a.optInt("line") > 1 || a.optInt("lines") > 0

    /**
     * read_file of a whole file the chat already shows as it is now (read, or written, and not changed since):
     * a short answer saying so, instead of the same text again.
     */
    private fun unchanged(a: JSONObject, history: List<Msg>): String? {
        if (history.isEmpty() || partOf(a)) return null
        val key = { p: String -> runCatching { Files.clean(p) }.getOrNull() }
        val path = key(a.optString("path")) ?: return null
        val text = Files.text(path) ?: return null
        val reading = runCatching { Files.read(path) }.getOrNull() ?: return null
        return when (Rereads.seen(history, path, text, reading, key)) {
            "wrote" -> "Unchanged since you wrote it: the content of your write_file above is $path as it is now."
            "read" -> "Unchanged since you read it: your read_file of it above is $path as it is now."
            else -> null
        }
    }

    /** The page a call wrote or opened, for its card's button. */
    fun page(call: ToolCall): String? = when (call.name) {
        "open_page" -> target(call.args).takeIf { it.isNotEmpty() }?.let { Files.pathOf(it) ?: it }
        else -> null
    }

    /** What an open_page call opens: a web address, or a file's (older calls named it path). */
    private fun target(a: JSONObject): String {
        val t = a.optString("page").ifBlank { a.optString("path") }.trim()
        // (Cards draw it while the call is still streaming in: half an address must not throw.)
        if (t.isEmpty()) return ""
        return when {
            Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(t) -> t
            Files.exists(t) -> Files.url(t)
            !t.contains(' ') && Regex("^[^/]+\\.[a-z]{2,}(:\\d+)?(/.*)?$", RegexOption.IGNORE_CASE).matches(t) && !t.endsWith(".html", true) -> "https://$t"
            else -> runCatching { Files.url(t) }.getOrDefault(t)
        }
    }

    /** The page of an open_page call is for the user: a site, or one of the model's own it means to show them; else it only checks it. */
    fun shows(call: ToolCall) = call.name == "open_page" && !call.args.optBoolean("test") && (call.args.optBoolean("show") || Files.pathOf(target(call.args)) == null)

    /** One line for the card (with why it asks, when it's only because of what the chat read). */
    fun describe(call: ToolCall): String = if (call.leaving && call.state == ToolCall.State.Confirm) {
        val a = call.args
        "This chat is on a local model, and ${call.chosen?.text} runs in the cloud. It would get this:\n\n" + a.optString(if (call.name == "agent") "task" else "brief") + (call.guarded?.let { "\n\nThis chat read $it: check that nothing private goes out." } ?: "")
    } else
        (call.install?.text?.takeIf { call.state == ToolCall.State.Confirm } ?: line(call)) + (call.guarded?.takeIf { call.state == ToolCall.State.Confirm }?.let { "\nThis chat read $it: check that nothing private goes out." } ?: "")

    private fun line(call: ToolCall): String {
        val a = call.args
        return when (call.name) {
            "agent" -> (if (a.optBoolean("local")) "Local agent" else "Agent") + (by(call)?.let { " ($it)" } ?: "") + ": " + a.optString("task").lineSequence().first().let { if (it.length > 90) it.take(90).substringBeforeLast(' ') + "…" else it } + beside(a)
            // (No tool any more: for the chats that have one.)
            "wait" -> if (a.has("job")) "Wait for background job ${a.optInt("job")}" else "Wait ${a.optInt("seconds")} s"
            "web_search" -> "Search: ${a.optString("query")}"
            "read_page" -> "Read ${short(a.optString("url"))}" + (a.optJSONArray("keep")?.takeIf { it.length() > 0 }?.let { k -> " (" + (0 until k.length()).joinToString(", ") { k.optString(it) } + ")" } ?: "") +
                (a.optInt("offset").takeIf { it > 0 }?.let { " from $it" } ?: "")
            "browse" -> a.optString("url").let { u -> if (u.startsWith("data:")) "Open a page it wrote" else Files.pathOf(u)?.let { "Open page $it" } ?: "Browse ${short(u)}" }
            "browser_click" -> "Click " + (Browser.element(a.optInt("number"))?.label?.takeIf { it.isNotBlank() }?.let { "“$it”" } ?: "[${a.optInt("number")}]")
            "browser_type" -> "Type “${a.optString("text")}”" + (Browser.element(a.optInt("number"))?.label?.takeIf { it.isNotBlank() }?.let { " into “$it”" } ?: "")
            "browser_screenshot" -> "Look at the page"
            "open_url" -> "Open ${short(a.optString("url"))}"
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
            "draft_email" -> "Email" + (a.optString("to").takeIf { it.isNotBlank() }?.let { " to $it" } ?: "") +
                (a.optString("subject").takeIf { it.isNotBlank() }?.let { ": “$it”" } ?: "") + "\n" + a.optString("body").take(200)
            "search_email" -> "Search email: ${a.optString("query").ifBlank { "in:inbox" }}"
            "read_email" -> a.optString("attachment").takeIf { it.isNotBlank() }?.let { "Save the attachment “$it”" }
                ?: call.result.lineSequence().firstOrNull { it.startsWith("Subject: ") }?.let { "Read “${it.removePrefix("Subject: ").take(80)}”" }
                ?: "Read email ${a.optString("id")}"
            "call" -> "Call ${a.optString("to")}"
            "directions" -> "Directions to ${a.optString("destination")}"
            "open_app" -> "Open ${a.optString("name")}"
            "get_location" -> if (call.state == ToolCall.State.Confirm) "Share your approximate location" else "Location"
            "flashlight" -> "Flashlight " + if (a.optBoolean("on")) "on" else "off"
            "schedule_task" -> schedule(a)?.let { (if (Schedules.list.any { s -> s.id == it.id }) "Change to " else "") + "${it.whenText}: “${it.prompt}”" + (by(call) ?: it.modelText)?.let { m -> " · $m" }.orEmpty() + if (it.local) " · local models only" else if (Schedules.list.any { s -> s.id == it.id && s.local }) " · no longer for local models only" else "" } ?: "Schedule “${a.optString("prompt")}”"
            "remind" -> reminders(a).let { list ->
                val ringing = list.count { it.alarm }
                when {
                    list.size > 1 -> (a.optString("label").takeIf { it.isNotBlank() }?.let { "$it: " } ?: "") + "${list.size} reminders, ${list.first().at.replace('T', ' ')} to ${list.last().at.replace('T', ' ')}: " +
                        list.map { it.text }.distinct().take(2).joinToString(", ") { "“$it”" }
                    else -> "Remind “${list.firstOrNull()?.text.orEmpty()}” · ${list.firstOrNull()?.at.orEmpty().replace('T', ' ')}"
                } + when {
                    ringing == 0 -> ""
                    ringing == list.size -> " · rings"
                    else -> " · $ringing ring"
                }
            }
            // The count while it waits for the tap; once they're deleted, there's none to count.
            "delete_reminders" -> "Delete " + (if (call.state == ToolCall.State.Confirm) runCatching { matching(a).size }.getOrDefault(0).let { if (it == 1) "the reminder" else "$it reminders" } else "reminders") +
                " “${a.optString("name")}”" + (a.optString("from").takeIf { it.isNotBlank() }?.let { " from $it on" } ?: "")
            "list_scheduled_tasks" -> "Scheduled tasks"
            "delete_scheduled_task" -> "Delete " + (Schedules.list.firstOrNull { it.id == a.optString("id") }?.let { "${it.whenText}: “${it.title}”" } ?: "scheduled task ${a.optString("id")}")
            "read_calendar" -> if (call.state == ToolCall.State.Confirm) "Let the model read your calendar" else "Calendar"
            "read_contacts" -> if (call.state == ToolCall.State.Confirm) "Let the model read your contacts" else
                a.optInt("birthday_month").takeIf { it in 1..12 }?.let { "Contacts: birthdays in " + java.time.Month.of(it).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) }
                    ?: "Contacts: ${a.optString("query")}"
            "read_notifications" -> if (call.state == ToolCall.State.Confirm) "Let the model read your notifications (Android asks for notification access)" else "Notifications"
            "media" -> "Media: " + a.optString("action").replace('_', '/')
            "do_not_disturb" -> "Do Not Disturb " + if (a.optBoolean("on")) "on" else "off"
            "copy_text" -> "Copy “${a.optString("text").take(60)}”"
            "termux" -> "Termux: ${a.optString("command").trim()}" + beside(a)
            "ping" -> "Ping ${a.optString("host").trim().take(80)}"
            "calculate" -> "Calculate"
            "new_chat" -> "Continue in a new chat" + (by(call)?.let { " with $it" } ?: "")
            "list_models" -> "List the models" + a.optString("search").trim().let { if (it.isEmpty()) "" else ": $it" }
            "write_file" -> "Write ${a.optString("path")}" + (a.optString("content").length.takeIf { it > 0 }?.let { " · ${Files.size(it.toLong())}" } ?: "")
            "edit_file" -> "Edit ${a.optString("path")}"
            "read_file" -> a.optString("path").takeIf { it.isNotBlank() }?.let { p -> "Read $p" + (a.optString("find").takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") + (a.optInt("line").takeIf { it > 1 }?.let { " from line $it" } ?: "") } ?: "List files"
            "delete_file" -> "Delete ${a.optString("path")}"
            "install_skill" -> "Add the skill " + a.optString("path").trimEnd('/').substringAfterLast('/').removeSuffix(".zip").removeSuffix(".md")
            "open_page" -> target(a).let { u -> (if (a.optBoolean("test")) "Test " else if (shows(call)) "Open " else "Check ") + (Files.pathOf(u) ?: short(u)) }
            "save_artifact" -> a.optString("update").takeIf { it.isNotBlank() }?.let { "Update artifact “$it”" }
                ?: "Save artifact “${a.optString("name").ifBlank { a.optString("page") }}”"
            "artifacts" -> when (a.optString("action")) {
                "change" -> "Open artifact “${a.optString("name")}” to change it"
                "publish" -> "Make a clean copy of “${a.optString("name")}” for the gallery"
                "gallery" -> "Look in the gallery" + a.optString("search").trim().let { if (it.isEmpty()) "" else " for “$it”" }
                "offer" -> "From the gallery"
                "use" -> call.skill?.let { s ->
                    if (call.state == ToolCall.State.Confirm) "Use the skill “${s.name}” by ${s.author} from the gallery, in this chat only?\n\n${SkillGallery.WARNING}" else "Use the gallery's skill “${s.name}”"
                } ?: "Get the skill “${a.optString("name")}” from the gallery"
                else -> "List artifacts"
            }
            "publish_skill" -> if (a.optString("action") == "ready") "Get the skill “${a.optString("skill")}” ready for the gallery" else "Copy the skill “${a.optString("skill")}” for the gallery"
            "publish_artifact" -> "Get “${a.optString("name")}” ready for the gallery"
            else -> call.name
        }
    }

    /** The model (and effort) a call names, for its card. */
    private fun by(call: ToolCall): String? = call.chosen?.text ?: listOf(call.args.optString("model"), call.args.optString("effort")).filter { it.isNotBlank() }.joinToString(", ").ifEmpty { null }

    /** The confirm button's word. */
    fun verb(call: ToolCall) = when (call.name) {
        "set_alarm" -> "Set alarm"
        "set_timer" -> "Start timer"
        "add_calendar_event" -> "Add to calendar"
        "draft_message", "draft_email" -> "Open draft"
        "web_search" -> "Search"
        "ping" -> "Ping"
        "termux" -> "Run"
        "agent", "new_chat" -> "Send it"
        "read_page", "browse", "open_page" -> "Open"
        "browser_type" -> "Type it"
        "save_artifact" -> call.install?.let { if (it.update) "Update" else "Install" } ?: "Save"
        "call" -> "Open dialer"
        "directions" -> "Open maps"
        "open_url" -> "Open"
        "schedule_task" -> "Schedule"
        "remind" -> "Remind me"
        "delete_scheduled_task", "delete_reminders", "delete_file" -> "Delete"
        "install_skill" -> "Add skill"
        "artifacts" -> "Use once"
        "read_calendar" -> "Allow calendar"
        "read_contacts" -> "Allow contacts"
        "read_notifications" -> "Give access"
        "do_not_disturb" -> if (Phone.dndGranted(app)) "Do it" else "Give access"
        "get_location" -> if (granted(Manifest.permission.ACCESS_COARSE_LOCATION)) "Turn on location" else "Allow location"
        else -> "Do it"
    }

    /** Tools that belong to a chat: a page's `llamachat.tool` can't use them. */
    private val chatOnly = setOf("agent", "termux", "list_models", "new_chat", "save_artifact", "artifacts", "publish_artifact", "publish_skill", "open_page", "browser_screenshot", "search_email", "read_email")

    /** The tools that read email, which anyone can have written to steer the model. */
    val mailReading = setOf("search_email", "read_email")

    /** The one that reads the notifications: a message anyone sends shows there too, beside login codes. */
    const val NOTES = "read_notifications"

    /**
     * What a chat read that others wrote and that holds private things, in words, or null: what reaches the web
     * asks first from then on. For notifications, unless the user turned that off (Settings → Tools).
     */
    fun wary(mail: Boolean, notes: Boolean, p: Settings = Prefs.current): String? =
        listOfNotNull("your email".takeIf { mail }, "your notifications".takeIf { notes && p.guardNotes }).takeIf { it.isNotEmpty() }?.joinToString(" and ")

    /**
     * What sends something to the web: once a chat read email or notifications, these wait for the user's tap, so a mail
     * can't have the model send the user's mail (or anything else) to an address of its choosing.
     * A page the model opens can fetch the web itself, so opening and saving its pages count too.
     */
    private val outward = setOf("web_search", "ping", "read_page", "browse", "browser_type", "open_page", "save_artifact")

    /** Tools that use the app's browser, where the model checks its own pages (a page there would go away). */
    private val browsing = setOf("browse", "browser_click", "browser_type", "read_page")

    private val names: Set<String> by lazy { (0 until definitions.length()).map { nameAt(definitions, it) }.toSet() }

    /** What an agent says it's doing, for people: one of these tools by its [title] ("write_page" → "Write page"), else as it says. */
    fun activity(status: String) = if (status in names) title(status) else status

    /** A tool's name for people: "set_alarm" → "Set alarm". */
    fun title(name: String) = name.replace('_', ' ').replaceFirstChar { it.uppercase() }

    /**
     * A call from a page's script (`llamachat.tool`), with what the model has. What needs the user's OK goes
     * through [ask] (the artifact's dialog: the context to run it with, or null when they said no); without
     * one (the model checking its page in the browser) it isn't done. The call's state says how it went.
     * [limited]: someone else's page, which gets only [Outside.TOOLS] and asks for nearly all of them.
     */
    suspend fun fromPage(name: String, arguments: String, limited: Boolean, ask: (suspend (ToolCall) -> Context?)?): ToolCall {
        val call = ToolCall("page", name, arguments)
        fun not(state: ToolCall.State, why: String) = call.also { it.state = state; it.result = why }
        if (name in chatOnly || name !in names) return not(ToolCall.State.Failed, "Pages can't use “$name”." + if (name == "termux") " For a device on the network or an http:// address, use llamachat.fetch(url, {method, headers, body})." else "")
        if (limited && name !in Outside.TOOLS) return not(ToolCall.State.Failed, "“$name” isn't for an artifact from someone else. Its files are in llamachat.read, write, list and remove.")
        val asks = needsConfirm(call) || (limited && name !in Outside.FREE)
        // While the model checks the page it reads what the page shows; an artifact the user opened shows it to them
        // (and what it asks the model after that goes to a local one: Files.Bridge.ask).
        val local = ask != null || Local.only()
        refusal(name, local)?.let { return not(ToolCall.State.Declined, it) }
        if (call.broken) return not(ToolCall.State.Failed, "The arguments aren't a JSON object.")
        if (ask == null && (asks || name in browsing)) {
            return not(ToolCall.State.Declined, "Not done while the page is checked in the chat: it runs when the user opens the artifact.")
        }
        call.result = if (asks) {
            val context = ask!!(call) ?: return not(ToolCall.State.Declined, "The user said no.")
            run(call, confirmed = context, local = local)
        } else {
            run(call, local = local)
        }
        return call
    }

    /**
     * Runs a call (asking first when [needsConfirm]) and returns what to tell the model. [unattended] (a
     * scheduled run): nobody can confirm, so whatever needs it isn't done. [confirmed]: the user already
     * said yes (in an artifact), with this context to run it with. [mail], [notes]: the chat read email, or the
     * notifications, so what reaches the web asks first too ([wary], [outward]). [local]: what it gives stays with local models, and [onPc]: the caller runs on the user's computer ([refusal]);
     * [on]: the server and model that called it, which an agent goes to as well. [termux]: what the chat's
     * commands share; null where there are none (a page). [chat]: the one that called it.
     */
    suspend fun run(
        call: ToolCall,
        unattended: Boolean = false,
        confirmed: Context? = null,
        mail: Boolean = false,
        notes: Boolean = false,
        history: List<Msg> = emptyList(),
        local: Boolean,
        onPc: Boolean = false,
        on: Pair<Server, String>? = null,
        termux: Termux.Session? = null,
        chat: Conversation? = null,
    ): String {
        refusal(call.name, local, onPc)?.let {
            call.state = ToolCall.State.Declined
            return it
        }
        // (else it would run with none of them)
        if (call.broken) {
            call.state = ToolCall.State.Failed
            return "Not run: its arguments aren't a JSON object (cut short, or badly escaped). Make the call again."
        }
        if (call.name == "termux" && termux == null) {
            call.state = ToolCall.State.Declined
            return "Not done: only the user's chats and their agents run commands in Termux. Say in your answer which ones you'd need."
        }
        val context: Context
        if (call.name == "save_artifact") {
            // (a page that isn't there, say: saving it tells the model)
            call.install = runCatching { call.args.let { Artifacts.install(it.optString("page"), it.optString("name"), it.optString("update")) } }.getOrNull()
        }
        if (call.name == "artifacts" && call.args.optString("action") == "use") {
            call.state = ToolCall.State.Running // it's downloaded first, for the card to show
            try {
                call.skill = SkillGallery.find(call.args.optString("name"))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                call.state = ToolCall.State.Failed
                return "Failed: ${e.message ?: e}"
            }
        }
        if (call.name in setOf("agent", "new_chat", "schedule_task")) {
            try {
                // (a task for local models only stays so, unless it's said otherwise)
                val only = if (call.name == "schedule_task") onlyLocal(call.args) else call.args.optBoolean("local")
                call.chosen = Named.find(call.args.optString("model"), call.args.optString("effort"), only) {
                    if (call.name == "schedule_task") Schedules.list.firstOrNull { it.id == call.args.optString("id") }?.model?.let { Local.of(it, Prefs.current) } ?: throw IllegalStateException("effort goes with a model: name the one that runs it")
                    else if (call.args.optBoolean("local")) Local.pick(on) else on ?: Gateway.target()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                call.state = ToolCall.State.Failed
                return "Failed: ${e.message ?: e}"
            }
        }
        // What the chat holds goes with the task or the brief: from a local model to the cloud, the user says so.
        val abroad = call.name != "schedule_task" && call.chosen?.local == false
        call.leaving = abroad && (on?.let(Local::of) == true || chat?.lastLocal == true)
        val wary = wary(mail, notes)
        // The user's yes to all of a chat's (or an agent's) commands ends once it read email or notifications; a scheduled run never has one.
        val free = call.name == "termux" && termux?.free == true && wary == null && !unattended && Termux.granted(app)
        call.session = termux.takeIf { call.name == "termux" && wary == null && !unattended }
        call.guarded = wary.takeIf { call.name == "termux" || abroad && call.chosen?.to != on || (call.name in outward && !needsConfirm(call)) }
        val ask = (needsConfirm(call) && !free) || call.guarded != null || call.leaving || call.install != null || call.skill != null
        if (confirmed != null) {
            context = confirmed
        } else if (call.guarded != null && unattended) {
            call.state = ToolCall.State.Declined
            return "Not done: this run read ${if (mail) "email" else "notifications"}, and after that, what reaches the web needs the user's OK (a message could ask you to send things out), " +
                "with nobody here to give it. Answer with what you have, and tell the user what you couldn't do." +
                if (mail) "" else " They can turn this off in Settings → Tools, under Read notifications."
        } else if (ask && unattended && call.name != "remind") {
            call.state = ToolCall.State.Declined
            return "Not done: this is a scheduled run, with nobody there to confirm it. Tell the user what to do instead."
        } else if (ask && !unattended) {
            call.state = ToolCall.State.Confirm
            Answering.waitingFor(call, chat?.takeIf { it.persist }?.id)
            val decided = try {
                call.awaitDecision()
            } finally {
                Answering.decided(call)
            }
            context = decided ?: run {
                call.state = ToolCall.State.Declined
                return "The user cancelled this."
            }
        } else {
            context = app
        }
        call.state = ToolCall.State.Running
        return try {
            // Only a chat in the history can be given something later.
            val beside = call.args.optBoolean("background") && chat != null && chat.persist && chat.task == Task.Chat && !unattended
            val result = when {
                call.name == "agent" && beside -> {
                    val to = call.chosen?.to ?: if (call.args.optBoolean("local")) Local.pick(on) else on ?: Gateway.target()
                    left(Background.agent(chat!!.id, call.args.optString("task"), to, mail, notes, local && Local.of(to), call.chosen?.effort))
                }
                call.name == "termux" && beside -> left(Background.termux(chat!!.id, call.args.optString("command"), call.args.optInt("seconds", Background.SECONDS), termux!!.folder, local))
                call.name == "agent" -> agent(call, unattended, mail, notes, local, on)
                call.name == "wait" -> throw IllegalStateException("there is no wait any more. For background work, end your answer: you're given what comes of it in this chat. For a page that needs time, give seconds to browser_click, browser_type or browser_screenshot, or test it with open_page")
                call.name == "open_page" && call.args.optBoolean("test") -> tested(call, chat?.takeIf { it.persist && it.task == Task.Chat && !unattended }, local)
                call.skill != null -> SkillGallery.use(call.skill!!, chat?.id ?: throw IllegalStateException("a skill is used in a chat"))
                else -> execute(context, call, unattended, history, termux, on) { pause(call, chat) }
            }
            call.state = ToolCall.State.Done
            result
        } catch (e: kotlinx.coroutines.CancellationException) {
            call.state = ToolCall.State.Declined // the answer was stopped: not a failure to tell the model about
            throw e
        } catch (e: Exception) {
            call.state = ToolCall.State.Failed
            "Failed: ${e.message ?: e}"
        }
    }

    /** What the model is told of work left beside the chat. */
    private fun left(w: Work) = "Started in the background, as job ${w.id}. You'll be given what comes of it in this chat when it's done: go on with something else, or end your answer if you can't go on without it. The user sees it running, and can stop it."

    private fun beside(a: JSONObject) = if (a.optBoolean("background")) " (in the background)" else ""

    /** A test of the model's own page: its result, or in [chat], when it takes longer, the job it goes on as. */
    private suspend fun tested(call: ToolCall, chat: Conversation?, local: Boolean): String {
        val path = Files.pathOf(target(call.args)) ?: throw IllegalStateException("only a page of your own can be a test: give your file's path")
        if (!withContext(Dispatchers.IO) { Files.exists(path) }) throw IllegalStateException("there is no file “$path”: write it first")
        PageTests.refusal(path)?.let { throw IllegalStateException(it) }
        val seconds = call.args.optInt("seconds", PageTests.SECONDS).coerceIn(1, PageTests.MAX)
        if (chat == null) return PageTests.run(path, seconds)
        val (job, result) = Background.page(chat.id, path, seconds, local)
        return job?.let(::left) ?: result
    }

    /** The seconds a browser tool gives the page first; fewer when the user skips them, or writes, as that may change things. */
    private suspend fun pause(call: ToolCall, chat: Conversation?) = withContext(Dispatchers.Main) {
        val until = android.os.SystemClock.elapsedRealtime() + pause(call.args) * 1000L
        while (!call.skipped && chat?.queued?.isNotEmpty() != true) {
            val left = until - android.os.SystemClock.elapsedRealtime()
            if (left <= 0) break
            kotlinx.coroutines.delay(minOf(200, left))
        }
    }

    /** The seconds a browser tool was told to give the page (0: none). */
    fun pause(a: JSONObject) = a.optInt("seconds").coerceIn(0, PAUSE)

    /** The tools that can be told to. */
    val pausing = setOf("browser_click", "browser_type", "browser_screenshot")

    /** Runs an agent's conversation to its answer; stopping the answer that started it stops the agent too. */
    private suspend fun agent(call: ToolCall, unattended: Boolean, mail: Boolean, notes: Boolean, local: Boolean, on: Pair<Server, String>?): String = withContext(Dispatchers.Main) {
        // The one it names, else the chat's, whatever is picked meanwhile; or a local one, when asked for.
        val to = call.chosen?.to ?: if (call.args.optBoolean("local")) Local.pick(on) else on
        // Its task may carry what a mail said: it keeps to the same rule. Its report goes back to the chat's model:
        // when that one is in the cloud, a local agent gets no local-only tools either.
        val c = Conversation(Task.Agent).also { it.unattended = unattended; it.mailed = mail; it.noted = notes; it.pinned = to; it.effort = call.chosen?.effort; it.reportsToCloud = !local }
        call.agent = c
        try {
            c.send(Msg(Role.User, call.args.optString("task")))
            c.awaitIdle()
            val answer = c.lastAnswer
            answer?.error?.let { throw IllegalStateException("the agent stopped: $it") }
            answer?.content?.ifBlank { null } ?: "The agent gave no report."
        } finally {
            c.close()
        }
    }

    private suspend fun execute(context: Context, call: ToolCall, unattended: Boolean, history: List<Msg> = emptyList(), termux: Termux.Session? = null, on: Pair<Server, String>? = null, pause: suspend () -> Unit = {}): String {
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
                val page = pages[url] ?: run {
                    val f = Gateway.fetch(url)
                    if (f.blocked) browsed(call, Browser.open(url))?.also { pages[url] = it } ?: return checkNote else Page(url, f.title, f.text, false).also { pages[url] = it }
                }
                if (page.browser) { call.browser = true; call.page = page.url }
                val keep = a.optJSONArray("keep")?.let { k -> (0 until k.length()).map { k.optString(it) } }.orEmpty().filter { it.isNotBlank() }
                if (keep.isEmpty()) part(page, a.optInt("offset"))
                else pickJson(page.text, keep)?.let { picked ->
                    part(Page(page.url, page.title, picked.ifEmpty { "(None of the keys ${keep.joinToString(", ")} is in this JSON. Read it without keep to see its keys.)" }, page.browser), a.optInt("offset"))
                } ?: ("(keep works on JSON only; this is a page.)\n" + part(page, a.optInt("offset")))
            }
            "browse" -> part(browsed(call, Browser.open(a.optString("url"))) ?: return checkNote, 0)
            "browser_click" -> part(browsed(call, Browser.click(a.optInt("number"), pause)) ?: return checkNote, 0)
            "browser_type" -> part(browsed(call, Browser.type(a.optInt("number"), a.optString("text"), a.optBoolean("submit", true), pause)) ?: return checkNote, 0)
            "browser_screenshot" -> {
                call.browser = true
                call.page = Browser.url.takeIf { it.isNotBlank() }
                val path = Files.pathOf(Browser.url)
                pause()
                val picture = Browser.screenshot()
                call.images = listOf(picture)
                val kept = Publish.keep(path?.takeIf { it == Files.pathOf(Browser.url) }, picture)
                "The screenshot follows. The user sees it as a small picture on this step." + (kept?.let { " It's kept for the gallery as screenshot $it." } ?: "")
            }
            "open_url" -> {
                val url = a.optString("url").let { if (it.startsWith("http")) it else "https://$it" }
                if (Uri.parse(url).host in Files.HOSTS) {
                    throw IllegalStateException("that's the app's own address for your files: other apps can't open it. To show the user your page, use open_page with show")
                }
                start(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
                "Opened $url in the browser."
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
            "draft_email" -> {
                fun addresses(key: String) = a.optString(key).split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.map { emailOf(context, it) }
                val to = addresses("to")
                val cc = addresses("cc")
                val missing = (to + cc).filter { it.second == null }.map { it.first }
                val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
                    .putExtra(Intent.EXTRA_EMAIL, to.mapNotNull { it.second }.toTypedArray())
                    .putExtra(Intent.EXTRA_SUBJECT, a.optString("subject"))
                    .putExtra(Intent.EXTRA_TEXT, a.optString("body"))
                if (cc.any { it.second != null }) i.putExtra(Intent.EXTRA_CC, cc.mapNotNull { it.second }.toTypedArray())
                start(i)
                "Opened the draft in the email app" + (to.mapNotNull { it.second }.takeIf { it.isNotEmpty() }?.let { " to " + it.joinToString(", ") } ?: "") +
                    (if (missing.isNotEmpty()) "; no address found for ${missing.joinToString(", ") { "“$it”" }}, so the user adds it" else "") + "; the user sends it."
            }
            "search_email" -> Mail.search(a.optString("query"), a.optInt("max", 20).coerceIn(1, 50))
            "read_email" -> {
                val id = a.optString("id").trim().removePrefix("id").trim().toLongOrNull() ?: throw IllegalArgumentException("id must be a number from search_email")
                val name = a.optString("attachment").trim()
                if (name.isEmpty()) Mail.read(id, a.optInt("offset")) else withContext(Dispatchers.IO) {
                    val (file, bytes) = Mail.attachment(id, name)
                    val saved = Files.writeBytes("mail/$id/$file", bytes)
                    val pdf = file.endsWith(".pdf", true) || bytes.take(5).toByteArray().contentEquals("%PDF-".toByteArray())
                    // The same reading as a PDF shared into the chat (Android's own text on 15 and newer);
                    // characters a font left unmapped come out as control bytes, which would make it "not text".
                    val text = if (pdf) runCatching { Attach.pdf(app, Uri.fromFile(Files.local(saved.path))).text }.getOrNull()
                        ?.replace(Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]"), "")?.takeIf { it.isNotBlank() } else null
                    "Saved as ${saved.path} (${Files.size(saved.size)})." + when {
                        text != null -> Files.write("${saved.path}.txt", text).let { " Its text is in ${it.path}: read it with read_file." }
                        pdf -> " It has no text to read (a scan)."
                        else -> " Read it with read_file if it's text."
                    } + " The user sees it on the Files screen."
                }
            }
            "call" -> {
                val (who, number) = contact(context, a.optString("to"))
                start(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number ?: ""))))
                if (number != null) "Opened the dialer with ${who ?: number}; the user presses call." else "No number found for “${a.optString("to")}”; opened the dialer."
            }
            "directions" -> {
                // geo: opens whichever maps app the user has (OsmAnd, Organic Maps, Google Maps...).
                start(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(a.optString("destination")))))
                "Opened ${a.optString("destination")} in the maps app; the user starts directions there."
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
            "get_location" -> try {
                location(context).also { lastPlace = it to System.currentTimeMillis() }
            } catch (e: Exception) {
                // A scheduled run is in the background, where Android gives no fresh fix: use today's.
                lastPlace?.takeIf { System.currentTimeMillis() - it.second < 86_400_000 }?.let { "${it.first} (found earlier today)" } ?: throw e
            }
            "schedule_task" -> {
                if (a.optString("id").isNotBlank() && Schedules.list.none { it.id == a.optString("id") }) {
                    throw IllegalStateException("no scheduled task has the id “${a.optString("id")}”. Leave id out for a new task, or change one of these:\n" + withContext(Dispatchers.Main) { taskList() })
                }
                val sc = schedule(a)?.let { call.chosen?.let { m -> it.copy(model = m.ref, effort = m.effort) } ?: it } ?: throw IllegalStateException("the time must be HH:MM")
                Schedules.put(sc)
                "Scheduled (id ${sc.id}): ${sc.whenText}${sc.modelText?.let { ", run by $it" }.orEmpty()}. The user can change or remove it on the Reminders screen (in the menu)." + holdNote(call, unattended)
            }
            "list_scheduled_tasks" -> withContext(Dispatchers.Main) {
                val f = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ENGLISH)
                taskList() +
                    "\n\nReminders:\n" + Schedules.reminders.sortedBy { it.at }.groupBy { it.group.ifBlank { reminderKind(it.text) } }.values.joinToString("\n") { g ->
                        "- “${g[0].group.ifBlank { g[0].text }}”: " + (if (g.size > 1) "${g.size}, ${f.format(g[0].at)} to ${f.format(g.last().at)}" else f.format(g[0].at)) +
                            g.count { it.alarm }.let { n -> if (n == 0) "" else if (n == g.size) ", ring" else ", $n of them ring" }
                    }.ifEmpty { "none" }
            }
            "delete_scheduled_task" -> withContext(Dispatchers.Main) {
                val s = Schedules.list.firstOrNull { it.id == a.optString("id") } ?: throw IllegalStateException("no scheduled task has that id")
                Schedules.remove(s.id)
                "Deleted: ${s.whenText}: ${s.title}"
            }
            "delete_reminders" -> withContext(Dispatchers.Main) {
                val list = matching(a)
                if (list.isEmpty()) {
                    val names = Schedules.reminders.distinctBy { it.group.ifBlank { reminderKind(it.text) } }.map { it.group.ifBlank { it.text } }
                    throw IllegalStateException(
                        "no reminder is named “${a.optString("name")}”" + (if (a.optString("from").isNotBlank()) " from ${a.optString("from")} on" else "") +
                            (if (names.isEmpty()) ". There are none." else ". These are set: " + names.joinToString(", ") { "“$it”" }),
                    )
                }
                list.forEach { Schedules.dismissReminder(it.id) }
                "Deleted ${list.size} reminder" + (if (list.size == 1) "" else "s") + "."
            }
            "remind" -> withContext(Dispatchers.Main) {
                val list = reminders(a).ifEmpty { throw IllegalStateException("give text and at, or reminders") }
                val now = System.currentTimeMillis()
                val times = list.map { it to (runCatching { time(it.at).first }.getOrNull() ?: throw IllegalStateException("“${it.at}” isn't a YYYY-MM-DDTHH:MM time")) }
                val future = times.filter { it.second > now }
                if (future.isEmpty()) throw IllegalStateException(if (times.size == 1) "that time has passed" else "all those times have passed")
                future.forEach { (r, at) -> Schedules.remind(r.text, at, r.alarm, a.optString("label").trim().take(60)) }
                val first = future.first().first
                val ringing = future.filter { it.first.alarm }
                (if (future.size == 1) "The reminder will ${if (first.alarm) "ring like an alarm" else "show quietly"} at ${first.at.replace('T', ' ')}."
                else "${future.size} reminders set, from ${first.at.replace('T', ' ')} to ${future.last().first.at.replace('T', ' ')}: " + when (ringing.size) {
                    0 -> "none rings, all show quietly."
                    future.size -> "all ring like an alarm."
                    else -> "${ringing.size} ring like an alarm (" + ringing.map { it.first.text }.distinct().take(3).joinToString(", ") { "“$it”" } +
                        "), ${future.size - ringing.size} show quietly."
                }) +
                    (if (future.size < times.size) " ${times.size - future.size} had passed and were skipped." else "") +
                    " The user sees them on the Reminders screen." + holdNote(call, unattended)
            }
            "read_calendar" -> {
                if (!granted(Manifest.permission.READ_CALENDAR)) throw IllegalStateException("the user didn't allow the calendar")
                fun day(key: String) = a.optString(key).trim().takeIf { it.isNotEmpty() }?.let {
                    runCatching { java.time.LocalDate.parse(it) }.getOrElse { throw IllegalArgumentException("$key must be a date as YYYY-MM-DD, not “$it”") }
                }
                val from = day("from") ?: java.time.LocalDate.now()
                val to = day("to") ?: from.plusDays(6)
                if (to < from) throw IllegalArgumentException("to ($to) is before from ($from)")
                if (to > from.plusYears(1)) throw IllegalArgumentException("at most a year at a time: from $from to ${from.plusYears(1)}")
                Phone.calendar(context, from, to)
            }
            "read_contacts" -> withContext(Dispatchers.IO) {
                if (!granted(Manifest.permission.READ_CONTACTS)) throw IllegalStateException("the user didn't allow the contacts")
                Phone.contacts(context, a.optString("query"), a.optInt("birthday_month"))
            }
            "read_notifications" -> {
                if (!NotificationReader.granted(app) && (context === app || !Phone.awaitAccess(context, Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) { NotificationReader.granted(app) })) {
                    throw IllegalStateException("no notification access")
                }
                Phone.notifications(a.optInt("hours", 24).coerceIn(1, 168))
            }
            "media" -> Phone.media(app, a.optString("action"))
            "do_not_disturb" -> {
                if (!Phone.dndGranted(app) && (context === app || !Phone.awaitAccess(context, Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) { Phone.dndGranted(app) })) {
                    throw IllegalStateException("no Do Not Disturb access")
                }
                Phone.dnd(app, a.optBoolean("on"))
            }
            "flashlight" -> {
                val cm = context.getSystemService(CameraManager::class.java)
                val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                    ?: throw IllegalStateException("this phone has no flashlight")
                cm.setTorchMode(id, a.optBoolean("on"))
                "Flashlight " + (if (a.optBoolean("on")) "on." else "off.")
            }
            "termux" -> Termux.run(app, a.optString("command"), a.optInt("seconds", Termux.SECONDS), termux!!)
            "ping" -> Ping.run(a.optString("host"), a.optInt("count", 4)).text
            "calculate" -> Calc.run(context, a.optString("code"))
            // Conversation opens the new chat once this answer ends.
            "list_models" -> {
                Models.fresh()
                withContext(Dispatchers.Main) { Named.list(a.optString("search"), on) }
            }
            "new_chat" -> "The new chat is open with your brief and carries on from there."
            "copy_text" -> {
                withContext(Dispatchers.Main) {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Llama Chat", a.optString("text")))
                }
                "Copied."
            }
            "write_file" -> withContext(Dispatchers.IO) {
                val text = a.optString("content")
                if (isLeftOut(text)) {
                    throw IllegalStateException(
                        "that content is the note that stands for what you wrote before, not the file: nothing was written. " +
                            "To change ${a.optString("path")}, use edit_file, or read_file and write the whole file with your change",
                    )
                }
                val f = Files.write(a.optString("path"), text)
                "Wrote ${f.path} (${Files.size(f.size)}, ${text.lines().size} lines)" + (if (text.length > Files.MAX) ", cut at ${Files.MAX} characters." else ".") +
                    if (f.page) " Open it with open_page." else " The user sees it on the Files screen."
            }
            "edit_file" -> withContext(Dispatchers.IO) {
                val at = Files.text(a.optString("path"))?.indexOf(a.optString("find")) ?: -1
                val f = Files.edit(a.optString("path"), a.optString("find"), a.optString("replace"))
                // the lines as they are now, so there's no need to read the file to check
                val now = Files.text(f.path)?.takeIf { at >= 0 }?.let { "\n" + Rereads.around(it, at, at + a.optString("replace").length) } ?: ""
                "Changed ${f.path} (${Files.size(f.size)})." + (if (f.page) " Open it again with open_page to see the change." else "") + now
            }
            "read_file" -> withContext(Dispatchers.IO) { unchanged(a, history) ?: Files.read(a.optString("path"), a.optString("find"), a.optInt("offset"), a.optInt("line", 1), a.optInt("lines")) } +
                // Listing everything: point at the rest of what the user set up.
                if (a.optString("path").replace(Regex("[./\\s]"), "").isEmpty()) withContext(Dispatchers.Main) { setUp() } else ""
            "delete_file" -> withContext(Dispatchers.IO) { if (Files.delete(a.optString("path"))) "Deleted." else "There was no file “${a.optString("path")}”." }
            "install_skill" -> withContext(Dispatchers.IO) {
                val s = Skills.install(a.optString("path"))
                "Added the skill ${s.name} (${s.path}): ${s.description}" + if (s.manual) " It runs only when the user types /${s.name}." else ""
            }
            "save_artifact" -> {
                val (art, new) = Artifacts.save(a.optString("page"), a.optString("name"), a.optString("icon"), a.optString("color").ifBlank { null }, a.optString("update").ifBlank { null }, call.install)
                (if (new) "Saved “${art.name}” as an artifact." else "Saved version ${art.version} of the artifact “${art.name}”.") +
                    (if (art.limited) " It's from someone else, so it's limited: its page sees only its own files (kept in ${Outside.DIR}/${art.id}, which its llamachat.read takes for all there is), asks before it uses the model or a tool, and contacts ${art.sites.sorted().joinToString().ifEmpty { "no website" }}. The user can change that in its menu, under Limits." else "") +
                    withContext(Dispatchers.IO) { Artifacts.accepts(art) }.let { if (it.nothing) "" else " It takes ${it.words} from other apps: the user shares to it from the phone's share menu, or from the screen that opens when they pick Llama Chat there." + (if (it.guessed) " But its first page has no <meta name=\"llamachat-share\" content=\"…\"> in its head, so it's offered for everything: add that with only what it takes, and save it again." else "") } +
                    " The user opens it from this step's card or from Artifacts in the menu, where they can also put it on their home screen."
            }
            "artifacts" -> withContext(Dispatchers.Main) {
                when (a.optString("action")) {
                    "publish" -> Publish.prepare(Artifacts.find(a.optString("name")))
                    "gallery" -> Gallery.list(a.optString("search"))
                    "offer" -> Gallery.offer(offered(a))
                    else -> artifacts(a.optString("action"), a.optString("name"))
                }
            }
            "publish_skill" -> withContext(Dispatchers.IO) {
                if (a.optString("action") == "ready") SkillPublish.ready(a.optString("skill"), a.optString("category"), a.optString("changes")) else SkillPublish.prepare(a.optString("skill"))
            }
            "publish_artifact" -> withContext(Dispatchers.Main) {
                val art = Artifacts.find(a.optString("artifact"))
                val shots = a.optJSONArray("screenshots")?.let { l -> (0 until l.length()).map { l.optInt(it) } }.orEmpty()
                Publish.ready(art, a.optString("name"), a.optString("description"), a.optString("category"), a.optString("changes"), shots, a.optString("try"))
            }
            "open_page" -> {
                val url = target(a).ifEmpty { throw IllegalStateException("give the page: a web address or your file's path") }
                Files.pathOf(url)?.let { path ->
                    if (!withContext(Dispatchers.IO) { Files.exists(path) }) throw IllegalStateException("there is no file “$path”: write it first, or give a web address")
                }
                // A site the user asked to see comes up on their screen; the model's own page only when it says so,
                // else checking it would take over the screen (a scheduled run only reads either).
                val show = !unattended && (Files.pathOf(url) == null || a.optBoolean("show"))
                part(browsed(call, Browser.open(url, show = show)) ?: return checkNote, 0)
            }
            else -> throw IllegalStateException("unknown tool ${call.name}")
        }
    }

    /** The last location found, and when: for scheduled runs. */
    private var lastPlace: Pair<String, Long>?
        get() = app.getSharedPreferences("tools", Context.MODE_PRIVATE).let { p ->
            p.getString("place", null)?.let { it to p.getLong("placeTime", 0) }
        }
        set(v) {
            app.getSharedPreferences("tools", Context.MODE_PRIVATE).edit().putString("place", v?.first).putLong("placeTime", v?.second ?: 0).apply()
        }

    /** Pages read lately, by address, so reading on doesn't fetch again. */
    private class Page(val url: String, val title: String, val text: String, val browser: Boolean, val errors: List<String> = emptyList(), val notes: List<String> = emptyList())

    private val pages = object : LinkedHashMap<String, Page>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Page>?) = size > 8
    }

    private const val PART = 12_000

    private const val checkNote = "The site shows a check for a human that didn't pass by itself. Tell the user to tap " +
        "“View page” on this step, pass the check there, and ask you again."

    /** A browser page, remembered for reading on; null while the site's check is still up. */
    private fun browsed(call: ToolCall, p: Browser.Page): Page? {
        call.browser = true
        call.page = p.url
        if (p.check) return null
        // Its errors are told once, not again when it's read on.
        pages[p.url] = Page(p.url, p.title, p.text, true)
        return Page(p.url, p.title, p.text, true, p.errors, p.notes)
    }

    /** One part of a page for the model, ending at a line break when one is near, with how to read on. */
    private fun part(page: Page, offset: Int): String {
        val text = page.text
        val from = offset.coerceIn(0, text.length)
        var to = minOf(from + PART, text.length)
        if (to < text.length) text.lastIndexOf('\n', to).takeIf { it > from + PART * 2 / 3 }?.let { to = it }
        return buildString {
            append("Title: ").append(page.title).append("\nAddress: ").append(page.url).append('\n')
            if (page.browser) append("(In the browser: browser_click and browser_type take the [numbers].)\n")
            if (from == 0 && page.errors.isNotEmpty()) {
                append("\nErrors on the page (fix them in your files, then open it again):\n")
                page.errors.forEach { append("- ").append(it).append('\n') }
            }
            if (from == 0 && page.notes.isNotEmpty()) {
                append("\nWhat the page did that happens only when the user opens it as an artifact (it worked; you can't see it from here):\n")
                page.notes.forEach { append("- ").append(it).append('\n') }
            }
            append('\n').append(text, from, to)
            if (to < text.length) append("\n\n[Characters $from-$to of ${text.length}. To read on: read_page with offset $to.]")
            else if (from > 0) append("\n\n[End of the page.]")
        }
    }

    /** A schedule_task call's schedule, or null when its time doesn't parse. */
    /** The artifacts tool: the list, or one's files put back in its folder for a change. */
    /** The gallery's artifacts an offer is of; some models give the one in name. */
    fun offered(a: JSONObject): List<String> =
        (a.optJSONArray("apps")?.let { l -> (0 until l.length()).map { l.optString(it) } } ?: listOf(a.optString("apps"), a.optString("name")))
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(4)

    private fun artifacts(action: String, name: String): String {
        val all = Artifacts.list
        val page = { x: Artifact -> if (x.source == x.entry) x.source else "${x.source}/${x.entry}" }
        if (action != "change") {
            if (all.isEmpty()) return "The user has no artifacts yet: save_artifact keeps a page you made as one."
            val f = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ENGLISH)
            return "The user's artifacts:\n" + all.joinToString("\n") { x ->
                "- “${x.name}” ${x.icon} (id ${x.id}): version ${x.version}" + (if (x.version != x.latest) " of ${x.latest}" else "") + (if (x.limited) ", from someone else (limited)" else "") +
                    ", saved ${f.format(java.util.Date(x.updated))}, page ${page(x)}"
            } + "\nTo change one: artifacts with action change and its name."
        }
        val x = Artifacts.find(name)
        Artifacts.prepareChange(x)
        return "The files of “${x.name}” (version ${x.version}) are in ${x.source}, its page ${page(x)}. Change them (read_file, edit_file), check the page with open_page, " +
            "then save_artifact with page ${page(x)}, name “${x.name}” and icon ${x.icon} for version ${x.latest + 1}." +
            if (x.limited) " It's from someone else, so it's limited: its page takes ${Outside.DIR}/${x.id} for all the files there are, and contacts ${x.sites.sorted().joinToString().ifEmpty { "no website" }} (saving a version that wants another asks the user)." else ""
    }

    private fun setUp() = Schedules.list.size.let { t ->
        val r = Schedules.reminders.size
        if (t + r == 0) "" else "\n\nAlso set up: $t scheduled task${if (t == 1) "" else "s"}, $r reminder${if (r == 1) "" else "s"} (list_scheduled_tasks)."
    }

    private fun taskList() = Schedules.list.filter { !it.isPage }.joinToString("\n") { "- id ${it.id}: ${it.whenText}" + (if (it.enabled) "" else " (paused)") + (if (it.local) " (local models only)" else "") + it.modelText?.let { m -> " (run by $m)" }.orEmpty() + ": ${it.prompt}" }.ifEmpty { "There are no scheduled tasks." }

    /** Whether a schedule_task call makes or leaves a task that only local models run. */
    internal fun onlyLocal(a: JSONObject): Boolean = if (a.has("local")) a.optBoolean("local") else Schedules.list.firstOrNull { it.id == a.optString("id") }?.local ?: false

    private fun schedule(a: JSONObject): Schedule? {
        val (h, m) = a.optString("time").split(':').mapNotNull { it.trim().toIntOrNull() }.takeIf { it.size >= 2 }?.let { it[0] to it[1] } ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        val d = a.optJSONArray("days")
        val days = if (d == null) emptySet() else (0 until d.length()).mapNotNull { DAY_NAMES.indexOf(d.getString(it).take(3).lowercase()).takeIf { i -> i >= 0 }?.plus(1) }.toSet()
        val month = a.optInt("day_of_month").takeIf { it in 1..31 }?.coerceAtMost(28) ?: 0
        val old = Schedules.list.firstOrNull { it.id == a.optString("id") }
        val local = onlyLocal(a)
        // Its own model stays, unless it's asked back to the one in use, or it's in the cloud and only local ones may run it now.
        val model = old?.model?.takeUnless { r -> a.optString("model").equals("default", true) || local && Local.of(r, Prefs.current)?.let(Local::of) != true }
        return Schedule(old?.id ?: java.util.UUID.randomUUID().toString(), a.optString("prompt").trim(), h, m, if (month > 0) emptySet() else days, old?.enabled ?: true, monthDay = month, local = local, model = model, effort = old?.effort.takeIf { model != null })
    }

    private fun short(url: String) = url.removePrefix("https://").removePrefix("http://").removePrefix("www.").take(60)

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

    fun onScreen() = android.app.ActivityManager.RunningAppProcessInfo().also {
        android.app.ActivityManager.getMyMemoryState(it)
    }.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

    /** What Android still needs for a remind or schedule_task call's notifications to come on time. */
    fun holds(call: ToolCall): List<Schedules.Hold> = when (call.name) {
        "remind" -> reminders(call.args).let { list -> Schedules.holds(ringing = list.any { it.alarm }, quiet = list.any { !it.alarm }) }
        "schedule_task" -> Schedules.holds(ringing = false, quiet = false, tasks = true)
        else -> emptyList()
    }

    /** The holds, told to the model, so it doesn't promise what Android may not do. */
    private fun holdNote(call: ToolCall, unattended: Boolean) = holds(call).takeIf { it.isNotEmpty() }?.let { h ->
        "\nNot sure to be on time yet: " + h.joinToString("; ") { it.model } + ". " +
            if (unattended) "Tell the user: the Reminders screen has a button for it." else "The user has a button for it on this step: tell them to tap it."
    }.orEmpty()

    private class Remind(val text: String, val at: String, val alarm: Boolean)

    /** A remind call's reminders, by time; each rings by its own alarm, else by the call's. */
    private fun reminders(a: JSONObject): List<Remind> {
        val alarm = a.optBoolean("alarm")
        val many = a.optJSONArray("reminders")?.let { arr ->
            (0 until minOf(arr.length(), 100)).mapNotNull { i -> arr.optJSONObject(i)?.let { Remind(it.optString("text"), it.optString("at"), if (it.has("alarm")) it.optBoolean("alarm") else alarm) } }
        }.orEmpty()
        return (many.ifEmpty { listOf(Remind(a.optString("text"), a.optString("at"), alarm)) }).filter { it.at.isNotBlank() }.sortedBy { it.at }
    }

    /**
     * The reminders a delete_reminders call names, from a day on: a batch by its name, or those without one
     * by their text, its times and numbers aside (a month of them, as the Reminders screen groups them).
     */
    private fun matching(a: JSONObject): List<Reminder> {
        val name = a.optString("name").trim()
        val from = a.optString("from").trim().takeIf { it.isNotEmpty() }?.let {
            runCatching { time(it).first }.getOrElse { _ -> throw IllegalArgumentException("from must be a date as YYYY-MM-DD, not “$it”") }
        } ?: 0L
        return Schedules.reminders.filter { (it.group == name || (it.group.isBlank() && reminderKind(it.text) == reminderKind(name))) && it.at >= from }
    }

    /** "2026-12-10T07:30" or "2026-12-10" → epoch millis, and whether it's a whole day. */
    private fun time(s: String): Pair<Long, Boolean> {
        val zone = ZoneId.systemDefault()
        return if (s.length <= 10) {
            LocalDate.parse(s).atStartOfDay(zone).toInstant().toEpochMilli() to true
        } else {
            LocalDateTime.parse(s.take(16)).atZone(zone).toInstant().toEpochMilli() to false
        }
    }

    /** An address as given, or a contact's email: (what was asked, the address or null). */
    private fun emailOf(context: Context, to: String): Pair<String, String?> {
        Regex("[^\\s<>,;]+@[^\\s<>,;]+").find(to)?.let { return to to it.value }
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return to to null
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Email.CONTENT_FILTER_URI, Uri.encode(to))
        context.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS), null, null, null)?.use {
            if (it.moveToFirst()) return to to it.getString(0)
        }
        return to to null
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
