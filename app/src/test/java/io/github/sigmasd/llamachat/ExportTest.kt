package io.github.sigmasd.llamachat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A chat exported as text, and as a file that opens again. */
class ExportTest {
    private fun chat() = Conversation(Task.Chat).apply {
        name = "My mail"
        messages += Msg(Role.User, "[Mon 1 Jan 2026, 10:00]\nWhat's new?", listOf("data:image/png;base64,AA=="), shown = "What's new?")
        messages += Msg(Role.Assistant).apply {
            reasoning = "Look at\nthe mail"
            model = "Qwen4"; where = "pc"; local = true; at = 5; took = 7
            toolCalls += ToolCall("1", "read_email", """{"id":3}""").apply { state = ToolCall.State.Done; result = "SECRET ``` code" }
        }
        messages += Msg(Role.Tool, "SECRET ``` code", toolCallId = "1")
        messages += Msg(Role.Assistant, "One mail.").apply { model = "Qwen4"; local = true; stats = Event.Stats(10.0, 1, 2, 3) }
    }

    @Test
    fun theTextLeavesOutWhatItReadUnlessAsked() {
        val text = Export.markdown(chat(), details = false) { "Read email" }
        assertEquals("# My mail\n\n**You**\n\n_[a picture]_\n\nWhat's new?\n\n**Qwen4**\n\n- _Read email_\n\nOne mail.\n", text)
        val all = Export.markdown(chat(), details = true) { "Read email" }
        assertTrue(all.contains("> Look at\n> the mail"))
        // the fence is longer than the one in the result
        assertTrue(all.contains("````\nSECRET ``` code\n````"))
        assertEquals("your email", Export.read(chat()))
        assertNull(Export.read(Conversation(Task.Chat)))
    }

    @Test
    fun theFileOpensAsAChatOfItsOwn() {
        val c = chat()
        val file = JSONObject().put("format", Export.FORMAT).put("version", 1).put("chat", History.json(c)).toString(1)
        val again = Export.open(Export.chatIn(file)!!).getOrThrow()
        assertNotEquals(c.id, again.id)
        assertEquals(History.json(c).put("id", "x").toString(), History.json(again).put("id", "x").toString())
        assertTrue(again.lastLocal)
        assertTrue(again.readMail)
    }

    @Test
    fun onlyAChatsFileIsOneAndItsPicturesAreItsOwn() {
        assertNull(Export.chatIn("""{"messages":[]}"""))
        assertNull(Export.chatIn("""{"format":"llama-chat-chat"}"""))
        assertNull(Export.chatIn("""{"format":"llama-chat-chat", not json"""))
        val m = JSONObject().put("role", "User").put("content", "hi").put("images", JSONArray(listOf("https://evil.example/x.png", "data:image/png;base64,AA==")))
        val file = JSONObject().put("format", Export.FORMAT).put("chat", JSONObject().put("id", "../../x").put("messages", JSONArray(listOf(m))))
        val c = Export.open(Export.chatIn(file.toString())!!).getOrThrow()
        assertEquals(listOf("data:image/png;base64,AA=="), c.messages[0].images)
        assertFalse(c.id.contains('/'))
        assertTrue(Export.open(JSONObject().put("messages", JSONArray())).isFailure)
    }
}
