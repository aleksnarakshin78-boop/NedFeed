package com.aleks.netfeed.crypto

import com.aleks.netfeed.db.HandshakeSessionEntity
import com.aleks.netfeed.db.HandshakeSessionPolicy
import com.aleks.netfeed.db.HandshakeSessionState
import com.aleks.netfeed.db.ReplayRegistryEntity
import com.aleks.netfeed.db.wasReplayInserted
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandshakeCoordinatorTest {
    @Test
    fun stateMachineRejectsIllegalRegressions() {
        assertTrue(HandshakeSessionState.AWAITING_ACK.canTransitionTo(HandshakeSessionState.VERIFYING))
        assertTrue(HandshakeSessionState.ACTIVE.canTransitionTo(HandshakeSessionState.REVOKED))
        assertTrue(HandshakeSessionState.ACK_PENDING.canTransitionTo(HandshakeSessionState.FAILED))
        assertFalse(HandshakeSessionState.ACTIVE.canTransitionTo(HandshakeSessionState.AWAITING_ACK))
        assertFalse(HandshakeSessionState.ACTIVE.canTransitionTo(HandshakeSessionState.VERIFYING))
        assertFalse(HandshakeSessionState.REVOKED.canTransitionTo(HandshakeSessionState.ACTIVE))
    }

    @Test
    fun simultaneousInitPeersChooseSameSessionAndOppositeRoles() {
        val lowIdentity = ByteArray(32) { 0x01 }
        val highIdentity = ByteArray(32) { 0x7f }
        val lowInitId = ByteArray(32) { 0x11 }
        val highInitId = ByteArray(32) { 0x22 }

        val lowDecision = HandshakeSimultaneousInit.resolve(
            lowIdentity, highIdentity, lowInitId, highInitId
        )
        val highDecision = HandshakeSimultaneousInit.resolve(
            highIdentity, lowIdentity, highInitId, lowInitId
        )

        assertEquals(HandshakeRole.INITIATOR, lowDecision.role)
        assertEquals(HandshakeRole.RESPONDER, highDecision.role)
        assertArrayEquals(lowInitId, lowDecision.sessionId)
        assertArrayEquals(lowDecision.sessionId, highDecision.sessionId)
    }

    @Test
    fun replayKeyIsStableAndBindsPacketTypeSessionNonceAndTranscript() {
        val packet = packet()
        val replayKey = packet.replayRegistryKey()
        assertEquals(32, replayKey.size)
        assertArrayEquals(replayKey, packet.copy().replayRegistryKey())
        assertArrayEquals(replayKey, ReplayRegistryEntity.forHandshakePacket(packet).registryKey)
        assertFalse(replayKey.contentEquals(
            packet.copy(sessionId = ByteArray(32) { 0x12 }).replayRegistryKey()
        ))
        assertFalse(replayKey.contentEquals(
            packet.copy(nonce = ByteArray(32) { 0x44 }).replayRegistryKey()
        ))
        assertFalse(replayKey.contentEquals(
            packet.copy(transcriptHash = ByteArray(32) { 0x56 }).replayRegistryKey()
        ))
        assertFalse(replayKey.contentEquals(
            packet.copy(type = HandshakeType.HANDSHAKE_ACK).replayRegistryKey()
        ))
    }

    @Test
    fun replayRegistryIgnoreResultRejectsDuplicate() {
        assertFalse(wasReplayInserted(-1L))
        assertTrue(wasReplayInserted(1L))
    }

    @Test
    fun ackTranscriptIsBoundToInitTranscript() {
        val initHash = packet().calculateTranscriptHash()
        val ack = packet().copy(
            type = HandshakeType.HANDSHAKE_ACK,
            peerEphemeralPublicKey = ByteArray(32) { 0x66 },
            peerIdentityPublicKey = ByteArray(32) { 0x77 },
            peerStaticPublicKey = ByteArray(32) { 0x33 }
        )
        assertFalse(ack.calculateTranscriptHash(initHash).contentEquals(
            ack.calculateTranscriptHash(ByteArray(32) { 0x12 })
        ))
    }

    @Test
    fun activeSessionCannotBeOverwrittenByOlderGenerationOrChangedIdentity() {
        val peerId = ByteArray(32) { 0x21 }
        val peerStatic = ByteArray(32) { 0x31 }
        val active = session(peerId, peerStatic, generation = 4, status = "ACTIVE")
        val stale = session(peerId, peerStatic, generation = 3, status = "VERIFYING")
        assertTrue(runCatching {
            HandshakeSessionPolicy.requireActivationAllowed(stale, active, 4)
        }.isFailure)

        val changedIdentity = session(peerId, ByteArray(32) { 0x32 }, generation = 5, status = "VERIFYING")
        assertTrue(runCatching {
            HandshakeSessionPolicy.requireActivationAllowed(changedIdentity, active, 4)
        }.isFailure)

        val next = session(peerId, peerStatic, generation = 5, status = "VERIFYING")
        HandshakeSessionPolicy.requireActivationAllowed(next, active, 4)
    }

    private fun packet() = HandshakePacket(
        protocolVersion = 1,
        type = HandshakeType.HANDSHAKE_INIT,
        sessionId = ByteArray(32) { 0x11 },
        nonce = ByteArray(32) { 0x22 },
        timestampMs = 1_700_000_000_000L,
        senderHashId = "#PEER",
        peerHashId = "#LOCAL",
        senderEphemeralPublicKey = ByteArray(32) { 0x33 },
        senderIdentityPublicKey = ByteArray(32) { 0x44 },
        senderStaticPublicKey = ByteArray(32) { 0x45 },
        peerEphemeralPublicKey = null,
        peerIdentityPublicKey = null,
        peerStaticPublicKey = null,
        transcriptHash = ByteArray(32) { 0x55 },
        signature = ByteArray(64) { 0x66 }
    )

    private fun session(
        peerId: ByteArray,
        peerStatic: ByteArray,
        generation: Long,
        status: String
    ) = HandshakeSessionEntity(
        sessionId = ByteArray(32) { generation.toByte() },
        peerMasterId = peerId,
        channelBindingHash = ByteArray(32) { 0x11 },
        encryptedSendKey = byteArrayOf(1),
        encryptedRecvKey = byteArrayOf(2),
        status = status,
        generation = generation,
        peerIdentityPublicKey = peerId,
        peerStaticPublicKey = peerStatic
    )
}
