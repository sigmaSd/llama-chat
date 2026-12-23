package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When connecting Tailscale is offered. */
class TailscaleTest {
    @Test
    fun itsOwnAddresses() {
        assertTrue(listOf("100.64.0.1", "100.127.255.254", "fd7a:115c:a1e0::1", "[fd7a:115c:a1e0:ab12::1]").all(Tailscale::own))
        assertFalse(listOf("100.63.0.1", "100.128.0.1", "10.2.0.2", "192.168.1.5", "fd00::1", "my-pc", "").any(Tailscale::own))
    }

    @Test
    fun serversReachedThroughIt() {
        assertTrue(listOf("http://my-pc.tail1.ts.net:9931/v1", "http://100.100.1.2:9931/v1", "http://my-pc:9931/v1", "http://[fd7a:115c:a1e0::5]:80/v1", "HTTPS://k@My-PC.tail1.TS.NET/v1").all(Tailscale::through))
        assertFalse(listOf("https://openrouter.ai/api/v1", "http://192.168.1.20:8080/v1", "http://127.0.0.1:8000/v1", "http://localhost:8000/v1", "http://[::1]:80/v1", "https://ts.net.example.com/v1").any(Tailscale::through))
    }

    @Test
    fun offeredOnlyWhenItWouldHelp() {
        val name = "http://my-pc.tail1.ts.net/v1"
        val ip = "http://100.100.1.2/v1"
        assertTrue(Tailscale.offered(on = false, name, error = true, connected = false))
        assertFalse(Tailscale.offered(on = true, name, error = true, connected = false))
        // a name may lead there without it (Funnel): only once it failed; an address can't, so no wait for the error
        assertEquals(false to true, Tailscale.offered(false, name, error = false, connected = false) to Tailscale.offered(false, ip, error = false, connected = false))
        assertFalse(Tailscale.offered(on = false, ip, error = false, connected = true))
        assertFalse(Tailscale.offered(on = false, "https://openrouter.ai/api/v1", error = true, connected = false))
    }
}
