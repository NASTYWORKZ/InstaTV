package com.instatv.app

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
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

    interface Listener {
        fun onComments(items: List<Comment>)
        fun onCollections(items: List<Collection>)
        fun onPlaylist(urls: List<String>)   // post URLs of the opened collection
        fun onActionFailed(name: String)
        fun onVideoEnded() {}               // the current video reached its end (it loops on the page)
        fun onSaveState(code: String, ok: Boolean, saved: Boolean) {}   // background single-reel page
    }

    private val main = Handler(Looper.getMainLooper())
    private val css: String by lazy { asset("inject.css") }
    private val script: String by lazy { asset("inject.js") }

    init {
        webView.addJavascriptInterface(Native(), "InstaTVNative")
    }

    /** Call from onPageFinished and doUpdateVisitedHistory. Idempotent on the JS side. */
    fun inject() {
        val styleJs = "(function(){try{var s=document.getElementById('instatv-css');" +
            "if(!s){s=document.createElement('style');s.id='instatv-css';" +
            "(document.head||document.documentElement).appendChild(s);}" +
            "s.textContent=" + JSONObject.quote(css) + ";}catch(e){}})();"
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

    /** The reply comes later through InstaTVNative.post; an explicit false return means it could not start. */
    private fun request(fn: String) {
        val js = "(function(){try{return window.InstaTV ? InstaTV.$fn() !== false : false}" +
            "catch(e){return false}})()"
        webView.evaluateJavascript(js) { result ->
            if (result != "true") listener.onActionFailed(fn)
        }
    }

    private fun asset(name: String): String =
        webView.context.assets.open(name).bufferedReader().use { it.readText() }

    /** Public so WebView's JavaScript bridge can reflect on it; only [post] is exposed to the page. */
    inner class Native {
        /** Called on a WebView binder thread with page-controlled data. */
        @JavascriptInterface
        fun post(kind: String?, json: String?) {
            if (kind == null || json == null || json.length > MAX_JSON_CHARS) return
            val deliver: (() -> Unit) = try {
                when (kind) {
                    "comments" -> parseComments(json).let { { listener.onComments(it) } }
                    "collections" -> parseCollections(json).let { { listener.onCollections(it) } }
                    "playlist" -> parsePlaylist(json).let { { listener.onPlaylist(it) } }
                    "ended" -> { { listener.onVideoEnded() } }
                    "saveState" -> parseSaveState(json)?.let { (c, ok, saved) -> { listener.onSaveState(c, ok, saved) } } ?: return
                    "actionResult" -> parseFailedAction(json)?.let { { listener.onActionFailed(it) } } ?: return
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
        val ACTIONS = setOf(
            "next", "prev", "togglePlay", "like", "save", "saveToCollection",
            "openComments", "closeOverlay", "goReels", "goSearch", "mute",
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
            "saveToCollection" -> "Save to collection"
            "openComments", "comments" -> "comments"
            "closeOverlay" -> "Close"
            "goReels" -> "Reels"
            "goSearch" -> "Search"
            "mute" -> "Mute"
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

        /** {"code": "<reel id>", "ok": bool, "saved": bool}; null if the code is not a plain reel id. */
        fun parseSaveState(json: String): Triple<String, Boolean, Boolean>? {
            val o = JSONObject(json)
            val code = o.optString("code", "")
            if (!REEL_CODE.matches(code)) return null
            return Triple(code, o.optBoolean("ok", false), o.optBoolean("saved", false))
        }

        val REEL_CODE = Regex("^[A-Za-z0-9_-]{5,64}$")

        /** {"name": "...", "ok": false} for actions that finish asynchronously (saveToCollection). */
        fun parseFailedAction(json: String): String? {
            val o = JSONObject(json)
            val name = o.optString("name", "")
            return if (name in ACTIONS && !o.optBoolean("ok", true)) name else null
        }
    }
}
