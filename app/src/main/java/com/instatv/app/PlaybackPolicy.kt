package com.instatv.app

internal data class BufferProfile(
    val minMs: Int,
    val maxMs: Int,
    val startMs: Int,
    val rebufferMs: Int,
    val targetBytes: Int,
    val preloadMs: Int? = null,
)

internal object PlaybackPolicy {
    private const val MIB = 1024 * 1024
    private const val SLOW_LINK_BPS = 3_000_000L
    private const val FAST_LINK_BPS = 12_000_000L
    private val lowMemoryProfile = BufferProfile(4_000, 10_000, 700, 1_500, 12 * MIB)

    fun bufferProfile(
        lowEnd: Boolean,
        availableBytes: Long?,
        memoryPressure: Boolean,
        bitrateEstimate: Long,
    ): BufferProfile {
        if (lowEnd || memoryPressure || (availableBytes != null && availableBytes < 256L * MIB)) {
            return when {
                memoryPressure || (availableBytes != null && availableBytes < 160L * MIB) ->
                    lowMemoryProfile.copy(targetBytes = 8 * MIB, preloadMs = 900)
                bitrateEstimate in 1 until SLOW_LINK_BPS ->
                    lowMemoryProfile.copy(rebufferMs = 2_200, preloadMs = 1_200)
                else -> lowMemoryProfile.copy(preloadMs = if (bitrateEstimate >= FAST_LINK_BPS) 3_500 else 2_000)
            }
        }
        val ampleMemory = availableBytes != null && availableBytes >= 768L * MIB
        val targetBytes = if (ampleMemory) 32 * MIB else 20 * MIB
        return when {
            bitrateEstimate in 1L until SLOW_LINK_BPS ->
                BufferProfile(6_000, 24_000, 700, 2_500, targetBytes, preloadMs = 1_200)
            ampleMemory && bitrateEstimate >= FAST_LINK_BPS ->
                BufferProfile(4_000, 24_000, 500, 1_200, targetBytes, preloadMs = 5_000)
            else ->
                BufferProfile(4_000, 20_000, 700, 1_500, targetBytes, preloadMs = 3_000)
        }
    }

    fun durationMs(playerMs: Long, reelMs: Long): Long = if (playerMs > 0) playerMs else reelMs.coerceAtLeast(0)

    fun seekPositionMs(requestedMs: Long, durationMs: Long): Long =
        requestedMs.coerceIn(0, if (durationMs > 0) durationMs else Long.MAX_VALUE)
}
