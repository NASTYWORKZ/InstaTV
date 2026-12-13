package com.instatv.app

import android.webkit.CookieManager
import android.content.SharedPreferences
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/** Instagram owns the linked profile list and session. Read only the active account ID. */
class TvProfiles(private val prefs: SharedPreferences) {
    private val secondary by lazy {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            runCatching { ProfileStore.getInstance().getOrCreateProfile(SECOND).cookieManager }.getOrNull()
        } else null
    }
    val supported get() = secondary != null
    val current = if (prefs.getInt("tvProfile", 1) == 2 && supported) 2 else 1
    val other get() = 3 - current
    fun bind(view: WebView) {
        if (current == 2) WebViewCompat.setProfile(view, SECOND)
    }
    val cookies get() = manager(current)!!
    private fun manager(number: Int) = if (number == 1) CookieManager.getInstance() else secondary
    private fun header(number: Int) = manager(number)?.getCookie("https://www.instagram.com").orEmpty()
    fun signedIn(number: Int = current) = SESSION.containsMatchIn(header(number))
    fun owner(number: Int = current) = accountId(header(number))
    fun swap() {
        check(supported)
        cookies.flush()
        prefs.edit().putInt("tvProfile", other).apply()
    }

    companion object {
        private const val SECOND = "InstaTV-2"

        private val SESSION = Regex("(?:^|;\\s*)sessionid=[^;\\s]")
        private val OWNER = Regex("(?:^|;\\s*)ds_user_id=([0-9]{1,30})(?:;|$)")
        fun accountId(header: String): String? = OWNER.find(header)?.groupValues?.get(1)
    }
}
