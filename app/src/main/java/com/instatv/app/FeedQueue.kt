package com.instatv.app

/**
 * The list the native player steps through (reels feed or a collection), with its pagination state.
 * Pure: the clock is passed in. Pacing rules:
 * - one page request at a time ([loading]);
 * - the next page is wanted only when at most [prefetchAt] items remain after the current one;
 * - at least [minGapMs] between page requests, and a failed request waits [retryGapMs];
 * - two pages in a row that add nothing new and skip nothing end the list (no tight loop on a repeating feed);
 * - only [keepBehind] items behind the current one are kept (their keys stay, so they are not added again);
 * - the list ends at [maxItems] items.
 */
class FeedQueue<T>(
    private val key: (T) -> String,
    private val prefetchAt: Int = 3,
    private val minGapMs: Long = 2_000,
    private val retryGapMs: Long = 15_000,
    private val maxItems: Int = 1_000,
    private val keepBehind: Int = 20,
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
        emptyPages = if (added == 0 && page.skipped == 0) emptyPages + 1 else 0
        hasMore = page.hasMore && page.cursor != null && emptyPages < 2 && list.size < maxItems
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
        trimBehind()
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
        trimBehind()
        return list[index]
    }

    /**
     * Puts [item] in the current item's place (e.g. the same reel with fresh video URLs). The old key stays
     * known, like a trimmed item's, so the old item is not added again. False when there is no current item.
     */
    fun replaceCurrent(item: T): Boolean {
        if (index !in list.indices) return false
        list[index] = item
        keys.add(key(item))
        return true
    }

    /** Drops the items more than [keepBehind] positions behind the current one; their keys stay in [keys]. */
    private fun trimBehind() {
        val drop = index - keepBehind
        if (drop <= 0) return
        list.subList(0, drop).clear()
        index -= drop
    }

    /**
     * Drops everything after the current item (e.g. stale video URLs) so the next page refills it. Only for an
     * endless feed: the cursor stays past the dropped items, so a finite list would never get them back.
     */
    fun dropAfterCurrent() {
        while (list.size > index + 1) keys.remove(key(list.removeAt(list.size - 1)))
        if (cursor != null && list.size < maxItems) hasMore = true
        emptyPages = 0
    }
}

/** Playback errors in a row. Three in a row on the endless feed means its queued video URLs went stale. */
class ErrorStreak(private val limit: Int = 3) {
    private var count = 0

    /** The current reel plays: the streak is over. */
    fun played() {
        count = 0
    }

    /**
     * One more error. True on the [limit]-th error in a row, and only when [endless]: drop what is queued and
     * read a fresh page. A new streak starts after the limit either way.
     */
    fun failed(endless: Boolean): Boolean {
        count++
        if (count < limit) return false
        count = 0
        return endless
    }
}
