package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a page's files are called and said to be on their way out. */
class OutboxTest {
    private fun name(name: String, type: String = "") = outName(name, type) { mapOf("application/json" to "json", "image/png" to "png")[it] }

    @Test
    fun keepsAName() {
        assertEquals("My voices.pop", name("My voices.pop"))
        assertEquals("أصوات.zip", name("أصوات.zip", "application/json"))
        assertEquals("v1.2 notes.json", name("v1.2 notes", "application/json; charset=utf-8"))
    }

    @Test
    fun noFoldersAndNothingUnseen() {
        assertEquals("-..-etc-passwd", name("../../etc/passwd"))
        assertEquals("hidden", name(".hidden"))
        assertEquals("picgnp.exe", name("pic\u202Egnp.exe"))
        assertEquals("a-b.txt", name("a\n/b.txt"))
    }

    @Test
    fun namesWhatHasNone() {
        assertEquals("file", name(""))
        assertEquals("file", name("..", "application/octet-stream"))
        assertEquals("file.png", name("", "image/png"))
        assertEquals(84, name("x".repeat(500) + ".txt").length)
    }

    @Test
    fun theTypeThatFitsAll() {
        assertEquals("image/png", commonType(listOf("image/png", "image/png")))
        assertEquals("image/*", commonType(listOf("image/png", "image/jpeg")))
        assertEquals("*/*", commonType(listOf("image/png", "text/plain")))
        assertEquals("audio/webm", outType("audio/webm;codecs=opus"))
        assertNull(outType("nonsense"))
    }
}
