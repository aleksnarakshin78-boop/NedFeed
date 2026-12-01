package com.aleks.netfeed.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandshakePacketTest {
    private fun initPacket(nowMs: Long = 1_700_000_000_000L): HandshakePacket =
        HandshakePacket(
            protocolVersion = 1,
            type = HandshakeType.HANDSHAKE_INIT,
            sessionId = ByteArray(32) { 0x11 },
            nonce = ByteArray(32) { 0x22 },
            timestampMs = nowMs,
            senderHashId = "#AAAA",
            peerHashId = "#BBBB",
            senderEphemeralPublicKey = ByteArray(32) { 0x33.toByte() },
            senderIdentityPublicKey = ByteArray(32) { 0x44.toByte() },
            senderStaticPublicKey = ByteArray(32) { 0x45.toByte() },
            peerEphemeralPublicKey = null,
            peerIdentityPublicKey = null,
            peerStaticPublicKey = null,
            transcriptHash = ByteArray(32) { 0x55.toByte() },
            signature = ByteArray(64) { 0x66.toByte() }
        )

    @Test
    fun initSerializesAndParsesV1Packet() {
        val packet = initPacket()

        val parsed = HandshakePacket.parseFromJson(packet.toJson(), nowMs = packet.timestampMs)

        assertNotNull(parsed)
        assertEquals(HandshakeType.HANDSHAKE_INIT, parsed!!.type)
        assertEquals("#AAAA", parsed.senderHashId)
        assertEquals("#BBBB", parsed.peerHashId)
        assertArrayEquals(packet.sessionId, parsed.sessionId)
        assertArrayEquals(packet.nonce, parsed.nonce)
        assertArrayEquals(packet.senderEphemeralPublicKey, parsed.senderEphemeralPublicKey)
    }

    @Test
    fun ackRequiresBothPeerIdentityAndEphemeralKeys() {
        val ack = HandshakePacket(
            protocolVersion = 1,
            type = HandshakeType.HANDSHAKE_ACK,
            sessionId = ByteArray(32) { 0x11 },
            nonce = ByteArray(32) { 0x22 },
            timestampMs = 1_700_000_000_000L,
            senderHashId = "#BBBB",
            peerHashId = "#AAAA",
            senderEphemeralPublicKey = ByteArray(32) { 0x77.toByte() },
            senderIdentityPublicKey = ByteArray(32) { 0x88.toByte() },
            senderStaticPublicKey = ByteArray(32) { 0x89.toByte() },
            peerEphemeralPublicKey = ByteArray(32) { 0x99.toByte() },
            peerIdentityPublicKey = ByteArray(32) { 0xaa.toByte() },
            peerStaticPublicKey = ByteArray(32) { 0xab.toByte() },
            transcriptHash = ByteArray(32) { 0xbb.toByte() },
            signature = ByteArray(64) { 0xcc.toByte() }
        )
        assertNotNull(
            HandshakePacket.parseFromJson(
                ack.toJson(),
                nowMs = ack.timestampMs
            )
        )

        val tamperedJson = ack.toJson()
            .replace("\"peerEphemeralPublicKey\":\"${ack.peerEphemeralPublicKey!!.joinToString("") { "%02x".format(it.toInt() and 0xff) }}\"", "")
        assertNull(HandshakePacket.parseFromJson(tamperedJson, nowMs = ack.timestampMs))
    }

    @Test
    fun rejectOldFormatAndWrongVersion() {
        val now = 1_700_000_000_000L
        assertNull(HandshakePacket.parseFromJson("""{"t":0,"s":"#A","k":"abcd"}""", nowMs = now))
        val packetJson = initPacket(now).toJson()
        assertNull(
            HandshakePacket.parseFromJson(
                packetJson.replace("\"protocolVersion\":1", "\"protocolVersion\":2"),
                nowMs = now
            )
        )
        assertNull(
            HandshakePacket.parseFromJson(
                packetJson.dropLast(1) + ",\"unexpected\":\"x\"}",
                nowMs = now
            )
        )
        assertNull(
            HandshakePacket.parseFromJson(
                packetJson.replace("\"type\":", "\"protocolVersion\":1,\"type\":"),
                nowMs = now
            )
        )
    }

    @Test
    fun rejectStaleAndFuturePackets() {
        val packet = initPacket(nowMs = 1_700_000_000_000L)
        assertNull(
            HandshakePacket.parseFromJson(
                packet.toJson(),
                nowMs = packet.timestampMs + 5 * 60 * 1000L + 1
            )
        )
        assertNull(
            HandshakePacket.parseFromJson(
                packet.toJson(),
                nowMs = packet.timestampMs - 60_001L
            )
        )
    }

    @Test
    fun rejectMalformedTranscriptAndSignatureLengths() {
        val now = 1_700_000_000_000L
        val packet = initPacket(now)
        val badTranscript = packet.toJson()
            .replace(packet.transcriptHash.joinToString("") { "%02x".format(it.toInt() and 0xff) }, "0")
        assertNull(HandshakePacket.parseFromJson(badTranscript, nowMs = now))

        val badSignature = packet.toJson()
            .replace(packet.signature.joinToString("") { "%02x".format(it.toInt() and 0xff) }, "00")
        assertNull(HandshakePacket.parseFromJson(badSignature, nowMs = now))
    }

    @Test
    fun rejectInitWithResponderPeerFieldsAndAckWithMissingStaticIdentity() {
        val now = 1_700_000_000_000L
        val init = initPacket(now).toJson()
            .replace(
                "\"peerEphemeralPublicKey\":\"\"",
                "\"peerEphemeralPublicKey\":\"" + "11".repeat(32) + "\""
            )
        assertNull(HandshakePacket.parseFromJson(init, nowMs = now))

        val ack = HandshakePacket(
            protocolVersion = 1,
            type = HandshakeType.HANDSHAKE_ACK,
            sessionId = ByteArray(32) { 0x11 },
            nonce = ByteArray(32) { 0x22 },
            timestampMs = now,
            senderHashId = "#BBBB",
            peerHashId = "#AAAA",
            senderEphemeralPublicKey = ByteArray(32) { 0x77.toByte() },
            senderIdentityPublicKey = ByteArray(32) { 0x88.toByte() },
            senderStaticPublicKey = ByteArray(32) { 0x89.toByte() },
            peerEphemeralPublicKey = ByteArray(32) { 0x99.toByte() },
            peerIdentityPublicKey = ByteArray(32) { 0xaa.toByte() },
            peerStaticPublicKey = null,
            transcriptHash = ByteArray(32) { 0xbb.toByte() },
            signature = ByteArray(64) { 0xcc.toByte() }
        )
        assertNull(HandshakePacket.parseFromJson(ack.toJson(), nowMs = now))
    }

    @Test
    fun transcriptAndSignatureFieldsAreStableAfterRoundTrip() {
        val packet = initPacket()

        val parsed = HandshakePacket.parseFromJson(packet.toJson(), nowMs = packet.timestampMs)

        assertNotNull(parsed)
        assertArrayEquals(packet.transcriptHash, parsed!!.transcriptHash)
        assertArrayEquals(packet.signature, parsed.signature)
        assertFalse(parsed.signature.all { it == 0.toByte() })
    }

    @Test
    fun directionalKeysAreSeparatedAndDeterministic() {
        val aEphemeralPrivate = ByteArray(32) { 0x10 }
        val bEphemeralPrivate = ByteArray(32) { 0x20 }
        val aStaticPrivate = ByteArray(32) { 0x30 }
        val bStaticPrivate = ByteArray(32) { 0x40 }

        val aEphemeral = EphemeralCryptoManager.validateAndDeriveX25519PublicForTest(aEphemeralPrivate)
        val bEphemeral = EphemeralCryptoManager.validateAndDeriveX25519PublicForTest(bEphemeralPrivate)
        val aStatic = EphemeralCryptoManager.validateAndDeriveX25519PublicForTest(aStaticPrivate)
        val bStatic = EphemeralCryptoManager.validateAndDeriveX25519PublicForTest(bStaticPrivate)

        val transcript = ByteArray(64) { 0x55 }
        val a = EphemeralCryptoManager.deriveDirectionalHandshakeKeys(
            aEphemeralPrivate,
            bEphemeral,
            aStaticPrivate,
            bStatic,
            transcript,
            initiator = true
        )
        val b = EphemeralCryptoManager.deriveDirectionalHandshakeKeys(
            bEphemeralPrivate,
            aEphemeral,
            bStaticPrivate,
            aStatic,
            transcript,
            initiator = false
        )

        assertArrayEquals(a.txKey, b.rxKey)
        assertArrayEquals(a.rxKey, b.txKey)
        assertArrayEquals(a.transcriptHash, b.transcriptHash)
        assertArrayEquals(a.epochRoot, b.epochRoot)
        assertFalse(a.txKey.contentEquals(a.rxKey))
        assertTrue(a.txKey.all { it == 0.toByte() }.not())
        assertTrue(a.rxKey.all { it == 0.toByte() }.not())

        val tampered = EphemeralCryptoManager.deriveDirectionalHandshakeKeys(
            aEphemeralPrivate,
            bEphemeral,
            aStaticPrivate,
            ByteArray(32) { 0x41 },
            transcript,
            initiator = true
        )
        assertFalse(a.txKey.contentEquals(tampered.txKey))
    }

    @Test
    fun rejectInvalidAndX25519AllZeroPublicKeys() {
        val privateKey = ByteArray(32) { 0x10 }
        val publicKey = EphemeralCryptoManager.validateAndDeriveX25519PublicForTest(privateKey)
        EphemeralCryptoManager.validateX25519PublicKey(publicKey)

        assertTrue(runCatching {
            EphemeralCryptoManager.validateX25519PublicKey(ByteArray(31))
        }.isFailure)
        assertTrue(runCatching {
            EphemeralCryptoManager.validateX25519PublicKey(ByteArray(32))
        }.isFailure)
        assertTrue(runCatching {
            EphemeralCryptoManager.validateX25519PublicKey(ByteArray(32) { 0xff.toByte() })
        }.isFailure)
    }

    @Test
    fun signatureRoundTripAndTamperingRejection() {
        val identity = EphemeralCryptoManager.createIdentityKeys()
        val transcript = EphemeralCryptoManager.sha256("NedFeed transcript".toByteArray())
        val signature = EphemeralCryptoManager.signHandshakeTranscriptForTest(identity, transcript)

        assertTrue(
            EphemeralCryptoManager.verifyHandshakeSignature(
                identity.ed25519PublicKey,
                transcript,
                signature
            )
        )

        transcript[0] = (transcript[0].toInt() xor 1).toByte()
        assertFalse(
            EphemeralCryptoManager.verifyHandshakeSignature(
                identity.ed25519PublicKey,
                transcript,
                signature
            )
        )
    }
}
