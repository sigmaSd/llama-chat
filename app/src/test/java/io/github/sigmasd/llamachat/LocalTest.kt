package io.github.sigmasd.llamachat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which models count as running on the user's own computer: in doubt, none. */
class LocalTest {
    private val pc = Server("pc", "http://my-pc.tail1234.ts.net:9931/v1")
    private fun model(id: String, s: Server, owner: String, ready: Boolean = true) = Model(id, ready, server = s.baseUrl, owner = owner)

    @Test
    fun privateAddresses() {
        for (a in listOf(
            "http://localhost:8080/v1", "http://127.0.0.1:8080", "http://10.0.2.2/v1", "http://192.168.1.5:9931/v1", "http://172.16.0.1", "http://172.31.9.9",
            "http://100.101.102.103:9931/v1", "http://100.127.0.1", "http://my-pc.tail1234.ts.net:9931/v1", "https://PC.LOCAL/v1", "http://pc:9931/v1",
            "http://[::1]:8080/v1", "http://[fd7a:115c:a1e0::1]:9931", "http://[fe80::1]/v1", "http://user:pw@192.168.1.5/v1",
        )) assertTrue(a, Local.privateAddress(a))
        for (a in listOf(
            "https://api.openai.com/v1", "http://8.8.8.8/v1", "http://100.63.0.1", "http://100.128.0.1", "http://172.32.0.1", "http://192.169.1.1",
            "https://192.168.1.5.evil.com/v1", "https://my-pc.ts.net.evil.com", "http://pc@api.example.com/v1", "http://2130706433/", "http://0x7f000001/",
            "http://[2001:db8::1]/v1", "https://tsxnet.example", "", "http://",
        )) assertFalse(a, Local.privateAddress(a))
    }

    @Test
    fun llamatopAtHomeIsLocalAndAcpChatNeverIsByItself() {
        assertTrue(Local.of(pc, "Qwen4", model("Qwen4", pc, "llamatop")))
        assertTrue(Local.of(pc, "Qwen4", model("Qwen4", pc, "llamacpp")))
        // the same network, but it hands what's said to Claude
        assertFalse(Local.of(pc, "claude", model("claude", pc, "acp-chat")))
        assertFalse(Local.of(pc, "claude/opus", model("claude/opus", pc, "llamatop").copy(agent = "claude")))
        // a program nobody knows, and a known name at a public address: cloud until the user says otherwise
        assertFalse(Local.of(pc, "gpt", model("gpt", pc, "openai")))
        assertFalse(Local.of(pc, "gpt"))
        val web = Server("api", "https://api.example.com/v1")
        assertFalse(Local.of(web, "Qwen4", model("Qwen4", web, "llamatop")))
        // Ollama's own, and the ones it only passes on
        assertTrue(Local.of(pc, "qwen4:30b", model("qwen4:30b", pc, "library")))
        assertFalse(Local.of(pc, "gpt-oss:120b-cloud", model("gpt-oss:120b-cloud", pc, "library")))
        assertFalse(Local.of(pc, "glm-5:cloud", model("glm-5:cloud", pc, "library")))
    }

    @Test
    fun theUserHasTheLastWordAndWhoItWasIsKeptUntilItsListedAgain() {
        val web = Server("api", "https://api.example.com/v1")
        assertTrue(Local.of(web.copy(local = true), "Qwen4", model("Qwen4", web, "whoever")))
        assertFalse(Local.of(pc.copy(local = false), "Qwen4", model("Qwen4", pc, "llamatop")))
        assertTrue(Local.of(pc.copy(owner = "llamatop"), "Qwen4"))
        assertFalse(Local.of(pc.copy(owner = "acp-chat"), "claude"))
        val s = Settings(servers = listOf(pc.copy(local = true, owner = "llamatop"), web.copy(local = false), Server("x", "http://x")), toolsOff = setOf("call"), toolsLocal = setOf("read_email"), localModel = "Qwen4", localServer = pc.baseUrl)
        assertEquals(s, settingsFrom(JSONObject(s.toJson().toString())))
    }

    @Test
    fun picksTheLocalModelLastUsedElseOneRunning() {
        val acp = Server("acp", "http://my-pc.tail1234.ts.net:9940/v1")
        val list = listOf(model("claude", acp, "acp-chat"), model("a", pc, "llamatop", ready = false), model("b", pc, "llamatop"), model("c", pc, "llamatop", ready = false))
        val p = Settings(servers = listOf(acp, pc), model = "claude", server = acp.baseUrl)
        assertEquals(pc to "b", Local.choose(list, p))
        assertEquals(pc to "c", Local.choose(list, p.copy(localModel = "c", localServer = pc.baseUrl)))
        assertEquals(pc to "a", Local.choose(list.filter { !it.ready }, p))
        assertNull(Local.choose(list.take(1), p))
        // the one named in Settings comes first, while it's listed
        val named = p.copy(localModel = "c", localServer = pc.baseUrl, onlyLocal = ModelRef(pc.baseUrl, "a"), pageModel = ModelRef(acp.baseUrl, "claude"))
        assertEquals(pc to "a", Local.choose(list, named))
        assertEquals(pc to "c", Local.choose(list.filter { it.id != "a" }, named))
        assertEquals(acp to "claude", Local.of(named.pageModel, named))
        assertNull(Local.of(named.pageModel, named.copy(servers = listOf(pc))))
        assertEquals(named, settingsFrom(JSONObject(named.toJson().toString())))
        assertNull(Local.choose(list, p.copy(servers = listOf(acp, pc.copy(local = false)))))
    }

    @Test
    fun toolsKeptForLocalModelsAreLeftOutForCloudOnes() {
        val p = Settings(toolsOff = setOf("call"), toolsLocal = setOf("read_email", "call"))
        assertEquals(setOf("call") + Tools.OPT_IN, Tools.withheld(p, local = true))
        assertEquals(setOf("call", "read_email") + Tools.OPT_IN, Tools.withheld(p, local = false))
        assertNull(Tools.withheldNote(Settings(), local = false))
        assertFalse(Tools.withheldNote(p, local = true)!!.contains("read_email"))
        assertTrue(Tools.withheldNote(p, local = false)!!.contains("read_email"))
    }

    @Test
    fun onlyALocalModelIsToldPrivateThingsAreFine() {
        val c = Conversation(Task.Chat)
        assertTrue(c.notes(local = true).contains(Local.PRIVATE + Local.OUTSIDE))
        assertEquals("", c.notes(local = false))
        // a local agent whose report goes to a cloud chat isn't told so
        assertEquals("", Conversation(Task.Agent).also { it.reportsToCloud = true }.notes(local = true))
    }

    @Test
    fun aModelsNameIsTheOneTheAppShows() {
        val acp = Server("acp", "http://my-pc.tail1234.ts.net:9940/v1")
        val opus = model("claude/opus", acp, "acp-chat").copy(agent = "claude")
        assertEquals("Opus (Claude)", Local.name(acp to opus.id, listOf(opus)))
        assertEquals("Qwen4-35B-A3B", Local.name(pc to "Qwen4-35B-A3B-UD-Q4_K_XL", listOf(opus)))
    }

    @Test
    fun settingsListEveryTool() {
        val listed = ToolList.groups.flatMap { it.second }.map { it.first }
        assertEquals(Tools.all.sorted(), listed.sorted())
    }

    @Test
    fun aChatStaysLocalUntilACloudModelAnswers() {
        val c = Conversation(Task.Chat)
        fun answer(local: Boolean?, error: String? = null) = Msg(Role.Assistant, if (error == null) "hi" else "").also { it.local = local; it.error = error }
        c.messages += Msg(Role.User, "hello")
        assertFalse(c.lastLocal)
        // an older chat: not known, so nothing is said
        c.messages += answer(null)
        assertFalse(c.lastLocal)
        c.messages += answer(true)
        assertTrue(c.lastLocal)
        // a cloud model that couldn't be reached got nothing
        c.messages += answer(false, "Can't reach it")
        assertTrue(c.lastLocal)
        c.messages += answer(false)
        assertFalse(c.lastLocal)
        // the local answer taken back: what's asked again was still said to a local model
        val d = Conversation(Task.Chat)
        val asked = Msg(Role.User, "hello")
        d.messages += asked
        d.messages += answer(true)
        d.rewind(asked)
        assertTrue(d.messages.isEmpty() && d.lastLocal)
    }

    @Test
    fun aChatGoesOnWithItsOwnModelWhateverIsPicked() {
        val web = Server("api", "https://api.example.com/v1")
        val p = Settings(servers = listOf(pc, web), model = "gpt", server = web.baseUrl)
        val qwen = ModelRef(pc.baseUrl, "Qwen4")
        fun on(r: ModelRef?, vararg models: Model) = p.on(r, models.toList()).let { it.server to it.model }
        val picked = web.baseUrl to "gpt"
        assertEquals(pc.baseUrl to "Qwen4", on(qwen, model("Qwen4", pc, "llamatop"), model("gpt", web, "openai")))
        // a new chat has none yet
        assertEquals(picked, on(null))
        // not listed now (the computer is off): still its model; gone from what its server lists, or the server gone: the picked one
        assertEquals(pc.baseUrl to "Qwen4", on(qwen, model("gpt", web, "openai")))
        assertEquals(picked, on(qwen, model("Gemma", pc, "llamatop")))
        assertEquals(picked, on(ModelRef("http://old:1/v1", "Qwen4")))
    }

    @Test
    fun aChatsModelIsKeptWithItAndNotInAnExport() {
        val c = Conversation(Task.Chat).also {
            it.messages += Msg(Role.User, "hi")
            it.model = ModelRef(pc.baseUrl, "Qwen4")
        }
        assertEquals(c.model, History.from(JSONObject(History.json(c).toString()), "x").model)
        assertFalse(Export.json(c).toString().contains("tail1234"))
        c.model = null
        assertNull(History.from(JSONObject(History.json(c).toString()), "x").model)
    }
}
