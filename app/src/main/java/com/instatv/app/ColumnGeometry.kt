package com.instatv.app

import java.util.Locale
import kotlin.math.roundToInt

/**
 * The phone-shaped column the WebView is shown in. Pure maths, no android.*.
 *
 * The column is full screen height, 9:16, centred. The WebView fills it; its CSS viewport would
 * only be width/density (~304 px on a 1080p TV), so the page's viewport meta is rewritten to a
 * [cssWidth]-px layout at [pageScale] (see [viewportContent]); Instagram then serves the
 * normal phone layout. (Scaling a larger WebView down or overriding its density does not work:
 * Chromium clamps the viewport to the window and ignores per-context density.)
 */
data class ColumnGeometry(
    val left: Int,
    val width: Int,
    val height: Int,
    val cssWidth: Int,
    val pageScale: Float,
) {
    /** Free screen width on each side of the column. */
    val side: Int get() = left

    /** Screen point (inside the column) -> WebView-local point. */
    fun toWebX(screenX: Float): Float = screenX - left
    fun toWebY(screenY: Float): Float = screenY

    /** Content for <meta name="viewport">: a [layoutWidth]-CSS-px layout scaled to fill the column. */
    fun viewportContent(layoutWidth: Int = cssWidth): String {
        val s = String.format(Locale.US, "%.4f", pageScale * cssWidth / layoutWidth)
        return "width=$layoutWidth, initial-scale=$s, minimum-scale=$s, maximum-scale=$s, " +
            "user-scalable=no, viewport-fit=cover"
    }

    companion object {
        const val CSS_WIDTH = 412
        const val WIDE_CSS_WIDTH = 1000   // desktop layout, used only on the saved page

        fun compute(screenW: Int, screenH: Int, density: Float, cssWidth: Int = CSS_WIDTH): ColumnGeometry {
            require(screenW > 0 && screenH > 0 && density > 0f && cssWidth > 0)
            val width = minOf(screenW, (screenH * 9f / 16f).roundToInt())
            return ColumnGeometry(
                left = (screenW - width) / 2,
                width = width,
                height = screenH,
                cssWidth = cssWidth,
                pageScale = width / (density * cssWidth),
            )
        }
    }
}
