package com.instatv.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import android.widget.ImageView

/**
 * Ambilight-style sides. A few times a second the column is copied (PixelCopy of the window) into
 * a tiny bitmap; [AmbientGlow] turns its left / right edge strips into eased zone colours and
 * renders each side as a small soft glow bitmap, which [left] / [right] (fitXY, bilinear) stretch
 * over the black space beside the column. Off video pages the glow eases to black.
 *
 * [light] (low-end devices, see [DeviceTier]) samples once a second and eases at 10 fps instead of
 * ~6 / 20 per second. [holdOff] freezes the glow for a moment, e.g. while a reel change is in
 * flight, so it does not compete with the page for the CPU / GPU.
 */
class AmbientController(
    private val activity: Activity,
    private val left: ImageView,
    private val right: ImageView,
    private val column: () -> ColumnGeometry?,
    private val shouldRun: () -> Boolean,
    light: Boolean = false,
    /** Native mode: the player's SurfaceView (window copies do not include SurfaceView layers). */
    private val surface: () -> SurfaceView? = { null },
) {
    private val sampleMs = if (light) LIGHT_SAMPLE_MS else SAMPLE_MS
    private val frameMs = if (light) LIGHT_FRAME_MS else FRAME_MS
    private val main = Handler(Looper.getMainLooper())
    private val glow = AmbientGlow()
    private val sample = Bitmap.createBitmap(SAMPLE_W, SAMPLE_H, Bitmap.Config.ARGB_8888)
    private val samplePixels = IntArray(SAMPLE_W * SAMPLE_H)
    private val leftBmp = Bitmap.createBitmap(AmbientGlow.OUT_W, AmbientGlow.OUT_H, Bitmap.Config.ARGB_8888)
    private val rightBmp = Bitmap.createBitmap(AmbientGlow.OUT_W, AmbientGlow.OUT_H, Bitmap.Config.ARGB_8888)
    private val out = IntArray(AmbientGlow.OUT_W * AmbientGlow.OUT_H)
    private var running = false
    private var busy = false
    private var lastSample = 0L
    private var lastFrame = 0L
    private var holdUntil = 0L
    private var resting = false   // the last step settled: the tick only samples or polls until woken

    init {
        left.setImageBitmap(leftBmp)
        right.setImageBitmap(rightBmp)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.uptimeMillis()
            if (now < holdUntil) {
                lastFrame = now
                main.postDelayed(this, frameMs)
                return
            }
            val active = shouldRun()
            if (active) {
                if (now - lastSample >= sampleMs) {
                    lastSample = now
                    capture()
                }
            } else {
                glow.setTargetsBlack()
            }
            // after a rest, one frame rather than the whole rest, so the ease never jumps
            val dt = if (lastFrame == 0L || resting) frameMs else now - lastFrame
            lastFrame = now
            val moving = glow.step(dt)
            if (moving) render()
            resting = !moving
            main.postDelayed(this, AmbientGlow.tickDelay(moving, active, frameMs, sampleMs, IDLE_MS))
        }
    }

    fun start() {
        if (running) return
        running = true
        lastFrame = 0L
        resting = false
        main.post(tick)
    }

    /** No sampling or redraw for [ms]; the glow then eases on from where it was. */
    fun holdOff(ms: Long) {
        holdUntil = SystemClock.uptimeMillis() + ms
    }

    fun stop() {
        running = false
        main.removeCallbacks(tick)
    }

    private fun capture() {
        val g = column() ?: return
        val window = activity.window ?: return
        if (busy || window.decorView.width <= 0) return
        val done = PixelCopy.OnPixelCopyFinishedListener { result ->
            busy = false
            if (running && result == PixelCopy.SUCCESS) {
                sample.getPixels(samplePixels, 0, SAMPLE_W, 0, 0, SAMPLE_W, SAMPLE_H)
                glow.setTargets(samplePixels, SAMPLE_W, SAMPLE_H)
                if (resting) {   // wake the resting tick: the new targets ease in from one frame later
                    lastFrame = SystemClock.uptimeMillis()
                    main.removeCallbacks(tick)
                    main.postDelayed(tick, frameMs)
                }
            }
        }
        val sv = surface()
        if (sv != null && !sv.holder.surface.isValid) return
        busy = true
        try {
            if (sv != null) PixelCopy.request(sv, sample, done, main)
            else PixelCopy.request(window, Rect(g.left, 0, g.left + g.width, g.height), sample, done, main)
        } catch (e: IllegalArgumentException) {
            busy = false   // window / surface not ready yet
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
        const val SAMPLE_MS = 160L
        const val FRAME_MS = 50L
        const val LIGHT_SAMPLE_MS = 1000L
        const val LIGHT_FRAME_MS = 100L
        const val IDLE_MS = 500L   // settled and off a video: only polls for one to appear
    }
}
