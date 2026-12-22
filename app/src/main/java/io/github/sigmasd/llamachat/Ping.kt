package io.github.sigmasd.llamachat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pings an address with Android's own ping command, which any app may run: the `ping` tool, and
 * `llamachat.ping` for pages (a live graph). Started directly, never through a shell, and only with an address
 * [host] took, so nothing else can be run with it.
 */
object Ping {
    /** What came of it: how many were sent, and the times of those that were answered, in ms. */
    class Result(val host: String, val sent: Int, val times: List<Double>) {
        /** For the model. */
        val text: String
            get() {
                if (times.isEmpty()) return "No answer from $host to $sent ping${if (sent == 1) "" else "s"}: it's off, out of reach, or ignores pings (many servers and firewalls do)."
                val lost = (sent - times.size) * 100 / sent
                return "$host answered ${times.size} of $sent pings ($lost% lost). Times in ms: ${times.joinToString(", ") { ms(it) }}" +
                    if (times.size > 1) " (lowest ${ms(times.min())}, average ${ms(times.average())}, highest ${ms(times.max())})." else "."
            }

        private fun ms(t: Double) = "%.1f".format(java.util.Locale.ROOT, t)
    }

    const val MAX_COUNT = 20
    private const val EVERY = 0.5

    /** A page can ask for many at once: each is a process of its own. */
    private val atOnce = Semaphore(4)

    private val NAME = Regex("[a-z0-9_]([a-z0-9_.-]{0,251}[a-z0-9_])?")
    private val V6 = Regex("[0-9a-f:.]{2,45}(%[a-z0-9_]{1,15})?")

    /** The host in [given] (a name, an IP address, or a URL's), as ping takes it; throws when there's none. */
    fun host(given: String): String {
        var h = given.trim().substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@').lowercase()
        if (h.startsWith("[")) h = h.substring(1).substringBefore(']') else if (h.count { it == ':' } == 1) h = h.substringBefore(':')
        h = h.removeSuffix(".")
        if (h.count { it == ':' } > 1 && V6.matches(h)) return h
        h = runCatching { java.net.IDN.toASCII(h) }.getOrDefault("").lowercase()
        require(NAME.matches(h)) { "“${given.trim().take(80)}” isn't an address to ping: give a name (example.com) or an IP address" }
        return h
    }

    /** Sends [count] pings to [given], waiting [wait] seconds at most for each answer. [bin]: the command (a test's own). */
    suspend fun run(given: String, count: Int = 4, wait: Int = 2, bin: String = "/system/bin/ping"): Result {
        val host = host(given)
        val n = count.coerceIn(1, MAX_COUNT)
        val w = wait.coerceIn(1, 10)
        val command = listOf(if (':' in host && java.io.File("${bin}6").canExecute()) "${bin}6" else bin, "-n", "-c", "$n", "-i", "$EVERY", "-W", "$w", host)
        val out = atOnce.withPermit {
            // (looking the name up has no limit of its own)
            withTimeoutOrNull((n * EVERY * 1000).toLong() + w * 1000L + 8000) { output(command) }
        } ?: throw IllegalStateException("ping took too long")
        return parse(host, n, out)
    }

    /** All a command says; stopped, it's killed, which ends the reading. */
    private suspend fun output(command: List<String>): String = withContext(Dispatchers.IO) {
        val p = ProcessBuilder(command).redirectErrorStream(true).start()
        try {
            suspendCancellableCoroutine { c ->
                c.invokeOnCancellation { p.destroy() }
                p.outputStream.close()
                c.resumeWith(runCatching { p.inputStream.bufferedReader().readText() })
            }
        } finally {
            p.destroy()
        }
    }

    private val ANSWER = Regex("(?:icmp_)?seq=(\\d+).*?time[=<]([\\d.]+) ?ms")
    private val SENT = Regex("(\\d+) packets transmitted")
    private val UNKNOWN = Regex("unknown host|not known|no address associated|name resolution|resolve", RegexOption.IGNORE_CASE)
    private val NO_NETWORK = Regex("network is unreachable", RegexOption.IGNORE_CASE)

    /** Reads ping's own words; throws when it couldn't send at all (no such name, no network). */
    fun parse(host: String, count: Int, out: String): Result {
        // (an answer that came twice counts once)
        val times = ANSWER.findAll(out).distinctBy { it.groupValues[1] }.mapNotNull { it.groupValues[2].toDoubleOrNull() }.toList()
        val sent = SENT.find(out)?.groupValues?.get(1)?.toIntOrNull()
        if (sent == null && times.isEmpty()) {
            throw IllegalStateException(
                when {
                    UNKNOWN.containsMatchIn(out) -> "no address found for $host (a wrong name, or no internet)"
                    NO_NETWORK.containsMatchIn(out) -> "$host can't be reached: the phone has no network for it"
                    else -> out.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(200) ?: "ping didn't run"
                },
            )
        }
        return Result(host, maxOf(sent ?: count, times.size, 1), times)
    }
}
