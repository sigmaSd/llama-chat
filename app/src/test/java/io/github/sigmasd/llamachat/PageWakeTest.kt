package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** A page that wakes weekly catches up a missed wake on any day of the following week. */
class PageWakeTest {
    private fun ms(t: LocalDateTime) = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    // Sundays (7) at 01:00.
    private val sunday = LocalDateTime.of(2026, 12, 13, 1, 0) // a Sunday
    private fun page(lastRun: LocalDateTime) = Schedule("page-x", "", 1, 0, setOf(7), lastRun = ms(lastRun), artifact = "x")

    @Test
    fun aMissedSundayRunsLaterInTheWeek() {
        val ranTheSundayBefore = page(sunday.minusDays(7))
        assertTrue(ranTheSundayBefore.missed(sunday.plusDays(3)))
        assertTrue(ranTheSundayBefore.missed(sunday.plusMinutes(1)))
    }

    @Test
    fun aWakeThatRanIsntMissed() {
        val ran = page(sunday.plusSeconds(5))
        assertFalse(ran.missed(sunday.plusDays(3)))
        assertFalse(ran.missed(sunday.plusDays(6)))
    }

    @Test
    fun beforeItsTimeNothingIsMissed() {
        // Saturday night, the last run the Sunday before: that one counts until Sunday 01:00.
        assertFalse(page(sunday.minusDays(7).plusSeconds(5)).missed(sunday.minusHours(2)))
    }

    @Test
    fun aDailyPageCatchesUpTheSameDay() {
        val daily = Schedule("page-y", "", 1, 0, lastRun = ms(sunday.minusDays(1)), artifact = "y")
        assertTrue(daily.missed(sunday.plusHours(8)))
        assertFalse(daily.copy(lastRun = ms(sunday.plusMinutes(1))).missed(sunday.plusHours(8)))
    }

    @Test
    fun theNextWakeIsTheComingSunday() {
        assertEquals(sunday.plusDays(7), page(sunday).next(sunday.plusMinutes(1)))
    }
}
