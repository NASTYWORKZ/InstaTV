package com.instatv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPolicyTest {
    private val mib = 1024 * 1024

    @Test fun lowEndAndMemoryPressureUseTheExistingLowEndBuffer() {
        val expected = BufferProfile(4_000, 10_000, 700, 1_500, 12 * mib, preloadMs = 3500)
        assertEquals(expected, PlaybackPolicy.bufferProfile(true, 1_024L * mib, false, 30_000_000))
        val pressure = PlaybackPolicy.bufferProfile(false, 1_024L * mib, true, 30_000_000)
        assertTrue(pressure.targetBytes < expected.targetBytes)
        assertTrue(pressure.preloadMs!! < expected.preloadMs!!)
        val slow = PlaybackPolicy.bufferProfile(true, 300L * mib, false, 1_000_000)
        assertTrue(slow.preloadMs!! < expected.preloadMs)
        assertEquals(expected, PlaybackPolicy.bufferProfile(false, 255L * mib, false, 30_000_000))
    }

    @Test fun throughputChangesForegroundCushionAndSpareDownloadBudget() {
        val available = 1_024L * mib
        val unknown = PlaybackPolicy.bufferProfile(false, available, false, 0)
        val slow = PlaybackPolicy.bufferProfile(false, available, false, 2_999_999)
        val fast = PlaybackPolicy.bufferProfile(false, available, false, 12_000_000)
        assertTrue(slow.minMs > unknown.minMs)
        assertTrue(slow.rebufferMs > unknown.rebufferMs)
        assertTrue(slow.preloadMs!! < unknown.preloadMs!!)
        assertTrue(fast.startMs < unknown.startMs)
        assertTrue(fast.preloadMs!! > unknown.preloadMs)
    }

    @Test fun fastConnectionDoesNotIncreaseTheMemoryBudgetWithoutHeadroom() {
        val moderate = PlaybackPolicy.bufferProfile(false, 767L * mib, false, 30_000_000)
        val ample = PlaybackPolicy.bufferProfile(false, 768L * mib, false, 30_000_000)
        val unknown = PlaybackPolicy.bufferProfile(false, null, false, 30_000_000)
        assertEquals(20 * mib, moderate.targetBytes)
        assertEquals(32 * mib, ample.targetBytes)
        assertEquals(moderate, unknown)
    }

    @Test fun durationUsesMediaMetadataAsFallbackAndSeeksAreBounded() {
        assertEquals(8_000L, PlaybackPolicy.durationMs(8_000, 9_000))
        assertEquals(9_000L, PlaybackPolicy.durationMs(Long.MIN_VALUE + 1, 9_000))
        assertEquals(0L, PlaybackPolicy.durationMs(-1, -1))
        assertEquals(0L, PlaybackPolicy.seekPositionMs(-500, 8_000))
        assertEquals(8_000L, PlaybackPolicy.seekPositionMs(Long.MAX_VALUE, 8_000))
        assertEquals(7_000L, PlaybackPolicy.seekPositionMs(7_000, 0))
    }
}
