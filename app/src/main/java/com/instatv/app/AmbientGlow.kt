package com.instatv.app

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Pure colour maths for the ambilight sides (no android.*).
 *
 * The outer [EDGE_FRACTION] of the frame on each side is averaged into a few broad, heavily
 * overlapping vertical zones ([ZONES], each [ZONE_SPAN] of the frame tall) so colours bleed into
 * each other. Each zone eases toward its target (time constant [TAU_MS]) so changes never flash.
 * [render] draws one side as an [OUT_W] x [OUT_H] ARGB image that fills the whole side: zones
 * blended smoothly top to bottom, darkened by [GAIN], and only gently dimmer toward the screen
 * edge ([EDGE_LEVEL] of the brightness next to the video).
 */
class AmbientGlow {
    var brightness = GAIN
    var intensity = EDGE_LEVEL
    var responseMs = TAU_MS
    // r, g, b per zone, side 0 = left, 1 = right
    private val cur = Array(2) { FloatArray(ZONES * 3) }
    private val target = Array(2) { FloatArray(ZONES * 3) }
    private val previousGreen = Array(2) { FloatArray(ZONES) }

    /** Forget unconfirmed samples across reel changes, seeks and gaps in capture. */
    fun resetSamples() {
        for (side in previousGreen) side.fill(0f)
    }

    /** Returns false if any zone needs another sample before its new colour can be trusted. */
    fun setTargets(pixels: IntArray, w: Int, h: Int): Boolean {
        require(w > 0 && h > 0 && pixels.size >= w * h)
        val strip = maxOf(1, (w * EDGE_FRACTION).roundToInt())
        var complete = true
        for (side in 0..1) {
            val x0 = if (side == 0) 0 else w - strip
            for (z in 0 until ZONES) {
                val centre = (z + 0.5f) / ZONES * h
                val half = ZONE_SPAN * h / 2f
                val y0 = (centre - half).roundToInt().coerceIn(0, h - 1)
                val y1 = (centre + half).roundToInt().coerceIn(y0 + 1, h)
                var r = 0f; var g = 0f; var b = 0f; var n = 0
                var greenPixels = 0
                for (y in y0 until minOf(y1, h)) for (x in x0 until x0 + strip) {
                    val p = pixels[y * w + x]
                    val red = p shr 16 and 0xFF
                    val green = p shr 8 and 0xFF
                    val blue = p and 0xFF
                    if (green >= 96 && green >= 2 * maxOf(red, blue)) greenPixels++
                    r += red; g += green; b += blue; n++
                }
                // A bad surface copy can be green across the frame or just along an edge.
                // Hold sudden spikes for one sample, then follow genuine sustained greens.
                val coverage = greenPixels.toFloat() / n
                val jump = coverage - previousGreen[side][z]
                previousGreen[side][z] = coverage
                if (jump >= GREEN_JUMP) {
                    complete = false
                    continue
                }
                val t = target[side]
                t[z * 3] = r / n; t[z * 3 + 1] = g / n; t[z * 3 + 2] = b / n
            }
        }
        return complete
    }

    fun setTargetsBlack() {
        resetSamples()
        for (t in target) t.fill(0f)
    }

    /** Eases every zone toward its target over [dtMs]; returns true if anything visibly changed. */
    fun step(dtMs: Long): Boolean {
        val a = (1.0 - exp(-dtMs.coerceAtLeast(0L) / responseMs)).toFloat()
        var changed = false
        for (side in 0..1) {
            val c = cur[side]; val t = target[side]
            for (i in c.indices) {
                val d = t[i] - c[i]
                if (abs(d) < 0.05f) {
                    if (c[i] != t[i]) { c[i] = t[i]; changed = true }
                } else {
                    c[i] += d * a
                    if (abs(d * a) >= 0.05f) changed = true
                }
            }
        }
        return changed
    }

    /** Current eased colour of a zone as 0xRRGGBB (for tests / diagnostics). */
    fun zoneColor(leftSide: Boolean, zone: Int): Int {
        val c = cur[if (leftSide) 0 else 1]
        return rgb(c[zone * 3], c[zone * 3 + 1], c[zone * 3 + 2])
    }

    /** Renders one side into [out] (OUT_W * OUT_H, row-major ARGB). The video is to the right of the left side. */
    fun render(out: IntArray, leftSide: Boolean) {
        val c = cur[if (leftSide) 0 else 1]
        for (y in 0 until OUT_H) {
            // Position between zone centres, eased with smoothstep so zones blend without creases.
            val f = ((y + 0.5f) / OUT_H * ZONES - 0.5f).coerceIn(0f, (ZONES - 1).toFloat())
            val z0 = floor(f).toInt().coerceAtMost(ZONES - 1)
            val z1 = (z0 + 1).coerceAtMost(ZONES - 1)
            val s = smooth(f - z0)
            val r = lerp(c[z0 * 3], c[z1 * 3], s)
            val g = lerp(c[z0 * 3 + 1], c[z1 * 3 + 1], s)
            val b = lerp(c[z0 * 3 + 2], c[z1 * 3 + 2], s)
            for (x in 0 until OUT_W) {
                // 0 at the video edge, 1 at the screen edge
                val d = if (leftSide) (OUT_W - 1 - x) / (OUT_W - 1f) else x / (OUT_W - 1f)
                val k = brightness * (1f - (1f - intensity) * smooth(d))
                out[y * OUT_W + x] = rgb(r * k, g * k, b * k)
            }
        }
    }

    companion object {
        const val ZONES = 3
        const val ZONE_SPAN = 0.6f        // each zone averages 60% of the frame height: heavy overlap
        const val EDGE_FRACTION = 0.15f
        private const val GREEN_JUMP = 0.25f  // catch even one of the three sampled edge columns
        const val TAU_MS = 95.0
        const val GAIN = 0.6f             // overall darkening so the glow never overpowers the video
        const val EDGE_LEVEL = 0.55f      // brightness at the screen edge relative to next to the video
        const val OUT_W = 32
        const val OUT_H = 32

        fun tickDelay(moving: Boolean, active: Boolean, busy: Boolean, frameMs: Long, untilSample: Long): Long? {
            if (!moving && !active) return null
            if (!active || busy) return frameMs
            val remaining = untilSample.coerceAtLeast(5L)
            return if (moving) minOf(frameMs, remaining) else remaining
        }

        private fun smooth(t: Float): Float {
            val x = t.coerceIn(0f, 1f)
            return x * x * (3f - 2f * x)
        }

        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

        private fun rgb(r: Float, g: Float, b: Float): Int =
            (0xFF shl 24) or (r.roundToInt().coerceIn(0, 255) shl 16) or
                (g.roundToInt().coerceIn(0, 255) shl 8) or b.roundToInt().coerceIn(0, 255)
    }
}
