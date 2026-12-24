package io.github.sigmasd.llamachat

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The `termux` tool: commands run in the Termux app, a Linux terminal kept apart from this one, so they can't
 * reach the chats and files here. Termux takes them from an app that has its permission, once the user also
 * allowed other apps in its settings file ([ALLOW]), and sends what came of it back when the command ended
 * (https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent).
 */
object Termux {
    const val PACKAGE = "com.termux"
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    const val SITE = "https://f-droid.org/packages/com.termux/"

    /** What the user runs once in Termux, so it takes commands from other apps. */
    const val ALLOW = "mkdir -p ~/.termux && echo 'allow-external-apps=true' >> ~/.termux/termux.properties"

    const val SECONDS = 120
    const val MAX_SECONDS = 1800

    /** The most of a command's output the model gets, its start and its end; Termux's own limit is 100 KB. */
    private const val MOST = 16_000

    /**
     * What a chat's commands share, while it's open: the folder the last one ended in, and the user's yes to all of
     * them. An [agent] has its own: a yes to the chat's isn't one to it, nor to the next agent.
     */
    class Session(val agent: Boolean = false) {
        @Volatile
        var folder = ""

        @Volatile
        var free = false
    }

    /** What Termux sent back. [error]: why it didn't run the command at all. */
    class Answer(val out: String, val err: String, val code: Int?, val error: String?)

    private val waiting = ConcurrentHashMap<String, CompletableDeferred<Answer>>()

    fun installed(context: Context) = runCatching { context.packageManager.getPackageInfo(PACKAGE, 0) }.isSuccess

    fun granted(context: Context) = context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    /**
     * What Termux's bash runs around the model's command ($1), which is given as it is, never pasted into a
     * script. In the folder $2 (or the home folder when it's gone), at most $3 seconds, as $4: `timeout` gives the
     * command a process group of its own, whose number is kept so [STOP] can end it. Its output goes to a file
     * first: a long one is cut in the middle ($5 bytes stay) and kept whole for a day. The folder it ended in is
     * what goes to the error output. With $6, the output and how it ended stay there for [LOOK].
     */
    internal const val RUN = """d="${'$'}HOME/.llama-chat"; f="${'$'}d/${'$'}4"; mkdir -p "${'$'}d" || exit 1
find "${'$'}d" -type f -mmin +1440 -delete 2>/dev/null
cd "${'$'}2" 2>/dev/null || cd "${'$'}HOME"
LLAMA_CWD="${'$'}f.cwd" timeout -k 3 "${'$'}3" bash -c 'trap "pwd >\"${'$'}LLAMA_CWD\"" EXIT; eval "${'$'}1"' termux "${'$'}1" >"${'$'}f.out" 2>&1 </dev/null &
p=${'$'}!; echo ${'$'}p >"${'$'}f.pid"; wait ${'$'}p; c=${'$'}?
[ -z "${'$'}6" ] || echo ${'$'}c >"${'$'}f.code"
n=${'$'}(wc -c <"${'$'}f.out")
if [ "${'$'}n" -gt "${'$'}5" ]; then
head -c ${'$'}((${'$'}5 / 2)) "${'$'}f.out"; printf '\n\n[%s bytes in the middle left out. All of it is in %s until tomorrow.]\n\n' ${'$'}((n - ${'$'}5)) "${'$'}f.out"; tail -c ${'$'}((${'$'}5 / 2)) "${'$'}f.out"
else cat "${'$'}f.out"; [ -n "${'$'}6" ] || rm -f "${'$'}f.out"; fi
cat "${'$'}f.cwd" >&2 2>/dev/null; rm -f "${'$'}f.cwd" "${'$'}f.pid"
exit ${'$'}c"""

    /**
     * What came of the background command kept as $1, for an answer that never arrived: on the error output, "ended"
     * with its exit code, "running", "gone" (it was ended with Termux) or "none"; on the other, what it printed.
     */
    internal const val LOOK = """f="${'$'}HOME/.llama-chat/${'$'}1"
if [ -s "${'$'}f.code" ]; then echo "ended ${'$'}(cat "${'$'}f.code")" >&2
elif [ -s "${'$'}f.pid" ] && kill -0 "${'$'}(cat "${'$'}f.pid")" 2>/dev/null; then echo running >&2; exit 0
elif [ -e "${'$'}f.out" ]; then echo gone >&2
else echo none >&2; exit 0; fi
n=${'$'}(wc -c <"${'$'}f.out")
if [ "${'$'}n" -gt "${'$'}2" ]; then
head -c ${'$'}((${'$'}2 / 2)) "${'$'}f.out"; printf '\n\n[%s bytes in the middle left out. All of it is in %s until tomorrow.]\n\n' ${'$'}((n - ${'$'}2)) "${'$'}f.out"; tail -c ${'$'}((${'$'}2 / 2)) "${'$'}f.out"
else cat "${'$'}f.out"; fi"""

    /** Ends the command kept as $1, and all it started (it may only just be starting). */
    internal const val STOP = """f="${'$'}HOME/.llama-chat/${'$'}1.pid"; for i in 1 2 3 4 5 6; do [ -s "${'$'}f" ] && break; sleep 0.5; done
kill -TERM -- "-${'$'}(cat "${'$'}f")" 2>/dev/null"""

    /** Runs [command] in the folder [session] is in, and says how it went, for the model. */
    suspend fun run(context: Context, command: String, seconds: Int, session: Session): String {
        require(command.isNotBlank()) { "no command given" }
        val limit = seconds.coerceIn(1, MAX_SECONDS)
        val id = UUID.randomUUID().toString()
        val answer = CompletableDeferred<Answer>().also { waiting[id] = it }
        var ended = false
        try {
            start(context, id, command, limit, session.folder)
            // (a little more than its own limit, for Termux to start and to answer)
            val a = withTimeoutOrNull(limit * 1000L + 25_000) { answer.await() }
            ended = a != null
            a ?: throw IllegalStateException("Termux didn't answer. The user should open Termux once and leave it open, then try again; some phones also need it allowed to run in the background")
            a.error?.let { throw IllegalStateException(explain(it)) }
            a.err.trim().lines().last().takeIf { it.startsWith("/") }?.let { session.folder = it }
            return said(a.out, a.code, limit, session.folder)
        } finally {
            waiting -= id
            // The answer was stopped, or Termux went quiet: the command shouldn't go on alone.
            if (!ended) runCatching { stop(context, id) }
        }
    }

    /** Starts [command] as [id]; its answer comes to [answered]. [keep]: what it printed stays in Termux too, for [lookUp]. */
    fun start(context: Context, id: String, command: String, limit: Int, folder: String, keep: Boolean = false) {
        require(command.isNotBlank()) { "no command given" }
        ready(context)
        send(context, id, listOf("-c", RUN, "termux", command, folder, "$limit", id, "$MOST", if (keep) "keep" else ""))
    }

    fun stop(context: Context, id: String) = send(context, null, listOf("-c", STOP, "termux", id))

    /**
     * What came of the background command [id], asked of Termux; null while it runs. [late]: it's past its time
     * limit, so it can't be running, nor still be starting.
     */
    suspend fun lookUp(context: Context, id: String, limit: Int, late: Boolean): String? {
        ready(context)
        val ask = UUID.randomUUID().toString()
        val answer = CompletableDeferred<Answer>().also { waiting[ask] = it }
        val a = try {
            send(context, ask, listOf("-c", LOOK, "termux", id, "$MOST"))
            withTimeoutOrNull(20_000) { answer.await() } ?: return null
        } finally {
            waiting -= ask
        }
        if (a.error != null) return null
        return found(a.out, a.err, limit, late)
    }

    /** [LOOK]'s answer, for the model; null: nothing to say yet. */
    internal fun found(out: String, err: String, limit: Int, late: Boolean): String? {
        val state = err.trim().lines().last()
        return when {
            state.startsWith("ended ") -> said(out, state.removePrefix("ended ").toIntOrNull(), limit, "")
            state == "gone" || late && state == "running" -> said(out, null, limit, "").removeSuffix("[done]") + "[Cut off before its end: Termux was closed, or the phone restarted]"
            late -> "Termux has nothing left of it: whether it ran to its end isn't known."
            else -> null
        }
    }

    private fun ready(context: Context) {
        if (!installed(context)) throw IllegalStateException("Termux isn't installed. The user gets it from $SITE and follows the steps in Settings → Tools → Termux")
        if (!granted(context)) throw IllegalStateException("the user hasn't allowed running commands in Termux: Settings → Tools → Termux")
    }

    private fun send(context: Context, id: String?, arguments: List<String>) {
        val i = Intent("$PACKAGE.RUN_COMMAND").setClassName(PACKAGE, "$PACKAGE.app.RunCommandService")
            .putExtra("$PACKAGE.RUN_COMMAND_PATH", "/data/data/$PACKAGE/files/usr/bin/bash")
            .putExtra("$PACKAGE.RUN_COMMAND_ARGUMENTS", arguments.toTypedArray())
            .putExtra("$PACKAGE.RUN_COMMAND_BACKGROUND", true)
            .putExtra("$PACKAGE.RUN_COMMAND_COMMAND_LABEL", "Llama Chat")
        if (id != null) {
            // Mutable, for Termux to put its result in; it can only ever reach our own receiver.
            val back = Intent(context, TermuxAnswer::class.java).setData(Uri.parse("termux-answer:$id"))
            val flags = PendingIntent.FLAG_ONE_SHOT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            i.putExtra("$PACKAGE.RUN_COMMAND_PENDING_INTENT", PendingIntent.getBroadcast(context, id.hashCode(), back, flags))
        }
        try {
            context.startForegroundService(i) ?: throw IllegalStateException("this Termux takes no commands from other apps: the one from F-Droid does ($SITE)")
        } catch (e: SecurityException) {
            throw IllegalStateException("Android didn't let Llama Chat run commands in Termux: Settings → Tools → Termux", e)
        } catch (e: IllegalStateException) {
            // (Android 12 and later, with the app out of sight)
            if (Build.VERSION.SDK_INT >= 31 && e is android.app.ForegroundServiceStartNotAllowedException) throw IllegalStateException("Android doesn't let it start Termux while Llama Chat is in the background: open Llama Chat and try again", e)
            throw e
        }
    }

    internal fun answered(id: String, a: Answer) {
        waiting[id]?.complete(a) ?: Background.termuxAnswered(id, a)
    }

    /** Termux's own refusal, in words that say what to do. */
    internal fun explain(error: String): String = when {
        "allow-external-apps" in error -> "Termux doesn't take commands from other apps yet. The user runs this once in Termux: $ALLOW"
        "/usr/bin/bash" in error -> "Termux isn't set up yet: the user should open it once and wait until it's ready"
        else -> "Termux: " + error.trim().take(400)
    }

    private val COLORS = Regex("\u001B(?:\\[[0-?]*[ -/]*[@-~]|\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)|[()][A-Z0-9])")

    /** What the model reads: the output without its colors, and how it ended. */
    internal fun said(out: String, code: Int?, limit: Int, folder: String): String {
        // (a progress line written over itself: only its last state)
        val text = COLORS.replace(out, "").replace("\r\n", "\n").split('\n').joinToString("\n") { it.trimEnd('\r').substringAfterLast('\r') }.trimEnd()
        val end = when (code) {
            0, null -> null
            124, 137 -> "stopped after $limit seconds, its time limit (or killed): give more seconds if it needs them"
            else -> "exit code $code"
        }
        return text.ifBlank { "(no output)" } + "\n\n[" + listOfNotNull(end, folder.takeIf { it.isNotEmpty() }?.let { "in $it" }).joinToString("; ").ifEmpty { "done" } + "]"
    }
}

/** Where Termux sends what came of a command. */
class TermuxAnswer : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.schemeSpecificPart ?: return
        val b = intent.getBundleExtra("result")
        // Termux's err is -1 (Activity.RESULT_OK) when it could run the command.
        val err = b?.getInt("err", -1) ?: 0
        Termux.answered(
            id,
            Termux.Answer(
                b?.getString("stdout").orEmpty(), b?.getString("stderr").orEmpty(), b?.takeIf { it.containsKey("exitCode") }?.getInt("exitCode"),
                if (b == null) "it sent no result" else if (err != -1) b.getString("errmsg").orEmpty().ifBlank { "error $err" } else null,
            ),
        )
    }
}
