package com.instatv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedQueueTest {
    private fun q() = FeedQueue<String>({ it }, prefetchAt = 3, minGapMs = 2000, retryGapMs = 15000)
    private fun page(vararg s: String, cursor: String? = "c", more: Boolean = true) = Page(s.toList(), cursor, more)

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
        f.append(page("c", "d", cursor = "p3"))
        assertEquals(listOf("a", "b", "c", "d"), f.items)
    }

    @Test fun lastKeysAreThePreviousPage() {
        val f = q()
        f.begin(0)
        f.append(page("a", "b"))
        assertEquals(listOf("a", "b"), f.lastKeys)
    }
}
