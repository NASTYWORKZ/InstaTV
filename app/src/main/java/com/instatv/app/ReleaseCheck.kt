package com.instatv.app

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Public release metadata only. No browser cookies, repository credentials or installation identifier. */
class ReleaseCheck(private val prefs: SharedPreferences, private val installed: String) {
    private var pending = false
    var newer = prefs.getString("latestRelease", null)?.takeIf { isNewer(it, installed) }
        private set

    fun check(manual: Boolean, callback: (String, ReleaseAsset?) -> Unit) {
        if (pending) return callback("Already checking GitHub…", null)
        val now = System.currentTimeMillis()
        if (!manual && now - prefs.getLong("updateChecked", 0) in 0 until 86_400_000L) return
        pending = true
        Thread({
            val metadata = runCatching {
                val conn = URL("https://api.github.com/repos/NASTYWORKZ/InstaTV/releases/latest")
                    .openConnection() as HttpsURLConnection
                try {
                    conn.connectTimeout = 6000
                    conn.readTimeout = 6000
                    conn.instanceFollowRedirects = false
                    conn.setRequestProperty("User-Agent", "InstaTV")
                    check(conn.responseCode == 200)
                    val body = conn.inputStream.bufferedReader().use { reader ->
                        val buf = CharArray(128 * 1024)
                        val text = StringBuilder()
                        while (true) {
                            val n = reader.read(buf)
                            if (n < 0) break
                            check(text.length + n <= buf.size)
                            text.append(buf, 0, n)
                        }
                        text.toString()
                    }
                    JSONObject(body)
                } finally { conn.disconnect() }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post {
                pending = false
                val tag = metadata?.optString("tag_name")?.takeIf { version(it) != null }
                if (tag != null) {
                    prefs.edit().putLong("updateChecked", now).putString("latestRelease", tag).apply()
                    newer = tag.takeIf { isNewer(it, installed) }
                }
                when {
                    tag == null && manual -> callback("Couldn’t check GitHub. Try again later.", null)
                    tag == null -> Unit
                    newer != null -> callback("InstaTV $tag is available on GitHub", ReleaseAsset.parse(metadata))
                    manual -> callback("InstaTV $installed is up to date", null)
                }
            }
        }, "release-check").start()
    }

    companion object {
        private fun version(s: String): List<Int>? {
            val parts = s.removePrefix("v").split('.')
            if (parts.size != 3) return null
            return parts.map { part ->
                if (part.isEmpty() || part.any { it !in '0'..'9' }) return null
                part.toIntOrNull() ?: return null
            }
        }

        fun isNewer(tag: String, current: String): Boolean {
            val next = version(tag) ?: return false
            val old = version(current) ?: return false
            for (i in old.indices) if (old[i] != next[i]) return next[i] > old[i]
            return false
        }
    }
}
