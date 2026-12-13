package com.instatv.app

import com.instatv.app.ApiBreaker.Refusal
import com.instatv.app.ApiBreaker.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiBreakerTest {
    private fun v(status: Int, loginUrl: Boolean = false, write: Boolean = false, soft: Boolean = false) =
        ApiBreaker.verdict(status, loginUrl, write, soft)

    @Test fun status200Parses() {
        assertEquals(Verdict.PARSE, v(200))
        assertEquals(Verdict.PARSE, v(200, write = true, soft = true))
    }

    @Test fun transientFailuresAllowOnlyReadsToRetryAndNeverCount() {
        for (status in listOf(0, 408, 500, 502, 503, 504)) {
            assertEquals(Verdict.RETRY, v(status))
            assertEquals(Verdict.RETRY, v(status, soft = true))
            assertEquals(Verdict.IGNORE, v(status, write = true))
        }
        assertTrue(ApiBreaker.canRetry(write = false, attempts = 1))
        assertFalse(ApiBreaker.canRetry(write = false, attempts = 2))
        assertFalse(ApiBreaker.canRetry(write = true, attempts = 1))
    }

    @Test fun status429Refuses() {
        assertEquals(Verdict.REFUSE, v(429))
        assertEquals(Verdict.REFUSE, v(401))
        assertEquals(Verdict.REFUSE, v(403))
    }

    @Test fun loginRedirectRefusesEvenWith200() {
        assertEquals(Verdict.REFUSE, v(200, loginUrl = true))
    }

    @Test fun refusalWinsOverWriteAndSoft() {
        assertEquals(Verdict.REFUSE, v(429, write = true, soft = true))
    }

    @Test fun unusableRequiredEndpointsCountAndOptionalEndpointsStayLocal() {
        assertEquals(Verdict.COUNT, v(404))
        assertEquals(Verdict.COUNT, v(ApiBreaker.TOKENS_UNAVAILABLE))
        assertEquals(Verdict.IGNORE, v(404, write = true))
        assertEquals(Verdict.IGNORE, v(404, soft = true))
        assertEquals(Verdict.IGNORE, v(403, soft = true))
        assertEquals(Verdict.IGNORE, v(ApiBreaker.TOKENS_UNAVAILABLE, soft = true))
        assertTrue(ApiBreaker.countsUnusable(write = false, soft = false))
        assertFalse(ApiBreaker.countsUnusable(write = true, soft = false))
        assertFalse(ApiBreaker.countsUnusable(write = false, soft = true))
    }

    @Test fun refusalReasonsSeparateLoginChallengeAndRateLimit() {
        assertEquals(Refusal.LOGIN_REQUIRED, ApiBreaker.refusalForStatus(401, soft = true))
        assertEquals(Refusal.RATE_LIMITED, ApiBreaker.refusalForStatus(429, soft = true))
        assertEquals(Refusal.FORBIDDEN, ApiBreaker.refusalForStatus(403, soft = false))
        assertEquals(Refusal.LOGIN_REQUIRED, ApiBreaker.refusalForUrl("https://www.instagram.com/accounts/login/?next=x"))
        assertEquals(Refusal.CHALLENGE_REQUIRED, ApiBreaker.refusalForUrl("https://www.instagram.com/checkpoint/123/"))
        assertNull(ApiBreaker.refusalForUrl("https://www.instagram.com/api/test?url=/accounts/login/"))
        assertNull(ApiBreaker.refusalForUrl("https://www.instagram.com.evil.example/accounts/login/"))
        assertNull(ApiBreaker.refusalForUrl("https://www.instagram.com/accounts/login_help/"))
    }

    @Test fun refusalRequiresAnExplicitErrorField() {
        assertEquals(Refusal.LOGIN_REQUIRED, ApiBreaker.refusalForBody("""{"require_login": true}"""))
        assertEquals(Refusal.CHALLENGE_REQUIRED, ApiBreaker.refusalForBody("""for (;;);{"message":"checkpoint_required"}"""))
        assertEquals(Refusal.RATE_LIMITED, ApiBreaker.refusalForBody("""{"errors":[{"error_type":"rate_limit_error"}]}"""))
        assertNull(ApiBreaker.refusalForBody("""{"data":{"caption":"checkpoint_required"},"note":"login_required"}"""))
        assertNull(ApiBreaker.refusalForBody("""{"message":"Not authorized to see this media"}"""))
        assertNull(ApiBreaker.refusalForBody("<!DOCTYPE html><html>"))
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
