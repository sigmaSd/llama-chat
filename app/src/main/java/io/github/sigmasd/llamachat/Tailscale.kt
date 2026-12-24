package io.github.sigmasd.llamachat

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The Tailscale app, through which a server at home is usually reached: whether it's connected, and asking it to
 * connect. It takes such requests from any app (its AutomationActivity, and IPNReceiver before that): it connects by
 * itself when it's set up, and opens when it needs the user.
 */
object Tailscale {
    const val PACKAGE = "com.tailscale.ipn"
    private const val CONNECT = "com.tailscale.ipn.CONNECT_VPN"
    private val scope = MainScope()

    /** The VPNs this app goes through, each with its addresses. */
    private val vpns = HashMap<Network, List<String>>()

    /** Tailscale is connected. */
    var on by mutableStateOf(false)
        private set

    /** Another VPN is: Android has one at a time, so Tailscale would take its place. */
    var other by mutableStateOf(false)
        private set
    var connecting by mutableStateOf(false)
        private set

    /** It came on by itself, and the picked server doesn't answer through it yet. */
    private var settling by mutableStateOf(false)

    /** On its way: a server that doesn't answer yet is no error to show ([Models.status]). */
    val waiting get() = connecting || settling

    /** It's taking longer than it usually does. */
    var slow by mutableStateOf(false)
        private set

    /** How long until it's [slow], and until it's given up on, in milliseconds. */
    private const val SLOW = 12_000L
    private const val PATIENCE = 60_000L

    /** It was asked to connect and didn't: its app is opened instead. */
    var failed by mutableStateOf(false)
        private set

    fun init(context: Context) {
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_VPN).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) = changed { vpns[network] = link.linkAddresses.mapNotNull { it.address.hostAddress } }

            override fun onLost(network: Network) = changed { vpns -= network }
        }
        // (some phones refuse a callback too many: then it's never offered as connected, only on an error)
        runCatching { context.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(request, callback) }
    }

    private fun changed(f: () -> Unit) {
        scope.launch {
            f()
            val now = vpns.values.any { it.any(::own) }
            other = vpns.isNotEmpty() && !now
            if (now == on) return@launch
            on = now
            if (now) failed = false
            // The servers behind it came or went ([connect] looks by itself).
            if (Answering.visible && !waiting) if (now) cameOn() else Models.load()
        }
    }

    /** An address Tailscale gives its devices: 100.64.0.0/10, or fd7a:115c:a1e0::/48. */
    internal fun own(ip: String): Boolean {
        val a = ip.trim('[', ']').lowercase()
        if (a.startsWith("fd7a:115c:a1e0:")) return true
        val parts = a.split('.').map { it.toIntOrNull() ?: return false }
        return parts.size == 4 && parts[0] == 100 && parts[1] in 64..127
    }

    private fun hostOf(baseUrl: String): String {
        val authority = baseUrl.trim().substringAfter("://").substringBefore('/').substringBefore('?').substringAfterLast('@').lowercase()
        return if (authority.startsWith("[")) authority.substringBefore(']') + "]" else authority.substringBefore(':').trimEnd('.')
    }

    /** Whether [baseUrl] may be reached through Tailscale: one of its addresses or names, or a computer's name alone ("my-pc"). */
    internal fun through(baseUrl: String): Boolean {
        val host = hostOf(baseUrl)
        return own(host) || host.endsWith(".ts.net") || (host != "localhost" && '.' !in host && !host.startsWith("[") && host.any { it.isLetter() })
    }

    fun installed(context: Context) = context.packageManager.getLaunchIntentForPackage(PACKAGE) != null

    /** Whether to offer it for [server]: it's off, and the server didn't answer ([error]), or can't, as the address is Tailscale's. */
    internal fun offered(on: Boolean, server: String, error: Boolean, connected: Boolean) = !on && through(server) && (error || !connected && own(hostOf(server)))

    /** Connects it, waits for [server] to answer, then does [then]. */
    fun connect(context: Context, server: String, then: () -> Unit) {
        if (connecting) return
        connecting = true
        slow = false
        failed = false
        scope.launch {
            try {
                ask(context)
                if (!within(SLOW) { on }) {
                    // It may still come by itself, or need the user: its app is offered, with no word of failure yet.
                    slow = true
                    if (!within(PATIENCE - SLOW) { on }) {
                        failed = true
                        return@launch
                    }
                }
                if (reached(server)) then()
            } finally {
                connecting = false
                slow = false
            }
        }
    }

    /** Asks [server] until it answers: Tailscale is up before the computers behind it can be found. False: it didn't, in a minute. */
    private suspend fun reached(server: String): Boolean {
        val end = SystemClock.elapsedRealtime() + PATIENCE
        while (on) {
            within(20_000) { !Models.loading }
            Models.load()
            within(20_000) { !Models.loading }
            if (server !in Models.errors) return true
            if (SystemClock.elapsedRealtime() > end) return false
            delay(1500)
        }
        return false
    }

    /** It came on by itself (from its own app, say): the servers are listed again, the picked one with the same patience. */
    private fun cameOn() {
        val server = Local.picked(Live.current?.settings() ?: Prefs.current)?.first?.baseUrl?.takeIf(::through) ?: return Models.load()
        settling = true
        scope.launch {
            try {
                reached(server)
            } finally {
                settling = false
            }
        }
    }

    private suspend fun within(ms: Long, ok: () -> Boolean): Boolean {
        var left = ms
        while (!ok() && left > 0) {
            delay(200)
            left -= 200
        }
        return ok()
    }

    private fun ask(context: Context) {
        val start = Intent(CONNECT).setPackage(PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(start) }.isSuccess) return
        // An older Tailscale, without that activity.
        runCatching { context.sendBroadcast(Intent(CONNECT).setComponent(ComponentName(PACKAGE, "$PACKAGE.IPNReceiver")).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)) }
    }

    fun open(context: Context) {
        runCatching { context.startActivity(context.packageManager.getLaunchIntentForPackage(PACKAGE)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

/** Over the message box, when the picked model's server can't be reached and Tailscale, which leads to it, is off: connects it. */
@Composable
fun TailscaleNotice(c: Conversation, modifier: Modifier = Modifier) {
    val s by Prefs.state.collectAsState()
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val server = (Local.picked(c.settings(s))?.first ?: s.servers.firstOrNull()) ?: return
    val answer = c.lastAnswer
    val error = server.baseUrl in Models.errors || answer?.error != null
    if (c.busy || !Tailscale.connecting && !Tailscale.offered(Tailscale.on, server.baseUrl, error, Models.statusOf(server.baseUrl) == Models.Status.Connected)) return
    if (!Tailscale.installed(context)) return
    // The last message got no answer at all: it's asked again, and the button says so.
    val again = answer?.error != null && answer.content.isBlank() && answer.toolCalls.isEmpty()
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceContainerHigh).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            when {
                Tailscale.connecting && Tailscale.on -> "Tailscale is on. Waiting for ${server.name} to answer…"
                Tailscale.slow -> "Still connecting Tailscale… If it needs you, to sign in for example, open it."
                Tailscale.connecting -> "Connecting Tailscale…"
                Tailscale.failed -> "Tailscale didn't connect by itself. Open it to see what it needs."
                Tailscale.other -> "Tailscale is off, and ${server.name} is reached through it. Another VPN is on: connecting Tailscale turns that one off."
                else -> "Tailscale is off, and ${server.name} is reached through it."
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                Tailscale.connecting -> {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    if (Tailscale.slow && !Tailscale.on) Pill("Open Tailscale") { Tailscale.open(context) }
                }
                Tailscale.failed -> Pill("Open Tailscale", filled = true) { Tailscale.open(context) }
                else -> Pill(if (again) "Connect and ask again" else "Connect", filled = true) {
                    Tailscale.connect(context, server.baseUrl) { if (again && !c.busy && c.lastAnswer === answer) c.retry() }
                }
            }
        }
    }
}
