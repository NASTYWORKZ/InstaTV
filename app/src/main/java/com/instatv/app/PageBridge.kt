package com.instatv.app

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject

/**
 * Injects assets/inject.css + assets/inject.js and talks to window.InstaTV.
 * Everything the page sends back is untrusted: parsed defensively, capped, URL-checked,
 * and delivered to [Listener] on the main thread.
 */
class PageBridge(private val webView: WebView, private val listener: Listener) {

    /** [media]: validated https image URL (GIF / sticker) or null; [likes]: display text such as "1,234". */
    data class Comment(
        val user: String,
        val text: String,
        val media: String? = null,
        val liked: Boolean = false,
        val likes: String = "",
        val likeable: Boolean = true,   // false for the caption (no per-comment Like control)
    )
    data class Collection(val name: String, val url: String, val cover: String? = null)
    /** [was]: the reel was already saved before this call (only meaningful with ok). */
    data class SaveState(val code: String, val ok: Boolean, val saved: Boolean, val was: Boolean = false)
    /** One step of the save-to job; [src] / [srcs]: validated image URLs (grid thumbnail / picker tiles, "" if not). */
    data class SaveToReply(val step: String, val ok: Boolean, val src: String = "", val srcs: List<String> = emptyList())

    interface Listener {
        fun onComments(items: List<Comment>)
        fun onCollections(items: List<Collection>)
        fun onPlaylist(urls: List<String>)   // post URLs of the opened collection
        fun onActionFailed(name: String)
        fun onVideoEnded() {}               // the current video reached its end (it loops on the page)
        fun onSaveState(state: SaveState) {}                            // background single-reel page
        fun onSaveTo(reply: SaveToReply) {}                             // background collection pages
    }

    private val main = Handler(Looper.getMainLooper())
    private val css: String by lazy { asset("inject.css") }
    private val script: String by lazy { asset("inject.js") }
    private val nativeBridge = Native()

    init {
        // With web message listeners, window.InstaTVNative exists only in frames at https://www.instagram.com
        // (the host UrlPolicy accepts), and only top-frame messages are taken. Older WebViews keep the
        // JavascriptInterface, which every frame (cross-origin iframes too) can call.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            val origins = setOf("https://www.instagram.com")
            WebViewCompat.addWebMessageListener(webView, "InstaTVNative", origins) { _, message, _, isMainFrame, _ ->
                if (!isMainFrame) return@addWebMessageListener
                val (kind, json) = UrlPolicy.unpackPageMessage(message.data, MAX_JSON_CHARS) ?: return@addWebMessageListener
                nativeBridge.post(kind, json)
            }
        } else {
            webView.addJavascriptInterface(nativeBridge, "InstaTVNative")
        }
    }

    /**
     * Call from onPageFinished and doUpdateVisitedHistory. Idempotent on the JS side. A page that is
     * already set up (in-page navigation, i.e. every reel change) only gets a tiny re-tag call instead
     * of the whole script and stylesheet again. The style text is only (re)written when it differs:
     * replacing a stylesheet re-matches the whole document, which costs a few hundred ms on a slow
     * TV stick.
     */
    fun inject() {
        webView.evaluateJavascript(QUICK_INJECT) { r -> if (r != "true") injectAll() }
    }

    private fun injectAll() {
        val styleJs = "(function(){try{var c=" + JSONObject.quote(css) + ";var s=document.getElementById('instatv-css');" +
            "if(!s){s=document.createElement('style');s.id='instatv-css';" +
            "(document.head||document.documentElement).appendChild(s);}" +
            "if(s.textContent!==c)s.textContent=c;}catch(e){}})();"
        webView.evaluateJavascript(styleJs + "\n" + script, null)
    }

    /** Runs InstaTV.act(name). Anything other than a literal true -> onActionFailed(name). */
    fun act(name: String) {
        if (name !in ACTIONS) {
            listener.onActionFailed(name)
            return
        }
        val js = "(function(){try{return window.InstaTV ? InstaTV.act(" + JSONObject.quote(name) +
            ") === true : false}catch(e){return false}})()"
        webView.evaluateJavascript(js) { result ->
            if (result != "true") listener.onActionFailed(name)
        }
    }

    fun requestComments() = request("comments")

    /** Like state of the current reel: true / false, or null when unknown. */
    fun likeState(cb: (Boolean?) -> Unit) {
        webView.evaluateJavascript("(function(){try{return window.InstaTV?InstaTV.likeState():''}catch(e){return ''}})()") { r ->
            cb(
                when (r) {
                    "\"liked\"" -> true
                    "\"unliked\"" -> false
                    else -> null
                },
            )
        }
    }

    /** Likes / unlikes comment [index] of the last scrape (Instagram's own per-comment control). */
    fun likeComment(index: Int) {
        webView.evaluateJavascript(
            "(function(){try{return window.InstaTV?InstaTV.likeComment($index,false)===true:false}catch(e){return false}})()",
        ) { result -> if (result != "true") listener.onActionFailed("likeComment") }
    }
    fun requestCollections() = request("collections")
    fun requestPlaylist() = request("playlist")

    /** The reply comes later through InstaTVNative (see init); an explicit false return means it could not start. */
    private fun request(fn: String) {
        val js = "(function(){try{return window.InstaTV ? InstaTV.$fn() !== false : false}" +
            "catch(e){return false}})()"
        webView.evaluateJavascript(js) { result ->
            if (result != "true") listener.onActionFailed(fn)
        }
    }

    private fun asset(name: String): String =
        webView.context.assets.open(name).bufferedReader().use { it.readText() }

    /** Public so WebView's JavaScript bridge can reflect on it. Only the fallback bridge (see init) exposes [post]. */
    inner class Native {
        /** Page-controlled data: on a binder thread via the fallback bridge, on the UI thread via the listener. */
        @JavascriptInterface
        fun post(kind: String?, json: String?) {
            if (kind == null || json == null || json.length > MAX_JSON_CHARS) return
            val deliver: (() -> Unit) = try {
                when (kind) {
                    "comments" -> parseComments(json).let { { listener.onComments(it) } }
                    "collections" -> parseCollections(json).let { { listener.onCollections(it) } }
                    "playlist" -> parsePlaylist(json).let { { listener.onPlaylist(it) } }
                    "ended" -> { { listener.onVideoEnded() } }
                    "saveState" -> parseSaveState(json)?.let { { listener.onSaveState(it) } } ?: return
                    "saveTo" -> parseSaveTo(json)?.let { { listener.onSaveTo(it) } } ?: return
                    else -> return
                }
            } catch (e: Exception) {
                return
            }
            main.post {
                // Only trust replies while the top page is Instagram itself.
                if (UrlPolicy.isInstagramContentUrl(webView.url)) deliver()
            }
        }
    }

    companion object {
        private const val QUICK_INJECT = "(function(){try{if(!window.InstaTV||!InstaTV.mark||" +
            "!document.getElementById('instatv-css'))return false;return InstaTV.mark()===true}catch(e){return false}})()"

        val ACTIONS = setOf(
            "next", "prev", "togglePlay", "like",
            "openComments", "closeOverlay", "goSearch",
        )
        const val MAX_COMMENTS = 50
        const val MAX_COLLECTIONS = 100
        const val MAX_PLAYLIST = 500
        private const val MAX_JSON_CHARS = 1_000_000

        /** Human-readable name for the failure toast. */
        fun label(name: String): String = when (name) {
            "next" -> "next reel"
            "prev" -> "previous reel"
            "togglePlay" -> "the video"
            "like" -> "Like"
            "save" -> "Save"
            "openComments", "comments" -> "comments"
            "closeOverlay" -> "Close"
            "goSearch" -> "Search"
            "collections" -> "collections"
            "likeComment" -> "that comment's Like"
            "playlist" -> "saved reels"
            else -> "that control"
        }

        private fun clean(s: String?, max: Int): String =
            (s ?: "").replace(Regex("\\s+"), " ").trim().take(max)

        fun parseComments(json: String): List<Comment> {
            val arr = JSONArray(json)
            val out = ArrayList<Comment>()
            for (i in 0 until arr.length()) {
                if (out.size >= MAX_COMMENTS) break
                val o = arr.optJSONObject(i) ?: continue
                val user = clean(o.optString("user", ""), 64)
                val text = clean(o.optString("text", ""), 2000)
                val media = o.optString("media", "").takeIf { UrlPolicy.isMediaUrl(it) }
                val likes = clean(o.optString("likes", ""), 16)
                if (text.isNotEmpty() || media != null) {
                    out.add(Comment(user, text, media, o.optBoolean("liked", false), likes, o.optBoolean("likeable", true)))
                }
            }
            return out
        }

        fun parseCollections(json: String): List<Collection> {
            val arr = JSONArray(json)
            val out = ArrayList<Collection>()
            val seen = HashSet<String>()
            for (i in 0 until arr.length()) {
                if (out.size >= MAX_COLLECTIONS) break
                val o = arr.optJSONObject(i) ?: continue
                val name = clean(o.optString("name", ""), 100)
                val url = o.optString("url", "")
                if (name.isEmpty() || !UrlPolicy.isInstagramContentUrl(url) || !seen.add(url)) continue
                val cover = o.optString("cover", "").takeIf { UrlPolicy.isMediaUrl(it) }
                out.add(Collection(name, url, cover))
            }
            return out
        }

        fun parsePlaylist(json: String): List<String> {
            val arr = JSONArray(json)
            val out = LinkedHashSet<String>()
            for (i in 0 until arr.length()) {
                if (out.size >= MAX_PLAYLIST) break
                val url = arr.opt(i) as? String ?: continue
                if (UrlPolicy.isInstagramContentUrl(url)) out.add(url)
            }
            return out.toList()
        }

        /** {"code": "<reel id>", "ok": bool, "saved": bool, "was": bool}; null if the code is not a plain reel id. */
        fun parseSaveState(json: String): SaveState? {
            val o = JSONObject(json)
            val code = o.optString("code", "")
            if (!REEL_CODE.matches(code)) return null
            return SaveState(code, o.optBoolean("ok", false), o.optBoolean("saved", false), o.optBoolean("was", false))
        }

        val SAVE_TO_STEPS = setOf("thumb", "present", "tiles", "added", "verify")
        const val MAX_TILES = 60

        /** {"step": ..., "ok": bool, "src": url, "srcs": [url|""]}; non-media URLs become "" (keeps tile order). */
        fun parseSaveTo(json: String): SaveToReply? {
            val o = JSONObject(json)
            val step = o.optString("step", "")
            if (step !in SAVE_TO_STEPS) return null
            val src = o.optString("src", "").takeIf { UrlPolicy.isMediaUrl(it) } ?: ""
            val arr = o.optJSONArray("srcs")
            val srcs = ArrayList<String>()
            if (arr != null) for (i in 0 until minOf(arr.length(), MAX_TILES)) {
                srcs.add((arr.opt(i) as? String)?.takeIf { UrlPolicy.isMediaUrl(it) } ?: "")
            }
            return SaveToReply(step, o.optBoolean("ok", false), src, srcs)
        }

        val REEL_CODE = Regex("^[A-Za-z0-9_-]{5,64}$")
    }
}
