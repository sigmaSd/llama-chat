package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TitlesTest {
    @Test
    fun leavesTheThinkingOut() {
        assertEquals("Fajr times in Tunis", Titles.of("Fajr times in Tunis."))
        assertEquals("Fajr times", Titles.of("**Title:** Fajr times"))
        assertEquals("Basic arithmetic", Titles.of("Basic arithmetic result: 2+2 equals 4.</think>Basic arithmetic"))
        assertEquals("Basic arithmetic", Titles.of("<think>\nThey add.\n</think>\n\nBasic arithmetic"))
        assertEquals("Basic arithmetic", Titles.of("Basic arithmetic</think>"))
        assertEquals("Basic arithmetic", Titles.of("<think>a</think>Basic arithmetic<think>so"))
        assertEquals(null, Titles.of("<think>They add"))
        assertEquals(null, Titles.of("The user asks for a sum"))
    }

    @Test
    fun mendsTheOnesSavedWithIt() {
        assertEquals("Basic arithmetic result: 2+2 equals 4", Titles.kept("Basic arithmetic result: 2+2 equals 4.</think>Basic arithmet"))
        assertEquals("Tea", Titles.kept("</think>Tea"))
        assertEquals("Tea.", Titles.kept("Tea."))
    }

    @Test
    fun saysWhatToAllow() = assertTrue("10.0.0.2:8080" in LocalNetwork.held("10.0.0.2:8080") && "Nearby devices" in LocalNetwork.held("x"))
}
