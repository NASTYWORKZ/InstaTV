package com.instatv.app

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Instagram's own web endpoints (docs/ig-web-api-notes.md), called with fetch() from a tiny hidden
 * WebView parked on https://www.instagram.com/robots.txt: cookies, user agent and origin are the
 * browser's own; no token ever reaches Kotlin. Replies come back through a JS bridge, are parsed off
 * the main thread by [IgParse] and delivered on the main thread.
 *
 * Safety: one request at a time with a short gap between them, a timeout per request, and a breaker:
 * HTTP 401/403/429, a login / challenge redirect, or two unusable replies in a row stop all calls for
 * good ([refused]) and tell the [Listener]. Writes are never retried.
 */
@SuppressLint("SetJavaScriptEnabled")
class IgApi(context: Context, host: ViewGroup, setup: (WebView) -> Unit, private val listener: Listener) {

    interface Listener {
        /** hard: Instagram refused us (remembered); false: unusable replies, this session only. */
        fun onApiRefused(hard: Boolean)
    }

    private class Call(
        val id: Int,
        val spec: JSONObject,
        val write: Boolean,
        val soft: Boolean,      // optional feature: a non-200 / unparseable reply does not count towards the breaker
        val parse: (String) -> Any?,
        val done: (Any?) -> Unit,
    )

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val script: String = context.assets.open("igapi.js").bufferedReader().use { it.readText() }
    private val web: WebView = WebView(context)
    private val queue = ArrayDeque<Call>()
    private var inFlight: Call? = null
    private var nextId = 1
    private var ready = false
    private val streak = BadStreak(MAX_BAD_IN_ROW)
    private var lastDone = 0L
    private var destroyed = false
    private val timeout = Runnable { inFlight?.let { finish(it, null, bad = true) } }
    private val pumpRunnable = Runnable { pump() }

    /** Set once Instagram refused us; nothing is sent after that. */
    var refused = false
        private set

    init {
        web.isFocusable = false
        web.isFocusableInTouchMode = false
        web.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        web.visibility = View.INVISIBLE
        host.addView(web, 0, FrameLayout.LayoutParams(1, 1))
        setup(web)
        web.settings.apply {
            mediaPlaybackRequiresUserGesture = true
            blockNetworkImage = true
            loadsImagesAutomatically = false
        }
        web.addJavascriptInterface(Native(), "InstaTVApi")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.toString() != PARK_URL   // the park page only; it never navigates itself

            override fun onPageFinished(view: WebView, url: String?) {
                if (url != PARK_URL) return
                web.evaluateJavascript(script) { r ->
                    ready = r == "true"
                    if (ready) pump()
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                ready = false
                inFlight?.let { finish(it, null, bad = false) }
                return true   // the activity's main WebView handler recreates everything
            }
        }
        web.loadUrl(PARK_URL)
    }

    // ---- reads ----

    fun feed(after: String?, seen: List<String>, cb: (Page<Reel>?) -> Unit) {
        val seenJson = JSONArray().also { a -> seen.take(20).forEach { a.put(JSONObject().put("id", it)) } }.toString()
        val vars = JSONObject()
            .put("after", after ?: JSONObject.NULL)
            .put("before", JSONObject.NULL)
            .put("data", JSONObject().put("container_module", "clips_viewer_clips_tab").put("seen_reels", seenJson))
            .put("first", 10)
            .put("last", JSONObject.NULL)
            .put("__relay_internal__pv__PolarisReelsRecoDebugOverlayEnabledrelayprovider", false)
            .put("__relay_internal__pv__PolarisShortDramaEnabledrelayprovider", true)
            .put("__relay_internal__pv__PolarisThreadsStyleCommentsEnabledrelayprovider", false)
        gql("PolarisClipsTabRootPaginationQuery", DOC_FEED, vars, write = false, parse = IgParse::feedPage, cb = cb)
    }

    fun comments(pk: String, cb: (List<Comment>?) -> Unit) {
        if (!PK.matches(pk)) return cb(null)
        rest("/api/v1/media/$pk/comments/?can_support_threading=true&permalink_enabled=false", IgParse::comments, cb)
    }

    fun collections(cb: (Page<IgCollection>?) -> Unit) {
        val vars = JSONObject()
            .put("collection_types", JSONArray(listOf("ALL_MEDIA_AUTO_COLLECTION", "MEDIA")))
            .put("first", 24)
        gql("PolarisProfileSavedTabContentQuery", DOC_COLLECTIONS, vars, write = false, parse = IgParse::collections, cb = cb)
    }

    /** Items of collection [id] ([IgCollection.all] = every saved post), continuing at [maxId]. */
    fun collectionItems(c: IgCollection, maxId: String?, cb: (Page<Reel>?) -> Unit) {
        if (!c.all && !PK.matches(c.id)) return cb(null)
        val base = if (c.all) "/api/v1/feed/saved/posts/" else "/api/v1/feed/collection/${c.id}/posts/"
        val q = if (maxId != null) "?max_id=" + java.net.URLEncoder.encode(maxId, "UTF-8") else ""
        rest(base + q, IgParse::mediaPage, cb)
    }

    /**
     * Videos the user liked, in the site's order, continuing at [cursor] (null = first page). The likes
     * list is the site's Bloks screen (REST /api/v1/feed/liked/ refuses web clients); it names the items
     * only, so each video's media is read with /api/v1/media/<pk>/info/, [LIKED_CHUNK] per returned
     * page. The cursor (JSON) holds the items not read yet and the params of the next Bloks page.
     */
    fun likedItems(cursor: String?, cb: (Page<Reel>?) -> Unit) {
        val st = try { cursor?.let { JSONObject(it) } } catch (e: Exception) { null }
        val pending = ArrayList<String>()
        st?.optJSONArray("pending")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { PK.matches(it) }?.let { pending.add(it) } }
        val next = st?.optString("next", "")?.takeIf { it.isNotEmpty() }
        if (pending.isNotEmpty()) return likedChunk(pending, next, cb)
        if (cursor != null && next == null) {
            main.post { cb(Page(emptyList(), null, false)) }
            return
        }
        val spec = JSONObject().put("kind", "bloks")
        if (next == null) {
            spec.put("appid", "com.instagram.privacy.activity_center.liked_media_screen").put("type", "app").put("params", JSONObject())
        } else {
            val p = try { JSONObject(next) } catch (e: Exception) { main.post { cb(null) }; return }
            spec.put("appid", "com.instagram.privacy.activity_center.liked_next").put("type", "action").put("params", p)
        }
        enqueue(spec, write = false, soft = true, parse = IgParse::likedBloks) { list: LikedList? ->
            if (list == null) return@enqueue cb(null)
            val videos = list.refs.filter { it.video }
            likedChunk(videos.map { it.pk }, list.next, cb, skipped = list.refs.size - videos.size)
        }
    }

    /** One reel read again (fresh video URLs, e.g. after they expired), or null. Not marked liked. */
    fun reelInfo(pk: String, cb: (Reel?) -> Unit) {
        if (!PK.matches(pk)) return cb(null)
        rest("/api/v1/media/$pk/info/", { IgParse.mediaPage(it).items.firstOrNull() }, cb, soft = true)
    }

    /** [skipped]: photos dropped from the reply this chunk starts (counted on its page only). */
    private fun likedChunk(pending: List<String>, next: String?, cb: (Page<Reel>?) -> Unit, skipped: Int = 0) {
        val take = pending.take(LIKED_CHUNK)
        val left = pending.drop(LIKED_CHUNK)
        val out = ArrayList<Reel>()
        fun finishChunk() {
            if (refused) return cb(null)
            val more = left.isNotEmpty() || next != null
            val c = JSONObject().put("pending", JSONArray(left)).put("next", next ?: "").toString()
            cb(Page(out, if (more) c else null, more, skipped))
        }
        fun step(i: Int) {
            if (i >= take.size) return finishChunk()
            rest("/api/v1/media/${take[i]}/info/", IgParse::likedInfo, { r: Reel? ->
                r?.let { out.add(it) }
                step(i + 1)
            }, soft = true)
        }
        step(0)
    }

    // ---- writes (sent only from a user's OK on the matching panel control; never retried) ----

    fun setLiked(reel: Reel, like: Boolean, cb: (Boolean) -> Unit) {
        val input = JSONObject().put("media_id", reel.pk).put("tracking_token", reel.trackingToken)
        if (like) input.put("container_module", CONTAINER)
        if (like) mutate("usePolarisLikeMediaXIGLikeMutation", DOC_LIKE, input, "xig_media_like", cb)
        else mutate("usePolarisLikeMediaXIGUnlikeMutation", DOC_UNLIKE, input, "xig_media_unlike", cb)
    }

    fun setSaved(reel: Reel, save: Boolean, cb: (Boolean) -> Unit) {
        val input = JSONObject().put("media_id", reel.pk)
        if (save) {
            input.put("container_module", CONTAINER)
            if (reel.inventorySource.isNotEmpty()) input.put("inventory_source", reel.inventorySource)
            if (reel.loggingToken.isNotEmpty()) input.put("logging_info_token", reel.loggingToken)
            mutate("usePolarisSaveMediaSaveMutation", DOC_SAVE, input, "xig_media_save", cb)
        } else {
            mutate("usePolarisSaveMediaUnsaveMutation", DOC_UNSAVE, input, "xig_media_unsave", cb)
        }
    }

    fun addToCollection(reel: Reel, c: IgCollection, cb: (Boolean) -> Unit) {
        if (c.all || !PK.matches(c.id)) return cb(false)
        val input = JSONObject().put("collection_id", c.id).put("media_id", reel.pk)
        mutate("usePolarisMediaSaveToCollectionAddMediaMutation", DOC_ADD_TO_COLLECTION, input, "xig_media_collection_add_media", cb)
    }

    fun setCommentLiked(comment: Comment, like: Boolean, cb: (Boolean) -> Unit) {
        if (!PK.matches(comment.pk) || comment.caption) return cb(false)
        val input = JSONObject().put("comment_id", comment.pk)
        if (like) mutate("usePolarisCommentLikeMutation", DOC_COMMENT_LIKE, input, "xig_comment_like", cb)
        else mutate("usePolarisCommentUnlikeMutation", DOC_COMMENT_UNLIKE, input, "xig_comment_unlike", cb)
    }

    // ---- plumbing ----

    private fun mutate(name: String, doc: String, input: JSONObject, root: String, cb: (Boolean) -> Unit) {
        if (!PK.matches(input.optString("media_id", "0")) && !input.has("comment_id")) return cb(false)
        gql(name, doc, JSONObject().put("input", input), write = true, parse = { IgParse.mutationOk(it, root) }) { ok -> cb(ok == true) }
    }

    private fun <T> gql(name: String, doc: String, vars: JSONObject, write: Boolean, parse: (String) -> T, cb: (T?) -> Unit) {
        val spec = JSONObject().put("kind", "gql").put("name", name).put("doc", doc).put("vars", vars)
        enqueue(spec, write, false, parse, cb)
    }

    private fun <T> rest(path: String, parse: (String) -> T, cb: (T?) -> Unit, soft: Boolean = false) {
        enqueue(JSONObject().put("kind", "rest").put("path", path), false, soft, parse, cb)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> enqueue(spec: JSONObject, write: Boolean, soft: Boolean, parse: (String) -> T, cb: (T?) -> Unit) {
        if (refused || destroyed) {
            main.post { cb(null) }
            return
        }
        if (queue.size >= MAX_QUEUE) {
            main.post { cb(null) }
            return
        }
        queue.addLast(Call(nextId++, spec, write, soft, parse) { cb(it as T?) })
        pump()
    }

    private fun pump() {
        if (refused || destroyed || !ready || inFlight != null || queue.isEmpty()) return
        val wait = lastDone + GAP_MS - SystemClock.uptimeMillis()
        if (wait > 0) {
            main.removeCallbacks(pumpRunnable)
            main.postDelayed(pumpRunnable, wait)
            return
        }
        val c = queue.removeFirst()
        inFlight = c
        main.postDelayed(timeout, TIMEOUT_MS)
        Log.i(TAG, "call ${c.id} ${c.spec.optString("name").ifEmpty { c.spec.optString("appid").substringAfterLast('.') }.ifEmpty { c.spec.optString("path").substringBefore('?') }}")
        web.evaluateJavascript("(function(){try{return IgApi.run(${c.id}," + c.spec.toString() + ")}catch(e){return false}})()") { r ->
            if (r != "true" && inFlight === c) finish(c, null, bad = true)
        }
    }

    /** Main thread. [result] null = failed; [bad] counts towards the breaker. */
    private fun finish(c: Call, result: Any?, bad: Boolean) {
        if (inFlight !== c) return
        main.removeCallbacks(timeout)
        inFlight = null
        lastDone = SystemClock.uptimeMillis()
        if (bad) {
            web.evaluateJavascript("(function(){try{return IgApi.reset()}catch(e){return false}})()", null)
            if (streak.bad()) {
                refuse("unusable replies", hard = false, current = c)
                return
            }
        } else if (result != null) {
            streak.good()
        }
        c.done(result)
        pump()
    }

    /** Stops every call for good: refused is set and the queue cleared before any callback runs. */
    private fun refuse(reason: String, hard: Boolean, current: Call) {
        if (refused) return
        refused = true
        Log.w(TAG, "refused: $reason")
        main.removeCallbacks(timeout)
        val pending = queue.toList()
        queue.clear()
        inFlight = null
        current.done(null)
        pending.forEach { it.done(null) }
        listener.onApiRefused(hard)
    }

    private fun onReply(id: Int, status: Int, url: String, redirected: Boolean, body: String) {
        val c = inFlight
        if (c == null || c.id != id) return
        Log.i(TAG, "reply $id status=$status len=${body.length}")
        when (ApiBreaker.verdict(status, isLoginUrl(url), c.write, c.soft)) {
            ApiBreaker.Verdict.REFUSE -> refuse(if (status == -1) "refused" else "http $status", hard = true, current = c)
            ApiBreaker.Verdict.COUNT -> finish(c, null, bad = true)
            ApiBreaker.Verdict.IGNORE -> finish(c, null, bad = false)
            ApiBreaker.Verdict.PARSE -> io.execute {
                val (value, bad) = try {
                    Pair(c.parse(body), false)
                } catch (e: IgParse.BadResponse) {
                    Pair(null, true)
                } catch (e: Exception) {
                    Pair(null, true)
                }
                main.post {
                    if (ApiBreaker.loginRequired(body, parseFailed = bad, write = c.write, ok = value == true)) {
                        if (inFlight === c) {
                            refuse("login required", hard = true, current = c)
                        }
                    } else {
                        finish(c, value, bad && !c.soft)
                    }
                }
            }
        }
    }

    fun destroy() {
        destroyed = true
        main.removeCallbacks(timeout)
        main.removeCallbacks(pumpRunnable)
        queue.clear()
        inFlight = null
        io.shutdown()
        web.destroy()
    }

    /** Public so WebView's JavaScript bridge can reflect on it; only [reply] is exposed. */
    inner class Native {
        @JavascriptInterface
        fun reply(id: Int, status: Int, url: String?, redirected: Boolean, body: String?) {
            if ((body?.length ?: 0) > MAX_BODY) {
                main.post { inFlight?.takeIf { it.id == id }?.let { finish(it, null, bad = true) } }
                return
            }
            val b = body ?: ""
            val u = url ?: ""
            main.post {
                // Only trust replies while the bridge page is the park page itself.
                if (web.url == PARK_URL) onReply(id, status, u, redirected, b)
            }
        }
    }

    companion object {
        private const val TAG = "InstaTV-Api"
        const val PARK_URL = "https://www.instagram.com/robots.txt"
        private const val CONTAINER = "clips_viewer_clips_tab"
        private const val TIMEOUT_MS = 25_000L
        private const val GAP_MS = 400L
        private const val MAX_QUEUE = 8
        private const val MAX_BAD_IN_ROW = 2
        private const val LIKED_CHUNK = 3
        private const val MAX_BODY = 8_000_000
        private val PK = Regex("^[0-9]{1,30}$")

        // Doc ids as used by instagram.com on 2026-11-22 (see docs/ig-web-api-notes.md).
        const val DOC_FEED = "40684727481141196"
        const val DOC_COLLECTIONS = "27584326974521636"
        const val DOC_LIKE = "27182485238052618"
        const val DOC_UNLIKE = "27345296031770102"
        const val DOC_SAVE = "27365486596441074"
        const val DOC_UNSAVE = "27371251859134880"
        const val DOC_ADD_TO_COLLECTION = "39663440886576281"
        const val DOC_COMMENT_LIKE = "25746541371686622"
        const val DOC_COMMENT_UNLIKE = "26466515576331833"

        private val SESSION = Regex("(?:^|;\\s*)sessionid=[^;\\s]")

        /** A session cookie exists (its value is never read out or logged). */
        fun hasSession(): Boolean =
            CookieManager.getInstance().getCookie("https://www.instagram.com")?.let { SESSION.containsMatchIn(it) } == true

        fun isLoginUrl(url: String?): Boolean {
            val p = try { java.net.URI(url ?: return false).rawPath ?: "" } catch (e: Exception) { return false }
            return p.startsWith("/accounts/login") || p.startsWith("/challenge") || p.startsWith("/checkpoint")
        }
    }
}
