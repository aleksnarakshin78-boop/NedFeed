package com.aleks.netfeed.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransportMessagePacketTest {

    @Test
    fun sequencedMessageRoundTripsIncludingNewlines() {
        val parsed = TransportMessagePacket.parse(
            TransportMessagePacket.encode(17L, "hello\nworld")
        )

        assertEquals(17L, parsed?.sequenceNumber)
        assertEquals("hello\nworld", parsed?.text)
    }

    @Test
    fun malformedAndNonPositiveSequencesAreRejected() {
        assertNull(TransportMessagePacket.parse("NedFeed/Message/v1\n0\ntext"))
        assertNull(TransportMessagePacket.parse("NedFeed/Message/v1\nnope\ntext"))
        assertNull(TransportMessagePacket.parse("legacy plaintext"))
    }

    @Test
    fun envelopeRequiresMatchingValidatedTopic() {
        assertEquals(
            "encoded payload",
            TransportMessagePacket.unwrap("#peer_topic", "peer_topic: encoded payload")
        )
        assertNull(
            TransportMessagePacket.unwrap("peer_topic", "other_topic: encoded payload")
        )
        assertNull(
            TransportMessagePacket.unwrap("invalid/topic", "invalid/topic: encoded payload")
        )
    }
}
