package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The gallery's list, as the model looks through it. */
class GalleryTest {
    private val json = """[
        {"slug":"card-vault","name":"Card Vault","description":"Keeps bank cards","category":"Tools","author":"a","version":1,"uses":["your model"],"sites":[]},
        {"slug":"pop-games","name":"Pop Games","description":"Nine simple\n  games for toddlers","category":"Learning","author":"b","version":3},
        {"slug":"../evil","name":"Evil"}, 5, {"name":"none"}
    ]"""

    @Test
    fun readsTheListWithoutWhatIsWrongInIt() {
        val all = shownIn(json)
        assertEquals(listOf("card-vault", "pop-games"), all.map { it.slug })
        assertEquals("Nine simple games for toddlers", all[1].description)
        assertEquals(listOf("your model"), all[0].uses)
    }

    @Test
    fun findsByWords() {
        val all = shownIn(json)
        assertEquals(listOf("pop-games"), matching(all, "a game for toddlers, please").map { it.slug })
        assertEquals(2, matching(all, "").size)
        assertEquals(0, matching(all, "weather").size)
        assertEquals(listOf("pop-games", "card-vault"), matching(all, "games learning card").map { it.slug })
    }

    @Test
    fun knowsWhichOneIsMeant() {
        val all = shownIn(json)
        for (said in listOf("pop-games", "Pop Games", "pop games", "${Gallery.SITE}a/pop-games/", "llamachat://gallery/pop-games")) assertEquals(said, "pop-games", meant(all, said)?.slug)
        assertNull(meant(all, "chess"))
        assertNull(meant(all, ""))
    }
}
