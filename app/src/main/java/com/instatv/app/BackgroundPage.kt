package com.instatv.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

/**
 * A second, hidden WebView (same cookies) that reads pages the user should not have to see:
 * the saved page (collection names + covers) and a collection's grid (playlist URLs). It sits
 * behind the main column, so it lays out and runs normally but is never visible. One job at a time.
 */
@SuppressLint("SetJavaScriptEnabled")
class BackgroundPage(
    context: Context,
    host: FrameLayout,
    column: ColumnGeometry,
    setup: (WebView) -> Unit,
    private val mobileUserAgent: String,
    private val listener: Listener,
) : PageBridge.Listener {

    interface Listener {
        fun onBackgroundCollections(items: List<PageBridge.Collection>)
        fun onBackgroundPlaylist(urls: List<String>)
        fun onBackgroundFailed(job: String)
        /** [ok] = the reel page was verified to be [code] (and, if toggled, the state flipped). */
        fun onBackgroundSave(code: String, ok: Boolean, saved: Boolean, toggled: Boolean)
    }

    private enum class Job { NONE, COLLECTIONS, PLAYLIST, SAVE }

    private val main = Handler(Looper.getMainLooper())
    private val web = WebView(context).apply {
        isFocusable = false
        isFocusableInTouchMode = false
        setBackgroundColor(Color.BLACK)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    private val bridge: PageBridge
    private var job = Job.NONE
    private var requested = false
    private var saveCode = ""
    private var saveToggle = false
    private val timeout = Runnable { fail() }

    val busy: Boolean get() = job != Job.NONE

    init {
        host.addView(web, 0, FrameLayout.LayoutParams(column.width, column.height, Gravity.CENTER))
        setup(web)
        web.settings.mediaPlaybackRequiresUserGesture = true   // never plays sound in the background

        bridge = PageBridge(web, this)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                return !UrlPolicy.isAllowedNavigation(u.scheme, u.host)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (job == Job.NONE || !UrlPolicy.isInstagramContentUrl(url) || requested) return
                bridge.inject()
                requested = true
                // Give the page's own scripts a moment to render the grid before asking.
                main.postDelayed({
                    when (job) {
                        Job.COLLECTIONS -> bridge.requestCollections()
                        Job.PLAYLIST -> bridge.requestPlaylist()
                        Job.SAVE -> web.evaluateJavascript(
                            "(function(){try{return window.InstaTV?InstaTV.saveState(" +
                                org.json.JSONObject.quote(saveCode) + "," + saveToggle + "):false}catch(e){return false}})()",
                        ) { r -> if (r != "true") fail() }
                        Job.NONE -> Unit
                    }
                }, 1500)
            }
        }
    }

    fun loadCollections(username: String) = start(Job.COLLECTIONS, "https://www.instagram.com/$username/saved/")

    fun loadPlaylist(url: String) = start(Job.PLAYLIST, url)

    /** Reads (or, with [toggle], flips) the saved state of reel [code] on its own mobile page. */
    fun save(code: String, toggle: Boolean) {
        if (!PageBridge.REEL_CODE.matches(code)) {
            listener.onBackgroundSave(code, false, false, toggle)
            return
        }
        saveCode = code
        saveToggle = toggle
        start(Job.SAVE, "https://www.instagram.com/reel/$code/")
    }

    private fun start(j: Job, url: String) {
        if (!UrlPolicy.isInstagramContentUrl(url)) {
            listener.onBackgroundFailed(j.name.lowercase())
            return
        }
        main.removeCallbacks(timeout)
        if (job != Job.NONE && job != j) fail()   // one job at a time: the old one reports failure
        job = j
        requested = false
        // The saved page lists collections only to desktop browsers; reel pages use the phone layout.
        web.settings.userAgentString = if (j == Job.SAVE) mobileUserAgent else DESKTOP_USER_AGENT
        web.onResume()
        web.loadUrl(url)
        main.postDelayed(timeout, TIMEOUT_MS)
    }

    private fun finish() {
        main.removeCallbacks(timeout)
        job = Job.NONE
        web.loadUrl("about:blank")
    }

    private fun fail() {
        val j = job
        if (j == Job.NONE) return
        finish()
        if (j == Job.SAVE) listener.onBackgroundSave(saveCode, false, false, saveToggle)
        else listener.onBackgroundFailed(j.name.lowercase())
    }

    fun destroy() {
        main.removeCallbacks(timeout)
        web.destroy()
    }

    // ---- PageBridge.Listener ----

    override fun onComments(items: List<PageBridge.Comment>) = Unit

    override fun onCollections(items: List<PageBridge.Collection>) {
        if (job != Job.COLLECTIONS) return
        finish()
        if (items.isEmpty()) listener.onBackgroundFailed("collections") else listener.onBackgroundCollections(items)
    }

    override fun onPlaylist(urls: List<String>) {
        if (job != Job.PLAYLIST) return
        finish()
        if (urls.isEmpty()) listener.onBackgroundFailed("playlist") else listener.onBackgroundPlaylist(urls)
    }

    override fun onSaveState(code: String, ok: Boolean, saved: Boolean) {
        if (job != Job.SAVE || code != saveCode) return
        val toggled = saveToggle
        finish()
        listener.onBackgroundSave(code, ok, saved, toggled)
    }

    override fun onActionFailed(name: String) {
        if ((name == "collections" && job == Job.COLLECTIONS) || (name == "playlist" && job == Job.PLAYLIST)) fail()
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L
        const val DESKTOP_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/157.0.0.0 Safari/537.36"
    }
}
