package io.github.sigmasd.llamachat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** The servers in the settings: old blobs (one address and key) still read, as a list of one. */
class SettingsTest {
    @Test
    fun anOldBlobGivesAListOfOne() {
        val s = settingsFrom(JSONObject("""{"baseUrl":"http://my-pc.tail1234.ts.net:9931/v1","apiKey":"k1","model":"qwen","thinking":["qwen"]}"""))
        assertEquals(listOf(Server("my-pc", "http://my-pc.tail1234.ts.net:9931/v1", "k1")), s.servers)
        assertEquals("qwen", s.model)
        assertEquals("http://my-pc.tail1234.ts.net:9931/v1", s.server)
        assertEquals(setOf("qwen"), s.thinking)
        assertEquals(emptyList<Server>(), settingsFrom(JSONObject("""{"model":"","voice":"phone"}""")).servers)
    }

    @Test
    fun serversAndThePickedModelGoAndComeBack() {
        val s = Settings(
            servers = listOf(Server("pc", "http://pc:9931/v1", "k"), Server("pc", "http://pc:9932/v1")),
            model = "Claude",
            server = "http://pc:9932/v1",
        )
        assertEquals(s, settingsFrom(JSONObject(s.toJson().toString())))
    }

    @Test
    fun aServerIsNamedByItsHost() {
        assertEquals("my-pc", serverName("http://my-pc.tail1234.ts.net:9931/v1"))
        assertEquals("pc", serverName("http://pc:9932/v1"))
        assertEquals("192.168.1.5", serverName("http://192.168.1.5:8080/v1"))
        assertEquals("[::1]", serverName("http://[::1]:9931/v1"))
    }
}
