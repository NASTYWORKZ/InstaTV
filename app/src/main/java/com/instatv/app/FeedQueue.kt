package com.instatv.app

/**
 * The list the native player steps through (reels feed or a collection), with its pagination state.
 * Pure: the clock is passed in. Pacing rules:
 * - one page request at a time ([loading]);
 * - the next page is wanted only when at most [prefetchAt] items remain after the current one;
 * - at least [minGapMs] between page requests, and a failed request waits [retryGapMs];
 * - two pages in a row that add nothing new end the list (no tight loop on a repeating feed).
 */
class FeedQueue<T>(
    private val key: (T) -> String,
    private val prefetchAt: Int = 3,
    private val minGapMs: Long = 2_000,
    private val retryGapMs: Long = 15_000,
    private val maxItems: Int = 1_000,
) {
    private val list = ArrayList<T>()
    private val keys = HashSet<String>()
    private var lastPageKeys: List<String> = emptyList()
    private var emptyPages = 0
    private var lastRequestAt = Long.MIN_VALUE / 2
    private var lastFailed = false

    var index = -1
        private set
    var cursor: String? = null
        private set
    var hasMore = true
        private set
    var loading = false
        private set

    val items: List<T> get() = list
    val size: Int get() = list.size
    val current: T? get() = list.getOrNull(index)

    fun peek(offset: Int): T? = list.getOrNull(index + offset)

    /** Items after the current one. */
    val remaining: Int get() = if (index < 0) list.size else list.size - 1 - index

    fun needsMore(now: Long): Boolean {
        if (loading || !hasMore || list.size >= maxItems) return false
        if (remaining > prefetchAt) return false
        val gap = if (lastFailed) retryGapMs else minGapMs
        return now - lastRequestAt >= gap
    }

    /** Marks a page request as started; returns the cursor to request with (null = first page). */
    fun begin(now: Long): String? {
        loading = true
        lastRequestAt = now
        return cursor
    }

    /** Adds a page (duplicates dropped). Returns how many items were new. */
    fun append(page: Page<T>): Int {
        loading = false
        lastFailed = false
        var added = 0
        val pageKeys = ArrayList<String>()
        for (it in page.items) {
            val k = key(it)
            pageKeys.add(k)
            if (list.size < maxItems && keys.add(k)) {
                list.add(it)
                added++
            }
        }
        lastPageKeys = pageKeys
        cursor = page.cursor
        emptyPages = if (added == 0) emptyPages + 1 else 0
        hasMore = page.hasMore && page.cursor != null && emptyPages < 2
        if (index < 0 && list.isNotEmpty()) index = 0
        return added
    }

    fun failed() {
        loading = false
        lastFailed = true
    }

    /** Keys of the last page, for "seen" de-duplication hints in the next request. */
    val lastKeys: List<String> get() = lastPageKeys

    fun next(): T? {
        if (index + 1 >= list.size) return null
        index++
        return list[index]
    }

    fun prev(): T? {
        if (index <= 0) return null
        index--
        return list[index]
    }

    fun moveTo(i: Int): T? {
        if (i !in list.indices) return null
        index = i
        return list[i]
    }

    /** Drops everything after the current item (e.g. stale video URLs) so the next page refills it. */
    fun dropAfterCurrent() {
        while (list.size > index + 1) keys.remove(key(list.removeAt(list.size - 1)))
        if (cursor != null) hasMore = true
        emptyPages = 0
    }
}
