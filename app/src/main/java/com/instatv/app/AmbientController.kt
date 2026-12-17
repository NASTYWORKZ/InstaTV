package com.instatv.app

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import android.widget.ImageView

/** Sample the visible video surface, independently of the frame rate used to ease the colours.
 * Only one copy is in flight. Each newly presented reel invalidates the previous sample. */
class AmbientController(
    private val left: ImageView,
    private val right: ImageView,
    private val playing: () -> Boolean,
    private val surface: () -> SurfaceView?,
    light: Boolean,
    private val diagnostics: Boolean,
) {
    private val frameMs = if (light) 33L else 25L
    private val sampleMs = if (light) 80L else 50L
    private val main = Handler(Looper.getMainLooper())
    private val glow = AmbientGlow()
    private val sample = Bitmap.createBitmap(SAMPLE_W, SAMPLE_H, Bitmap.Config.ARGB_8888)
    private val samplePixels = IntArray(SAMPLE_W * SAMPLE_H)
    private val leftBmp = Bitmap.createBitmap(AmbientGlow.OUT_W, AmbientGlow.OUT_H, Bitmap.Config.ARGB_8888)
    private val rightBmp = Bitmap.createBitmap(AmbientGlow.OUT_W, AmbientGlow.OUT_H, Bitmap.Config.ARGB_8888)
    private val out = IntArray(AmbientGlow.OUT_W * AmbientGlow.OUT_H)
    private var running = false
    private var busy = false
    private var generation = 0
    private var lastFrame = 0L
    private var nextSample = 0L
    private var once = false
    private var samples = 0
    private var sampleStart = 0L
    private var lastSwitch = 0L

    init {
        left.setImageBitmap(leftBmp)
        right.setImageBitmap(rightBmp)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running || glow.brightness == 0f) return
            val now = SystemClock.uptimeMillis()
            val video = surface()
            if (video == null) glow.setTargetsBlack()
            val active = video != null && (playing() || once)
            if (active && !busy && now >= nextSample) {
                nextSample = now + sampleMs
                capture(video!!)
            }
            val dt = if (lastFrame == 0L) frameMs else (now - lastFrame).coerceAtMost(frameMs * 2)
            lastFrame = now
            val moving = glow.step(dt)
            if (moving) render()
            AmbientGlow.tickDelay(moving, active, busy, frameMs, nextSample - now)?.let {
                main.postDelayed(this, it)
            }
        }
    }

    fun configure(brightness: Float, intensity: Float, responseMs: Double) {
        glow.brightness = brightness.coerceIn(0f, 1f)
        glow.intensity = intensity.coerceIn(0f, 1f)
        glow.responseMs = responseMs.coerceIn(45.0, 600.0)
        render()
        refresh()
    }

    fun start() {
        running = true
        refresh()
    }

    fun refresh(switched: Boolean = false) {
        if (!running) return
        if (switched) lastSwitch = SystemClock.uptimeMillis()
        generation++
        glow.resetSamples()
        samples = 0
        lastFrame = 0L
        nextSample = 0L
        once = true
        main.removeCallbacks(tick)
        main.post(tick)
    }

    fun stop() {
        running = false
        generation++
        main.removeCallbacks(tick)
    }

    private fun capture(view: SurfaceView) {
        if (!view.holder.surface.isValid) {
            glow.resetSamples()
            return
        }
        busy = true
        val id = generation
        try {
            PixelCopy.request(view, sample, { result ->
                busy = false
                if (id != generation || view !== surface() || !running) return@request
                if (result != PixelCopy.SUCCESS) {
                    glow.resetSamples()
                    return@request
                }
                val now = SystemClock.uptimeMillis()
                sample.getPixels(samplePixels, 0, SAMPLE_W, 0, 0, SAMPLE_W, SAMPLE_H)
                // A paused seek or first frame still needs a follow-up if a zone was held.
                once = !glow.setTargets(samplePixels, SAMPLE_W, SAMPLE_H)
                if (diagnostics) {
                    if (once) android.util.Log.d("InstaTV-Glow", "Holding sudden green until next sample")
                    if (!once && lastSwitch > 0L) {
                        android.util.Log.i("InstaTV-Glow", "First sample after switch: ${now - lastSwitch} ms")
                        lastSwitch = 0
                    }
                    if (samples++ == 0) sampleStart = now
                    if (samples == 31) {
                        android.util.Log.i("InstaTV-Glow", "Mean interval: ${(now - sampleStart) / 30} ms")
                        samples = 0
                    }
                }
                // A new sample wakes the animation even if the previous colours had settled.
                main.removeCallbacks(tick)
                main.postDelayed(tick, (frameMs - (now - lastFrame)).coerceAtLeast(1))
            }, main)
        } catch (e: IllegalArgumentException) {
            busy = false
            glow.resetSamples()
        }
    }

    private fun render() {
        glow.render(out, leftSide = true)
        leftBmp.setPixels(out, 0, AmbientGlow.OUT_W, 0, 0, AmbientGlow.OUT_W, AmbientGlow.OUT_H)
        glow.render(out, leftSide = false)
        rightBmp.setPixels(out, 0, AmbientGlow.OUT_W, 0, 0, AmbientGlow.OUT_W, AmbientGlow.OUT_H)
        left.invalidate()
        right.invalidate()
    }

    private companion object {
        const val SAMPLE_W = 20
        const val SAMPLE_H = 32
    }
}
