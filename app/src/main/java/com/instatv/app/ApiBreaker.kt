package com.instatv.app

/** The breaker's rule for one reply (JVM-testable). */
object ApiBreaker {
    enum class Verdict { REFUSE, PARSE, COUNT, IGNORE }

    /** Refusal (401/403/429, the page's -1, a login URL) | 200 | failure not counted (status <= 0, write, soft) | counted. */
    fun verdict(status: Int, loginUrl: Boolean, write: Boolean, soft: Boolean): Verdict = when {
        status == -1 || status == 401 || status == 403 || status == 429 || loginUrl -> Verdict.REFUSE
        status == 200 -> Verdict.PARSE
        status <= 0 || write || soft -> Verdict.IGNORE
        else -> Verdict.COUNT
    }

    /** The body says a login or a checkpoint is required (the text markers Instagram sends). */
    fun loginBody(body: String): Boolean =
        body.contains("\"require_login\":true") || body.contains("checkpoint_required") || body.contains("login_required")

    /**
     * A parsed reply means login required: its body carries a login marker and either the parse threw, or it is a
     * write that did not succeed. A successful write is never login-required, whatever its text says.
     */
    fun loginRequired(body: String, parseFailed: Boolean, write: Boolean, ok: Boolean): Boolean =
        loginBody(body) && (parseFailed || (write && !ok))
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
