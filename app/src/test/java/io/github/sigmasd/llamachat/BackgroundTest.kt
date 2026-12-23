package io.github.sigmasd.llamachat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Work left beside a chat: how it's kept, what the model reads, and when it stops going on by itself. */
class BackgroundTest {
    private fun back(w: Work) = Work.from(JSONObject(w.toJson().toString()))!!

    @Test
    fun aJobIsKeptAsItWas() {
        val w = back(Work(3, "c", Work.Kind.Termux, "nmap -sT x", 5L, 60, "key", local = true))
        assertTrue(w.running && w.local && w.on == null)
        assertEquals(listOf(3, "c", "nmap -sT x", 5L, 60, "key"), listOf(w.id, w.chat, w.what, w.at, w.seconds, w.key))
        val a = back(Work(4, "c", Work.Kind.Agent, "find", 5L, on = ModelRef("http://pc/v1", "m"), reportsToCloud = true).apply { result = "done"; took = 9; mailed = true })
        assertEquals(ModelRef("http://pc/v1", "m"), a.on)
        assertTrue(!a.running && a.mailed && a.reportsToCloud && a.took == 9L)
        assertNull(Work.from(JSONObject("{}")))
    }

    @Test
    fun theModelIsToldItsOutputIsntTheUser() {
        val r = Work(3, "c", Work.Kind.Termux, "make\nmore", 0).apply { result = "ok"; took = 125_000 }.report()
        assertTrue(r.startsWith("[Background job 3 ended after 2 min: the command “make”.") && "not a message from the user" in r && r.endsWith("]\nok"))
        assertEquals("1 h 5 min", Work.span(3_900_000))
    }

    @Test
    fun itsReportsAreShownButCountAsNoWordFromTheUser() {
        fun wake() = Msg(Role.User, "r", shown = "Background work is done: x", auto = true)
        val m = listOf(Msg(Role.User, "a"), Msg(Role.Assistant), wake(), Msg(Role.Assistant), Msg(Role.User, "shot", auto = true), wake())
        assertEquals(2, Steps.wakes(m))
        assertEquals(0, Steps.wakes(m + Msg(Role.User, "b")))
        val c = Conversation(Task.Chat).apply { messages += m }
        val kept = History.from(JSONObject(History.json(c).toString()), "x").messages
        assertEquals(2, Steps.wakes(kept))
    }

    @Test
    fun onlyAChatInTheHistoryCanLeaveWorkBeside() {
        fun params(c: Conversation, tool: String) = Tools.definitions(agent = c.task != Task.Agent, newChat = c.persist, local = true).let { l ->
            (0 until l.length()).map { l.getJSONObject(it).getJSONObject("function") }.single { it.getString("name") == tool }.getJSONObject("parameters").getJSONObject("properties")
        }
        val chat = Conversation(Task.Chat).apply { persist = true }
        val agent = Conversation(Task.Agent)
        assertTrue(params(chat, "agent").has("background") && params(chat, "wait").has("job"))
        assertFalse(params(Conversation(Task.Share), "agent").has("background"))
        assertFalse(params(agent, "wait").has("job"))
        assertTrue(params(agent, "wait").has("seconds"))
        assertFalse("wait" in Outside.TOOLS)
    }

    @Test
    fun waitingAgainIsNoCircle() {
        val r = Repeats()
        repeat(5) { assertNull(r.note(ToolCall("c", "wait", """{"seconds":60}""").apply { result = "Waited 60 s." })) }
    }
}
