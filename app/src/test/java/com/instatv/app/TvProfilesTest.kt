package com.instatv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvProfilesTest {
    @Test fun historyBelongsToTheActiveInstagramAccount() {
        assertEquals("42", TvProfiles.accountId("locale=en; ds_user_id=42; theme=dark"))
        assertEquals("73", TvProfiles.accountId("ds_user_id=73"))
    }

    @Test fun missingAndMalformedIdsNeverSelectSavedHistory() {
        for (header in listOf("", "other_ds_user_id=42", "ds_user_id=42abc", "ds_user_id=", "ds_user_id=../history")) {
            assertNull(TvProfiles.accountId(header))
        }
    }
}
