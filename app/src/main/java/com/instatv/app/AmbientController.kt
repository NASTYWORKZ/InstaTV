package com.instatv.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.widget.ImageView

/**
 * Ambilight-style sides. A few times a second the column is copied (PixelCopy of the window) into
 * a tiny bitmap; [AmbientGlow] turns its left / right edge strips into eased zone colours and
 * renders each side as a small soft glow bitmap, which [left] / [right] (fitXY, bilinear) stretch
 * over the black space beside the column. Off video pages the glow eases to black.
 */
class AmbientController(
    private val activity: Activity,
    private val left: ImageView,
    private val right: ImageView,
    private val column: () -> ColumnGeometry?,
    private val shouldRun: () -> Boolean,
) {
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

    init {
        left.setImageBitmap(leftBmp)
        right.setImageBitmap(rightBmp)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.uptimeMillis()
            if (shouldRun()) {
                if (now - lastSample >= SAMPLE_MS) {
                    lastSample = now
                    capture()
                }
            } else {
                glow.setTargetsBlack()
            }
            val dt = if (lastFrame == 0L) FRAME_MS else now - lastFrame
            lastFrame = now
            if (glow.step(dt)) render()
            main.postDelayed(this, FRAME_MS)
        }
    }

    fun start() {
        if (running) return
        running = true
        lastFrame = 0L
        main.post(tick)
    }

    fun stop() {
        running = false
        main.removeCallbacks(tick)
    }

    private fun capture() {
        val g = column() ?: return
        val window = activity.window ?: return
        if (busy || window.decorView.width <= 0) return
        busy = true
        try {
            PixelCopy.request(window, Rect(g.left, 0, g.left + g.width, g.height), sample, { result ->
                busy = false
                if (running && result == PixelCopy.SUCCESS) {
                    sample.getPixels(samplePixels, 0, SAMPLE_W, 0, 0, SAMPLE_W, SAMPLE_H)
                    glow.setTargets(samplePixels, SAMPLE_W, SAMPLE_H)
                }
            }, main)
        } catch (e: IllegalArgumentException) {
            busy = false   // window not ready yet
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
    }
}
