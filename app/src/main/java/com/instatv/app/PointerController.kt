package com.instatv.app

import android.os.SystemClock
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import java.util.Locale
import kotlin.math.min

/**
 * On-screen cursor moved by the D-pad; OK sends a real tap to the WebView at the cursor tip.
 * The cursor lives in screen coordinates, confined to the phone column; taps are mapped into
 * the (scaled) WebView's own coordinates.
 */
class PointerController(
    private val cursor: View,
    private val webView: WebView,
    private val column: () -> ColumnGeometry?,
) {

    var enabled: Boolean = false
        set(value) {
            field = value
            if (value && !placed) {
                val (minX, maxX, maxY) = bounds()
                x = (minX + maxX) / 2f
                y = maxY / 2f
                placed = true
            }
            if (value) clampAndPlace()
            cursor.visibility = if (value) View.VISIBLE else View.GONE
        }

    private var x = 0f
    private var y = 0f
    private var placed = false
    private var lastKey: Key? = null
    private var lastMoveAt = 0L
    private var streak = 0

    /** 40px steps, accelerating on repeat, clamped to screen; near top/bottom edge scrolls the page. */
    fun move(key: Key) {
        val now = SystemClock.uptimeMillis()
        streak = if (key == lastKey && now - lastMoveAt < REPEAT_WINDOW_MS) streak + 1 else 0
        lastKey = key
        lastMoveAt = now
        val step = STEP_PX * min(1f + streak * 0.5f, MAX_SPEEDUP)

        when (key) {
            Key.LEFT -> x -= step
            Key.RIGHT -> x += step
            Key.UP -> y -= step
            Key.DOWN -> y += step
            else -> return
        }
        val maxY = clampAndPlace()

        if (key == Key.UP && y <= EDGE_PX) scrollPage(-step)
        if (key == Key.DOWN && y >= maxY - EDGE_PX) scrollPage(step)
    }

    /** Dispatches ACTION_DOWN/UP MotionEvents to the WebView at the cursor. */
    fun click() {
        val down = SystemClock.uptimeMillis()
        send(down, down, MotionEvent.ACTION_DOWN)
        send(down, down + 50, MotionEvent.ACTION_UP)
    }

    private var swiping = false
    private var pendingSwipe: Boolean? = null   // at most one queued step (direction)

    /**
     * A quick vertical finger flick through the middle of the WebView (independent of the cursor):
     * [up] = finger moves up = next item. Real MotionEvents, one MOVE per display frame
     * (Choreographer) with real timestamps, so the page sees a clean, consistent fling.
     * A press during a flick is queued (only the latest one) and runs once the page has settled.
     */
    fun swipe(up: Boolean) {
        if (swiping) {
            pendingSwipe = up
            return
        }
        val w = webView.width.toFloat()
        val h = webView.height.toFloat()
        if (w <= 0f || h <= 0f) return
        swiping = true
        val x = w / 2f
        val y0 = if (up) h * 0.70f else h * 0.30f
        val y1 = if (up) h * 0.30f else h * 0.70f
        val down = SystemClock.uptimeMillis()
        sendAt(down, down, MotionEvent.ACTION_DOWN, x, y0)
        var frame = 0
        val choreographer = Choreographer.getInstance()
        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                frame++
                val now = SystemClock.uptimeMillis()
                val t = (frame / SWIPE_FRAMES.toFloat()).coerceAtMost(1f)
                val y = y0 + (y1 - y0) * t   // constant speed: the release velocity is the fling velocity
                sendAt(down, now, MotionEvent.ACTION_MOVE, x, y)
                if (frame < SWIPE_FRAMES) {
                    choreographer.postFrameCallback(this)
                } else {
                    sendAt(down, now, MotionEvent.ACTION_UP, x, y)
                    webView.postDelayed({
                        swiping = false
                        pendingSwipe?.let {
                            pendingSwipe = null
                            swipe(it)
                        }
                    }, SETTLE_MS)
                }
            }
        }
        choreographer.postFrameCallback(cb)
    }

    /** (minX, maxX, maxY) of the column on screen. */
    private fun bounds(): Triple<Float, Float, Float> {
        val g = column()
        return if (g != null) {
            Triple(g.left.toFloat(), (g.left + g.width - 1).toFloat(), (g.height - 1).toFloat())
        } else {
            Triple(0f, (webView.width - 1).coerceAtLeast(0).toFloat(), (webView.height - 1).coerceAtLeast(0).toFloat())
        }
    }

    /** Keeps the cursor inside the column; returns maxY. */
    private fun clampAndPlace(): Float {
        val (minX, maxX, maxY) = bounds()
        x = x.coerceIn(minX, maxX.coerceAtLeast(minX))
        y = y.coerceIn(0f, maxY.coerceAtLeast(0f))
        place()
        return maxY
    }

    private fun webX(): Float = column()?.toWebX(x) ?: x
    private fun webY(): Float = column()?.toWebY(y) ?: y

    private fun send(downTime: Long, eventTime: Long, action: Int) = sendAt(downTime, eventTime, action, webX(), webY())

    private fun sendAt(downTime: Long, eventTime: Long, action: Int, px: Float, py: Float) {
        val props = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
        val coords = MotionEvent.PointerCoords().apply {
            this.x = px
            this.y = py
            pressure = 1f
            size = 1f
        }
        val ev = MotionEvent.obtain(
            downTime, eventTime, action, 1, arrayOf(props), arrayOf(coords),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        webView.dispatchTouchEvent(ev)
        ev.recycle()
    }

    private fun place() {
        cursor.translationX = x
        cursor.translationY = y
    }

    /** Scrolls the nearest scrollable element under the cursor (Instagram scrolls inner containers). */
    private fun scrollPage(deltaPx: Float) {
        val d = webView.resources.displayMetrics.density * (column()?.pageScale ?: 1f)   // px per CSS px
        val js = String.format(
            Locale.US,
            "(function(x,y,d){try{var e=document.elementFromPoint(x,y);" +
                "while(e&&e!==document.body&&e!==document.documentElement){" +
                "var o=getComputedStyle(e).overflowY;" +
                "if((o==='auto'||o==='scroll')&&e.scrollHeight>e.clientHeight){e.scrollBy(0,d);return;}" +
                "e=e.parentElement;}window.scrollBy(0,d);}catch(_){}})(%.1f,%.1f,%.1f)",
            webX() / d, webY() / d, deltaPx / d,
        )
        webView.evaluateJavascript(js, null)
    }

    private companion object {
        const val STEP_PX = 40f
        const val MAX_SPEEDUP = 5f
        const val EDGE_PX = 40f
        const val REPEAT_WINDOW_MS = 250L
        const val SWIPE_FRAMES = 8          // ~133 ms at 60 Hz
        const val SETTLE_MS = 350L          // let the page's snap animation finish before a queued step
    }
}
