package com.instatv.app

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONArray
import java.math.BigInteger

/** Read only the reel links in the account grid available to this viewer.
 * No JavaScript interface, page playback, synthetic taps, or copy of the page HTML. */
class ProfileGrid(
    private val host: ViewGroup,
    private val setup: (WebView) -> Unit,
    private val username: String,
    private val result: (List<String>?) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val url = "https://www.instagram.com/$username/reels/"
    private var page: WebView? = null
    private var busy = false
    private var best = emptyList<String>()

    fun start() {
        val view = WebView(host.context)
        page = view
        view.isFocusable = false
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setup(view)
        view.settings.apply {
            mediaPlaybackRequiresUserGesture = true
            blockNetworkImage = true
            loadsImagesAutomatically = false
        }
        view.alpha = 0f
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                !request.isForMainFrame || request.url.toString().substringBefore('?') != url
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                finish(null)
                return true
            }
        }
        host.addView(view, 0, FrameLayout.LayoutParams(host.width.coerceAtLeast(412), host.height.coerceAtLeast(720)))
        handler.postDelayed({ finish(best.ifEmpty { null }) }, 16_000)
        view.loadUrl(url)
        handler.postDelayed(::read, 1200)
    }

    private fun read() {
        val view = page ?: return
        handler.postDelayed(::read, 900)
        if (busy || view.url?.substringBefore('?') != url) return
        busy = true
        view.evaluateJavascript("""Array.from(document.querySelectorAll('main a[href]'))
            .map(function(a){return a.pathname;}).filter(function(p){return /\/(reel|p)\//.test(p);}).slice(0,40)""") { raw ->
            busy = false
            if (page !== view || view.url?.substringBefore('?') != url) return@evaluateJavascript
            val paths = runCatching { JSONArray(raw) }.getOrNull() ?: return@evaluateJavascript
            val ids = (0 until paths.length()).mapNotNull { mediaId(paths.optString(it), username) }.distinct().take(24)
            if (ids.size >= 3 || (ids.isNotEmpty() && ids == best)) finish(ids)
            else if (ids.size > best.size) best = ids
        }
    }

    private fun finish(ids: List<String>?) {
        if (page == null) return
        destroy()
        result(ids)
    }

    fun destroy() {
        handler.removeCallbacksAndMessages(null)
        val view = page ?: return
        page = null
        host.removeView(view)
        view.destroy()
    }

    companion object {
        private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        private val pathPattern = Regex("^/(?:([A-Za-z0-9._]{1,30})/)?(?:reel|p)/([A-Za-z0-9_-]{5,12})/?$")
        fun mediaId(path: String, username: String): String? {
            val (_, owner, code) = pathPattern.matchEntire(path)?.groupValues ?: return null
            if (owner.isNotEmpty() && !owner.equals(username, true)) return null
            var id = BigInteger.ZERO
            for (ch in code) id = id.shiftLeft(6).add(BigInteger.valueOf(ALPHABET.indexOf(ch).toLong()))
            return id.takeIf { it.signum() > 0 }?.toString()
        }
    }
}
