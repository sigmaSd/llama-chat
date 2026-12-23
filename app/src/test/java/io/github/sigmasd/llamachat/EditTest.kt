package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One of the user's messages, changed and sent again: the model reads what it says now. */
class EditTest {
    private val c = Conversation(Task.Chat)
    private val date = "[Wed 23 Dec 2026, 22:06]\n"

    private fun edit(sent: String, shown: String?, to: String, skill: String? = null) = c.replacing(Msg(Role.User, date + sent, shown = shown), to, emptyList(), skill)

    @Test
    fun whatTheAppSentAlongStays() {
        assertEquals("new", edit("old", "old", "new").content)
        val page = edit("<page>\nold news\n</page>\n\nold", "old", "new")
        assertEquals("<page>\nold news\n</page>\n\nnew", page.content)
        assertEquals("new", page.shown)
    }

    @Test
    fun aMessageShownInOtherWordsCarriesTheChange() {
        val sent = "Publish my artifact “Recharge” (id abc) in the gallery."
        val shown = "Publish “Recharge” in the gallery"
        assertEquals(sent, edit(sent, shown, shown).content)
        val m = edit(sent, shown, "$shown, in French")
        assertTrue(m.content, m.content.startsWith(sent) && m.content.endsWith("]\n$shown, in French"))
        assertEquals("$shown, in French", m.shown)
        // changed once more: only the newest words are there
        val again = edit(m.content, m.shown, "Never mind")
        assertTrue(again.content, again.content.startsWith(sent) && again.content.endsWith("]\nNever mind"))
        assertFalse(again.content, "French" in again.content)
    }

    @Test
    fun aSkillIsRunAsTypedNow() {
        val ran = Skills.RUNS + "news” (skills/news/SKILL.md). Follow it now.]\nRead the news."
        val other = "$ran\n\n[What they added:] sport"
        assertEquals(other, edit(ran, "/news", "/news sport", skill = other).content)
        // sent again as it was, the skill gone since: what it was then
        assertEquals(ran, edit(ran, "/news", "/news").content)
        val plain = edit(ran, "/news", "Hello")
        assertEquals("Hello", plain.content)
        assertNull(plain.shown)
    }
}
