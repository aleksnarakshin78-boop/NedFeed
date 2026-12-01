package com.aleks.netfeed.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportEventDeduplicatorTest {
    @Test
    fun deduplicatesByTopicAndTransportId() = runBlocking {
        val deduplicator = TransportEventDeduplicator()
        val store = RecordingStore()

        assertTrue(store.accept(deduplicator, "topic-a", "event-1", "payload"))
        assertFalse(store.accept(deduplicator, "topic-a", "event-1", "changed payload"))
        assertTrue(store.accept(deduplicator, "topic-b", "event-1", "payload"))
    }

    @Test
    fun payloadHashFallbackAndPersistentStoreSurviveMemoryEviction() = runBlocking {
        val deduplicator = TransportEventDeduplicator(maxMemoryEntries = 1)
        val store = RecordingStore()

        assertTrue(store.accept(deduplicator, "topic", "", "payload-a"))
        assertTrue(store.accept(deduplicator, "topic", "", "payload-b"))
        assertFalse(store.accept(deduplicator, "topic", "", "payload-a"))
    }

    @Test
    fun expiresPersistentEntriesAfterTtl() = runBlocking {
        var now = 1_000L
        val deduplicator = TransportEventDeduplicator(
            ttlMs = 100L,
            cleanupIntervalMs = 1L,
            nowMs = { now }
        )
        val store = RecordingStore()

        assertTrue(store.accept(deduplicator, "topic", "event", "payload"))
        now += 200L
        assertTrue(store.accept(deduplicator, "topic", "event", "payload"))
    }

    @Test
    fun eventKeyChangesWithTopicOrIdentityAndIsStable() {
        val deduplicator = TransportEventDeduplicator()
        val baseline = deduplicator.eventKey("topic-a", "event-1", "payload")

        assertEquals(baseline, deduplicator.eventKey("topic-a", "event-1", "other payload"))
        assertNotEquals(baseline, deduplicator.eventKey("topic-b", "event-1", "payload"))
        assertNotEquals(baseline, deduplicator.eventKey("topic-a", "event-2", "payload"))
        assertNotEquals(
            deduplicator.eventKey("topic-a", "", "payload-a"),
            deduplicator.eventKey("topic-a", "", "payload-b")
        )
    }

    @Test
    fun concurrentDuplicatesArePersistedOnce() = runBlocking {
        val deduplicator = TransportEventDeduplicator()
        val store = RecordingStore()

        val results = (0 until 32).map {
            async(Dispatchers.Default) {
                store.accept(deduplicator, "topic", "same-event", "payload")
            }
        }.awaitAll()

        assertEquals(1, results.count { it })
    }

    private class RecordingStore {
        private val entries = mutableMapOf<String, Long>()

        suspend fun accept(
            deduplicator: TransportEventDeduplicator,
            topic: String,
            eventId: String,
            payload: String
        ): Boolean = deduplicator.shouldProcess(topic, eventId, payload) { key, seenAt, cleanupBefore ->
            synchronized(entries) {
                if (cleanupBefore != null) {
                    entries.entries.removeAll { it.value < cleanupBefore }
                }
                if (entries.containsKey(key)) {
                    false
                } else {
                    entries[key] = seenAt
                    true
                }
            }
        }
    }
}
