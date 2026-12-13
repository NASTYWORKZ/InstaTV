package com.instatv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedQueueTest {
    private fun q() = FeedQueue<String>({ it }, prefetchAt = 3, minGapMs = 2000, retryGapMs = 15000)
    private fun page(vararg s: String, cursor: String? = "c", more: Boolean = true, skipped: Int = 0) =
        Page(s.toList(), cursor, more, skipped)

    @Test fun firstPageThenPrefetchWhenThreeRemain() {
        val f = q()
        assertTrue(f.needsMore(0))
        assertNull(f.begin(0))
        assertFalse(f.needsMore(10_000))              // one request at a time
        f.append(page("a", "b", "c", "d", "e", "f", cursor = "p2"))
        assertEquals("a", f.current)
        assertFalse(f.needsMore(10_000))              // 5 remain
        f.next(); assertFalse(f.needsMore(10_000))    // 4 remain
        f.next(); assertTrue(f.needsMore(10_000))     // 3 remain
        assertEquals("p2", f.begin(10_000))
    }

    @Test fun minimumGapBetweenRequests() {
        val f = q()
        f.begin(1000)
        f.append(page("a", cursor = "p2"))
        assertFalse(f.needsMore(2000))
        assertTrue(f.needsMore(3000))
    }

    @Test fun failureBacksOff() {
        val f = q()
        f.begin(0)
        f.failed()
        assertFalse(f.needsMore(5_000))
        assertTrue(f.needsMore(15_000))
    }

    @Test fun duplicatesDroppedAndRepeatingFeedStops() {
        val f = q()
        f.begin(0)
        assertEquals(2, f.append(page("a", "b")))
        f.begin(5000)
        assertEquals(1, f.append(page("b", "c")))
        f.begin(10000)
        assertEquals(0, f.append(page("a", "c")))
        assertTrue(f.hasMore)
        f.begin(15000)
        assertEquals(0, f.append(page("b")))
        assertFalse(f.hasMore)                        // two empty pages in a row
        assertFalse(f.needsMore(100_000))
        assertEquals(listOf("a", "b", "c"), f.items)
    }

    @Test fun endOfList() {
        val f = q()
        f.begin(0)
        f.append(page("a", "b", cursor = null, more = true))
        assertFalse(f.hasMore)                        // no cursor: nothing to continue with
        assertEquals("b", f.next())
        assertNull(f.next())
        assertEquals("b", f.current)
        assertEquals("a", f.prev())
        assertNull(f.prev())
    }

    @Test fun dropAfterCurrentAllowsRefill() {
        val f = q()
        f.begin(0)
        f.append(page("a", "b", "c", cursor = "p2"))
        f.next()
        f.dropAfterCurrent()
        assertEquals(listOf("a", "b"), f.items)
        assertEquals("b", f.current)
        assertTrue(f.needsMore(10_000))
        assertEquals("p2", f.begin(10_000))
        f.append(page("d", "e", cursor = "p3"))              // the page after the cursor: only new items
        assertEquals(listOf("a", "b", "d", "e"), f.items)     // "c" is gone for good
        assertEquals("d", f.next())                           // playback continues with the new page
    }

    @Test fun photoOnlyPagesAreProgressNotEmptyPages() {
        val f = q()
        f.begin(0)
        f.append(page("a", cursor = "p2"))
        f.begin(5000)
        assertEquals(0, f.append(page("a", cursor = "p3")))           // a repeat: one empty page
        f.begin(10000)
        assertEquals(0, f.append(page(cursor = "p4", skipped = 3)))   // photos only: progress, the count starts over
        f.begin(15000)
        assertEquals(0, f.append(page(cursor = "p5", skipped = 2)))   // photos only again
        assertTrue(f.hasMore)                         // not two empty pages in a row
        f.begin(20000)
        assertEquals(2, f.append(page("b", "c", cursor = "p6")))
        assertEquals(listOf("a", "b", "c"), f.items)
        assertTrue(f.hasMore)
    }

    @Test fun trimsItemsFarBehindButKeepsTheirKeys() {
        val f = FeedQueue<String>({ it }, keepBehind = 2)
        f.begin(0)
        f.append(page("a", "b", "c", "d", "e", "f", cursor = "p2"))
        f.next(); f.next(); f.next()
        assertEquals("d", f.current)
        assertEquals(listOf("b", "c", "d", "e", "f"), f.items)    // "a" is three behind: gone
        f.next(); f.next()
        assertEquals("f", f.current)
        assertEquals(listOf("d", "e", "f"), f.items)
        assertEquals("e", f.prev())
        assertEquals("d", f.prev())
        assertNull(f.prev())                          // the oldest kept item
        f.begin(10_000)
        assertEquals(1, f.append(page("a", "b", "g", cursor = "p3")))   // a and b were trimmed: not new again
        assertEquals(listOf("d", "e", "f", "g"), f.items)
    }

    @Test fun moveToTrimsToo() {
        val f = FeedQueue<String>({ it }, keepBehind = 2)
        f.begin(0)
        f.append(page("a", "b", "c", "d", "e", "f", cursor = "p2"))
        assertEquals("f", f.moveTo(5))
        assertEquals(listOf("d", "e", "f"), f.items)
        assertEquals("e", f.prev())
    }

    @Test fun capEndsTheList() {
        val f = FeedQueue<String>({ it }, maxItems = 3)
        f.begin(0)
        f.append(page("a", "b", "c", "d", cursor = "p2"))      // only three fit
        assertEquals(3, f.size)
        assertFalse(f.hasMore)                        // at the cap the list ends like any other
        assertFalse(f.needsMore(100_000))
        f.next(); f.next()                            // at "c", the last one
        f.dropAfterCurrent()                          // nothing to drop: must not reopen the list
        assertFalse(f.hasMore)
        assertFalse(f.needsMore(100_000))
    }

    @Test fun replaceCurrentInPlace() {
        val f = q()
        f.begin(0)
        f.append(page("a", "b", "c", cursor = "p2"))
        f.next()
        assertTrue(f.replaceCurrent("x"))
        assertEquals("x", f.current)
        assertEquals(1, f.index)
        assertEquals(listOf("a", "x", "c"), f.items)
        assertEquals("a", f.peek(-1))
        assertEquals("c", f.peek(1))
        f.begin(10_000)
        assertEquals(1, f.append(page("x", "b", "d", cursor = "p3")))   // new and old key both known: only "d"
        assertEquals(listOf("a", "x", "c", "d"), f.items)
    }

    @Test fun replaceCurrentSameKey() {
        val f = FeedQueue<Pair<String, Int>>({ it.first })
        f.begin(0)
        f.append(Page(listOf("a" to 1, "b" to 1), "p2", true))
        assertTrue(f.replaceCurrent("a" to 2))                 // a renewed item: same key, fresh data
        assertEquals("a" to 2, f.current)
        f.begin(10_000)
        assertEquals(0, f.append(Page(listOf("a" to 3), "p3", true)))
        assertEquals(listOf("a" to 2, "b" to 1), f.items)
    }

    @Test fun replaceCurrentOnEmptyQueueIsNoOp() {
        val f = q()
        assertFalse(f.replaceCurrent("x"))
        assertNull(f.current)
        assertEquals(0, f.size)
        f.begin(0)
        assertEquals(1, f.append(page("x")))                  // the key was not taken
    }

    @Test fun lastKeysAreThePreviousPage() {
        val f = q()
        f.begin(0)
        f.append(page("a", "b"))
        assertEquals(listOf("a", "b"), f.lastKeys)
    }

    @Test fun expiredHistoryCanReenterWhileRecentAndQueuedKeysStayDeduplicated() {
        val f = FeedQueue<String>({ it }, keepBehind = 1, maxRecentKeys = 2)
        f.append(page("a", "b", "c", "d", "e", "f"))
        f.moveTo(4) // a, b, c retire, leaving b and c in history
        assertEquals(1, f.append(page("a", "b", "c", "d", "e", "f", "a")))
        assertEquals(listOf("d", "e", "f", "a"), f.items)
        assertEquals("e", f.current)
    }

    @Test fun replacementKeysFollowTheSameHistoryBoundAndDroppedItemsCanRefill() {
        val f = FeedQueue<String>({ it }, maxRecentKeys = 1)
        f.append(page("a", "b", "c"))
        assertFalse(f.replaceCurrent("b"))
        assertTrue(f.replaceCurrent("x"))
        assertTrue(f.replaceCurrent("y")) // x retires and evicts a
        f.dropAfterCurrent()
        assertEquals(3, f.append(page("a", "b", "c", "x", "y")))
        assertEquals(listOf("y", "a", "b", "c"), f.items)
    }

    @Test fun onlyTheServerHintLimitIsRetainedFromLargePages() {
        val f = q()
        val keys = List(60) { "reel-$it" }
        assertEquals(60, f.append(Page(keys, "p2", true)))
        assertEquals(keys.take(20), f.lastKeys)
        assertEquals(0, f.append(page(keys.last())))
    }
}
