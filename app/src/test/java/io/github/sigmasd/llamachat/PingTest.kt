package io.github.sigmasd.llamachat

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** The ping tool: which addresses it takes, and what it reads in the command's words. */
class PingTest {
    @Test
    fun takesNamesAndAddresses() {
        assertEquals("example.com", Ping.host(" https://Example.com:8443/a?b=c "))
        assertEquals("192.168.1.1", Ping.host("192.168.1.1"))
        assertEquals("fedora-2", Ping.host("fedora-2:9931"))
        assertEquals("example.com", Ping.host("example.com."))
        assertEquals("2606:4700:4700::1111", Ping.host("2606:4700:4700::1111"))
        assertEquals("::1", Ping.host("http://[::1]:8080/"))
        assertEquals("fe80::1%wlan0", Ping.host("fe80::1%wlan0"))
        assertEquals("xn--bcher-kva.example", Ping.host("bücher.example"))
    }

    @Test
    fun nothingElseReachesTheCommand() {
        for (bad in listOf("", " ", "-f", "-I eth0", "a b", "a;ls", "\$(id)", "a\nb", "example.com -c 9", "::1 -f", "a|b", "'a'")) {
            assertThrows(bad, IllegalArgumentException::class.java) { Ping.host(bad) }
        }
    }

    @Test
    fun readsTheTimesAndTheLoss() {
        val r = Ping.parse(
            "1.1.1.1", 4,
            """
            PING 1.1.1.1 (1.1.1.1) 56(84) bytes of data.
            64 bytes from 1.1.1.1: icmp_seq=1 ttl=57 time=12.3 ms
            64 bytes from 1.1.1.1: icmp_seq=2 ttl=57 time=14 ms
            64 bytes from 1.1.1.1: icmp_seq=2 ttl=57 time=15 ms (DUP!)
            64 bytes from 1.1.1.1: icmp_seq=4 ttl=57 time=10.0 ms

            --- 1.1.1.1 ping statistics ---
            4 packets transmitted, 3 received, 25% packet loss, time 1503ms
            rtt min/avg/max/mdev = 10.0/12.1/14.0/1.6 ms
            """.trimIndent(),
        )
        assertEquals(listOf(12.3, 14.0, 10.0), r.times)
        assertEquals("1.1.1.1 answered 3 of 4 pings (25% lost). Times in ms: 12.3, 14.0, 10.0 (lowest 10.0, average 12.1, highest 14.0).", r.text)
    }

    @Test
    fun noAnswerIsNotAnError() {
        val r = Ping.parse("10.0.0.9", 2, "PING 10.0.0.9 (10.0.0.9) 56(84) bytes of data.\nFrom 10.0.0.2 icmp_seq=1 Destination Host Unreachable\n\n--- 10.0.0.9 ping statistics ---\n2 packets transmitted, 0 received, +1 errors, 100% packet loss, time 501ms\n")
        assertTrue(r.times.isEmpty())
        assertTrue(r.text, r.text.startsWith("No answer from 10.0.0.9 to 2 pings"))
    }

    @Test
    fun aWrongNameOrNoNetworkIs() {
        fun why(out: String) = assertThrows(IllegalStateException::class.java) { Ping.parse("nope.example", 1, out) }.message!!
        assertTrue(why("ping: unknown host nope.example\n").startsWith("no address found"))
        assertTrue(why("ping: nope.example: Name or service not known\n").startsWith("no address found"))
        assertTrue(why("connect: Network is unreachable\n").contains("no network"))
    }

    /** The real command, on this computer alone: Android's is the same program (iputils). */
    @Test
    fun runsTheCommand() {
        val bin = listOf("/usr/bin/ping", "/bin/ping").firstOrNull { File(it).canExecute() }
        assumeTrue(bin != null)
        val r = runBlocking { runCatching { Ping.run("127.0.0.1", 2, 1, bin!!) }.getOrNull() }
        assumeTrue("ping isn't permitted here", r != null)
        assertEquals(2, r!!.sent)
        assertEquals(2, r.times.size)
    }

    @Test
    fun someoneElsesPageAsksForEachAddress() {
        assertTrue("ping" in Outside.TOOLS && "ping" in Outside.EACH_TIME && "ping" !in Outside.FREE)
        assertEquals("ping 1.1.1.1", Outside.ping("1.1.1.1"))
    }
}
