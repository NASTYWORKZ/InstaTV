package com.instatv.app

import org.json.JSONArray
import org.json.JSONObject

/** Local replay pointers only. Never persist a media URL, a tracking token or a browser session. */
data class Watched(val pk: String, val user: String, val caption: String, val position: Long) {
    fun startAt(duration: Long): Long =
        if (position < 1000 || (duration > 0 && duration - position <= 1500)) 0 else position
}

class WatchHistory(json: String?, private val persist: (String) -> Unit) {
    private val recent = mutableListOf<Watched>()
    val items: List<Watched> get() = recent
    private val validId = Regex("[0-9]{1,30}")

    init {
        val array = runCatching { JSONArray(json ?: "[]") }.getOrNull()
        if (array != null) for (i in 0 until minOf(array.length(), LIMIT)) {
            val row = array.optJSONObject(i) ?: continue
            val pk = row.optString("pk")
            if (pk.matches(validId) && recent.none { it.pk == pk }) {
                recent.add(Watched(pk, row.optString("user").take(50), row.optString("caption").take(90),
                    row.optLong("at").coerceAtLeast(0)))
            }
        }
    }

    fun record(entry: Watched) {
        if (!entry.pk.matches(validId)) return
        val clean = entry.copy(user = entry.user.take(50), caption = entry.caption.take(90), position = entry.position.coerceAtLeast(0))
        if (recent.firstOrNull() == clean) return
        recent.removeAll { it.pk == clean.pk }
        recent.add(0, clean)
        if (recent.size > LIMIT) recent.removeAt(LIMIT)
        val array = JSONArray()
        recent.forEach {
            array.put(JSONObject().put("pk", it.pk).put("user", it.user).put("caption", it.caption).put("at", it.position))
        }
        persist(array.toString())
    }

    fun clear() {
        recent.clear()
        persist("[]")
    }

    companion object { const val LIMIT = 60 }
}
