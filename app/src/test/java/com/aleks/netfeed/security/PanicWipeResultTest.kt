package com.aleks.netfeed.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanicWipeResultTest {

    @Test
    fun panicWipeResultReportsIndependentFailures() {
        val complete = PanicWipeResult(emptyList())
        assertTrue(complete.isComplete)
        assertEquals(emptyList<String>(), complete.failures)

        val incomplete = PanicWipeResult(
            listOf("contacts.dat", "local database", "NetFeedForegroundService")
        )
        assertFalse(incomplete.isComplete)
        assertEquals(
            listOf("contacts.dat", "local database", "NetFeedForegroundService"),
            incomplete.failures
        )
    }
}
