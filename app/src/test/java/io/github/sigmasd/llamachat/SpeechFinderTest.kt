package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Speech told from the room by loudness, 50 frames a second: whenever it starts, and however loud the room is. */
class SpeechFinderTest {
    private fun room(seconds: Double, level: Double = 60.0) = List((seconds * 50).toInt()) { level * (if (it % 3 == 0) 1.2 else 0.9) }

    /** Syllables of 160 ms with 60 ms between them that fall towards the room. */
    private fun speech(seconds: Double, level: Double = 2500.0) = List((seconds * 50).toInt()) { if (it % 11 < 8) level else level / 12 }

    private fun heard(frames: List<Double>) = SpeechFinder().let { f ->
        var speaking = false
        frames.map { level -> f.add(level, speaking).also { if (it) speaking = true } }
    }

    private fun said(frames: List<Double>, from: Int = 0, unsure: Boolean = false) =
        SpeechFinder().apply { frames.forEach(::add) }.saidSince(from, unsure)

    @Test fun `speaking as soon as the mic is tapped is speech`() {
        for (wait in listOf(0.0, 0.1, 0.2, 0.25, 0.5)) {
            val h = heard(room(wait) + speech(2.0))
            assertTrue("after $wait s", h.take(((wait + 0.6) * 50).toInt()).any { it })
        }
    }

    @Test fun `a word of a third of a second at once is speech looking back`() {
        assertTrue(said(speech(0.34) + room(0.24)))
    }

    @Test fun `a finger on the phone is not speech, and does not hide what follows`() {
        val tap = listOf(6000.0, 6000.0)
        assertFalse(heard(room(0.1) + tap + room(2.0)).any { it })
        assertFalse(said(room(0.1) + tap + room(2.0)))
        assertTrue(heard(room(0.1) + tap + room(0.4) + speech(1.0)).any { it })
    }

    @Test fun `a quiet room is not speech, nor a fan`() {
        for (level in listOf(0.0, 60.0, 200.0, 900.0)) {
            assertFalse("$level", heard(room(8.0, level)).any { it })
            assertFalse("$level", said(room(8.0, level)))
        }
    }

    @Test fun `zeros as the mic starts are not the room`() {
        assertFalse(heard(List(10) { 0.0 } + room(4.0, 400.0)).any { it })
    }

    @Test fun `long speech goes on being heard, with no second of quiet in it`() {
        val h = heard(speech(30.0))
        var quiet = 0
        var most = 0
        h.drop(50).forEach { quiet = if (it) 0 else quiet + 1; most = maxOf(most, quiet) }
        assertTrue("$most frames", most < 24)
    }

    @Test fun `a voice that drops is not a pause, a room is`() {
        val before = room(0.5) + speech(2.0)
        assertTrue(heard(before + speech(1.0, 220.0)).drop(before.size + 10).count { it } > 20)
        assertFalse(heard(before + room(1.5)).drop(before.size + 5).any { it })
    }

    @Test fun `softer last words count, the quiet after a phrase does not`() {
        val before = room(0.5) + speech(3.0) + room(0.5)
        assertTrue(said(before + speech(0.6, 220.0), before.size))
        assertFalse(said(before + room(1.0), before.size))
    }

    @Test fun `in a room too loud to tell, a tap on stop sends it`() {
        assertFalse(said(room(2.0, 900.0)))
        assertTrue(said(room(2.0, 900.0), unsure = true))
        assertEquals(false, said(room(2.0), unsure = true))
    }
}
