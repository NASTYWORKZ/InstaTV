package com.instatv.app

import org.junit.Assert.*
import org.junit.Test

class ViewingTest {
    @Test fun profileGridAcceptsOnlyValidReelPathsForThisCreator() {
        assertEquals("1", ProfileGrid.mediaId("/nasa/reel/AAAAB/", "NASA"))
        assertEquals("64", ProfileGrid.mediaId("/reel/AAABA/", "nasa"))
        assertNull(ProfileGrid.mediaId("/nasa2/reel/AAAAB/", "nasa"))
        assertNull(ProfileGrid.mediaId("/p/AAAAA/", "nasa"))
        assertNull(ProfileGrid.mediaId("https://example.com/p/AAAAB/", "nasa"))
    }

    @Test fun resumedFeedStartsAtPageOneWithoutRepeatingTheSameReel() {
        val q = FeedQueue<String>({ it })
        q.seed("first")
        assertTrue(q.needsMore(0))
        assertNull(q.begin(0))
        assertEquals(1, q.append(Page(listOf("first", "second"), "next", true)))
        assertEquals("second", q.next())
        assertEquals("first", q.prev())
    }

    @Test fun historyMovesToFrontAndSurvivesRelaunch() {
        var cache = ""
        val history = WatchHistory(null) { cache = it }
        val first = Watched("12", "name", "caption", 7999)
        history.record(first)
        history.record(first.copy(pk = "45"))
        history.record(first.copy(position = 8001))
        val restored = WatchHistory(cache) {}
        assertEquals(listOf("12", "45"), restored.items.map { it.pk })
        assertEquals(8001L, restored.items.first().position)
        history.clear()
        assertTrue(WatchHistory(cache) {}.items.isEmpty())
    }

    @Test fun historyIsBoundedAndRejectsInvalidIds() {
        val h = WatchHistory("bad") {}
        repeat(100) { h.record(Watched(it.toString(), "u", "c".repeat(300), -99)) }
        h.record(Watched("no", "", "", 0))
        assertEquals(WatchHistory.LIMIT, h.items.size)
        assertEquals("99", h.items.first().pk)
        assertEquals(90, h.items.last().caption.length)
        assertEquals(0L, h.items.last().position)
    }

    @Test fun replayRestartsCompletedReels() {
        val entry = Watched("1", "user", "text", 5000)
        assertEquals(0L, entry.startAt(5555))
        assertEquals(5000L, entry.startAt(10000))
        assertEquals(0L, entry.startAt(3000))
        assertEquals(5000L, entry.startAt(0))
    }

    @Test fun updateVersionOrderingIsNumericAndStable() {
        assertTrue(ReleaseCheck.isNewer("v1.10.0", "1.2.0"))
        assertTrue(ReleaseCheck.isNewer("2.0.0", "1.10.0"))
        assertTrue(ReleaseCheck.isNewer("v1.2.1", "1.2.0"))
        listOf("v1.2.0", "1.2.0-beta", "v1.1.9", "1.2", "3.2.9.0", "v9999999999999.0.0")
            .forEach { assertFalse(ReleaseCheck.isNewer(it, "1.2.0")) }
    }

    @Test fun glowControlsAffectBothSides() {
        val glow = AmbientGlow()
        glow.setTargets(IntArray(64) { -1 }, 8, 8)
        glow.responseMs = 700.0
        glow.step(100)
        val slow = glow.zoneColor(true, 0)
        val fast = AmbientGlow().apply {
            responseMs = 120.0
            setTargets(IntArray(64) { -1 }, 8, 8)
            step(100)
        }
        assertTrue(fast.zoneColor(true, 0) > slow)
        val pixels = IntArray(AmbientGlow.OUT_W * AmbientGlow.OUT_H)
        glow.intensity = .2f
        glow.render(pixels, true)
        val edge = pixels.first()
        glow.intensity = .95f
        glow.render(pixels, true)
        assertTrue(pixels.first() > edge)
        glow.brightness = 0f
        glow.render(pixels, false)
        assertTrue(pixels.all { it == 0xff000000.toInt() })
    }
}
