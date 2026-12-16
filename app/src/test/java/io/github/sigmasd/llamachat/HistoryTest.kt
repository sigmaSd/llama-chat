package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The drawer's order, shared with the desktop app: pinned first, then the rest, each as the user arranged it. */
class HistoryTest {
    private fun chat(id: String, pinned: Boolean = false) = ChatInfo(id, id.uppercase(), 1, pinned)
    private fun order(list: List<ChatInfo>) = list.map { (if (it.pinned) "*" else "") + it.id }

    @Test
    fun aNewChatGoesOnTopOfTheUnpinnedOnesAndWritingInOneDoesntMoveIt() {
        var list = listOf<ChatInfo>()
        for (id in listOf("a", "b", "c")) list = ChatOrder.placed(list, chat(id))
        assertEquals(listOf("c", "b", "a"), order(list))
        list = ChatOrder.moved(list, "a", true, null)
        list = ChatOrder.placed(list, chat("d"))
        assertEquals(listOf("*a", "d", "c", "b"), order(list))
        // saved again (a new message, a new title): in its place, still pinned
        list = ChatOrder.placed(list, ChatInfo("b", "Named", 5))
        list = ChatOrder.placed(list, ChatInfo("a", "Mine", 6))
        assertEquals(listOf("*a", "d", "c", "b"), order(list))
        assertEquals("Named", list[3].title)
    }

    @Test
    fun movingReordersWithinAGroupPinsAndUnpins() {
        var list = listOf("d", "c", "b", "a").map { chat(it) }
        list = ChatOrder.moved(list, "a", false, "c") // dragged above c
        assertEquals(listOf("d", "a", "c", "b"), order(list))
        list = ChatOrder.moved(list, "b", true, null) // Pin: the end of Pinned
        list = ChatOrder.moved(list, "c", true, "b") // dragged above b in Pinned
        assertEquals(listOf("*c", "*b", "d", "a"), order(list))
        list = ChatOrder.moved(list, "c", false, "d") // Unpin: the top of the rest
        assertEquals(listOf("*b", "c", "d", "a"), order(list))
        list = ChatOrder.moved(list, "d", false, null) // the end of the list
        assertEquals(listOf("*b", "c", "a", "d"), order(list))
        // a "before" in the other group: the end of the group asked for
        list = ChatOrder.moved(list, "a", true, "d")
        assertEquals(listOf("*b", "*a", "c", "d"), order(list))
        // unknown, or before itself: nothing moves
        assertEquals(list, ChatOrder.moved(list, "x", false, null))
        assertEquals(list, ChatOrder.moved(list, "c", false, "c"))
    }

    @Test
    fun theIndexGoesAndComesBackAndAnOldOneIsReadAsItIs() {
        val list = listOf(chat("b", true), chat("a"))
        assertEquals(list, ChatOrder.indexFrom(ChatOrder.indexJson(list)))
        // written before pins (Android) or by hand: pinned first, the order kept otherwise; no id: left out
        val old = ChatOrder.indexFrom("""[{"id":"x","title":"X","updated":2},{"id":"y","title":"Y","updated":1,"pinned":true},{"title":"no id"},{"id":"z","title":"Z","updated":3}]""")
        assertEquals(listOf("*y", "x", "z"), order(old))
        assertEquals(ChatInfo("x", "X", 2, false), old[1])
    }

    @Test
    fun whereADraggedChatLands() {
        val list = listOf(chat("p1", true), chat("p2", true), chat("a"), chat("b"), chat("c"))
        // over a chat: before it going up, after it going down
        assertEquals(false to "a", ChatOrder.dropAt(list, "c", "a", down = false))
        assertEquals(false to "c", ChatOrder.dropAt(list, "a", "b", down = true))
        assertEquals(false to null, ChatOrder.dropAt(list, "a", "c", down = true))
        // into Pinned: over a pinned chat, or its heading (the top)
        assertEquals(true to "p2", ChatOrder.dropAt(list, "b", "p2", down = false))
        assertEquals(true to "p1", ChatOrder.dropAt(list, "b", ChatOrder.PINNED, down = false))
        // the Recents heading: from below, the end of Pinned; from above, the top of the rest
        assertEquals(true to null, ChatOrder.dropAt(list, "b", ChatOrder.RECENTS, down = false))
        assertEquals(false to "a", ChatOrder.dropAt(list, "p1", ChatOrder.RECENTS, down = true))
        // out of Pinned, down onto a chat of the rest: after it
        assertEquals(false to "b", ChatOrder.dropAt(list, "p1", "a", down = true))
        // none pinned yet: the drop zone pins it
        assertEquals(true to null, ChatOrder.dropAt(listOf(chat("a"), chat("b")), "b", ChatOrder.PINNED, down = false))
        assertNull(ChatOrder.dropAt(list, "a", "a", down = true))
        assertNull(ChatOrder.dropAt(list, "gone", "a", down = true))
    }
}
