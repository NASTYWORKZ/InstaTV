package com.instatv.app

import org.json.JSONObject
import java.net.URI

/** The breaker's rule for one reply (JVM-testable). */
object ApiBreaker {
    enum class Verdict { REFUSE, PARSE, RETRY, COUNT, IGNORE }
    enum class Refusal { LOGIN_REQUIRED, CHALLENGE_REQUIRED, RATE_LIMITED, FORBIDDEN, UNUSABLE_REPLIES }

    // The token page loaded successfully, but its expected bootstrap fields were absent.
    const val TOKENS_UNAVAILABLE = -2

    fun verdict(status: Int, loginUrl: Boolean, write: Boolean, soft: Boolean): Verdict = when {
        loginUrl || refusalForStatus(status, soft) != null -> Verdict.REFUSE
        status == 200 -> Verdict.PARSE
        status == 0 || status == 408 || status in 500..599 && status != 501 && status != 505 ->
            if (write) Verdict.IGNORE else Verdict.RETRY
        (status <= 0 && status != TOKENS_UNAVAILABLE) || !countsUnusable(write, soft) -> Verdict.IGNORE
        else -> Verdict.COUNT
    }

    fun countsUnusable(write: Boolean, soft: Boolean): Boolean = !write && !soft

    /** The first dispatch consumes one attempt, even if the bridge disappears before it replies. */
    fun canRetry(write: Boolean, attempts: Int): Boolean = !write && attempts == 1

    fun refusalForStatus(status: Int, soft: Boolean): Refusal? = when {
        status == 401 -> Refusal.LOGIN_REQUIRED
        status == 429 -> Refusal.RATE_LIMITED
        status == 403 && !soft -> Refusal.FORBIDDEN
        else -> null
    }

    fun refusalForUrl(url: String?): Refusal? {
        val uri = try { URI(url ?: return null) } catch (e: Exception) { return null }
        val host = uri.host?.lowercase() ?: return null
        if (uri.scheme != "https" || (host != "instagram.com" && !host.endsWith(".instagram.com"))) return null
        val path = uri.path.orEmpty().trimEnd('/')
        return when {
            path == "/accounts/login" || path.startsWith("/accounts/login/") -> Refusal.LOGIN_REQUIRED
            path == "/challenge" || path.startsWith("/challenge/") ||
                path == "/checkpoint" || path.startsWith("/checkpoint/") -> Refusal.CHALLENGE_REQUIRED
            else -> null
        }
    }

    /** Inspect the error envelope so captions, usernames and other data cannot look like a refusal. */
    fun refusalForBody(body: String): Refusal? {
        val json = body.trimStart().removePrefix("for (;;);").trimStart()
        if (!json.startsWith('{')) return null
        val root = try { JSONObject(json) } catch (e: Exception) { return null }
        errorMarker(root)?.let { return it }
        val errors = root.optJSONArray("errors") ?: return null
        for (i in 0 until minOf(errors.length(), 16)) {
            errors.optJSONObject(i)?.let { errorMarker(it) }?.let { return it }
        }
        return null
    }

    private fun errorMarker(error: JSONObject): Refusal? {
        if (error.optBoolean("require_login", false)) return Refusal.LOGIN_REQUIRED
        for (field in listOf("message", "error_type")) {
            when (error.optString(field).trim().lowercase()) {
                "login_required", "login required" -> return Refusal.LOGIN_REQUIRED
                "checkpoint_required", "challenge_required" -> return Refusal.CHALLENGE_REQUIRED
                "rate_limit_error", "rate_limit_exceeded", "please wait a few minutes before you try again." ->
                    return Refusal.RATE_LIMITED
            }
        }
        return null
    }
}

/** Counted bad replies in a row; [limit] in a row trip the breaker. */
class BadStreak(private val limit: Int) {
    private var count = 0

    /** One more counted bad reply; true = trip. */
    fun bad(): Boolean {
        count++
        return count >= limit
    }

    /** A usable reply: streak over. */
    fun good() {
        count = 0
    }
}
