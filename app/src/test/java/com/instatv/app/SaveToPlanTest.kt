package com.instatv.app

import com.instatv.app.BackgroundJobs.Decision
import com.instatv.app.BackgroundJobs.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SaveToPlanTest {
    private val cdn = "https://scontent.cdninstagram.com/v/t51.2885-15/"

    @Test fun namedCollections() {
        assertEquals("me.x", SaveToPlan.collectionUser("https://www.instagram.com/me.x/saved/cats/17900000000/"))
        assertTrue(SaveToPlan.isNamedCollection("https://www.instagram.com/me/saved/My%20cats/123"))
        assertFalse(SaveToPlan.isNamedCollection("https://www.instagram.com/me/saved/all-posts/"))
        assertFalse(SaveToPlan.isNamedCollection("https://www.instagram.com/me/saved/"))
        assertFalse(SaveToPlan.isNamedCollection("https://evil.com/me/saved/cats/123/"))
        assertNull(SaveToPlan.collectionUser("https://www.instagram.com/me/saved/cats/abc/"))
    }

    @Test fun fileNames() {
        assertEquals("123_n.jpg", SaveToPlan.fileName(cdn + "123_n.jpg?stp=dst-jpg&_nc_ht=x"))
        assertEquals("123_n.jpg", SaveToPlan.fileName(cdn + "123_n.jpg"))
        assertEquals("", SaveToPlan.fileName(cdn))
        assertEquals("", SaveToPlan.fileName(null))
    }

    @Test fun tileMatchedByThumbnail() {
        val tiles = listOf(cdn + "a.jpg?x=1", cdn + "b.jpg?x=2", cdn + "c.jpg")
        assertEquals(1, SaveToPlan.chooseTile(tiles, cdn + "b.jpg?other=size", freshlySaved = false))
        assertEquals(1, SaveToPlan.chooseTile(tiles, cdn + "b.jpg", freshlySaved = true))
    }

    @Test fun alreadySavedNeverGuesses() {
        val tiles = listOf(cdn + "a.jpg", cdn + "b.jpg")
        assertEquals(-1, SaveToPlan.chooseTile(tiles, cdn + "z.jpg", freshlySaved = false))
        assertEquals(-1, SaveToPlan.chooseTile(tiles, "", freshlySaved = false))
        assertEquals(-1, SaveToPlan.chooseTile(tiles, null, freshlySaved = false))
    }

    @Test fun freshlySavedFallsBackToFirstTile() {
        val tiles = listOf(cdn + "a.jpg", cdn + "b.jpg")
        assertEquals(0, SaveToPlan.chooseTile(tiles, "", freshlySaved = true))
        assertEquals(0, SaveToPlan.chooseTile(tiles, cdn + "z.jpg", freshlySaved = true))
        assertEquals(-1, SaveToPlan.chooseTile(emptyList(), "", freshlySaved = true))
    }

    @Test fun jobPolicy() {
        assertEquals(Decision.START, BackgroundJobs.decide(null, Kind.SAVE_TO, emptyList()))
        assertEquals(Decision.START, BackgroundJobs.decide(null, Kind.SAVE, emptyList()))
        // A running save-to is never interrupted.
        for (k in listOf(Kind.SAVE, Kind.COLLECTIONS, Kind.PLAYLIST)) {
            assertEquals(Decision.QUEUE, BackgroundJobs.decide(Kind.SAVE_TO, k, emptyList()))
        }
        assertEquals(Decision.REJECT, BackgroundJobs.decide(Kind.SAVE_TO, Kind.SAVE_TO, emptyList()))
        // A save-to waits for a running light job instead of aborting it.
        assertEquals(Decision.QUEUE, BackgroundJobs.decide(Kind.SAVE, Kind.SAVE_TO, emptyList()))
        assertEquals(Decision.REJECT, BackgroundJobs.decide(Kind.SAVE, Kind.SAVE_TO, listOf(Kind.SAVE_TO)))
        assertEquals(Decision.REPLACE, BackgroundJobs.decide(Kind.SAVE, Kind.COLLECTIONS, emptyList()))
    }

    @Test fun runningWriteQueuesEverythingElse() {
        // A running Save toggle is a write: a save for another reel, a light job or a save-to waits behind it.
        assertEquals(Decision.QUEUE, BackgroundJobs.decide(Kind.SAVE, Kind.SAVE, emptyList(), runningWrite = true))
        for (k in listOf(Kind.COLLECTIONS, Kind.PLAYLIST, Kind.SAVE_TO)) {
            assertEquals(Decision.QUEUE, BackgroundJobs.decide(Kind.SAVE, k, emptyList(), runningWrite = true))
        }
        assertEquals(Decision.REJECT, BackgroundJobs.decide(Kind.SAVE, Kind.SAVE_TO, listOf(Kind.SAVE_TO), runningWrite = true))
    }

    @Test fun readReplacesReadWhenNoWriteRuns() {
        assertEquals(Decision.REPLACE, BackgroundJobs.decide(Kind.SAVE, Kind.SAVE, emptyList()))
        assertEquals(Decision.REPLACE, BackgroundJobs.decide(Kind.SAVE, Kind.SAVE, emptyList(), runningWrite = false))
    }

    @Test fun queueKeepsLatestPerKindAndSaveToFirst() {
        var q = emptyList<Pair<Kind, String>>()
        q = BackgroundJobs.enqueue(q, Kind.SAVE, "read a")
        q = BackgroundJobs.enqueue(q, Kind.COLLECTIONS, "c")
        q = BackgroundJobs.enqueue(q, Kind.SAVE, "read b")
        q = BackgroundJobs.enqueue(q, Kind.SAVE_TO, "to")
        assertEquals(listOf("to", "c", "read b"), q.map { it.second })
    }
}
