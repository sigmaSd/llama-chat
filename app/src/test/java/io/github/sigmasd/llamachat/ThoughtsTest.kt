package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the model thought before its tool calls, sent back to it with their results. */
class ThoughtsTest {
    private fun step(id: String, by: String? = "muse") = Msg(Role.Assistant).apply {
        reasoning = "why $id"
        model = by
        toolCalls += ToolCall(id, "calculate", "{}")
    }

    private fun thought(m: Msg, thinker: String? = "muse") = m.toJson(thinker).optString("reasoning_content")

    @Test
    fun aStepGoesBackWithItsThinking() {
        assertEquals("why a", thought(step("a")))
    }

    @Test
    fun notToAnotherModelNorAServerThatRefusedIt() {
        assertEquals("", thought(step("a"), "qwen"))
        assertEquals("", thought(step("a"), null))
        assertEquals("", thought(step("a", by = null), null))
    }

    @Test
    fun anAnswersOwnThinkingStaysHere() {
        assertEquals("", thought(Msg(Role.Assistant, "Done").apply { reasoning = "why"; model = "muse" }))
    }

    @Test
    fun forgottenWithTheResultsClearedToMakeRoom() {
        val steps = listOf("a", "b", "c").map { step(it) }
        val chat = steps.flatMap { listOf(it, Msg(Role.Tool, "r", toolCallId = it.toolCalls[0].id)) }
        val before = Compact.weight(steps[0])
        Compact.forget(chat, 2)
        assertEquals(listOf(true, false, false), steps.map { it.forgot })
        assertEquals("", thought(steps[0]))
        assertEquals("why a", steps[0].reasoning)
        assertTrue(Compact.weight(steps[0]) < before)
        assertFalse(steps[2].forgot)
        Compact.forget(chat, 0)
        assertTrue(steps.all { it.forgot })
    }
}
