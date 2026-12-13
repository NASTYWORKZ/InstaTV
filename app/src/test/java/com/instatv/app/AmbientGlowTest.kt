package com.instatv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientGlowTest {
    /** 20x32 frame: left edge red, right edge blue, middle green. */
    private fun frame(): IntArray {
        val w = 20; val h = 32
        return IntArray(w * h) { i ->
            val x = i % w
            when {
                x < 3 -> 0xFFFF0000.toInt()
                x >= 17 -> 0xFF0000FF.toInt()
                else -> 0xFF00FF00.toInt()
            }
        }
    }

    @Test fun edgesAreSampledPerSide() {
        val g = AmbientGlow()
        g.setTargets(frame(), 20, 32)
        g.step(10_000)   // fully settled
        assertEquals(0xFF0000, g.zoneColor(true, 0) and 0xFFFFFF)
        assertEquals(0x0000FF, g.zoneColor(false, AmbientGlow.ZONES - 1) and 0xFFFFFF)
    }

    @Test fun colourEasesInsteadOfJumping() {
        val g = AmbientGlow()
        g.setTargets(frame(), 20, 32)
        assertTrue(g.step(50))
        val red = g.zoneColor(true, 1) shr 16 and 0xFF
        assertTrue("after 50 ms red=$red", red in 20..120)
        g.step(10_000)
        assertFalse("settled: nothing changes", g.step(50))
    }

    @Test fun glowFillsTheSideBrightestNextToTheVideo() {
        val g = AmbientGlow()
        g.setTargets(frame(), 20, 32)
        g.step(10_000)
        val out = IntArray(AmbientGlow.OUT_W * AmbientGlow.OUT_H)
        g.render(out, leftSide = true)
        val row = 10 * AmbientGlow.OUT_W
        val nearVideo = out[row + AmbientGlow.OUT_W - 1] shr 16 and 0xFF
        val atEdge = out[row] shr 16 and 0xFF
        assertEquals(255 * AmbientGlow.GAIN, nearVideo.toFloat(), 2f)
        assertEquals(nearVideo * AmbientGlow.EDGE_LEVEL, atEdge.toFloat(), 2f)   // dimmer, never black
        g.render(out, leftSide = false)
        assertEquals(255 * AmbientGlow.GAIN, (out[row] and 0xFF).toFloat(), 2f)   // right side: video at x = 0
    }

    @Test fun easesToBlackOffVideoPages() {
        val g = AmbientGlow()
        g.setTargets(frame(), 20, 32)
        g.step(10_000)
        g.setTargetsBlack()
        g.step(10_000)
        assertEquals(0, g.zoneColor(true, 0) and 0xFFFFFF)
    }

    /** frameMs 50, sampleMs 160, idleMs 500: all distinct, so a mix-up between them fails. */
    private fun delay(moving: Boolean, active: Boolean) =
        AmbientGlow.tickDelay(moving = moving, active = active, frameMs = 50L, sampleMs = 160L, idleMs = 500L)

    @Test fun tickRunsEveryFrameWhileTheGlowMoves() {
        assertEquals(50L, delay(moving = true, active = true))
        assertEquals(50L, delay(moving = true, active = false))
    }

    @Test fun settledOnAVideoWaitsForTheNextSample() {
        assertEquals(160L, delay(moving = false, active = true))
    }

    @Test fun settledOffAVideoOnlyPollsSlowly() {
        assertEquals(500L, delay(moving = false, active = false))
    }
}
