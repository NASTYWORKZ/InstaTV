package com.instatv.app

import java.net.URI

/** Pure URL checks, kept free of android.* so they run in JVM unit tests. */
object UrlPolicy {
    const val MAX_COLLECTIONS = 100
    val REEL_CODE = Regex("^[A-Za-z0-9_-]{5,64}$")

    /** Main-frame navigation is allowed only to instagram.com and its subdomains, over HTTPS. */
    fun isAllowedNavigation(scheme: String?, host: String?): Boolean {
        val s = scheme?.lowercase() ?: return false
        if (s != "https") return false
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        return h == "instagram.com" || h.endsWith(".instagram.com")
    }

    /** Show local sign-in help instead of silently discarding a Facebook navigation. */
    fun isFacebookSignInHost(scheme: String?, host: String?): Boolean {
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        return scheme.equals("https", ignoreCase = true) && (h == "facebook.com" || h.endsWith(".facebook.com"))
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

}
