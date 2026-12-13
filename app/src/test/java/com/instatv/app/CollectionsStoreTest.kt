package com.instatv.app

import com.instatv.app.CollectionsStore.Load
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionsStoreTest {
    private val one = listOf(PageBridge.Collection("A", "https://www.instagram.com/u/saved/a/1/"))
    private val fresh = 1_000L
    private val stale = CollectionsStore.STALE_MS + 1

    @Test fun idleAndFailedAlwaysFetch() {
        assertTrue(CollectionsStore.needsFetch(Load.IDLE, one, fresh))
        assertTrue(CollectionsStore.needsFetch(Load.FAILED, one, fresh))
    }

    @Test fun loadingNeverStartsASecondFetch() {
        assertFalse(CollectionsStore.needsFetch(Load.LOADING, null, stale))
    }

    @Test fun loadedFetchesAgainOnlyWhenEmptyOrStale() {
        assertFalse(CollectionsStore.needsFetch(Load.LOADED, one, fresh))
        assertFalse(CollectionsStore.needsFetch(Load.LOADED, one, CollectionsStore.STALE_MS))   // strictly older
        assertTrue(CollectionsStore.needsFetch(Load.LOADED, one, stale))
        assertTrue(CollectionsStore.needsFetch(Load.LOADED, emptyList(), fresh))
        assertTrue(CollectionsStore.needsFetch(Load.LOADED, null, fresh))
    }
}
