package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** read_page's keep: only the named keys of a JSON answer. */
class JsonPickTest {
    // The JVM's org.json keeps an object's keys in no order (Android's keeps them as written): compare sorted.
    private fun lines(s: String?) = s!!.lines().sorted()

    private val month = """
        {"code":200,"data":[
          {"timings":{"Fajr":"05:51 (CET)","Sunrise":"07:24 (CET)","Dhuhr":"12:20 (CET)"},"date":{"readable":"14 Dec 2026","hijri":{"month":{"ar":"x"}}},"meta":{"method":{"name":"MWL"}}},
          {"timings":{"Fajr":"05:52 (CET)","Sunrise":"07:25 (CET)","Dhuhr":"12:20 (CET)"},"date":{"readable":"15 Dec 2026"},"meta":{"method":{"name":"MWL"}}}
        ]}
    """.trimIndent()

    @Test
    fun keepsOnlyTheNamedKeysWithTheirPaths() {
        assertEquals(
            """
            data[0].timings.Fajr: 05:51 (CET)
            data[0].timings.Sunrise: 07:24 (CET)
            data[0].date.readable: 14 Dec 2026
            data[1].timings.Fajr: 05:52 (CET)
            data[1].timings.Sunrise: 07:25 (CET)
            data[1].date.readable: 15 Dec 2026
            """.trimIndent().let(::lines),
            lines(pickJson(month, listOf("Fajr", "Sunrise", "readable"))),
        )
    }

    @Test
    fun aKeyOverAnObjectKeepsAllUnderIt() {
        assertEquals(
            lines("data[0].meta.method.name: MWL\ndata[1].meta.method.name: MWL"),
            lines(pickJson(month, listOf("meta"))),
        )
    }

    @Test
    fun textThatIsNotJsonGivesNull() {
        assertNull(pickJson("<html><body>Hi</body></html>", listOf("Fajr")))
        assertNull(pickJson("\"just a string\"", listOf("Fajr")))
    }
}
