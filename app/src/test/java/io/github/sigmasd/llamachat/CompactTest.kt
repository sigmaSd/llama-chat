package io.github.sigmasd.llamachat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a compacted chat sends, and where it's cut. */
class CompactTest {
    private fun user(text: String, tokens: Int = 0) = Msg(Role.User, text + "u".repeat(tokens * 3))
    private fun answer(text: String, tokens: Int = 0) = Msg(Role.Assistant, text + "a".repeat(tokens * 3))
    private fun chat(n: Int, tokens: Int) = (1..n).flatMap { listOf(user("q$it ", tokens), answer("a$it ", tokens)) }

    @Test
    fun keepsTheLastTwoWhenTheyFit() {
        val m = chat(5, 300)
        assertEquals(6, Compact.cut(m, 2000))
        assertEquals("only the last one fits", 8, Compact.cut(m, 700))
        assertEquals("not even that one", 10, Compact.cut(m, 100))
    }

    @Test
    fun alwaysKeepsWhatIsntAnswered() {
        val m = chat(4, 300) + user("now ", 5000)
        assertEquals(8, Compact.cut(m, 1000))
        val steps = m + Msg(Role.Assistant, "").apply { toolCalls += ToolCall("1", "read_page", "{}") } + Msg(Role.Tool, "x".repeat(9000), toolCallId = "1")
        assertEquals("nor what came of it", 8, Compact.cut(steps, 1000))
        assertNull("one long request: nothing before it", Compact.cut(listOf(user("now ", 5000)), 1000))
    }

    @Test
    fun leavesAShortChatAlone() {
        assertNull(Compact.cut(emptyList(), 1000))
        assertNull(Compact.cut(chat(3, 20), 1000))
    }

    @Test
    fun sendsTheSummaryInPlaceOfWhatsBeforeIt() {
        val m = chat(4, 300).toMutableList()
        assertEquals(m, Compact.sent(m))
        m.add(4, Compact.message("They like tea."))
        val sent = Compact.sent(m)
        assertEquals(4, sent.size)
        assertEquals("never two of the user's in a row", listOf(Role.User, Role.Assistant, Role.User, Role.Assistant), sent.map { it.role })
        assertTrue(sent[0].content.contains("They like tea.") && sent[0].content.contains("q3 "))
        assertFalse(sent.any { it.content.contains("q1 ") || it.content.contains("a2 ") })
        // again: from the last one on, and the older summary is among what the new one stands for
        assertEquals("again right away: one more exchange goes", 7, Compact.cut(m, 5000))
        m += chat(3, 300)
        assertEquals(11, Compact.cut(m, 1300))
        assertEquals("a summary at the end, with nothing after it yet", 1, Compact.sent(chat(1, 9) + Compact.message("x")).size)
    }

    @Test
    fun givesALongChatAsTextThatFits() {
        val m = listOf(Compact.message("OLD SUMMARY")) + chat(50, 300) + Msg(Role.Tool, "r".repeat(9000), toolCallId = "1")
        val t = Compact.transcript(m, 10_000)
        assertTrue("${t.length}", t.length < 10_200)
        assertTrue(t.contains("OLD SUMMARY") && t.contains("a50 ") && t.contains("older messages left out") && !t.contains("q1 "))
        assertFalse(t.contains("r".repeat(600)))
        assertFalse(Compact.transcript(chat(2, 10), 10_000).contains("left out"))
    }

    @Test
    fun knowsItsCommand() {
        assertEquals("", Compact.command(" /compact "))
        assertEquals("the recipe\nand times", Compact.command("/Compact the recipe\nand times"))
        assertNull(Compact.command("/compacted"))
        assertNull(Compact.command("what is /compact"))
    }

    @Test
    fun saysWhatItsDoing() {
        val r = Msg(Role.Assistant).also { it.at = 1000 }
        assertEquals("Waiting for the model · 0:02", Compact.doing(r, 3000))
        r.status = "Reading the chat… 40%"
        assertEquals("Reading the chat… 40% · 1:05", Compact.doing(r, 66_000))
        r.status = null
        r.reasoning = "so the user wants"
        assertEquals("Thinking, 4 words so far · 0:00", Compact.doing(r, 0))
        r.content = "They like tea."
        assertEquals("Writing the summary, 3 words so far · 0:10", Compact.doing(r, 11_000))
    }

    @Test
    fun asksWithTheChatsOwnEffort() {
        val levels = Model("muse", efforts = listOf("low", "medium", "high", "xhigh"))
        assertEquals(Thinking.Request(null, "high"), Thinking.same(levels, "high"))
        val both = Model("qwen", efforts = listOf("low", "high", "off"), thinkingSwitch = true)
        assertEquals(Thinking.Request(false, "high"), Thinking.same(both, "high"))
        assertEquals(Thinking.request(both, "off"), Thinking.same(both, "off"))
    }

    @Test
    fun staysInTheChatsFile() {
        val c = Conversation(Task.Chat, "x").apply { messages += chat(2, 300); messages.add(2, Compact.message("S").also { it.at = 5; it.stats = Event.Stats(0.0, 0, 900, 0) }) }
        val back = History.from(JSONObject(History.json(c).toString()), "x")
        assertEquals(listOf(false, false, true, false, false), back.messages.map { it.compact })
        assertEquals("S", back.messages[2].shown)
        assertEquals("the summary's count, and what follows it", 900 + back.messages.drop(3).sumOf(Compact::weight), back.tokens)
        back.undoCompact(back.messages[2])
        assertEquals(4, back.messages.size)
    }

    @Test
    fun cutsALongTextInPiecesThatMakeItAgain() {
        for (t in listOf("", "short", "line\n".repeat(3000), "word ".repeat(3000), "x".repeat(10_000), "😀".repeat(4000), "a" + "😀".repeat(4000))) {
            val p = pieces(t, 1000)
            assertEquals(t, p.joinToString(""))
            assertTrue(p.all { it.length <= 1001 })
            assertTrue("no half emoji", p.none { it.lastOrNull()?.isHighSurrogate() == true })
        }
        assertEquals("content:\na\nb\npath: x.txt", given("""{"path":"x.txt","content":"a\nb"}"""))
        assertEquals("{\"half", given("{\"half"))
    }
}
