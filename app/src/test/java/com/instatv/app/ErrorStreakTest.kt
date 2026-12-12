package com.instatv.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorStreakTest {
    @Test fun threeInARowOnTheEndlessFeedDropsOnTheThird() {
        val s = ErrorStreak()
        assertFalse(s.failed(endless = true))
        assertFalse(s.failed(endless = true))
        assertTrue(s.failed(endless = true))
    }

    @Test fun playedBreaksTheStreak() {
        val s = ErrorStreak()
        assertFalse(s.failed(endless = true))
        assertFalse(s.failed(endless = true))
        s.played()
        assertFalse(s.failed(endless = true))
        assertFalse(s.failed(endless = true))
        assertTrue(s.failed(endless = true))
    }

    @Test fun threeInARowOnAFiniteListNeverDrops() {
        val s = ErrorStreak()
        repeat(9) { assertFalse(s.failed(endless = false)) }
    }

    @Test fun afterTheLimitTheCountStartsAgain() {
        val s = ErrorStreak()
        repeat(2) { s.failed(endless = true) }
        assertTrue(s.failed(endless = true))
        assertFalse(s.failed(endless = true))
        assertFalse(s.failed(endless = true))
        assertTrue(s.failed(endless = true))
    }
}
