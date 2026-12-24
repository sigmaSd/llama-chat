package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words of a phrase as it's spoken: which are sure, from readings of it as it grows (Cohere Transcribe nano's). */
class LiveWordsTest {
    @Test fun `words two readings agree on are sure, the last one never`() {
        val w = LiveWords()
        assertEquals("" to "Can you curse", w.read("Can you curse?"))
        assertEquals("Can you" to "search for the cheapest", w.read("Can you search for the cheapest?"))
        assertEquals("Can you search for the cheapest" to "flight to Rome next week", w.read("Can you search for the cheapest flight to Rome next week?"))
        assertEquals("Can you search for the cheapest flight to Rome next" to "weekend", w.read("Can you search for the cheapest flight to Rome next weekend?"))
        assertEquals("Can you search for the cheapest flight to Rome next" to "weekend", w.read("Can you search for the cheapest flight to Rome next weekend?"))
    }

    @Test fun `each phrase starts anew, and an empty reading is nothing`() {
        val w = LiveWords()
        w.read("One two three.")
        w.next()
        assertEquals("" to "One two", w.read("One two"))
        assertEquals("" to "", w.read(" . "))
        assertEquals("" to "ذكرني غدا", w.read("ذكرني غدا؟"))
    }

    @Test fun `one slow reading may be the model loading, two are a slow server`() {
        val w = LiveWords()
        assertFalse(w.slow())
        assertTrue(w.slow())
    }
}
