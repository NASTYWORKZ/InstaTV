package com.instatv.app

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import java.util.Locale
import kotlin.math.min

/** On-screen cursor moved by the D-pad; OK sends a real tap to the WebView at the cursor tip. */
class PointerController(private val cursor: View, private val webView: WebView) {

    var enabled: Boolean = false
        set(value) {
            field = value
            if (value && !placed) {
                x = webView.width / 2f
                y = webView.height / 2f
                placed = true
                place()
            }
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

        val maxX = (webView.width - 1).coerceAtLeast(0).toFloat()
        val maxY = (webView.height - 1).coerceAtLeast(0).toFloat()
        when (key) {
            Key.LEFT -> x -= step
            Key.RIGHT -> x += step
            Key.UP -> y -= step
            Key.DOWN -> y += step
            else -> return
        }
        x = x.coerceIn(0f, maxX)
        y = y.coerceIn(0f, maxY)
        place()

        if (key == Key.UP && y <= EDGE_PX) scrollPage(-step)
        if (key == Key.DOWN && y >= maxY - EDGE_PX) scrollPage(step)
    }

    /** Dispatches ACTION_DOWN/UP MotionEvents to the WebView at the cursor. */
    fun click() {
        val down = SystemClock.uptimeMillis()
        send(down, down, MotionEvent.ACTION_DOWN)
        send(down, down + 50, MotionEvent.ACTION_UP)
    }

    private fun send(downTime: Long, eventTime: Long, action: Int) {
        val props = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
        val coords = MotionEvent.PointerCoords().apply {
            this.x = this@PointerController.x
            this.y = this@PointerController.y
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
        val d = webView.resources.displayMetrics.density
        val js = String.format(
            Locale.US,
            "(function(x,y,d){try{var e=document.elementFromPoint(x,y);" +
                "while(e&&e!==document.body&&e!==document.documentElement){" +
                "var o=getComputedStyle(e).overflowY;" +
                "if((o==='auto'||o==='scroll')&&e.scrollHeight>e.clientHeight){e.scrollBy(0,d);return;}" +
                "e=e.parentElement;}window.scrollBy(0,d);}catch(_){}})(%.1f,%.1f,%.1f)",
            x / d, y / d, deltaPx / d,
        )
        webView.evaluateJavascript(js, null)
    }

    private companion object {
        const val STEP_PX = 40f
        const val MAX_SPEEDUP = 5f
        const val EDGE_PX = 40f
        const val REPEAT_WINDOW_MS = 250L
    }
}
