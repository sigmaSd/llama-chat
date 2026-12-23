package io.github.sigmasd.llamachat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Models by the names people say, and efforts by theirs. */
class NamedTest {
    private val pc = "http://pc:9931/v1"
    private val acp = "http://pc:9932/v1"
    private fun home(id: String, ready: Boolean = false) = Model(id, ready, server = pc, where = "pc", owner = "llamatop")
    private fun agent(id: String, title: String = "", opens: String = "") = Model(id, server = acp, where = "pc", owner = "acp-chat", agent = id.substringBefore('/'), title = title, opens = opens, efforts = listOf("low", "medium", "high", "max"))
    private val models = listOf(
        home("Qwen4-35B-A3B-UD-Q4_K_XL", true), home("Qwen3.5-4B"), home("gemma-4-26B"), home("gemma-4-E4B"),
        agent("claude", opens = "opus"), agent("claude/default"), agent("claude/opus", "Opus 5.5"), agent("claude/sonnet", "Sonnet 5"), agent("claude/claude-opus-4-8"),
        agent("codex"), agent("codex/gpt-6.3-astra", "GPT-6.3 Astra"), agent("opencode"), agent("opencode/anthropic/claude-opus-4-8"), agent("opencode/deepseek/deepseek-v4-pro", "deepseek/DeepSeek V4 Pro"),
    )

    private fun match(said: String, only: Boolean = false, l: List<Model> = models) = Named.match(said, l, only, isLocal = { it.owner == "llamatop" }, at = pc).id
    private fun fails(f: () -> Unit) = assertThrows(IllegalStateException::class.java) { f() }.message!!

    @Test
    fun aNameIsEnough() {
        for (s in listOf("opus", "Opus", "claude/opus", "Claude Opus", "opus (Claude)", "opus 5.5", "Opus 5.5 (Claude)")) assertEquals(s, "claude/opus", match(s))
        assertEquals("claude", match("claude"))
        assertEquals("claude/claude-opus-4-8", match("claude-opus-4-8"))
        assertEquals("claude/claude-opus-4-8", match("opus 4.8"))
        assertEquals("codex/gpt-6.3-astra", match("gpt"))
        assertEquals("codex/gpt-6.3-astra", match("astra"))
        assertEquals("opencode/deepseek/deepseek-v4-pro", match("deepseek"))
        assertEquals("opencode/anthropic/claude-opus-4-8", match("opencode/anthropic/claude-opus-4-8"))
    }

    @Test
    fun theRunningOneOfSeveralElseItAsks() {
        assertEquals("Qwen4-35B-A3B-UD-Q4_K_XL", match("qwen"))
        for (s in listOf("qwen 3.5", "qwen3.5", "qwen 3", "Qwen3.5-4B")) assertEquals(s, "Qwen3.5-4B", match(s)) // not the 35B
        for (s in listOf("qwen 4", "qwen4", "qwen 35b", "Qwen4-35B")) assertEquals(s, "Qwen4-35B-A3B-UD-Q4_K_XL", match(s))
        val said = fails { match("gemma") }
        assertTrue(said, "gemma-4-26B" in said && "gemma-4-E4B" in said && "Qwen" !in said)
        assertEquals("gemma-4-26B", match("gemma 26b"))
    }

    @Test
    fun whatIsntThereIsSaidWithWhatIs() {
        val said = fails { match("mistral") }
        assertTrue(said, "no model here is called “mistral”" in said && "claude/opus" in said && "claude/default" !in said)
        val cloud = fails { match("opus", only = true) }
        assertTrue(cloud, "runs in the cloud" in cloud)
        assertTrue("Qwen3.5-4B" in fails { match("mistral", only = true) }.also { assertTrue("claude" !in it) })
        assertTrue("is the computer on" in fails { match("opus", l = emptyList()) })
    }

    @Test
    fun theSameModelOnTwoServersIsThePickedOnes() {
        val two = listOf(home("Qwen4").copy(server = "http://other/v1", ready = true), home("Qwen4"))
        assertEquals(pc, Named.match("qwen4", two, isLocal = { true }, at = pc).server)
        assertEquals("http://other/v1", Named.match("qwen4", two, isLocal = { true }, at = "").server)
    }

    @Test
    fun effortsAsPeopleSayThem() {
        val sonnet = models.first { it.id == "claude/sonnet" }
        val qwen = Model("q", efforts = listOf("off", "low", "high", "xhigh"), thinkingSwitch = true)
        assertEquals(listOf("high", "max", "medium", "low", ""), listOf("High", "maximum", "med", "lowest", "default").map { Thinking.said(sonnet, it) })
        assertEquals(listOf("xhigh", "xhigh", "off", "off", "xhigh", "high"), listOf("extra high", "max", "none", "off", "x-high", "high effort").map { Thinking.said(qwen, it) })
        assertTrue("low, medium, high, max" in fails { Thinking.said(sonnet, "ultra") })
        assertTrue("it takes" in fails { Thinking.said(sonnet, "off") }) // an agent can't stop thinking: not quietly ignored
        assertTrue("no effort to choose" in fails { Thinking.said(Model("g"), "high") })
    }

    @Test
    fun aBackgroundAgentKeepsItsEffort() {
        val w = Work(1, "c", Work.Kind.Agent, "x", 1, on = ModelRef(acp, "claude/opus"), effort = "high")
        assertEquals("high", Work.from(JSONObject(w.toJson().toString()))!!.effort)
        assertEquals(null, Work.from(JSONObject(Work(1, "c", Work.Kind.Agent, "x", 1).toJson().toString()))!!.effort)
    }

    @Test
    fun onlyAServerThatSaysSoGivesSignsOfLife() {
        val list = Gateway.modelsFrom(JSONObject("""{"data":[{"id":"a","meta":{"heartbeat":5}},{"id":"b","meta":{}},{"id":"c"}]}"""), Server("pc", pc))
        assertEquals(listOf(5.0, 0.0, 0.0), list.map { it.heartbeat })
    }
}
