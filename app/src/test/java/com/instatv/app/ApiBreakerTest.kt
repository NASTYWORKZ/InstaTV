package com.instatv.app

import com.instatv.app.ApiBreaker.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiBreakerTest {
    private fun v(status: Int, loginUrl: Boolean = false, write: Boolean = false, soft: Boolean = false) =
        ApiBreaker.verdict(status, loginUrl, write, soft)

    @Test fun status200Parses() {
        assertEquals(Verdict.PARSE, v(200))
        assertEquals(Verdict.PARSE, v(200, write = true, soft = true))
    }

    @Test fun status0IsNotCounted() {
        assertEquals(Verdict.IGNORE, v(0))
        assertEquals(Verdict.IGNORE, v(-2))
        assertEquals(Verdict.IGNORE, v(0, write = true))
    }

    @Test fun status429Refuses() {
        assertEquals(Verdict.REFUSE, v(429))
        assertEquals(Verdict.REFUSE, v(401))
        assertEquals(Verdict.REFUSE, v(403))
        assertEquals(Verdict.REFUSE, v(-1))
    }

    @Test fun loginRedirectRefusesEvenWith200() {
        assertEquals(Verdict.REFUSE, v(200, loginUrl = true))
    }

    @Test fun refusalWinsOverWriteAndSoft() {
        assertEquals(Verdict.REFUSE, v(429, write = true, soft = true))
    }

    @Test fun status500OnReadIsCounted() {
        assertEquals(Verdict.COUNT, v(500))
        assertEquals(Verdict.COUNT, v(404))
    }

    @Test fun status500OnWriteOrSoftIsNotCounted() {
        assertEquals(Verdict.IGNORE, v(500, write = true))
        assertEquals(Verdict.IGNORE, v(500, soft = true))
    }

    private val login = "{\"require_login\":true}"
    private val checkpoint = "{\"message\":\"checkpoint_required\",\"status\":\"fail\"}"

    @Test fun failedWriteWithLoginBodyIsLoginRequired() {
        assertTrue(ApiBreaker.loginRequired(login, parseFailed = false, write = true, ok = false))
        assertTrue(ApiBreaker.loginRequired(checkpoint, parseFailed = false, write = true, ok = false))
    }

    @Test fun failedWriteWithOrdinaryErrorIsNotLoginRequired() {
        val error = "{\"data\":{\"xig_media_like\":null},\"errors\":[{\"message\":\"x\"}]}"
        assertFalse(ApiBreaker.loginRequired(error, parseFailed = false, write = true, ok = false))
    }

    @Test fun successfulWriteNamingTheMarkerIsNotLoginRequired() {
        val success = "{\"data\":{\"xig_media_like\":{\"success\":true}},\"note\":\"checkpoint_required\"}"
        assertFalse(ApiBreaker.loginRequired(success, parseFailed = false, write = true, ok = true))
    }

    @Test fun readParseFailureWithLoginBodyIsLoginRequired() {
        assertTrue(ApiBreaker.loginRequired(login, parseFailed = true, write = false, ok = false))
    }

    @Test fun readParseFailureWithOtherBodyIsNotLoginRequired() {
        assertFalse(ApiBreaker.loginRequired("<!DOCTYPE html><html>", parseFailed = true, write = false, ok = false))
    }

    @Test fun twoBadInARowTrip() {
        val s = BadStreak(2)
        assertFalse(s.bad())
        assertTrue(s.bad())
    }

    @Test fun badGoodBadDoesNotTrip() {
        val s = BadStreak(2)
        assertFalse(s.bad())
        s.good()
        assertFalse(s.bad())
    }

    @Test fun countStartsAgainAfterGood() {
        val s = BadStreak(3)
        assertFalse(s.bad())
        assertFalse(s.bad())
        s.good()
        assertFalse(s.bad())
        assertFalse(s.bad())
        assertTrue(s.bad())
    }
}
