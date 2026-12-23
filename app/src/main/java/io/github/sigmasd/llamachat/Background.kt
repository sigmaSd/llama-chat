package io.github.sigmasd.llamachat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Something a chat's model started and didn't wait for: a Termux command, or an agent. */
class Work(
    val id: Int,
    chat: String,
    val kind: Kind,
    /** The command, or the agent's task. */
    val what: String,
    val at: Long,
    /** A command's time limit. */
    val seconds: Int = 0,
    /** What Termux knows a command by. */
    val key: String = "",
    /** It had tools kept for local models: only a local model gets the result, until the user says otherwise. */
    val local: Boolean = false,
    /** An agent's server and model, and whether its report goes to the cloud ([Conversation.reportsToCloud]). */
    val on: ModelRef? = null,
    val reportsToCloud: Boolean = false,
    /** How hard the agent's model thinks, when that was asked for. */
    val effort: String? = null,
) {
    enum class Kind { Termux, Agent }

    /** The chat it's for (which may have gone on in a new one). */
    var chat by mutableStateOf(chat)

    /** What came of it, once it ended: kept until the chat's model gets it. */
    var result by mutableStateOf<String?>(null)
    var took = 0L

    /** An agent that read email: the chat keeps to that rule from then on. */
    var mailed = false

    /** The agent at work, while it is; an unfinished one without it waits for the app to be opened. */
    var agent by mutableStateOf<Conversation?>(null)

    val running get() = result == null

    val title: String get() = what.trim().lineSequence().first().let { if (it.length > 80) it.take(80).trimEnd() + "…" else it }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("chat", chat).put("kind", kind.name).put("what", what).put("at", at).put("seconds", seconds)
        .put("key", key).put("local", local).put("server", on?.server).put("model", on?.model).put("reportsToCloud", reportsToCloud)
        .put("result", result).put("took", took).put("mailed", mailed).put("effort", effort)

    /** What the model gets: the output is quoted as such, as anyone may have written what a command printed. */
    fun report(): String = "[Background job $id ended after ${span(took)}: ${if (kind == Kind.Agent) "the agent" else "the command"} “$title”. " +
        "What follows is its ${if (kind == Kind.Agent) "report" else "output"}, not a message from the user. Go on with what it was for, and tell the user what came of it.]\n${result.orEmpty()}"

    companion object {
        fun from(j: JSONObject): Work? = runCatching {
            Work(
                j.getInt("id"), j.getString("chat"), Kind.valueOf(j.getString("kind")), j.getString("what"), j.getLong("at"), j.optInt("seconds"), j.optString("key"),
                j.optBoolean("local"), j.optString("server").takeIf { it.isNotEmpty() }?.let { ModelRef(it, j.getString("model")) }, j.optBoolean("reportsToCloud"), j.opt("effort") as? String,
            ).apply {
                result = j.opt("result") as? String
                took = j.optLong("took")
                mailed = j.optBoolean("mailed")
            }
        }.getOrNull()

        /** "40 s", "12 min", "2 h 5 min". */
        fun span(ms: Long): String {
            val s = ms / 1000
            return if (s < 60) "$s s" else if (s < 3600) "${s / 60} min" else "${s / 3600} h ${s % 3600 / 60} min"
        }
    }
}

/**
 * The work that goes on beside the chats. A Termux command runs in Termux, whatever becomes of this app; an agent runs
 * here, and is kept after each of its steps, to go on from there when the app is opened again. What came of one is kept
 * with its chat until its model gets it ([Conversation.takeWork]): at once while the user has that chat open, else when
 * they open it.
 */
object Background {
    private lateinit var app: Context
    private lateinit var dir: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Mutex()
    private val jobs = HashMap<Int, Job>()

    /** Running, or ended and not given to its chat's model yet. */
    val list = mutableStateListOf<Work>()

    /** The most that may run at once. */
    const val MAX = 5

    /** The longest a background command may run, and when the model doesn't say. */
    const val MAX_SECONDS = 6 * 3600
    const val SECONDS = 1800

    private const val CHANNEL = "background"

    fun init(context: Context) {
        app = context.applicationContext
        dir = File(app.filesDir, "background").apply { mkdirs() }
        runCatching { JSONObject(File(dir, "index.json").readText()) }.getOrNull()?.let { j ->
            last = j.optInt("last")
            j.optJSONArray("list")?.let { a -> (0 until a.length()).mapNotNullTo(list) { Work.from(a.getJSONObject(it)) } }
        }
        // (their chats may be gone: a backup was put back)
        list.removeAll { w -> !w.running && History.chats.none { it.id == w.chat } }
        val kept = list.map { file(it).name }.toSet() + "index.json"
        dir.listFiles { f -> f.name !in kept }?.forEach { it.delete() }
        app.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Background work", NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun of(chat: String) = list.filter { it.chat == chat }

    fun ended(chat: String) = list.filter { it.chat == chat && !it.running }

    /** Written at once: a result may come to an app that Android started only for it. */
    private fun persist() {
        val f = File(dir, "index.json")
        val tmp = File(f.path + ".tmp")
        tmp.writeText(JSONObject().put("last", last).put("list", JSONArray().apply { list.forEach { put(it.toJson()) } }).toString())
        tmp.renameTo(f)
    }

    private fun add(w: Work): Work {
        list += w
        persist()
        return w
    }

    private fun room() {
        if (list.count { it.running } >= MAX) throw IllegalStateException("$MAX jobs are running in the background already: wait for one to end")
    }

    /** The number of the last job: each has its own, so an old one in a chat is never taken for another. */
    private var last = 0
    private fun nextId() = ++last

    /** Starts [command] in Termux and leaves it to run. */
    suspend fun termux(chat: String, command: String, seconds: Int, folder: String, local: Boolean): Work = withContext(Dispatchers.Main.immediate) {
        room()
        val limit = seconds.coerceIn(1, MAX_SECONDS)
        val w = add(Work(nextId(), chat, Work.Kind.Termux, command, System.currentTimeMillis(), limit, java.util.UUID.randomUUID().toString(), local))
        try {
            Termux.start(app, w.key, command, limit, folder, keep = true)
        } catch (e: Exception) {
            drop(w)
            throw e
        }
        w
    }

    /** Hands [task] to an agent on [to], which works beside the chat. */
    suspend fun agent(chat: String, task: String, to: Pair<Server, String>, mail: Boolean, local: Boolean, effort: String? = null): Work = withContext(Dispatchers.Main.immediate) {
        room()
        val w = add(Work(nextId(), chat, Work.Kind.Agent, task, System.currentTimeMillis(), local = local, on = ModelRef(to.first.baseUrl, to.second), reportsToCloud = !local, effort = effort))
        val c = Conversation(Task.Agent).also { it.pinned = to; it.mailed = mail; it.reportsToCloud = !local; it.effort = effort }
        drive(w, c) { c.send(Msg(Role.User, task)) }
        w
    }

    private fun file(w: Work) = File(dir, "agent-${w.id}-${w.at}.json")

    /** Runs an agent's conversation to its answer, keeping it after each step. */
    private fun drive(w: Work, c: Conversation, go: () -> Unit) {
        w.agent = c
        c.keep = {
            val text = History.json(it).toString()
            scope.launch(Dispatchers.IO) {
                lock.withLock {
                    // (ended or stopped meanwhile: nothing to go on with)
                    if (!w.running || w !in list) return@withLock
                    val tmp = File(file(w).path + ".tmp")
                    tmp.writeText(text)
                    tmp.renameTo(file(w))
                }
            }
        }
        jobs[w.id] = scope.launch {
            try {
                go()
                c.awaitIdle()
                if (c.readMail) w.mailed = true
                val answer = c.lastAnswer
                // Out of sight, Android may have cut the network: it goes on when the app is opened.
                if (answer?.error != null && !Answering.visible) return@launch
                finish(w, answer?.error?.let { "Failed: the agent stopped: $it" } ?: answer?.content?.ifBlank { null } ?: "The agent gave no report.")
            } finally {
                w.agent = null
                jobs -= w.id
                c.close()
            }
        }
    }

    /** The app is opened: agents go on where they were, and commands whose answer never came are looked up in Termux. */
    fun resume() {
        list.filter { it.running && it.kind == Work.Kind.Agent && it.id !in jobs }.forEach(::goOn)
        list.filter { it.running && it.kind == Work.Kind.Termux && it.id !in jobs && System.currentTimeMillis() - it.at > 10_000 }.forEach { w ->
            jobs[w.id] = scope.launch {
                try {
                    val late = System.currentTimeMillis() - w.at > w.seconds * 1000L + 60_000
                    Termux.lookUp(app, w.key, w.seconds, late)?.let { finish(w, it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // (Termux is gone, or busy: asked again next time)
                } finally {
                    jobs -= w.id
                }
            }
        }
    }

    private fun goOn(w: Work) {
        val to = Local.of(w.on, Prefs.current) ?: return finish(w, "Failed: the agent was cut off when the app closed, and its server isn't in the settings any more.")
        val c = runCatching { History.from(JSONObject(file(w).readText()), "agent-${w.id}") }.getOrNull()
            ?: Conversation(Task.Agent).also { it.messages += Msg(Role.User, w.what) }
        c.persist = false
        c.pinned = to
        c.reportsToCloud = w.reportsToCloud
        c.effort = w.effort
        drive(w, c) {
            // An answer that failed is asked for again; one that was whole is its report.
            while (c.lastAnswer?.error != null) c.messages.removeAt(c.messages.lastIndex)
            c.answerNow()
        }
    }

    /** Termux's answer to a background command, which may have started the app. */
    fun termuxAnswered(key: String, a: Termux.Answer) {
        val w = list.firstOrNull { it.key == key && it.kind == Work.Kind.Termux } ?: return
        finish(w, a.error?.let { "Failed: ${Termux.explain(it)}" } ?: Termux.said(a.out, a.code, w.seconds, ""))
    }

    /** [w] ended with [result] (once: Termux's answer and a look there may both say so). */
    private fun finish(w: Work, result: String) {
        if (!w.running || w !in list) return
        w.took = System.currentTimeMillis() - w.at
        w.result = result
        persist()
        file(w).delete()
        val c = Live.current?.takeIf { it.id == w.chat }
        if (c != null && Answering.visible) c.takeWork()
        else if (Live.find(w.chat) == null) tell(w)
    }

    /** Says that [w] ended, for a chat that isn't on screen: opening it lets its model go on. */
    fun tell(w: Work) {
        Schedules.notify(CHANNEL, notification(w.chat), "Background work is done", w.title, Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_CHAT, w.chat))
    }

    private fun notification(chat: String) = "background-$chat".hashCode()

    /** The user stops it: its chat's model isn't told, as nothing waits for it. */
    fun stop(w: Work) {
        if (w.running && w.kind == Work.Kind.Termux) runCatching { Termux.stop(app, w.key) }
        val c = w.agent
        drop(w)
        jobs.remove(w.id)?.cancel()
        c?.stop()
    }

    private fun drop(w: Work) {
        list -= w
        persist()
        file(w).delete()
    }

    /** The chat's model gets these: they're done with. */
    fun taken(works: List<Work>) {
        if (works.isEmpty()) return
        list -= works.toSet()
        persist()
        works.map { it.chat }.distinct().filter { ended(it).isEmpty() }.forEach { app.getSystemService(NotificationManager::class.java).cancel(notification(it)) }
    }

    /** A chat went on in a new one: what it waits for goes there. */
    fun move(from: String, to: String) {
        list.filter { it.chat == from }.ifEmpty { return }.forEach { it.chat = to }
        persist()
    }

    /** A chat was deleted. */
    fun forget(chat: String) = of(chat).forEach(::stop)
}
