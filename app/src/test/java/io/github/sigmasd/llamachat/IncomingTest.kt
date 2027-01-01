package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Test

/** Where something shared can go, and what a message says came with it. */
class IncomingTest {
    private val chats = listOf(ChatInfo("p", "Pinned", 10, pinned = true), ChatInfo("a", "A", 30), ChatInfo("b", "B", 50), ChatInfo("c", "C", 20))

    private fun ids(current: String?, of: List<ChatInfo> = chats) = shareTargets(current, of).let { (first, others) -> first?.id to others.map { it.id } }

    @Test
    fun theOpenChatComesFirst() = assertEquals("c" to listOf("p", "a", "b"), ids("c"))

    @Test
    fun elseTheOneWrittenInLast() = assertEquals("b" to listOf("p", "a", "c"), ids(null))

    @Test
    fun noneYet() {
        assertEquals(null to emptyList<String>(), ids(null, emptyList()))
        // one not in the list yet is the open chat all the same: the others are all there
        assertEquals(null to listOf("p", "a", "b", "c"), ids("new"))
    }

    private fun clips(title: String? = null, page: String? = null, url: String? = null, text: String? = null, vararg files: String) = Incoming.clips(title, page, url, text, files.toList())

    @Test
    fun saysWhatCame() {
        assertEquals(listOf("📎 A page (https://a.b)"), clips(page = "A page", url = "https://a.b", text = "https://a.b"))
        assertEquals(listOf("📎 https://a.b"), clips(url = "https://a.b", text = "https://a.b"))
        assertEquals(listOf("📎 “two lines”"), clips(text = "two\n lines "))
        assertEquals(listOf("📎 “${"x".repeat(80)}…”"), clips(text = "x".repeat(300)))
        assertEquals(listOf("📎 A note", "📎 a.txt", "📎 b.pdf"), clips(title = "A note", text = "some words", files = arrayOf("a.txt", "b.pdf")))
        assertEquals(emptyList<String>(), clips(text = " "))
    }
}
