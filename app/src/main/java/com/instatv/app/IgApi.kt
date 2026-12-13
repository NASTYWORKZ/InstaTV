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
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.Future

data class SearchUser(val id: String, val username: String, val name: String)

/**
 * Instagram's own web endpoints (docs/ig-web-api-notes.md), called with fetch() from a tiny hidden
 * WebView parked on https://www.instagram.com/robots.txt: cookies, user agent and origin are the
 * browser's own; no token ever reaches Kotlin. Replies come back through a JS bridge, are parsed off
 * the main thread by [IgParse] and delivered on the main thread.
 *
 * Requests are serial and paced. Transport failures can retry reads once. An Instagram refusal or
 * repeated unusable replies from required endpoints stop the API and notify the [Listener].
 */
@SuppressLint("SetJavaScriptEnabled")
class IgApi(
    private val context: Context,
    private val host: ViewGroup,
    private val setup: (WebView) -> Unit,
    private val listener: Listener,
) {

    interface Listener {
        /** [IgApi.refusalReason] is set before the listener runs. */
        fun onApiRefused(hard: Boolean)
    }

    private class Call(
        var spec: JSONObject,
        val write: Boolean,
        val soft: Boolean,
        val parse: (String) -> Any?,
        val fallback: JSONObject?,
        val done: (Any?) -> Unit,
    ) {
        var attempts = 0
    }

    private class BridgePage(val id: Int, val view: WebView) {
        var injecting = false
        var ready = false
        var resetSessionData = false
    }

    private class Attempt(val id: Int, val pageId: Int, val call: Call) {
        var received = false
        var parsing: Future<*>? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val script: String = context.assets.open("igapi.js").bufferedReader().use { it.readText() }
    private val queue = ArrayDeque<Call>()
    private val usernames = object : LinkedHashMap<String, String>(MAX_CACHED_USERS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > MAX_CACHED_USERS
    }
    private var bridge: BridgePage? = null
    private var inFlight: Attempt? = null
    private var nextAttemptId = 1
    private var nextPageId = 1
    private var parkAttempts = 0
    private val streak = BadStreak(MAX_BAD_IN_ROW)
    private var nextPumpAt = 0L
    private var destroyed = false
    private val requestTimeout = Runnable {
        inFlight?.let { a ->
            val page = bridge
            if (a.received) finish(a, null)
            else if (page != null) loseBridge(page)
        }
    }
    private val parkTimeout = Runnable { bridge?.takeUnless { it.ready }?.let(::loseBridge) }
    private val startupDeadline = Runnable { failStartup() }
    private val pumpRunnable = Runnable { pump() }

    var refusalReason: ApiBreaker.Refusal? = null
        private set
    val refused: Boolean get() = refusalReason != null

    private fun openBridge() {
        if (parkAttempts == 0) main.postDelayed(startupDeadline, STARTUP_MS)
        parkAttempts++
        val view = WebView(context)
        val page = BridgePage(nextPageId++, view)
        bridge = page
        view.isFocusable = false
        view.isFocusableInTouchMode = false
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.visibility = View.INVISIBLE
        setup(view)
        view.settings.apply {
            mediaPlaybackRequiresUserGesture = true
            blockNetworkImage = true
            loadsImagesAutomatically = false
        }
        view.addJavascriptInterface(Native(page.id), "InstaTVApi")
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (request.isForMainFrame && url == PARK_URL) return false
                if (request.isForMainFrame) main.post { unexpectedNavigation(page, url) }
                return true
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) unexpectedNavigation(page, request.url.toString())
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (bridge !== page || !request.isForMainFrame) return
                val reason = ApiBreaker.refusalForStatus(response.statusCode, soft = false)
                    ?: ApiBreaker.refusalForUrl(request.url.toString())
                if (reason != null) refuse(reason) else loseBridge(page)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (bridge !== page) return
                val currentUrl = view.url
                if (url != PARK_URL || currentUrl != PARK_URL) {
                    unexpectedNavigation(page, if (url != PARK_URL) url else currentUrl)
                    return
                }
                if (page.injecting) return
                page.injecting = true
                try {
                    view.evaluateJavascript(script) { result ->
                        if (bridge !== page) return@evaluateJavascript
                        if (result == "true" && view.url == PARK_URL) {
                            page.ready = true
                            clearStartup()
                            schedulePump()
                        } else {
                            loseBridge(page)
                        }
                    }
                } catch (e: RuntimeException) {
                    loseBridge(page)
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                loseBridge(page)
                return true
            }
        }
        host.addView(view, 0, FrameLayout.LayoutParams(1, 1))
        main.postDelayed(parkTimeout, PARK_ATTEMPT_MS)
        view.loadUrl(PARK_URL)
    }

    private fun unexpectedNavigation(page: BridgePage, url: String?) {
        if (bridge !== page) return
        val reason = ApiBreaker.refusalForUrl(url)
        if (reason != null) refuse(reason) else loseBridge(page)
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
        // Fire TV on Android 9 can decode an animated WebP yet render a blank tile.
        val preferGif = android.os.Build.VERSION.SDK_INT == 28
        rest("/api/v1/media/$pk/comments/?can_support_threading=true&permalink_enabled=false",
            { IgParse.comments(it, preferGif) }, cb)
    }

    /** Account suggestions in Instagram's order. Null means the search could not be completed. */
    fun searchUsers(query: String, cb: (List<SearchUser>?) -> Unit) {
        val q = query.trim().removePrefix("@").trim()
        if (q.isEmpty()) { main.post { cb(emptyList()) }; return }
        if (q.length > MAX_QUERY) { main.post { cb(null) }; return }
        val vars = JSONObject().put("hasQuery", true).put("data", JSONObject()
            .put("context", "blended").put("include_reel", "true").put("query", q)
            .put("rank_token", "").put("search_surface", "web_top_search"))
        val spec = gqlSpec("PolarisSearchBoxRefetchableQuery", DOC_SEARCH, vars)
            .put("route", "comet.igweb.PolarisExploreRoute")
            .put("root", "xdt_api__v1__fbsearch__topsearch_connection")
        val fallback = restSpec("/web/search/topsearch/?context=blended&include_reel=false&query=" + URLEncoder.encode(q, "UTF-8"))
        enqueue(spec, write = false, soft = true, parse = IgParse::searchUsers, fallback = fallback) { users ->
            users?.forEach { usernames[it.id] = it.username }
            cb(users)
        }
    }

    private var profile: ProfileGrid? = null

    fun cancelProfile() {
        profile?.destroy()
        profile = null
    }

    /** Resolve visible grid links a few at a time, using the same media reader as history. */
    fun userReels(id: String, after: String?, cb: (Page<Reel>?) -> Unit) {
        val username = usernames[id]
        if (username == null || refused || destroyed) return cb(null)
        fun chunk(ids: List<String>) {
            val items = arrayListOf<Reel>()
            val take = ids.take(if (after == null) 1 else 2)
            fun step(i: Int) {
                if (destroyed || refused) return cb(null)
                if (i == take.size) {
                    val left = ids.drop(i)
                    return cb(Page(items, left.takeIf { it.isNotEmpty() }?.joinToString(","), left.isNotEmpty(), i - items.size))
                }
                reelInfo(take[i]) { r ->
                    if (r != null && r.user.equals(username, ignoreCase = true)) items.add(r)
                    step(i + 1)
                }
            }
            step(0)
        }
        if (after != null) return chunk(after.split(',').take(24).filter { PK.matches(it) })
        cancelProfile()
        profile = ProfileGrid(host, setup, username) { ids ->
            profile = null
            if (ids == null) cb(null) else chunk(ids)
        }.also { it.start() }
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
        val q = if (maxId != null) "?max_id=" + URLEncoder.encode(maxId, "UTF-8") else ""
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
        enqueue(gqlSpec(name, doc, vars), write, false, parse, cb = cb)
    }

    private fun gqlSpec(name: String, doc: String, vars: JSONObject): JSONObject =
        JSONObject().put("kind", "gql").put("name", name).put("doc", doc).put("vars", vars)

    private fun <T> rest(path: String, parse: (String) -> T, cb: (T?) -> Unit, soft: Boolean = false) {
        enqueue(restSpec(path), false, soft, parse, cb = cb)
    }

    private fun restSpec(path: String): JSONObject = JSONObject().put("kind", "rest").put("path", path)

    @Suppress("UNCHECKED_CAST")
    private fun <T> enqueue(
        spec: JSONObject,
        write: Boolean,
        soft: Boolean,
        parse: (String) -> T,
        fallback: JSONObject? = null,
        cb: (T?) -> Unit,
    ) {
        if (Looper.myLooper() != main.looper) {
            main.post { enqueue(spec, write, soft, parse, fallback, cb) }
            return
        }
        if (refused || destroyed || queue.size >= MAX_QUEUE) {
            main.post { cb(null) }
            return
        }
        queue.addLast(Call(spec, write, soft, parse, fallback) { cb(it as T?) })
        schedulePump()
    }

    private fun pump() {
        if (refused || destroyed || inFlight != null || queue.isEmpty()) return
        val page = bridge
        if (page == null) {
            try {
                openBridge()
            } catch (e: RuntimeException) {
                Log.w(TAG, "could not open API bridge", e)
                releaseBridge()
                parkFailed()
            }
            return
        }
        if (!page.ready) return
        if (page.view.url != PARK_URL) { loseBridge(page); return }
        val c = queue.removeFirst()
        val a = Attempt(nextAttemptId++, page.id, c)
        inFlight = a
        c.attempts++
        main.postDelayed(requestTimeout, REQUEST_TIMEOUT_MS)
        val reset = page.resetSessionData
        page.resetSessionData = false
        try {
            page.view.evaluateJavascript("(function(){try{return IgApi.run(${a.id},${c.spec},$reset)}catch(e){return false}})()") { r ->
                if (r != "true" && inFlight === a && !a.received) loseBridge(page)
            }
        } catch (e: RuntimeException) {
            loseBridge(page)
        }
    }

    private fun schedulePump(delay: Long = 0L) {
        val now = SystemClock.uptimeMillis()
        nextPumpAt = maxOf(nextPumpAt, now + delay)
        main.removeCallbacks(pumpRunnable)
        if (!destroyed && !refused && inFlight == null && queue.isNotEmpty()) {
            main.postAtTime(pumpRunnable, nextPumpAt)
        }
    }

    private fun clearStartup() {
        main.removeCallbacks(parkTimeout)
        main.removeCallbacks(startupDeadline)
        parkAttempts = 0
    }

    private fun releaseBridge() {
        val view = bridge?.view ?: return
        bridge = null
        main.removeCallbacks(parkTimeout)
        host.removeView(view)
        view.destroy()
    }

    private fun loseBridge(page: BridgePage) {
        if (bridge !== page) return
        releaseBridge()
        if (!page.ready) {
            parkFailed()
            return
        }
        schedulePump(RECOVERY_GAP_MS)
        inFlight?.let { a ->
            // A reply already delivered to the parser remains valid after the renderer exits.
            if (!a.received) finish(a, null, retry = true)
        }
    }

    private fun parkFailed() {
        if (parkAttempts >= MAX_PARK_ATTEMPTS) failStartup() else schedulePump(RECOVERY_GAP_MS)
    }

    private fun failStartup() {
        Log.w(TAG, "API bridge did not become ready")
        releaseBridge()
        clearStartup()
        failQueue()
    }

    private fun clearAttempt() {
        main.removeCallbacks(requestTimeout)
        inFlight?.parsing?.cancel(false)
        inFlight = null
    }

    private fun finish(a: Attempt, result: Any?, bad: Boolean = false, retry: Boolean = false, fallback: Boolean = false) {
        if (inFlight !== a) return
        val c = a.call
        if (ApiBreaker.canRetry(c.write, c.attempts)) {
            val alternate = c.fallback?.takeIf { fallback }
            if (retry || alternate != null) {
                if (alternate != null) c.spec = alternate
                clearAttempt()
                queue.addFirst(c)
                schedulePump(RETRY_GAP_MS)
                return
            }
        }
        if (bad && ApiBreaker.countsUnusable(c.write, c.soft)) {
            bridge?.resetSessionData = true
            if (streak.bad()) {
                refuse(ApiBreaker.Refusal.UNUSABLE_REPLIES)
                return
            }
        } else if (result != null && result != false) {
            streak.good()
        }
        clearAttempt()
        schedulePump(GAP_MS)
        c.done(result)
    }

    private fun failQueue(current: Call? = null) {
        main.removeCallbacks(pumpRunnable)
        val pending = queue.toList()
        queue.clear()
        current?.done?.invoke(null)
        pending.forEach { it.done(null) }
    }

    private fun refuse(reason: ApiBreaker.Refusal) {
        if (refused || destroyed) return
        cancelProfile()
        refusalReason = reason
        Log.w(TAG, "refused: $reason")
        val current = inFlight?.call
        clearAttempt()
        clearStartup()
        releaseBridge()
        failQueue(current)
        if (!destroyed) listener.onApiRefused(reason != ApiBreaker.Refusal.UNUSABLE_REPLIES)
    }

    private fun onReply(a: Attempt, status: Int, url: String?, body: String?) {
        a.received = true
        Log.i(TAG, "reply ${a.id} status=$status len=${body?.length ?: 0}")
        val c = a.call
        val refusal = if (status == 429) ApiBreaker.Refusal.RATE_LIMITED else ApiBreaker.refusalForUrl(url)
            ?: ApiBreaker.refusalForStatus(status, soft = true)
        if (refusal != null) { refuse(refusal); return }
        val verdict = ApiBreaker.verdict(status, loginUrl = false, write = c.write, soft = c.soft)
        if (verdict == ApiBreaker.Verdict.RETRY) { finish(a, null, retry = true); return }
        val alternateStatus = status in FALLBACK_STATUSES
        if (verdict == ApiBreaker.Verdict.IGNORE && status !in 400..499 && !alternateStatus) {
            finish(a, null)
            return
        }
        a.parsing = io.submit {
            val parse = verdict == ApiBreaker.Verdict.PARSE
            val text = body?.takeIf { it.length <= MAX_BODY }
            var badResponse = parse
            val value = if (parse && text != null) try {
                c.parse(text).also { badResponse = false }
            } catch (e: Exception) {
                null
            } else null
            val bodyRefusal = if (value == null || value == false) text?.let(ApiBreaker::refusalForBody) else null
            main.post {
                if (inFlight !== a) return@post
                val reason = bodyRefusal ?: ApiBreaker.refusalForStatus(status, c.soft)
                if (reason != null) refuse(reason)
                else finish(a, value, bad = badResponse || verdict == ApiBreaker.Verdict.COUNT,
                    fallback = badResponse || alternateStatus)
            }
        }
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        main.removeCallbacksAndMessages(null)
        queue.clear()
        cancelProfile()
        usernames.clear()
        clearAttempt()
        releaseBridge()
        io.shutdownNow()
    }

    /** Public so WebView's JavaScript bridge can reflect on it; only [reply] is exposed. */
    inner class Native(private val pageId: Int) {
        @JavascriptInterface
        fun reply(id: Int, status: Int, url: String?, body: String?) {
            main.post {
                val a = inFlight ?: return@post
                val page = bridge ?: return@post
                if (a.id == id && !a.received && a.pageId == pageId && page.id == pageId && page.view.url == PARK_URL) {
                    onReply(a, status, url, body)
                }
            }
        }
    }

    companion object {
        private const val TAG = "InstaTV-Api"
        const val PARK_URL = "https://www.instagram.com/robots.txt"
        private const val CONTAINER = "clips_viewer_clips_tab"
        private const val STARTUP_MS = 15_000L
        private const val PARK_ATTEMPT_MS = 7_000L
        private const val MAX_PARK_ATTEMPTS = 2
        private const val REQUEST_TIMEOUT_MS = 11_000L // JavaScript aborts the fetch at 9 seconds
        private const val GAP_MS = 400L
        private const val RECOVERY_GAP_MS = 700L
        private const val RETRY_GAP_MS = 900L
        private const val MAX_QUEUE = 8
        private const val MAX_BAD_IN_ROW = 2
        private const val LIKED_CHUNK = 3
        private const val MAX_BODY = 8_000_000
        private const val MAX_QUERY = 100
        private const val MAX_CURSOR = 2000
        private const val MAX_CACHED_USERS = 120
        private val PK = Regex("^[0-9]{1,30}$")
        private val FALLBACK_STATUSES = setOf(404, 405, 410, 501, ApiBreaker.TOKENS_UNAVAILABLE)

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
        private const val DOC_SEARCH = "27706427925724183"

        private val SESSION = Regex("(?:^|;\\s*)sessionid=[^;\\s]")

        /** A session cookie exists (its value is never read out or logged). */
        fun hasSession(): Boolean =
            CookieManager.getInstance().getCookie("https://www.instagram.com")?.let { SESSION.containsMatchIn(it) } == true

        fun isLoginUrl(url: String?): Boolean = ApiBreaker.refusalForUrl(url) != null
    }
}
