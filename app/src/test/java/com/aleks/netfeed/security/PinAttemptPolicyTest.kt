package com.aleks.netfeed.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinAttemptPolicyTest {
    @Test
    fun backoffIncreasesAndCapsAtHardLockout() {
        val delays = (1..PinAttemptPolicy.MAX_ATTEMPTS)
            .map(PinAttemptPolicy::delayForAttempt)

        assertEquals(2_000L, delays.first())
        assertEquals(60 * 60_000L, delays[8])
        assertEquals(PinAttemptPolicy.HARD_LOCKOUT_MS, delays.last())
        assertTrue(delays.zipWithNext().all { (first, next) -> next > first })
    }
}
