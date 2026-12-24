package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What read_file gives of a long text. */
class ReadingTest {
    private val long = (1..2000).joinToString("\n") { "line $it of the file" }

    @Test
    fun aShortFileComesAsItIs() {
        for (t in listOf("", "a", "a\nb\n", "x".repeat(12_000))) assertEquals(t, Reading.part(t))
    }

    @Test
    fun readingOnGivesEveryLineOnce() {
        val got = ArrayList<String>()
        var line = 1
        while (true) {
            val p = Reading.part(long, line)
            assertTrue(p.length < 12_200)
            got += p.lines().dropLast(1)
            line = Regex("to read on: line (\\d+)\\.]$").find(p)?.groupValues?.get(1)?.toInt() ?: break
        }
        assertEquals(long.lines(), got)
        assertTrue(Reading.part(long, 1990).endsWith("line 2000 of the file\n[Lines 1990-2000 of 2000; the end of it.]"))
    }

    @Test
    fun readsTheLinesAskedFor() {
        assertEquals("line 840 of the file\nline 841 of the file\n[Lines 840-841 of 2000; to read on: line 842.]", Reading.part(long, 840, 2))
        assertEquals("a\n[Lines 1-1 of 3; to read on: line 2.]", Reading.part("a\nb\nc\n", 1, 1))
        assertEquals("[There is no line 9: the file has 3.]", Reading.part("a\nb\nc\n", 9))
        assertEquals("[There is no line 4: the file has 3.]", Reading.part("a\nb\nc\n", 4))
        assertEquals("a\nb", Reading.part("a\nb", 0, 10))
    }

    @Test
    fun aLineLongerThanAPartGoesOnByCharacters() {
        val t = "start\n" + "x".repeat(30_000) + "\nend"
        var p = Reading.part(t)
        var got = ""
        while (true) {
            got += p.substringBeforeLast("\n[")
            p = Reading.part(t, offset = Regex("offset (\\d+)\\.]$").find(p)?.groupValues?.get(1)?.toInt() ?: break)
        }
        assertEquals(t, got)
    }

    @Test
    fun aSearchShowsWhatsAround() {
        assertEquals("838- line 838 of the file\n839- line 839 of the file\n840: line 840 of the file\n841- line 841 of the file\n842- line 842 of the file", Reading.find(long, "LINE 840 "))
        assertEquals("1: a\n2- b\n3- c\n--\n6- f\n7- g\n8: a", Reading.find("a\nb\nc\nd\ne\nf\ng\na", "a"))
        assertEquals("near each other: no line twice", "1: a\n2- b\n3: a\n4- c", Reading.find("a\nb\na\nc", "a"))
        assertNull(Reading.find(long, "tea"))
        assertNull(Reading.find(long, "line 840 ", line = 841))
    }

    @Test
    fun aSearchHasALimitAndGoesOn() {
        val got = ArrayList<Int>()
        var line = 1
        while (true) {
            val f = Reading.find(long, "file", line)!!
            assertTrue(f.length < 12_300)
            got += Regex("(?m)^(\\d+): ").findAll(f).map { it.groupValues[1].toInt() }
            line = Regex("find with line (\\d+)\\.]$").find(f)?.groupValues?.get(1)?.toInt() ?: break
        }
        assertEquals((1..2000).toList(), got)
        val packed = "a".repeat(50_000) + "NEEDLE" + "b".repeat(50_000)
        val f = Reading.find("$packed\n$packed", "needle")!!
        assertTrue("${f.length}", f.length < 900 && f.contains("NEEDLE"))
    }

    @Test
    fun aSharedTextStaysShortInTheMessage() {
        assertEquals(12_000, Reading.inMessage(0))
        assertEquals(12_000, Reading.inMessage(16_000))
        assertEquals(48_000, Reading.inMessage(128_000))
        assertEquals(60_000, Reading.inMessage(1_000_000))
        val s = Reading.start(long, ".chats/x/a.txt")
        assertTrue(s.length < 4300 && s.contains("2000 lines, is in .chats/x/a.txt"))
        // what it says to read next is what comes next
        val next = Regex("line (\\d+), or").find(s)!!.groupValues[1].toInt()
        assertEquals(long.lines().take(next - 1), s.lines().dropLast(1))
        val one = "x".repeat(20_000)
        assertTrue(Reading.start(one, "a").contains("offset 4000"))
        assertFalse(Reading.start(one, "a").contains("line 1,"))
    }

    @Test
    fun knowsAPartFromTheWhole() {
        fun a(s: String) = Tools.partOf(org.json.JSONObject(s))
        assertFalse(a("""{"path":"a"}""") || a("""{"path":"a","line":1,"offset":0,"find":""}"""))
        assertTrue(a("""{"line":2}""") && a("""{"lines":5}""") && a("""{"offset":9}""") && a("""{"find":"x"}"""))
    }
}
