package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** A tool call's arguments read while they stream in. */
class CloseJsonTest {
    @Test
    fun readsAFileBeingWritten() {
        val a = closeJson("""{"path": "card.html", "content": "<p class=\"x\">Hi""")!!
        assertEquals("card.html", a.getString("path"))
        assertEquals("<p class=\"x\">Hi", a.getString("content"))
    }

    @Test
    fun leavesOutAnEscapeCutInTwo() {
        assertEquals("a", closeJson("{\"content\": \"a\\")!!.getString("content"))
        assertEquals("a", closeJson("""{"content": "a\u00""")!!.getString("content"))
        assertEquals("a\n", closeJson("""{"content": "a\n""")!!.getString("content"))
    }

    @Test
    fun cutAtAKeyOrAColon() {
        assertEquals("card.html", closeJson("""{"path": "card.html", "cont""")!!.getString("path"))
        assertEquals("card.html", closeJson("""{"path": "card.html", "content":""")!!.getString("path"))
        assertEquals("card.html", closeJson("""{"path": "card.html",""")!!.getString("path"))
        assertFalse(closeJson("{")!!.has("path"))
    }

    @Test
    fun closesArrays() {
        assertEquals(2, closeJson("""{"keep": ["a", "b""")!!.getJSONArray("keep").length())
    }

    @Test
    fun nothingForWhatIsntAnObject() {
        assertNull(closeJson("hello"))
    }
}
