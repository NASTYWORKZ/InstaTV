package com.instatv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistTest {
    @Test fun emptyPlaylist() {
        val p = Playlist(emptyList())
        assertNull(p.current)
        assertNull(p.next())
        assertNull(p.prev())
        assertNull(p.current)
    }

    @Test fun stepsAndStopsAtBothEnds() {
        val p = Playlist(listOf("a", "b"))
        assertEquals("a", p.current)
        assertEquals("b", p.next())
        assertNull(p.next())
        assertEquals("b", p.current)
        assertEquals("a", p.prev())
        assertNull(p.prev())
        assertEquals("a", p.current)
    }

    @Test fun outOfRangeStartIsClamped() {
        assertEquals("b", Playlist(listOf("a", "b"), start = 7).current)
        assertEquals("a", Playlist(listOf("a", "b"), start = -3).current)
    }
}
