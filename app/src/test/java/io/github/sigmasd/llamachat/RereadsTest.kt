package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** read_file of a file the chat already shows as it is now. */
class RereadsTest {
    private val key = { p: String -> p.trim().trimStart('/') }

    private fun call(id: String, name: String, args: String, cut: Boolean = false) =
        ToolCall(id, name, args).apply { state = ToolCall.State.Done; this.cut = cut }

    private fun turn(vararg calls: Pair<ToolCall, String>): List<Msg> =
        listOf(Msg(Role.Assistant, "").apply { toolCalls += calls.map { it.first } }) +
            calls.map { Msg(Role.Tool, it.second, toolCallId = it.first.id) }

    @Test
    fun aFileJustWrittenIsUnchanged() {
        val h = turn(call("1", "write_file", """{"path":"a.html","content":"<p>Hi</p>"}""") to "Wrote a.html")
        assertEquals("wrote", Rereads.seen(h, "a.html", "<p>Hi</p>", "<p>Hi</p>", key))
    }

    @Test
    fun notOnceItChanged() {
        val h = turn(call("1", "write_file", """{"path":"a.html","content":"<p>Hi</p>"}""") to "Wrote a.html")
        assertNull(Rereads.seen(h, "a.html", "<p>Hello</p>", "<p>Hello</p>", key))
        val edited = h + turn(call("2", "edit_file", """{"path":"a.html","find":"Hi","replace":"Hi"}""") to "Changed a.html")
        assertNull(Rereads.seen(edited, "a.html", "<p>Hi</p>", "<p>Hi</p>", key))
    }

    @Test
    fun notOnceItsContentIsLeftOut() {
        val h = turn(call("1", "write_file", """{"path":"a.html","content":"<p>Hi</p>"}""", cut = true) to "Wrote a.html")
        assertNull(Rereads.seen(h, "a.html", "<p>Hi</p>", "<p>Hi</p>", key))
    }

    @Test
    fun aReadStillWhole() {
        val h = turn(call("1", "read_file", """{"path":"notes.md"}""") to "- tea\n\n[Context: about 9000 of 16000 tokens used (56%)]")
        assertEquals("read", Rereads.seen(h, "notes.md", "- tea", "- tea", key))
        val cleared = turn(call("1", "read_file", """{"path":"notes.md"}""") to "- tea\n[…cleared to make room in the context]")
        assertNull(Rereads.seen(cleared, "notes.md", "- tea", "- tea", key))
    }

    @Test
    fun aPartOrSomeLinesAreNotTheFile() {
        val h = turn(call("1", "read_file", """{"path":"notes.md","find":"tea"}""") to "1: - tea")
        assertNull(Rereads.seen(h, "notes.md", "- tea", "- tea", key))
    }

    @Test
    fun theLinesAnEditChanged() {
        val text = (1..10).joinToString("\n") { "line $it" }
        val at = text.indexOf("line 5")
        assertEquals("3: line 3\n4: line 4\n5: line 5\n6: line 6\n7: line 7", Rereads.around(text, at, at + "line 5".length))
        assertEquals("1: line 1\n2: line 2\n3: line 3\n[…7 lines more]", Rereads.around(text, 0, text.length, max = 3))
    }
}
