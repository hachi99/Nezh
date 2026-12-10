package com.nezhlabs.nezh.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerTest {

    @Test
    fun aDurationBecomesADeadlineFromNow() {
        assertEquals(SleepTimer.At(1_000 + 15 * 60_000L), SleepTimerChoice.After(15 * 60_000L).startAt(now = 1_000))
        assertEquals(SleepTimer.EndOfSong, SleepTimerChoice.EndOfSong.startAt(now = 1_000))
    }

    @Test
    fun aTimerIsDueOnceItsDeadlineIsReached() {
        val timer = SleepTimer.At(deadline = 10_000)
        assertFalse(timer.isDue(now = 9_999))
        assertTrue(timer.isDue(now = 10_000))
        assertTrue("also long after, e.g. after the device slept", timer.isDue(now = 99_000))
    }

    @Test
    fun theRemainingTimeNeverGoesBelowZero() {
        val timer = SleepTimer.At(deadline = 10_000)
        assertEquals(4_000, timer.remainingMs(now = 6_000))
        assertEquals(0, timer.remainingMs(now = 12_000))
    }

    @Test
    fun theRemainingTimeShowsAsMinutesAndSecondsRoundedUp() {
        assertEquals("15:00", remainingText(15 * 60_000L))
        assertEquals("14:59", remainingText(14 * 60_000L + 59_000))
        assertEquals("never 14:60", "15:00", remainingText(14 * 60_000L + 59_500))
        assertEquals("a part of a second counts as one", "0:01", remainingText(1))
        assertEquals("0:00", remainingText(0))
        assertEquals("60:00", remainingText(60 * 60_000L))
        assertEquals("1:05", remainingText(64_200))
    }

    @Test
    fun theRequestedTimerTravelsAsABundleOfPlainValues() {
        assertEquals(SleepTimerChoice.After(90_000), SleepTimerChoice.read(duration = 90_000, endOfSong = false))
        assertEquals(SleepTimerChoice.EndOfSong, SleepTimerChoice.read(duration = null, endOfSong = true))
        assertNull("neither: switch it off", SleepTimerChoice.read(duration = null, endOfSong = false))
        assertNull("a duration that is not positive is no timer", SleepTimerChoice.read(duration = 0, endOfSong = false))
    }
}
