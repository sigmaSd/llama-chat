package io.github.sigmasd.llamachat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How long an answer goes on by itself, and a model going in circles. */
class StepsTest {
    private fun call(result: String, args: String = "{}", images: List<String> = emptyList()) =
        ToolCall("1", "read_page", args).apply { this.result = result; this.images = images }

    @Test
    fun theSameCallWithTheSameResultGetsANoteTheThirdTime() {
        val r = Repeats()
        assertNull(r.note(call("a")))
        assertNull(r.note(call("a")))
        assertNull(r.note(call("b")))
        assertNull(r.note(call("a", """{"page":2}""")))
        assertTrue(r.note(call("a"))!!.startsWith("[You made this same call 3 times"))
    }

    @Test
    fun anotherPictureOrALongWhileBetweenIsNoCircle() {
        val shots = Repeats()
        for (i in 1..5) assertNull(shots.note(call("Shown", images = listOf("$i"))))
        val far = Repeats()
        for (i in 0 until 30) assertNull(far.note(call(if (i % 6 == 0) "same" else "$i")))
    }

    @Test
    fun stepsAreCountedSinceTheUsersLastMessage() {
        val m = listOf(
            Msg(Role.User, "a"), Msg(Role.Assistant), Msg(Role.Tool),
            Msg(Role.User, "b"), Msg(Role.Assistant), Msg(Role.Tool), Msg(Role.User, "[The screenshot]", auto = true), Msg(Role.Assistant), Msg(Role.Tool),
        )
        assertEquals(2, Steps.taken(m))
        assertEquals(0, Steps.taken(m + Msg(Role.User, "c")))
    }

    @Test
    fun aPausedChatOpensPaused() {
        val c = Conversation(Task.Chat).apply { messages += Msg(Role.User, "a") }
        assertFalse(History.json(c).has("paused"))
        c.paused = true
        assertTrue(History.from(JSONObject(History.json(c).toString()), "x").paused)
    }

    @Test
    fun aFileReadAgainIsStillKnownWithTheNoteAfterIt() {
        val read = ToolCall("1", "read_file", """{"path":"a.txt"}""").apply { state = ToolCall.State.Done }
        val h = listOf(Msg(Role.Assistant).apply { toolCalls += read }, Msg(Role.Tool, "text\n\n${Repeats.NOTE} 3 times lately…]", toolCallId = "1"))
        assertEquals("read", Rereads.seen(h, "a.txt", "text", "text") { it })
    }
}
