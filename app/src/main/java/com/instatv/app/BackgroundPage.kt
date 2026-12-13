package com.instatv.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.instatv.app.BackgroundJobs.Decision
import com.instatv.app.BackgroundJobs.Kind
import org.json.JSONObject

/**
 * A second, hidden WebView (same cookies) that reads pages the user should not have to see:
 * the saved page (collection names + covers), a collection's grid (playlist URLs), a reel's saved
 * state, and the multi-page "Save to <collection>" job. It sits behind the main column, so it lays
 * out and runs normally but is never visible. One job at a time; see [BackgroundJobs] for overlaps.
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
        /** [ok] = reel [code] was verified in the collection; [saved] = the reel is known to be saved. */
        fun onBackgroundSaveTo(code: String, name: String, ok: Boolean, saved: Boolean)
    }

    /** Steps of the save-to job, each a page load (PICK runs on the COLLECTION page). */
    private enum class Step { REEL, THUMB, COLLECTION, PICK, VERIFY }

    private class SaveTo(val code: String, val url: String, val name: String, val user: String) {
        var step = Step.REEL
        var saved = false        // the reel is saved (known after REEL)
        var fresh = false        // ... and it was saved by this job
        var thumb = ""
    }

    private val main = Handler(Looper.getMainLooper())
    private val web = WebView(context).apply {
        isFocusable = false
        isFocusableInTouchMode = false
        setBackgroundColor(Color.BLACK)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        visibility = View.INVISIBLE   // shown (behind the column) only while a job runs; see load / finish
    }
    private val bridge: PageBridge
    private var job: Kind? = null
    private var queue = emptyList<Pair<Kind, () -> Unit>>()
    private var requested = false
    private var loadGen = 0                  // ignores a delayed ask() meant for an earlier page load
    private var saveCode = ""
    private var saveToggle = false
    private var saveTo: SaveTo? = null
    private val timeout = Runnable { fail() }

    val busy: Boolean get() = job != null

    /** A save-to job is running or waiting: the app must not advance the reel meanwhile. */
    val savingTo: Boolean get() = job == Kind.SAVE_TO || queue.any { it.first == Kind.SAVE_TO }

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
                if (job == null || !UrlPolicy.isInstagramContentUrl(url) || requested) return
                bridge.inject()
                requested = true
                // Give the page's own scripts a moment to render before asking.
                val g = loadGen
                main.postDelayed({ if (g == loadGen) ask() }, 1500)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                queue = emptyList()
                fail(next = false)   // the running job (if any) reports failure; nothing else starts
                return true          // the activity's main WebView handler recreates everything
            }
        }
    }

    private fun ask() {
        when (job) {
            Kind.COLLECTIONS -> bridge.requestCollections()
            Kind.PLAYLIST -> bridge.requestPlaylist()
            Kind.SAVE -> call("saveState(" + JSONObject.quote(saveCode) + "," + saveToggle + ",false)")
            Kind.SAVE_TO -> {
                val s = saveTo ?: return fail()
                val c = JSONObject.quote(s.code)
                when (s.step) {
                    Step.REEL -> call("saveState($c,false,true)")      // saves it only if not saved yet
                    Step.THUMB -> call("saveToThumb($c)")
                    Step.COLLECTION -> call("saveToOpen($c)")
                    Step.VERIFY -> call("saveToVerify($c)")
                    Step.PICK -> Unit
                }
            }
            null -> Unit
        }
    }

    /** Runs InstaTV.<expr>; anything but a literal true (the step could not start) fails the job. */
    private fun call(expr: String) {
        val j = job
        web.evaluateJavascript("(function(){try{return window.InstaTV?InstaTV.$expr===true:false}catch(e){return false}})()") { r ->
            if (r != "true" && job == j) fail()
        }
    }

    fun loadCollections(username: String) =
        submit(Kind.COLLECTIONS) { start(Kind.COLLECTIONS, "https://www.instagram.com/$username/saved/") }

    fun loadPlaylist(url: String) = submit(Kind.PLAYLIST) { start(Kind.PLAYLIST, url) }

    /** Reads (or, with [toggle], flips) the saved state of reel [code] on its own mobile page. */
    fun save(code: String, toggle: Boolean) {
        if (!PageBridge.REEL_CODE.matches(code)) {
            listener.onBackgroundSave(code, false, false, toggle)
            return
        }
        // The running toggle of this reel reports the state and sets the button: a read or second toggle is dropped.
        if (job == Kind.SAVE && saveToggle && saveCode == code) return
        submit(Kind.SAVE) {
            saveCode = code
            saveToggle = toggle
            start(Kind.SAVE, "https://www.instagram.com/reel/$code/")
        }
    }

    /**
     * Saves reel [code] (if needed) and adds it to the named collection at [url] through the desktop
     * "Add from saved" picker, then verifies it on the reloaded collection page.
     */
    fun saveToCollection(code: String, url: String, name: String) {
        val user = SaveToPlan.collectionUser(url)
        if (!PageBridge.REEL_CODE.matches(code) || user == null) {
            listener.onBackgroundSaveTo(code, name, false, false)
            return
        }
        val accepted = submit(Kind.SAVE_TO) {
            saveTo = SaveTo(code, url, name, user)
            start(Kind.SAVE_TO, "https://www.instagram.com/reel/$code/", SAVE_TO_TIMEOUT_MS)
        }
        if (!accepted) listener.onBackgroundSaveTo(code, name, false, false)
    }

    /** Applies [BackgroundJobs.decide]; false = rejected. */
    private fun submit(kind: Kind, run: () -> Unit): Boolean {
        when (BackgroundJobs.decide(job, kind, queue.map { it.first }, runningWrite = job == Kind.SAVE && saveToggle)) {
            Decision.START, Decision.REPLACE -> run()
            Decision.QUEUE -> queue = BackgroundJobs.enqueue(queue, kind, run)
            Decision.REJECT -> return false
        }
        return true
    }

    private fun start(j: Kind, url: String, timeoutMs: Long = TIMEOUT_MS) {
        if (!UrlPolicy.isInstagramContentUrl(url)) {
            listener.onBackgroundFailed(j.name.lowercase())
            return
        }
        main.removeCallbacks(timeout)
        if (job != null && job != j) fail(next = false)   // replaced: the old one reports failure
        job = j
        load(url, mobile = j == Kind.SAVE)
        main.postDelayed(timeout, timeoutMs)
    }

    /** Loads a page for the current job (the job's overall timeout keeps running). */
    private fun load(url: String, mobile: Boolean) {
        requested = false
        loadGen++
        // The saved / collection pages list what we need only to desktop browsers; reel pages use the phone layout.
        web.settings.userAgentString = if (mobile) mobileUserAgent else DESKTOP_USER_AGENT
        web.visibility = View.VISIBLE
        web.onResume()
        web.loadUrl(url)
    }

    private fun finish(next: Boolean = true) {
        main.removeCallbacks(timeout)
        job = null
        saveTo = null
        web.loadUrl("about:blank")
        // Idle: not drawn every frame behind the column (the render thread composites every
        // visible WebView, covered or not), and its page counts as hidden.
        web.visibility = View.INVISIBLE
        web.onPause()
        loadGen++
        if (next && queue.isNotEmpty()) main.post { drain() }
    }

    /** Starts the next queued job once the view is free. */
    private fun drain() {
        if (job != null || queue.isEmpty()) return
        val (_, run) = queue.first()
        queue = queue.drop(1)
        run()
    }

    private fun fail(next: Boolean = true) {
        val j = job ?: return
        val s = saveTo
        finish(next)
        when (j) {
            Kind.SAVE -> listener.onBackgroundSave(saveCode, false, false, saveToggle)
            Kind.SAVE_TO -> if (s != null) listener.onBackgroundSaveTo(s.code, s.name, false, s.saved)
            else -> listener.onBackgroundFailed(j.name.lowercase())
        }
    }

    private fun succeedSaveTo(s: SaveTo) {
        finish()
        listener.onBackgroundSaveTo(s.code, s.name, true, true)
    }

    fun destroy() {
        main.removeCallbacks(timeout)
        queue = emptyList()
        web.destroy()
    }

    // ---- PageBridge.Listener ----

    override fun onComments(items: List<PageBridge.Comment>) = Unit

    override fun onCollections(items: List<PageBridge.Collection>) {
        if (job != Kind.COLLECTIONS) return
        finish()
        if (items.isEmpty()) listener.onBackgroundFailed("collections") else listener.onBackgroundCollections(items)
    }

    override fun onPlaylist(urls: List<String>) {
        if (job != Kind.PLAYLIST) return
        finish()
        if (urls.isEmpty()) listener.onBackgroundFailed("playlist") else listener.onBackgroundPlaylist(urls)
    }

    override fun onSaveState(state: PageBridge.SaveState) {
        if (job == Kind.SAVE_TO) {
            val s = saveTo ?: return
            if (s.step != Step.REEL || state.code != s.code) return
            if (!state.ok || !state.saved) return fail()
            s.saved = true
            s.fresh = !state.was
            s.step = Step.THUMB
            load(SaveToPlan.allPostsUrl(s.user), mobile = false)
            return
        }
        if (job != Kind.SAVE || state.code != saveCode) return
        val toggled = saveToggle
        finish()
        listener.onBackgroundSave(state.code, state.ok, state.saved, toggled)
    }

    override fun onSaveTo(reply: PageBridge.SaveToReply) {
        val s = saveTo ?: return
        if (job != Kind.SAVE_TO) return
        when {
            reply.step == "thumb" && s.step == Step.THUMB -> {
                s.thumb = reply.src
                // Already saved before: only an exact thumbnail match may pick the tile.
                if (s.thumb.isEmpty() && !s.fresh) return fail()
                s.step = Step.COLLECTION
                load(s.url, mobile = false)
            }
            reply.step == "present" && s.step == Step.COLLECTION -> succeedSaveTo(s)   // nothing clicked
            reply.step == "tiles" && s.step == Step.COLLECTION -> {
                if (!reply.ok) return fail()
                val i = SaveToPlan.chooseTile(reply.srcs, s.thumb, s.fresh)
                if (i < 0) return fail()
                s.step = Step.PICK
                call("saveToPick($i)")
            }
            reply.step == "added" && s.step == Step.PICK -> {
                if (!reply.ok) return fail()
                s.step = Step.VERIFY
                load(s.url, mobile = false)
            }
            reply.step == "verify" && s.step == Step.VERIFY -> if (reply.ok) succeedSaveTo(s) else fail()
        }
    }

    override fun onActionFailed(name: String) {
        if ((name == "collections" && job == Kind.COLLECTIONS) || (name == "playlist" && job == Kind.PLAYLIST)) fail()
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L
        const val SAVE_TO_TIMEOUT_MS = 40_000L
        const val DESKTOP_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/157.0.0.0 Safari/537.36"
    }
}
