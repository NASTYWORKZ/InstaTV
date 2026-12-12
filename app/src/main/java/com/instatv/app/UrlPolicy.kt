package com.instatv.app

import java.net.URI
import org.json.JSONObject

/** Pure URL checks, kept free of android.* so they run in JVM unit tests. */
object UrlPolicy {
    /** Main-frame navigation is allowed only to instagram.com and its subdomains, over http(s). */
    fun isAllowedNavigation(scheme: String?, host: String?): Boolean {
        val s = scheme?.lowercase() ?: return false
        if (s != "https" && s != "http") return false
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        return h == "instagram.com" || h.endsWith(".instagram.com")
    }

    /** URLs scraped from the page (collections, playlist) must be https://www.instagram.com/... */
    fun isInstagramContentUrl(url: String?): Boolean {
        if (url.isNullOrEmpty() || url.length > 2048) return false
        return try {
            val u = URI(url)
            u.scheme.equals("https", ignoreCase = true) &&
                u.rawUserInfo == null &&
                (u.port == -1 || u.port == 443) &&
                u.host.equals("www.instagram.com", ignoreCase = true)
        } catch (e: Exception) {
            false
        }
    }

    /** https://www.instagram.com/ (any query, e.g. ?next=... after login): the home feed. */
    fun isHomePage(url: String?): Boolean {
        if (!isInstagramContentUrl(url)) return false
        return try {
            val p = URI(url).rawPath
            p.isNullOrEmpty() || p == "/"
        } catch (e: Exception) {
            false
        }
    }

    /** Reels feed, a single reel or a post: pages that show a playing video. */
    fun isVideoPage(url: String?): Boolean = path(url)?.let { VIDEO_PATH.containsMatchIn(it) } ?: false

    /** Images shown natively (comment GIFs, collection covers): https on Instagram / Facebook / Giphy CDNs. */
    fun isMediaUrl(url: String?): Boolean {
        if (url.isNullOrEmpty() || url.length > 4096) return false
        return try {
            val u = URI(url)
            val h = u.host?.lowercase() ?: return false
            u.scheme.equals("https", ignoreCase = true) && u.rawUserInfo == null &&
                (u.port == -1 || u.port == 443) &&
                MEDIA_HOSTS.any { h == it || h.endsWith(".$it") }
        } catch (e: Exception) {
            false
        }
    }

    private val MEDIA_HOSTS = listOf("cdninstagram.com", "fbcdn.net", "fbsbx.com", "giphy.com")

    /** Id of the reel / post on screen: /reels/<id>/, /reel/<id>/ or /p/<id>/; null elsewhere. */
    fun reelCode(url: String?): String? = path(url)?.let { REEL_PATH.find(it)?.groupValues?.get(1) }

    private val REEL_PATH = Regex("^/(?:reels?|p)/([A-Za-z0-9_-]{5,64})/?$")

    /** Instagram's search / explore pages. */
    fun isSearchPage(url: String?): Boolean = path(url)?.startsWith("/explore/") ?: false

    /** The Reels feed (https://www.instagram.com/reels/ or /reels/<id>/). */
    fun isReelsFeed(url: String?): Boolean = path(url)?.startsWith("/reels/") ?: false

    /** Page message from inject.js, {"k": kind, "d": json}: both must be strings and [json] at most [maxJsonChars]. */
    fun unpackPageMessage(message: String?, maxJsonChars: Int): Pair<String, String>? {
        if (message == null) return null
        return try {
            val o = JSONObject(message)
            val kind = o.opt("k") as? String
            val json = o.opt("d") as? String
            if (kind == null || json == null || json.length > maxJsonChars) null else Pair(kind, json)
        } catch (e: Exception) {
            null
        }
    }

    private fun path(url: String?): String? {
        if (!isInstagramContentUrl(url)) return null
        return try {
            URI(url).rawPath
        } catch (e: Exception) {
            null
        }
    }

    private val VIDEO_PATH = Regex("^/(reels?|p)/")
}
