package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The model list's sections and names, as the desktop app's picker has them. */
class PickerTest {
    private val agents = "http://laptop:9932/v1"
    private fun llamatop(id: String, ready: Boolean = true) = Model(id, ready, server = "http://pc:9931/v1", where = "pc", owner = "llamatop")
    private fun agent(id: String, title: String = "", description: String = "", opens: String = "") =
        Model(id, server = agents, where = "laptop", owner = "acp-chat", agent = id.substringBefore('/'), title = title, description = description, opens = opens)

    // Claude as the gateway lists it: its own entry, its "default", aliases, and the full ids behind them
    private val claude = listOf(
        agent("claude"),
        agent("claude/default", description = "Use the default model (currently Sonnet 5) · Best for everyday tasks"),
        agent("claude/opus"),
        agent("claude/sonnet"),
        agent("claude/haiku"),
        agent("claude/claude-opus-4-8"),
        agent("claude/claude-haiku-4-5-20251001"),
    )
    private val opencode = listOf("cerebras", "deepseek", "github-copilot").flatMap { p -> (1..3).map { agent("opencode/$p/model-$it") } }
    private val models = listOf(llamatop("Qwen4-35B-A3B"), llamatop("gemma-4", false)) + claude +
        listOf(agent("codex", opens = "gpt-6.3-astra"), agent("codex/gpt-6.3-astra", title = "GPT-6.3 Astra"), agent("opencode")) + opencode

    private fun names(s: Picker.Section) = s.rows.map { it.name }

    @Test
    fun aSectionPerServerAndPerAgent() {
        assertEquals(
            listOf("llamatop" to "pc", "Claude" to "laptop", "Codex" to "laptop", "opencode" to "laptop"),
            Picker.sections(models).map { it.title to it.note },
        )
    }

    @Test
    fun anAgentsDefaultIsOneRowSayingWhatItResolvesTo() {
        val (_, c, x, o) = Picker.sections(models)
        assertEquals(listOf("Your default · Sonnet 5", "Opus", "Sonnet", "Haiku"), names(c))
        assertEquals(listOf("Your default · GPT-6.3 Astra", "GPT-6.3 Astra"), names(x))
        // nothing known: no guess
        assertEquals(listOf("Your default"), names(o))
    }

    @Test
    fun theGatewaysNamesAsTheAgentsGiveThem() {
        val today = listOf(
            agent("claude", title = "Opus 5.5", description = "Best for everyday, complex tasks", opens = "opus"),
            agent("claude/default", title = "Default (recommended)", description = "Opus 5.5"),
            agent("claude/opus", title = "Opus"),
            agent("claude/claude-opus-4-8", title = "Opus 4.8"),
            agent("codex", title = "6.2 Sol", opens = "gpt-6.2-sol"),
            agent("codex/gpt-6.2-sol", title = "6.2 Sol"),
            agent("opencode", title = "deepseek/DeepSeek V4 Pro", opens = "deepseek/deepseek-v4-pro"),
            agent("opencode/deepseek/deepseek-v4-pro", title = "deepseek/DeepSeek V4 Pro"),
        )
        val (c, x, o) = Picker.sections(today)
        assertEquals(listOf("Your default · Opus 5.5", "Opus"), names(c))
        // the description under the name
        assertEquals("Best for everyday, complex tasks", c.rows[0].description)
        assertEquals(listOf(Picker.VERSIONS to listOf("Opus 4.8")), c.folders.map { f -> f.title to f.rows.map { it.name } })
        assertEquals(listOf("Your default · 6.2 Sol", "6.2 Sol"), names(x))
        assertEquals(listOf("Your default · DeepSeek V4 Pro"), names(o))
        assertEquals(listOf("DeepSeek V4 Pro"), o.folders[0].rows.map { it.name })
        assertEquals("Opus 5.5" to "Claude", Picker.label(today[0], today))
        // without the gateway's word, Claude's "default" says which model it is
        val older = listOf(agent("claude"), agent("claude/default", description = "Opus 5.5"))
        assertEquals(listOf("Your default · Opus 5.5"), names(Picker.sections(older)[0]))
    }

    @Test
    fun fullIdsGoInOtherVersionsAfterTheProviders() {
        val (_, c, _, o) = Picker.sections(models)
        assertEquals(listOf(Picker.VERSIONS to listOf("claude-opus-4-8", "claude-haiku-4-5-20251001")), c.folders.map { f -> f.title to f.rows.map { it.name } })
        assertEquals(listOf("cerebras" to 3, "deepseek" to 3, "github-copilot" to 3), o.folders.map { it.title to it.rows.size })
        assertEquals("model-1", o.folders[1].rows[0].name)
    }

    @Test
    fun onlyLlamatopsRunningModelsSayLoaded() {
        val (l, c) = Picker.sections(models)
        assertEquals(listOf(true, false), l.rows.map { it.loaded })
        assertFalse(c.rows.any { it.loaded })
        assertFalse(Picker.sections(listOf(llamatop("a"), llamatop("b")))[0].rows.any { it.loaded })
    }

    @Test
    fun aServersFewModelsWithProvidersStayAListManyGoInFolders() {
        fun server(id: String) = Model(id, server = "https://openrouter.ai/api/v1", where = "openrouter")
        assertEquals(listOf("openai/gpt-5", "openai/gpt-5-mini"), names(Picker.sections(listOf(server("openai/gpt-5"), server("openai/gpt-5-mini")))[0]))
        val many = (0 until 20).map { server("${if (it % 2 == 1) "openai" else "google"}/m$it") }
        assertEquals(listOf("google", "openai"), Picker.sections(many)[0].folders.map { it.title })
    }

    @Test
    fun theChipShowsTheModelsNameAndWhereItComesFrom() {
        assertEquals("Sonnet" to "Claude", Picker.label(agent("claude/sonnet"), models))
        assertEquals("Sonnet 5" to "Claude", Picker.label(agent("claude"), models))
        assertEquals("opencode's default" to "opencode", Picker.label(agent("opencode"), models))
        assertEquals("deepseek/chat" to "opencode", Picker.label(agent("opencode/deepseek/chat"), models))
    }
}
