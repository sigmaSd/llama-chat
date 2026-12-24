package io.github.sigmasd.llamachat

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/** `llamachat.fetch`: what it asks about before it sends anything, and what comes back. The server stands for a TV. */
class PageFetchTest {
    private lateinit var tv: HttpServer
    private val got = java.util.Collections.synchronizedList(ArrayList<String>())
    private val asked = ArrayList<Pair<String, Boolean>>()
    private var volume = 10
    private val at get() = "http://127.0.0.1:${tv.address.port}"

    @Before
    fun start() {
        tv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        tv.createContext("/") { x ->
            val body = x.requestBody.readBytes().decodeToString()
            got += "${x.requestMethod} ${x.requestURI} auth=${x.requestHeaders.getFirst("Authorization")} type=${x.requestHeaders.getFirst("Content-type")} $body"
            val answer = when (x.requestURI.path) {
                "/keycode_control" -> { if (x.requestURI.query == "keycode=24") volume++; "volume $volume" }
                "/away" -> { x.responseHeaders.add("Location", "http://localhost:${tv.address.port}/there"); x.sendResponseHeaders(302, -1); x.close(); return@createContext }
                "/loop" -> { x.responseHeaders.add("Location", "/loop"); x.sendResponseHeaders(302, -1); x.close(); return@createContext }
                "/slow" -> { Thread.sleep(3000); "late" }
                "/none" -> { x.sendResponseHeaders(404, -1); x.close(); return@createContext }
                else -> "ok"
            }.toByteArray()
            x.sendResponseHeaders(200, answer.size.toLong())
            x.responseBody.use { it.write(answer) }
        }
        tv.executor = java.util.concurrent.Executors.newCachedThreadPool()
        tv.start()
    }

    @After
    fun stop() = tv.stop(0)

    private fun fetch(url: String, method: String = "GET", headers: Map<String, String> = emptyMap(), body: String? = null, seconds: Int = 5, no: (String) -> Boolean = { false }) = runBlocking {
        PageFetch.run(url, method, headers, body?.toByteArray(), seconds) { place, home, _ ->
            asked += place to home
            if (no(place)) throw PageFetch.Refused("no")
        }
    }

    @Test
    fun aRemotesButtonWorksEachTimeItsPressed() {
        repeat(2) { fetch("$at/keycode_control?keycode=24") }
        assertEquals("volume 13", fetch("$at/keycode_control?keycode=24").body.decodeToString())
        assertEquals(List(3) { "127.0.0.1:${tv.address.port}" to true }, asked)
    }

    @Test
    fun sendsABodyAndHeaders() {
        val a = fetch("$at/set", "post", mapOf("Content-Type" to "application/json", "Authorization" to "k", "Host" to "elsewhere"), "{\"on\":true}")
        assertEquals(200, a.status)
        assertEquals("POST /set auth=k type=application/json {\"on\":true}", got.single())
        assertEquals("a POST with nothing to say", 200, fetch("$at/keypress/Home", "POST").status)
        assertEquals("not an error: the page looks at the status", 404, fetch("$at/none").status)
    }

    @Test
    fun aNoSendsNothing() {
        assertThrows(PageFetch.Refused::class.java) { fetch("$at/keycode_control?keycode=24", no = { true }) }
        assertTrue(got.isEmpty())
    }

    @Test
    fun asksAgainWhenSentOnToAnotherAddress() {
        assertThrows(PageFetch.Refused::class.java) { fetch("$at/away", no = { it.startsWith("localhost") }) }
        assertEquals(1, got.size)
        got.clear()
        fetch("$at/away", headers = mapOf("Authorization" to "secret"))
        assertEquals(listOf("GET /away auth=secret type=null ", "GET /there auth=null type=null "), got.toList())
        assertThrows(PageFetch.Refused::class.java) { fetch("$at/loop") }
    }

    @Test
    fun givesUpInTime() {
        assertThrows(java.io.InterruptedIOException::class.java) { fetch("$at/slow", seconds = 1) }
    }

    @Test
    fun refusesWhatIsntAWebAddress() {
        for (bad in listOf("", "192.168.1.20/on", "file:///etc/hosts", "ftp://a.b/c", "javascript:1")) {
            assertThrows(bad, PageFetch.Refused::class.java) { fetch(bad) }
        }
        assertThrows(PageFetch.Refused::class.java) { fetch(at, "CONNECT") }
        assertThrows(PageFetch.Refused::class.java) { fetch(at, body = "x") }
        assertTrue(asked.isEmpty())
    }

    @Test
    fun namesAPlaceTheSameHoweverItsWritten() {
        fun place(u: String) = PageFetch.place(u.toHttpUrl())
        assertEquals("192.168.1.20:8060", place("http://192.168.1.20:8060/a"))
        assertEquals("192.168.1.20", place("http://user:x@192.168.1.20:80/"))
        assertEquals("[::1]:81", place("http://[0:0::1]:81/"))
        assertEquals("tv.local", place("http://TV.local/"))
    }

    @Test
    fun knowsTheUsersOwnAddresses() {
        fun ip(a: String) = InetAddress.getByName(a)
        for (a in listOf("192.168.1.20", "10.0.0.2", "172.16.3.4", "127.0.0.1", "0.0.0.0", "169.254.1.1", "100.84.1.7", "::1", "fe80::1", "fd12::3", "::ffff:192.168.1.2", "64:ff9b::c0a8:102", "255.255.255.255")) assertTrue(a, PageFetch.home(ip(a)))
        for (a in listOf("1.1.1.1", "100.128.0.1", "172.32.0.1", "2606:4700:4700::1111", "64:ff9b::101:101")) assertFalse(a, PageFetch.home(ip(a)))
        assertTrue(LocalNetwork.behind(ip("192.168.1.20")))
        for (a in listOf("127.0.0.1", "100.84.1.7", "1.1.1.1")) assertFalse(a, LocalNetwork.behind(ip(a)))
    }
}
