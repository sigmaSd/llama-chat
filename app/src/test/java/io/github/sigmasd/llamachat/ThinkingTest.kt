package io.github.sigmasd.llamachat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Thinking chip offers only what the model really does, and a request sends only what the model reads. */
class ThinkingTest {
    private val qwen4 = Model("qwen4", efforts = listOf("off", "low", "high", "xhigh"), thinkingSwitch = true)
    private val qwen3 = Model("qwen3", thinkingSwitch = true)
    private val sonnet = Model("claude/sonnet", efforts = listOf("low", "medium", "high", "max"), agent = "claude")
    private val gemma = Model("gemma")

    @Test
    fun onlyWhatTheModelDoesIsOffered() {
        assertEquals(listOf("", "low", "high", "xhigh", "off"), Thinking.choices(qwen4))
        // on or off only
        assertEquals(listOf("", "off"), Thinking.choices(qwen3))
        assertTrue(Thinking.onOff(qwen3))
        // an agent: its levels, no Off (it ignores enable_thinking)
        assertEquals(listOf("", "low", "medium", "high", "max"), Thinking.choices(sonnet))
        assertFalse(Thinking.onOff(sonnet))
        // an off level alone turns thinking off, without the template's switch
        assertEquals(listOf("", "low", "high", "off"), Thinking.choices(Model("inkling", efforts = listOf("none", "low", "high"))))
        // nothing to choose
        assertEquals(emptyList<String>(), Thinking.choices(gemma))
    }

    @Test
    fun whatARequestSendsForEachChoice() {
        assertEquals(Thinking.Request(false, "off"), Thinking.request(qwen4, "off"))
        assertEquals(Thinking.Request(true, "high"), Thinking.request(qwen4, "high"))
        assertEquals(Thinking.Request(true), Thinking.request(qwen4, ""))
        assertEquals(Thinking.Request(false, "none"), Thinking.request(Model("inkling", efforts = listOf("none", "low")), "off"))
        assertEquals(Thinking.Request(false), Thinking.request(qwen3, "off"))
        assertEquals(Thinking.Request(effort = "high"), Thinking.request(sonnet, "high"))
        // Off isn't offered to an agent: nothing pretends to turn it off
        assertEquals(Thinking.Request(), Thinking.request(sonnet, "off"))
        assertEquals(Thinking.Request(), Thinking.request(gemma, ""))
    }

    @Test
    fun theChoiceRememberedElseTheOldSwitchsElseDefault() {
        assertEquals("high", Thinking.choiceFor(qwen4, "high", null))
        // a level the model no longer offers: Default
        assertEquals("", Thinking.choiceFor(qwen4, "medium", null))
        // the switch was off for it: Off where Off exists, else Default
        assertEquals("off", Thinking.choiceFor(qwen3, null, emptySet()))
        assertEquals("", Thinking.choiceFor(sonnet, null, emptySet()))
        // it was on: Default
        assertEquals("", Thinking.choiceFor(qwen3, null, setOf("qwen3")))
        // picked since (even Default): the switch no longer counts
        assertEquals("", Thinking.choiceFor(qwen3, "", emptySet()))
        // a new install: Default
        assertEquals("", Thinking.choiceFor(qwen3, null, null))
        // "none" picked is Off
        assertEquals("off", Thinking.choiceFor(Model("inkling", efforts = listOf("none", "low")), "none", null))
    }

    @Test
    fun theOldSwitchIsReadAndTheChoicesKept() {
        // an install from before: its switch, nothing picked
        val old = settingsFrom(JSONObject("""{"model":"qwen3","thinking":["qwen4"]}"""))
        assertEquals(setOf("qwen4"), old.thinking)
        assertEquals(emptyMap<String, String>(), old.efforts)
        // a new one never had the switch
        assertEquals(null, settingsFrom(JSONObject("{}")).thinking)
        assertFalse(Settings().toJson().has("thinking"))
        val s = Settings(efforts = mapOf("qwen4" to "high", "qwen3" to ""), thinking = setOf("a"))
        assertEquals(s, settingsFrom(JSONObject(s.toJson().toString())))
    }

    @Test
    fun aServersListGivesEffortsAndTheSwitch() {
        val server = Server("pc", "http://pc:9931/v1")
        val list = Gateway.modelsFrom(
            JSONObject(
                """{"data":[
                {"id":"Qwen4","owned_by":"llamatop","meta":{"ready":false,"n_ctx":8192,"efforts":["xhigh","off","low","default","high"],"enable_thinking":true}},
                {"id":"claude","owned_by":"acp-chat","meta":{"agent":"claude","model":"opus","title":"Opus 5.5","description":"Best for everyday tasks"}},
                {"id":"plain"}
                ]}""",
            ),
            server,
        )
        val q = list[0]
        assertEquals(listOf("low", "high", "xhigh", "off"), q.efforts)
        assertTrue(q.thinkingSwitch)
        assertFalse(q.ready)
        assertEquals(8192, q.context)
        assertEquals("llamatop", q.owner)
        val c = list[1]
        assertEquals(listOf("claude", "opus", "Opus 5.5", "Best for everyday tasks"), listOf(c.agent, c.opens, c.title, c.description))
        assertFalse(c.thinkingSwitch)
        assertEquals(Model("plain", server = server.baseUrl, where = "pc"), list[2])
    }

    @Test
    fun aRequestCarriesTheSwitchAndTheEffort() {
        val body = JSONObject()
        Gateway.thinkingFields(body, Thinking.Request(false, "off"), "http://a/v1")
        val kwargs = body.getJSONObject("chat_template_kwargs")
        assertEquals(false, kwargs.getBoolean("enable_thinking"))
        assertEquals("off", kwargs.getString("reasoning_effort"))
        assertEquals("off", body.getString("reasoning_effort"))
        // an agent's level: the effort, no enable_thinking
        val agent = JSONObject()
        Gateway.thinkingFields(agent, Thinking.Request(effort = "high"), "http://a/v1")
        assertFalse(agent.getJSONObject("chat_template_kwargs").has("enable_thinking"))
        assertEquals("high", agent.getString("reasoning_effort"))
        // nothing to say: nothing sent
        val none = JSONObject()
        Gateway.thinkingFields(none, Thinking.Request(), "http://a/v1")
        assertEquals(0, none.length())
    }

    @Test
    fun aTemplatesEfforts() {
        val t = "{%- if reasoning_effort not in ('xhigh', 'high', 'low', 'off') %}{%- if enable_thinking %}"
        assertEquals(listOf("low", "high", "xhigh", "off"), Thinking.sorted(Thinking.templateEfforts(t)))
        // Muse Glimmer: the keys of a map
        val muse = "{%- set reasoning_effort_map = {'low': 8, 'medium': 32, 'high': 256, 'xhigh': 512} -%}" +
            "{%- if not (reasoning_effort is string and reasoning_effort in reasoning_effort_map) -%}{%- endif -%}"
        assertEquals(listOf("low", "medium", "high", "xhigh"), Thinking.sorted(Thinking.templateEfforts(muse)))
    }

    @Test
    fun effortsByName() {
        assertEquals(listOf("Default", "On", "Off", "Low", "Extra high", "Persistent"), listOf(Thinking.name(""), Thinking.name("", onOff = true), Thinking.name("off"), Thinking.name("low"), Thinking.name("xhigh"), Thinking.name("persistent")))
    }
}
