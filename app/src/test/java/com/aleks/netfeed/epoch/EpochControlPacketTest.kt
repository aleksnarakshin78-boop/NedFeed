package com.aleks.netfeed.epoch

import com.aleks.netfeed.db.ContactEpochEntity
import com.aleks.netfeed.db.EpochState
import com.aleks.netfeed.db.isAllowedContactEpochTransition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpochControlPacketTest {
    @Test
    fun parsesExactControlPacketAndRoundTrips() {
        val packet = EpochControlPacket(
            type = PacketType.EPOCH_PROPOSE,
            topic = "topic_123",
            epochNumber = 2L,
            senderContactId = "#ABC123"
        )

        assertEquals(packet, EpochControlPacket.parseFromJson(packet.toJson()))
    }

    @Test
    fun rejectsDuplicateAndUnknownFields() {
        assertNull(
            EpochControlPacket.parseFromJson(
                """{"type":"EPOCH_ACK","type":"EPOCH_PROPOSE","topic":"topic","epochNumber":1,"senderContactId":"#ABC123"}"""
            )
        )
        assertNull(
            EpochControlPacket.parseFromJson(
                """{"type":"EPOCH_ACK","topic":"topic","epochNumber":1,"senderContactId":"#ABC123","extra":true}"""
            )
        )
    }

    @Test
    fun rejectsInvalidTypesAndValues() {
        listOf(
            """{"type":"EPOCH_ACK","topic":"topic","epochNumber":"1","senderContactId":"#ABC123"}""",
            """{"type":"EPOCH_ACK","topic":"topic","epochNumber":1.0,"senderContactId":"#ABC123"}""",
            """{"type":"EPOCH_ACK","topic":"topic","epochNumber":0,"senderContactId":"#ABC123"}""",
            """{"type":"EPOCH_ACK","topic":"topic","epochNumber":-1,"senderContactId":"#ABC123"}""",
            """{"type":"EPOCH_ACK","topic":"","epochNumber":1,"senderContactId":"#ABC123"}""",
            """{"type":"EPOCH_ACK","topic":"bad topic","epochNumber":1,"senderContactId":"#ABC123"}""",
            """{"type":"EPOCH_ACK","topic":"#topic","epochNumber":1,"senderContactId":"#ABC123"}""",
            """{"type":"EPOCH_ACK","topic":"Topic","epochNumber":1,"senderContactId":"#ABC123"}""",
            """{"type":"EPOCH_ACK","topic":"topic","epochNumber":1,"senderContactId":"ABC123"}""",
            """{"type":true,"topic":"topic","epochNumber":1,"senderContactId":"#ABC123"}"""
        ).forEach { assertNull(EpochControlPacket.parseFromJson(it)) }
    }

    @Test
    fun validatesExpectedSenderAndExactlyNextEpoch() {
        val valid = EpochControlPacket(
            PacketType.EPOCH_ACK,
            "topic",
            4L,
            "#PEER123"
        )

        assertTrue(isExpectedEpochControlPacket(valid, PacketType.EPOCH_ACK, "#peer123", 3L))
        assertFalse(isExpectedEpochControlPacket(valid, PacketType.EPOCH_ACK, "#OTHER123", 3L))
        assertFalse(isExpectedEpochControlPacket(valid, PacketType.EPOCH_ACK, "#PEER123", 4L))
        assertFalse(isExpectedEpochControlPacket(valid, PacketType.EPOCH_ACK, "invalid", 3L))
        assertFalse(isExpectedEpochControlPacket(valid, PacketType.EPOCH_ACK, "#PEER123", 0L))
        assertFalse(isExpectedEpochControlPacket(valid, PacketType.EPOCH_PROPOSE, "#PEER123", 3L))
    }

    @Test
    fun everyHandshakeStartsAtTheSameEpoch() {
        assertEquals(1L, initialEpochNumberForHandshake())
        assertEquals(1L, initialEpochNumberForHandshake())
    }

    @Test
    fun activeOrPendingEpochCannotBeReinitializedByRepeatedHandshake() {
        val active = ContactEpochEntity(
            contactId = "#PEER",
            sharedSecret = "",
            currentIncomingTopic = "incoming",
            currentOutgoingTopic = "outgoing",
            epochState = EpochState.ACTIVE,
            epochNumber = 7L
        )
        val pending = active.copy(
            epochState = EpochState.PENDING_CONFIRMATION,
            nextIncomingTopic = "next"
        )
        val revoked = active.copy(epochState = EpochState.REVOKED)

        assertFalse(shouldInitializeHandshakeEpoch(active))
        assertFalse(shouldInitializeHandshakeEpoch(pending))
        assertTrue(shouldInitializeHandshakeEpoch(null))
        assertTrue(shouldInitializeHandshakeEpoch(revoked))
    }

    @Test
    fun confirmedEpochTransitionsPromoteCorrectTopicForEachRole() {
        val initiatorPending = epochState(isInitiator = true).copy(
            nextIncomingTopic = "proposed-topic",
            epochState = EpochState.PENDING_CONFIRMATION
        )
        val initiatorActive = initiatorPending.copy(
            currentIncomingTopic = "proposed-topic",
            nextIncomingTopic = null,
            epochState = EpochState.ACTIVE,
            epochNumber = 2L,
            messageCounter = 0
        )
        val responderPending = epochState(isInitiator = false).copy(
            nextIncomingTopic = "proposed-topic",
            epochState = EpochState.PENDING_CONFIRMATION
        )
        val responderActive = responderPending.copy(
            currentOutgoingTopic = "proposed-topic",
            nextIncomingTopic = null,
            epochState = EpochState.ACTIVE,
            epochNumber = 2L,
            messageCounter = 0
        )

        assertTrue(isAllowedContactEpochTransition(
            initiatorPending, initiatorActive
        ))
        assertTrue(isAllowedContactEpochTransition(
            responderPending, responderActive
        ))
        assertFalse(isAllowedContactEpochTransition(
            responderPending,
            responderActive.copy(currentIncomingTopic = "unrelated-topic")
        ))
    }

    @Test
    fun duplicateProposalAndDelayedAckCannotAdvanceCommittedEpoch() {
        val committed = epochState(isInitiator = false).copy(
            currentOutgoingTopic = "proposed-topic",
            epochNumber = 2L
        )
        val duplicateProposal = EpochControlPacket(
            PacketType.EPOCH_PROPOSE, "proposed-topic", 2L, "#PEER"
        )
        val delayedAck = duplicateProposal.copy(type = PacketType.EPOCH_ACK)

        assertEquals(
            EpochProposalDisposition.COMMITTED_DUPLICATE,
            classifyEpochProposal(committed, "#PEER", duplicateProposal, "incoming")
        )
        assertFalse(shouldPromoteEpochAck(
            committed.copy(isInitiator = true), "#PEER", delayedAck, "proposed-topic"
        ))
    }

    @Test
    fun proposalClassificationCoversAllDispositionsAndRejections() {
        val responderActive = epochState(isInitiator = false)
        val validPropose = EpochControlPacket(
            PacketType.EPOCH_PROPOSE, "next-topic", 2L, "#PEER"
        )

        // NEW
        assertEquals(
            EpochProposalDisposition.NEW,
            classifyEpochProposal(responderActive, "#PEER", validPropose, "incoming")
        )

        // RETRY_PENDING
        val responderPending = responderActive.copy(
            nextIncomingTopic = "next-topic",
            epochState = EpochState.PENDING_CONFIRMATION
        )
        assertEquals(
            EpochProposalDisposition.RETRY_PENDING,
            classifyEpochProposal(responderPending, "#PEER", validPropose, "incoming")
        )

        // COMMITTED_DUPLICATE
        val responderCommitted = responderActive.copy(
            currentOutgoingTopic = "next-topic",
            epochNumber = 2L
        )
        assertEquals(
            EpochProposalDisposition.COMMITTED_DUPLICATE,
            classifyEpochProposal(responderCommitted, "#PEER", validPropose, "incoming")
        )

        // REJECT - initiator role
        assertEquals(
            EpochProposalDisposition.REJECT,
            classifyEpochProposal(responderActive.copy(isInitiator = true), "#PEER", validPropose, "incoming")
        )

        // REJECT - wrong sender
        assertEquals(
            EpochProposalDisposition.REJECT,
            classifyEpochProposal(responderActive, "#OTHER", validPropose, "incoming")
        )

        // REJECT - wrong epoch number
        assertEquals(
            EpochProposalDisposition.REJECT,
            classifyEpochProposal(responderActive, "#PEER", validPropose.copy(epochNumber = 1L), "incoming")
        )

        // REJECT - wrong transport topic
        assertEquals(
            EpochProposalDisposition.REJECT,
            classifyEpochProposal(responderActive, "#PEER", validPropose, "wrong-topic")
        )
    }

    @Test
    fun promoteEpochAckValidatesAllRequirements() {
        val initiatorPending = epochState(isInitiator = true).copy(
            nextIncomingTopic = "next-topic",
            epochState = EpochState.PENDING_CONFIRMATION
        )
        val validAck = EpochControlPacket(
            PacketType.EPOCH_ACK, "next-topic", 2L, "#PEER"
        )

        // Valid promotion
        assertTrue(shouldPromoteEpochAck(initiatorPending, "#PEER", validAck, "next-topic"))

        // Rejection - responder role
        assertFalse(shouldPromoteEpochAck(initiatorPending.copy(isInitiator = false), "#PEER", validAck, "next-topic"))

        // Rejection - mismatched nextIncomingTopic
        assertFalse(shouldPromoteEpochAck(initiatorPending, "#PEER", validAck.copy(topic = "other-topic"), "next-topic"))

        // Rejection - wrong receivedOnTopic
        assertFalse(shouldPromoteEpochAck(initiatorPending, "#PEER", validAck, "wrong-topic"))

        // Rejection - wrong epochNumber
        assertFalse(shouldPromoteEpochAck(initiatorPending, "#PEER", validAck.copy(epochNumber = 3L), "next-topic"))

        // Rejection - wrong sender
        assertFalse(shouldPromoteEpochAck(initiatorPending, "#OTHER", validAck, "next-topic"))
    }

    @Test
    fun proposalRetryRequiresTheSamePendingTopicAndAckRequiresMatchingPendingState() {
        val pendingResponder = epochState(isInitiator = false).copy(
            nextIncomingTopic = "first-topic",
            epochState = EpochState.PENDING_CONFIRMATION
        )
        val retry = EpochControlPacket(
            PacketType.EPOCH_PROPOSE, "first-topic", 2L, "#PEER"
        )
        val conflictingProposal = retry.copy(topic = "second-topic")
        val pendingInitiator = pendingResponder.copy(isInitiator = true)
        val matchingAck = retry.copy(type = PacketType.EPOCH_ACK)

        assertEquals(
            EpochProposalDisposition.RETRY_PENDING,
            classifyEpochProposal(pendingResponder, "#PEER", retry, "incoming")
        )
        assertEquals(
            EpochProposalDisposition.REJECT,
            classifyEpochProposal(pendingResponder, "#PEER", conflictingProposal, "incoming")
        )
        assertTrue(shouldPromoteEpochAck(
            pendingInitiator, "#PEER", matchingAck, "first-topic"
        ))
        assertFalse(shouldPromoteEpochAck(
            pendingInitiator, "#PEER", matchingAck.copy(topic = "second-topic"), "first-topic"
        ))
        assertFalse(shouldPromoteEpochAck(
            pendingInitiator, "#OTHER", matchingAck, "first-topic"
        ))
        assertFalse(shouldPromoteEpochAck(
            pendingInitiator, "#PEER", matchingAck.copy(epochNumber = 1L), "first-topic"
        ))
        assertFalse(shouldPromoteEpochAck(
            pendingInitiator, "#PEER", matchingAck, "wrong-transport-topic"
        ))
    }

    @Test
    fun invalidProposalSenderEpochOrTransportTopicIsRejected() {
        val activeResponder = epochState(isInitiator = false)
        val valid = EpochControlPacket(
            PacketType.EPOCH_PROPOSE, "next-topic", 2L, "#PEER"
        )

        assertEquals(
            EpochProposalDisposition.NEW,
            classifyEpochProposal(activeResponder, "#PEER", valid, "incoming")
        )
        assertEquals(
            EpochProposalDisposition.REJECT,
            classifyEpochProposal(activeResponder, "#OTHER", valid, "incoming")
        )
        assertEquals(
            EpochProposalDisposition.REJECT,
            classifyEpochProposal(activeResponder, "#PEER", valid.copy(epochNumber = 1L), "incoming")
        )
        assertEquals(
            EpochProposalDisposition.REJECT,
            classifyEpochProposal(activeResponder, "#PEER", valid.copy(type = PacketType.EPOCH_ACK), "incoming")
        )
        assertEquals(
            EpochProposalDisposition.REJECT,
            classifyEpochProposal(activeResponder, "#PEER", valid, "wrong-transport-topic")
        )
    }

    @Test
    fun failedAckSendKeepsResponderPendingAndProposalRetryable() {
        val pendingResponder = epochState(isInitiator = false).copy(
            nextIncomingTopic = "first-topic",
            epochState = EpochState.PENDING_CONFIRMATION
        )

        assertFalse(shouldPromoteResponderEpochAfterAckSent(
            ackSent = false,
            state = pendingResponder,
            expectedTopic = "first-topic",
            expectedEpochNumber = 2L
        ))
        assertTrue(shouldPromoteResponderEpochAfterAckSent(
            ackSent = true,
            state = pendingResponder,
            expectedTopic = "first-topic",
            expectedEpochNumber = 2L
        ))
        assertFalse(shouldPromoteResponderEpochAfterAckSent(
            ackSent = true,
            state = pendingResponder,
            expectedTopic = "other-topic",
            expectedEpochNumber = 2L
        ))
        assertTrue(isRetryablePendingEpochProposal(pendingResponder.copy(isInitiator = true)))
        assertFalse(isRetryablePendingEpochProposal(
            pendingResponder.copy(isInitiator = true, epochNumber = Long.MAX_VALUE)
        ))
    }

    @Test
    fun failedProposeSendLeavesPendingInitiatorEpochRetryable() {
        val pendingInitiator = epochState(isInitiator = true).copy(
            nextIncomingTopic = "next-topic",
            epochNumber = 7L,
            epochState = EpochState.PENDING_CONFIRMATION
        )

        assertTrue(isRetryablePendingEpochProposal(pendingInitiator))
        assertEquals(7L, pendingInitiator.epochNumber)
        assertEquals("next-topic", pendingInitiator.nextIncomingTopic)
    }

    @Test
    fun pendingEpochCannotBeReplacedByAnotherTopicOrRewriteRoot() {
        val active = epochState(isInitiator = true)
        val pending = active.copy(
            nextIncomingTopic = "first-topic",
            epochState = EpochState.PENDING_CONFIRMATION
        )

        assertTrue(isAllowedContactEpochTransition(
            active,
            active.copy(
                nextIncomingTopic = "first-topic",
                epochState = EpochState.PENDING_CONFIRMATION
            )
        ))
        assertFalse(isAllowedContactEpochTransition(
            pending,
            pending.copy(nextIncomingTopic = "second-topic")
        ))
        assertFalse(isAllowedContactEpochTransition(
            active,
            active.copy(encryptedEpochRoot = byteArrayOf(9))
        ))
    }

    private fun epochState(isInitiator: Boolean) = ContactEpochEntity(
        contactId = "#PEER",
        sharedSecret = "",
        encryptedEpochRoot = byteArrayOf(1, 2, 3),
        currentIncomingTopic = "incoming",
        currentOutgoingTopic = "outgoing",
        isInitiator = isInitiator,
        epochNumber = 1L,
        messageCounter = 4,
        lastEpochTimestamp = 100L
    )
}
