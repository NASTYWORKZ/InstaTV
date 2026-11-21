package com.instatv.app

import java.net.URI

/** Pure URL checks, kept free of android.* so they run in JVM unit tests. */
object UrlPolicy {
    /** Main-frame navigation is allowed only to Instagram and the Facebook login hosts, over http(s). */
    fun isAllowedNavigation(scheme: String?, host: String?): Boolean {
        val s = scheme?.lowercase() ?: return false
        if (s != "https" && s != "http") return false
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        return h == "instagram.com" || h.endsWith(".instagram.com") || h.endsWith(".facebook.com")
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
}
