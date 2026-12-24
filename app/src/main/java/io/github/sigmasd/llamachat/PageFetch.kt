package io.github.sigmasd.llamachat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * `llamachat.fetch`: a request the app makes for a page. A page can't reach a TV or a lamp itself: it's served over
 * https, from where the browser refuses plain http, and such a device doesn't say other sites may read it (CORS).
 * What it may reach is asked through [run]'s `may`, for each address on the way (a redirect goes to another).
 */
object PageFetch {
    class Answer(val status: Int, val message: String, val url: String, val headers: List<Pair<String, String>>, val body: ByteArray)

    /** Not done, and what the page is told. */
    class Refused(message: String) : Exception(message)

    private const val MAX_BYTES = 10_000_000L
    private const val MAX_HOPS = 5
    private val METHOD = Regex("[A-Z]{1,20}")

    /** The connection's own, which the app sets. */
    private val OURS = setOf("host", "content-length", "connection", "transfer-encoding", "upgrade", "te", "trailer", "keep-alive", "expect")
    private val SECRET = setOf("authorization", "cookie", "proxy-authorization")

    private val atOnce = Semaphore(6)

    private val http by lazy {
        // Nothing is kept open: a kept connection could be used again without asking where its name goes now.
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS)).build()
    }

    /** Where [url] goes, as the user is asked about it and as it's kept: "192.168.1.20:8060", without the usual port. */
    fun place(url: HttpUrl): String = url.host.let { if (':' in it) "[$it]" else it } + if (url.port == HttpUrl.defaultPort(url.scheme)) "" else ":${url.port}"

    /** An address of the user's own: this phone, their network, their tailnet; not one of the internet's. */
    fun home(ip: InetAddress): Boolean {
        if (ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress || ip.isSiteLocalAddress || ip.isMulticastAddress) return true
        val b = ip.address.map { it.toInt() and 0xff }
        if (ip is Inet4Address) return b[0] == 0 || b[0] >= 240 || (b[0] == 100 && b[1] in 64..127)
        // fc00::/7; and an IPv4 address inside an IPv6 one (64:ff9b::/96, 2002::/16)
        return b[0] and 0xfe == 0xfc || (b.take(4) == listOf(0, 0x64, 0xff, 0x9b) && home(InetAddress.getByAddress(ip.address.copyOfRange(12, 16)))) ||
            (b[0] == 0x20 && b[1] == 0x02 && home(InetAddress.getByAddress(ip.address.copyOfRange(2, 6))))
    }

    /**
     * Makes the request. [may] is asked before anything is sent, even to look a name up: with the [place], whether it's
     * [home], and the address; and once more if a name turns out to lead home. It throws [Refused] for no.
     */
    suspend fun run(
        given: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        seconds: Int = 15,
        may: suspend (place: String, home: Boolean, url: String) -> Unit,
    ): Answer {
        var url = given.trim().toHttpUrlOrNull() ?: throw Refused("give a whole http:// or https:// address")
        var verb = method.trim().uppercase()
        if (!METHOD.matches(verb) || verb == "CONNECT" || verb == "TRACE") throw Refused("“${method.take(20)}” isn't a method it can use")
        var sent = if (verb == "GET" || verb == "HEAD") null else body ?: ByteArray(0)
        if (body != null && sent == null) throw Refused("a $verb request has no body")
        var with = headers.filterKeys { it.lowercase() !in OURS }
        repeat(MAX_HOPS) {
            val named = Local.privateAddress(url.toString())
            may(place(url), named, url.toString())
            val at = withContext(Dispatchers.IO) { runCatching { InetAddress.getAllByName(url.host).toList() }.getOrNull() }
                ?: throw Refused("no address found for ${url.host} (a wrong name, or no network)")
            val home = at.any(::home)
            if (home && !named) may(place(url), true, url.toString())
            val r = Request.Builder().url(url).method(verb, sent?.toRequestBody())
            if (with.keys.none { it.equals("User-Agent", true) }) r.header("User-Agent", USER_AGENT)
            for ((k, v) in with) try {
                r.header(k, v)
            } catch (_: IllegalArgumentException) {
                throw Refused("the header “${k.take(40)}” has a character it can't have")
            }
            // To the addresses just looked at, and no other.
            val client = http.newBuilder().callTimeout(seconds.coerceIn(1, 60).toLong(), TimeUnit.SECONDS).dns(object : Dns {
                override fun lookup(hostname: String) = at
            }).apply { if (home) proxy(Proxy.NO_PROXY) }.build()
            val (answer, next) = atOnce.withPermit {
                val call = client.newCall(r.build())
                try {
                    runInterruptible(Dispatchers.IO) {
                        call.execute().use { a ->
                            val to = if (a.code in setOf(301, 302, 303, 307, 308)) a.header("Location")?.let(url::resolve) else null
                            if (to != null) null to (a.code to to)
                            else {
                                val out = Buffer()
                                val from = a.body!!.source()
                                while (from.read(out, 65_536) != -1L) if (out.size > MAX_BYTES) throw Refused("the answer is over ${MAX_BYTES / 1_000_000} MB")
                                Answer(a.code, a.message, url.toString(), a.headers.toList(), out.readByteArray()) to null
                            }
                        }
                    }
                } finally {
                    call.cancel()
                }
            }
            if (answer != null) return answer
            val (code, to) = next!!
            if (code == 303 && verb != "HEAD" || (code == 301 || code == 302) && verb == "POST") {
                verb = "GET"
                sent = null
                with = with.filterKeys { !it.startsWith("content-", true) }
            }
            if (place(to) != place(url) || (url.isHttps && !to.isHttps)) with = with.filterKeys { it.lowercase() !in SECRET }
            url = to
        }
        throw Refused("it was sent on to another address too many times")
    }
}

/**
 * Android 17's permission to reach the devices of the user's network, without which a server or a TV there just never
 * answers. Older Androids don't have it, and Tailscale's addresses and the phone's own don't need it.
 */
object LocalNetwork {
    const val PERMISSION = Manifest.permission.ACCESS_LOCAL_NETWORK

    /** Set as the app starts. */
    var app: Context? = null

    /** What's said when [host] can't be reached for want of it (Android shows it as "Nearby devices"). */
    fun held(host: String) = "Android isn't letting Llama Chat reach $host on your local network. Allow “Nearby devices” in Android's settings: Apps → Llama Chat → Permissions"

    /** Whether [host] is on that network, and Android hasn't been asked yet, or said no. */
    suspend fun missing(context: Context, host: String): Boolean {
        if (Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED) return false
        val name = host.trim('[', ']')
        val at = withContext(Dispatchers.IO) { runCatching { InetAddress.getAllByName(name).toList() }.getOrNull() }
        return at?.any(::behind) ?: name.endsWith(".local")
    }

    /** A device of the local network, among the addresses that are the user's own. */
    fun behind(ip: InetAddress) = PageFetch.home(ip) && !ip.isLoopbackAddress && !ip.isAnyLocalAddress && !Tailscale.own(ip.hostAddress.orEmpty())
}
