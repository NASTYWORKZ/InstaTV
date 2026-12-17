package com.instatv.app

import org.junit.Assert.assertArrayEquals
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

    @Test fun aSingleGreenCopyNeverReachesTheRenderedSides() {
        val g = AmbientGlow().apply { responseMs = 50.0 } // Fast
        val before = IntArray(AmbientGlow.OUT_W * AmbientGlow.OUT_H)
        val after = IntArray(before.size)
        for (side in listOf(true, false)) {
            g.setTargets(frame(), 20, 32)
            g.step(10_000)
            g.render(before, side)
            for (green in listOf(0xFF008700.toInt(), 0xFF00FF00.toInt())) {
                g.setTargets(IntArray(20 * 32) { green }, 20, 32)
                g.step(80)
                g.render(after, side)
                assertArrayEquals(before, after)
                g.setTargets(frame(), 20, 32)
                assertFalse(g.step(50))
            }
        }
    }

    @Test fun oneBadEdgeColumnDoesNotTintThatSideOrFreezeTheOther() {
        val g = AmbientGlow()
        g.setTargets(frame(), 20, 32)
        g.step(10_000)
        val pixels = frame()
        for (row in 0 until 32) {
            pixels[row * 20] = 0xFF008800.toInt()
            pixels.fill(0xFFFFFFFF.toInt(), row * 20 + 17, row * 20 + 20)
        }
        g.setTargets(pixels, 20, 32)
        g.step(10_000)
        for (zone in 0 until AmbientGlow.ZONES) {
            assertEquals(0xFF0000, g.zoneColor(true, zone) and 0xFFFFFF)
            assertEquals(0xFFFFFF, g.zoneColor(false, zone) and 0xFFFFFF)
        }
    }

    @Test fun sustainedGreenNeedsJustOneFollowUpEvenOnTheFirstFrame() {
        val g = AmbientGlow()
        val green = IntArray(20 * 32) { 0xFF10C020.toInt() }
        assertFalse(g.setTargets(green, 20, 32))
        assertFalse(g.step(80))
        assertTrue(g.setTargets(green, 20, 32))
        g.step(10_000)
        assertEquals(0x10C020, g.zoneColor(true, 1) and 0xFFFFFF)
        green.fill(0xFF10EA20.toInt())
        assertTrue(g.setTargets(green, 20, 32))
        g.step(10_000)
        assertEquals(0x10EA20, g.zoneColor(false, 1) and 0xFFFFFF)
    }

    @Test fun aNewReelOrGapCannotConfirmAnEarlierSpike() {
        val g = AmbientGlow()
        val green = IntArray(20 * 32) { 0xFF008700.toInt() }
        assertFalse(g.setTargets(green, 20, 32))
        g.resetSamples()
        assertFalse(g.setTargets(green, 20, 32))
        g.setTargetsBlack()
        assertFalse(g.setTargets(green, 20, 32))
        assertTrue(g.setTargets(frame(), 20, 32))
        g.step(10_000)
        assertEquals(0x0000FF, g.zoneColor(false, 0) and 0xFFFFFF)
    }

    @Test fun ordinarySceneCutsAndSparseGreenDetailsRemainImmediate() {
        val g = AmbientGlow()
        val pixels = IntArray(20 * 32) { 0xFF70B068.toInt() }
        assertTrue(g.setTargets(pixels, 20, 32))
        g.step(10_000)
        assertEquals(0x70B068, g.zoneColor(true, 1) and 0xFFFFFF)
        pixels.fill(0xFF00FFFF.toInt())
        pixels[0] = 0xFF00FF00.toInt()
        assertTrue(g.setTargets(pixels, 20, 32))
        g.step(10_000)
        assertEquals(0x00FFFF, g.zoneColor(false, 0) and 0xFFFFFF)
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

    @Test fun movingGlowDoesNotDelaySampling() {
        assertEquals(33L, AmbientGlow.tickDelay(true, true, false, 33, 80))
        assertEquals(14L, AmbientGlow.tickDelay(true, true, false, 33, 14))
        assertEquals(33L, AmbientGlow.tickDelay(true, true, true, 33, 0))
    }

    @Test fun settledOnAVideoWaitsForTheNextSample() {
        assertEquals(80L, AmbientGlow.tickDelay(false, true, false, 33, 80))
    }

    @Test fun settledWhilePausedDoesNotPoll() {
        assertEquals(null, AmbientGlow.tickDelay(false, false, false, 33, 0))
    }

    @Test fun defaultResponseGetsMostOfTheWayToACutInOneHundredMs() {
        val g = AmbientGlow()
        g.setTargets(frame(), 20, 32)
        g.step(100)
        assertTrue((g.zoneColor(true, 1) shr 16 and 255) in 160..210)
    }
}
