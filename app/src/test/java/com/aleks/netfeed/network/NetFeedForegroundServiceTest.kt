package com.aleks.netfeed.network

import com.aleks.netfeed.db.ContactEpochEntity
import com.aleks.netfeed.db.EpochState
import com.aleks.netfeed.epoch.EpochControlPacket
import com.aleks.netfeed.epoch.PacketType
import com.aleks.netfeed.epoch.classifyEpochProposal
import com.aleks.netfeed.epoch.shouldPromoteEpochAck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetFeedForegroundServiceTest {

    @Test
    fun backgroundTransportTopicMatchingAndEpochControlProcessing() {
        val responderActive = ContactEpochEntity(
            contactId = "#PEER_1",
            sharedSecret = "",
            encryptedEpochRoot = byteArrayOf(1, 2, 3),
            currentIncomingTopic = "incoming_topic_1",
            currentOutgoingTopic = "outgoing_topic_1",
            epochState = EpochState.ACTIVE,
            epochNumber = 1L,
            isInitiator = false
        )

        val proposePacket = EpochControlPacket(
            type = PacketType.EPOCH_PROPOSE,
            topic = "new_next_topic",
            epochNumber = 2L,
            senderContactId = "#PEER_1"
        )

        // Verifying that background service topic match correctly identifies incoming proposal
        val disposition = classifyEpochProposal(
            state = responderActive,
            expectedSender = "#PEER_1",
            packet = proposePacket,
            receivedOnTopic = "incoming_topic_1"
        )

        assertEquals(com.aleks.netfeed.epoch.EpochProposalDisposition.NEW, disposition)
    }

    @Test
    fun backgroundTransportRejectsMismatchedTopic() {
        val initiatorPending = ContactEpochEntity(
            contactId = "#PEER_2",
            sharedSecret = "",
            encryptedEpochRoot = byteArrayOf(4, 5, 6),
            currentIncomingTopic = "old_incoming",
            nextIncomingTopic = "expected_next_topic",
            currentOutgoingTopic = "old_outgoing",
            epochState = EpochState.PENDING_CONFIRMATION,
            epochNumber = 1L,
            isInitiator = true
        )

        val ackPacket = EpochControlPacket(
            type = PacketType.EPOCH_ACK,
            topic = "expected_next_topic",
            epochNumber = 2L,
            senderContactId = "#PEER_2"
        )

        // Matching topic promotes
        assertTrue(
            shouldPromoteEpochAck(
                state = initiatorPending,
                expectedSender = "#PEER_2",
                packet = ackPacket,
                receivedOnTopic = "expected_next_topic"
            )
        )

        // Mismatched topic rejected
        assertFalse(
            shouldPromoteEpochAck(
                state = initiatorPending,
                expectedSender = "#PEER_2",
                packet = ackPacket,
                receivedOnTopic = "wrong_topic"
            )
        )
    }

    @Test
    fun subscribeToActiveTopicsReturnsActiveJob() = kotlinx.coroutines.runBlocking {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default + kotlinx.coroutines.Job())
        val topicsFlow = kotlinx.coroutines.flow.MutableStateFlow(listOf("topic1", "topic2"))
        val job = NetFeedNetworkService.subscribeToActiveTopics(
            scope = scope,
            topicsFlow = topicsFlow
        ) { _, _ -> }

        assertTrue(job.isActive)
        job.cancel()
        assertFalse(job.isActive)
    }
}
