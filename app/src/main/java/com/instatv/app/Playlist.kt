package com.instatv.app

/** Ordered URL list with a cursor. Never wraps: next()/prev() return null and stay put at the ends. */
class Playlist(val urls: List<String>, start: Int = 0) {
    private var index = if (urls.isEmpty()) -1 else start.coerceIn(0, urls.size - 1)

    val current: String?
        get() = urls.getOrNull(index)

    fun next(): String? {
        if (index < 0 || index >= urls.size - 1) return null
        index++
        return urls[index]
    }

    fun prev(): String? {
        if (index <= 0) return null
        index--
        return urls[index]
    }
}
