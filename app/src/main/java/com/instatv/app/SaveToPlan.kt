package com.instatv.app

import java.net.URI

/** Pure decisions for "Save to <collection>" and the background job queue (JVM-testable). */
object SaveToPlan {

    /** A named collection page: https://www.instagram.com/<user>/saved/<name>/<id>/ (not "All posts"). */
    fun isNamedCollection(url: String?): Boolean = collectionUser(url) != null

    /** The owner in a named collection URL, or null. */
    fun collectionUser(url: String?): String? {
        if (!UrlPolicy.isInstagramContentUrl(url)) return null
        val p = try { URI(url).rawPath } catch (e: Exception) { null } ?: return null
        val m = COLLECTION_PATH.matchEntire(p) ?: return null
        if (m.groupValues[2] == "all-posts") return null
        return m.groupValues[1]
    }

    fun allPostsUrl(user: String) = "https://www.instagram.com/$user/saved/all-posts/"

    /** Last path segment of an image URL, without query / fragment ("" if none). */
    fun fileName(url: String?): String {
        if (url.isNullOrEmpty()) return ""
        val path = url.substringBefore('#').substringBefore('?')
        val name = path.substringAfterLast('/')
        return if (name.length in 1..200) name else ""
    }

    /**
     * Which "Add from saved" tile to tick: the one whose background image file equals the reel's
     * thumbnail in the saved grid. Only when the reel was saved just now (so it is the most recent,
     * i.e. the first tile) may an unmatched thumbnail fall back to tile 0. -1 = do nothing.
     */
    fun chooseTile(tiles: List<String>, thumb: String?, freshlySaved: Boolean): Int {
        val want = fileName(thumb)
        if (want.isNotEmpty()) {
            val i = tiles.indexOfFirst { fileName(it) == want }
            if (i >= 0) return i
        }
        return if (freshlySaved && tiles.isNotEmpty()) 0 else -1
    }

    private val COLLECTION_PATH = Regex("^/([A-Za-z0-9._]{1,30})/saved/([^/]+)/(\\d+)/?$")
}

/**
 * One-at-a-time policy for the shared hidden WebView. A save-to job and a running Save toggle (a write,
 * [runningWrite]) are never interrupted: everything else queues behind them. A running read or light
 * job is replaced by a newer one.
 */
object BackgroundJobs {
    enum class Kind { COLLECTIONS, PLAYLIST, SAVE, SAVE_TO }
    enum class Decision { START, REPLACE, QUEUE, REJECT }

    fun decide(running: Kind?, incoming: Kind, queued: List<Kind>, runningWrite: Boolean = false): Decision = when {
        incoming == Kind.SAVE_TO && (running == Kind.SAVE_TO || Kind.SAVE_TO in queued) -> Decision.REJECT
        running == null -> Decision.START
        running == Kind.SAVE_TO || runningWrite || incoming == Kind.SAVE_TO -> Decision.QUEUE
        else -> Decision.REPLACE   // as before: the newer light job wins, the old one reports failure
    }

    /** Adds [item] of [kind]: replaces a queued job of the same kind; a save-to job goes first. */
    fun <T> enqueue(queue: List<Pair<Kind, T>>, kind: Kind, item: T): List<Pair<Kind, T>> {
        val rest = queue.filter { it.first != kind }
        return if (kind == Kind.SAVE_TO) listOf(kind to item) + rest else rest + (kind to item)
    }
}
