package com.aleks.netfeed.security

internal object PinAttemptPolicy {
    const val MAX_ATTEMPTS = 10
    const val HARD_LOCKOUT_MS = 24 * 60 * 60 * 1000L

    private val backoffByAttempt = longArrayOf(
        2_000L,
        5_000L,
        15_000L,
        30_000L,
        60_000L,
        2 * 60_000L,
        5 * 60_000L,
        15 * 60_000L,
        60 * 60_000L
    )

    fun delayForAttempt(attempt: Int): Long {
        require(attempt > 0)
        return if (attempt >= MAX_ATTEMPTS) {
            HARD_LOCKOUT_MS
        } else {
            backoffByAttempt[attempt - 1]
        }
    }
}
