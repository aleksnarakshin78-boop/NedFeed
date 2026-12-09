package com.aleks.netfeed.crypto

import com.aleks.netfeed.db.HandshakeSessionDao
import com.aleks.netfeed.db.HandshakeSessionEntity
import com.aleks.netfeed.db.HandshakeSessionState
import android.content.Context
import com.aleks.netfeed.db.ReplayRegistryEntity
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface HandshakeCoordinatorResult {
    data class InitReady(val packet: HandshakePacket) : HandshakeCoordinatorResult
    data class AckReady(val packet: HandshakePacket) : HandshakeCoordinatorResult
    class SessionActivated(
        val sessionId: ByteArray,
        val generation: Long,
        val epochRoot: ByteArray,
        val isInitiator: Boolean
    ) : HandshakeCoordinatorResult
    data class LocalInitiatorWins(val sessionId: ByteArray) : HandshakeCoordinatorResult
    data object DuplicateOrStale : HandshakeCoordinatorResult
}

enum class HandshakeRole { INITIATOR, RESPONDER }

class SimultaneousInitResolution(val role: HandshakeRole, val sessionId: ByteArray)

object HandshakeSimultaneousInit {
    fun resolve(
        localIdentityPublicKey: ByteArray,
        peerIdentityPublicKey: ByteArray,
        localInitSessionId: ByteArray,
        peerInitSessionId: ByteArray
    ): SimultaneousInitResolution {
        require(localIdentityPublicKey.size == 32 && peerIdentityPublicKey.size == 32)
        require(localInitSessionId.size == 32 && peerInitSessionId.size == 32)
        val comparison = compareUnsigned(localIdentityPublicKey, peerIdentityPublicKey)
        require(comparison != 0) { "Peer identity keys must be distinct" }
        return if (comparison < 0) {
            SimultaneousInitResolution(HandshakeRole.INITIATOR, localInitSessionId.clone())
        } else {
            SimultaneousInitResolution(HandshakeRole.RESPONDER, peerInitSessionId.clone())
        }
    }

    private fun compareUnsigned(left: ByteArray, right: ByteArray): Int {
        for (index in left.indices) {
            val difference = (left[index].toInt() and 0xff) - (right[index].toInt() and 0xff)
            if (difference != 0) return difference
        }
        return 0
    }
}

class HandshakeCoordinator(
    private val sessionDao: HandshakeSessionDao,
    private val localHashId: String,
    private val peerHashId: String,
    private val localIdentity: IdentityKeyPair,
    trustedPeerIdentityPublicKey: ByteArray,
    trustedPeerStaticPublicKey: ByteArray,
    private val sessionKeyProtector: (sessionId: ByteArray, direction: String, key: ByteArray) -> ByteArray,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val createEphemeralPair: () -> Pair<ByteArray, ByteArray> =
        EphemeralCryptoManager::createX25519EphemeralPair
) {
    private val lock = Mutex()
    private val random = SecureRandom()
    private val peerIdentity = trustedPeerIdentityPublicKey.clone()
    private val peerStatic = trustedPeerStaticPublicKey.clone()
    private val initiatorSessions = ConcurrentHashMap<String, PendingInitiator>()
    private val responderSessions = ConcurrentHashMap<String, PendingResponder>()

    init {
        require(isValidHashId(localHashId) && isValidHashId(peerHashId))
        require(EphemeralCryptoManager.validateIdentityKeyPair(localIdentity))
        require(peerIdentity.size == 32)
        EphemeralCryptoManager.validateX25519PublicKey(peerStatic)
        require(!localIdentity.ed25519PublicKey.contentEquals(peerIdentity))
    }

    suspend fun createInit(): HandshakeCoordinatorResult.InitReady = lock.withLock {
        check(initiatorSessions.isEmpty()) { "An INIT is already pending for this peer" }
        check(sessionDao.getActiveForPeer(peerIdentity) == null) {
            "A confirmed session is already active for this peer"
        }
        val generation = Math.addExact(sessionDao.getHighestEstablishedGeneration(peerIdentity) ?: 0L, 1L)
        val (ephemeralPrivate, ephemeralPublic) = createEphemeralPair()
        val sessionId = ByteArray(32).also(random::nextBytes)
        val nonce = ByteArray(32).also(random::nextBytes)
        try {
            val unsigned = HandshakePacket(
                protocolVersion = 1,
                type = HandshakeType.HANDSHAKE_INIT,
                sessionId = sessionId,
                nonce = nonce,
                timestampMs = nowMs(),
                senderHashId = localHashId.trim(),
                peerHashId = peerHashId.trim(),
                senderEphemeralPublicKey = ephemeralPublic,
                senderIdentityPublicKey = localIdentity.ed25519PublicKey.clone(),
                senderStaticPublicKey = localIdentity.x25519PublicKey.clone(),
                peerEphemeralPublicKey = null,
                peerIdentityPublicKey = null,
                peerStaticPublicKey = null,
                transcriptHash = ByteArray(32),
                signature = ByteArray(64)
            )
            val transcriptHash = unsigned.calculateTranscriptHash()
            val packet = unsigned.copy(
                transcriptHash = transcriptHash,
                signature = EphemeralCryptoManager.signHandshakeTranscript(localIdentity, transcriptHash)
            )
            val session = HandshakeSessionEntity(
                sessionId = sessionId.clone(),
                peerMasterId = peerIdentity.clone(),
                peerHashId = peerHashId.trim(),
                channelBindingHash = transcriptHash.clone(),
                encryptedSendKey = byteArrayOf(),
                encryptedRecvKey = byteArrayOf(),
                status = HandshakeSessionState.INIT_CREATED.name,
                generation = generation,
                peerIdentityPublicKey = peerIdentity.clone(),
                peerStaticPublicKey = peerStatic.clone(),
                isInitiator = true
            )
            check(sessionDao.createOutgoingSession(
                ReplayRegistryEntity.forHandshakePacket(packet, sessionId, "OUTGOING_INIT"),
                session
            )) { "Could not register outgoing INIT" }
            initiatorSessions[sessionId.toHexKey()] = PendingInitiator(packet, ephemeralPrivate, generation)
            HandshakeCoordinatorResult.InitReady(packet)
        } catch (error: Exception) {
            EphemeralCryptoManager.safeShred(ephemeralPrivate, ephemeralPublic, sessionId, nonce)
            throw error
        }
    }

    suspend fun markInitSent(sessionId: ByteArray): Boolean = lock.withLock {
        val pending = initiatorSessions[sessionId.toHexKey()] ?: return@withLock false
        sessionDao.markInitAwaitingAck(sessionId, pending.generation)
        pending.awaitingAck = true
        true
    }

    suspend fun onIncomingInit(packet: HandshakePacket): HandshakeCoordinatorResult = lock.withLock {
        if (packet.type != HandshakeType.HANDSHAKE_INIT || !verifyPacket(packet, null) ||
            packet.peerEphemeralPublicKey != null || packet.peerIdentityPublicKey != null ||
            packet.peerStaticPublicKey != null
        ) return@withLock HandshakeCoordinatorResult.DuplicateOrStale

        if (sessionDao.getActiveForPeer(peerIdentity) != null) {
            return@withLock HandshakeCoordinatorResult.DuplicateOrStale
        }

        val competing = initiatorSessions.values.firstOrNull()
        if (competing != null && !competing.awaitingAck) {
            return@withLock HandshakeCoordinatorResult.DuplicateOrStale
        }
        if (competing != null) {
            val resolution = HandshakeSimultaneousInit.resolve(
                localIdentity.ed25519PublicKey,
                peerIdentity,
                competing.packet.sessionId,
                packet.sessionId
            )
            if (resolution.role == HandshakeRole.INITIATOR) {
                val replay = ReplayRegistryEntity.forHandshakePacket(packet, state = "HANDSHAKE_ACCEPTED")
                if (!sessionDao.recordCompetingInitForLocalWinner(replay, competing.packet.sessionId)) {
                    return@withLock HandshakeCoordinatorResult.DuplicateOrStale
                }
                competing.heldBySimultaneousInit = true
                return@withLock HandshakeCoordinatorResult.LocalInitiatorWins(resolution.sessionId)
            }
        }

        val sessionId = packet.sessionId.clone()
        val generation = competing?.generation
            ?: Math.addExact(sessionDao.getHighestEstablishedGeneration(peerIdentity) ?: 0L, 1L)
        val pending = prepareAck(packet, generation)
        val losingSessionId = competing?.packet?.sessionId
        val accepted = try {
            sessionDao.acceptVerifiedInit(
                ReplayRegistryEntity.forHandshakePacket(packet, sessionId),
                pending.session,
                losingLocalSessionId = losingSessionId
            )
        } catch (error: Exception) {
            pending.destroy()
            throw error
        }
        if (!accepted) {
            pending.destroy()
            return@withLock HandshakeCoordinatorResult.DuplicateOrStale
        }
        if (competing != null) {
            initiatorSessions.remove(competing.packet.sessionId.toHexKey())
            competing.destroy()
        }
        responderSessions[sessionId.toHexKey()] = pending
        HandshakeCoordinatorResult.AckReady(pending.ackPacket)
    }

    suspend fun onIncomingAck(packet: HandshakePacket): HandshakeCoordinatorResult = lock.withLock {
        if (packet.type != HandshakeType.HANDSHAKE_ACK) {
            return@withLock HandshakeCoordinatorResult.DuplicateOrStale
        }
        val pending = initiatorSessions[packet.sessionId.toHexKey()]
            ?: return@withLock HandshakeCoordinatorResult.DuplicateOrStale
        if (!pending.awaitingAck || !verifyPacket(packet, pending.packet.transcriptHash) ||
            !packet.sessionId.contentEquals(pending.packet.sessionId) ||
            !packet.nonce.contentEquals(pending.packet.nonce) ||
            packet.peerEphemeralPublicKey?.contentEquals(pending.packet.senderEphemeralPublicKey) != true ||
            packet.peerIdentityPublicKey?.contentEquals(localIdentity.ed25519PublicKey) != true ||
            packet.peerStaticPublicKey?.contentEquals(localIdentity.x25519PublicKey) != true
        ) return@withLock HandshakeCoordinatorResult.DuplicateOrStale

        val transcriptPrefix = EphemeralCryptoManager.concatSensitive(
            pending.packet.transcriptHash,
            packet.transcriptHash
        )
        var keys: DirectionalHandshakeKeys? = null
        var protectedSend: ByteArray? = null
        var protectedRecv: ByteArray? = null
        try {
            keys = EphemeralCryptoManager.deriveDirectionalHandshakeKeys(
                pending.ephemeralPrivate,
                packet.senderEphemeralPublicKey,
                localIdentity.x25519PrivateKey,
                packet.senderStaticPublicKey,
                transcriptPrefix,
                initiator = true
            )
            protectedSend = protectKey(packet.sessionId, "send", keys.txKey)
            protectedRecv = protectKey(packet.sessionId, "recv", keys.rxKey)
            val accepted = sessionDao.activateFromVerifiedAck(
                ReplayRegistryEntity.forHandshakePacket(packet),
                packet.sessionId,
                if (pending.heldBySimultaneousInit) HandshakeSessionState.INIT_HELD.name
                else HandshakeSessionState.AWAITING_ACK.name,
                protectedSend,
                protectedRecv,
                keys.transcriptHash
            )
            if (!accepted) {
                initiatorSessions.remove(packet.sessionId.toHexKey())
                pending.destroy()
                return@withLock HandshakeCoordinatorResult.DuplicateOrStale
            }
            initiatorSessions.remove(packet.sessionId.toHexKey())
            val generation = pending.generation
            pending.destroy()
            HandshakeCoordinatorResult.SessionActivated(
                sessionId = packet.sessionId.clone(),
                generation = generation,
                epochRoot = keys.epochRoot.clone(),
                isInitiator = true
            )
        } finally {
            EphemeralCryptoManager.safeShred(
                transcriptPrefix,
                protectedSend,
                protectedRecv,
                keys?.txKey,
                keys?.rxKey,
                keys?.transcriptHash,
                keys?.epochRoot
            )
        }
    }

    suspend fun confirmAckSent(sessionId: ByteArray): HandshakeCoordinatorResult.SessionActivated = lock.withLock {
        val pending = responderSessions[sessionId.toHexKey()]
            ?: throw IllegalStateException("No pending ACK for session")
        var protectedSend: ByteArray? = null
        var protectedRecv: ByteArray? = null
        try {
            protectedSend = protectKey(sessionId, "send", pending.keys.txKey)
            protectedRecv = protectKey(sessionId, "recv", pending.keys.rxKey)
            check(sessionDao.activateAfterAckSent(
                sessionId,
                HandshakeSessionState.ACK_PENDING.name,
                protectedSend,
                protectedRecv,
                pending.keys.transcriptHash
            )) { "Unable to activate the verified handshake session" }
            responderSessions.remove(sessionId.toHexKey())
            val generation = pending.session.generation
            val epochRoot = pending.keys.epochRoot.clone()
            pending.destroy()
            HandshakeCoordinatorResult.SessionActivated(
                sessionId = sessionId.clone(),
                generation = generation,
                epochRoot = epochRoot,
                isInitiator = false
            )
        } finally {
            EphemeralCryptoManager.safeShred(protectedSend, protectedRecv)
        }
    }

    suspend fun failAckSend(sessionId: ByteArray): Boolean = lock.withLock {
        val key = sessionId.toHexKey()
        val pending = responderSessions[key] ?: return@withLock false
        val failed = try {
            sessionDao.failAckSend(sessionId, pending.session.generation)
        } catch (_: Exception) {
            false
        }
        responderSessions.remove(key)
        pending.destroy()
        failed
    }

    fun destroyPendingSecrets() {
        initiatorSessions.values.forEach { it.destroy() }
        responderSessions.values.forEach { it.destroy() }
        initiatorSessions.clear()
        responderSessions.clear()
    }

    private fun prepareAck(packet: HandshakePacket, generation: Long): PendingResponder {
        val (ephemeralPrivate, ephemeralPublic) = createEphemeralPair()
        var prefix: ByteArray? = null
        var keys: DirectionalHandshakeKeys? = null
        try {
            val unsigned = HandshakePacket(
                protocolVersion = 1,
                type = HandshakeType.HANDSHAKE_ACK,
                sessionId = packet.sessionId.clone(),
                nonce = packet.nonce.clone(),
                timestampMs = nowMs(),
                senderHashId = localHashId.trim(),
                peerHashId = peerHashId.trim(),
                senderEphemeralPublicKey = ephemeralPublic,
                senderIdentityPublicKey = localIdentity.ed25519PublicKey.clone(),
                senderStaticPublicKey = localIdentity.x25519PublicKey.clone(),
                peerEphemeralPublicKey = packet.senderEphemeralPublicKey.clone(),
                peerIdentityPublicKey = packet.senderIdentityPublicKey.clone(),
                peerStaticPublicKey = packet.senderStaticPublicKey.clone(),
                transcriptHash = ByteArray(32),
                signature = ByteArray(64)
            )
            val ackTranscript = unsigned.calculateTranscriptHash(packet.transcriptHash)
            val ack = unsigned.copy(
                transcriptHash = ackTranscript,
                signature = EphemeralCryptoManager.signHandshakeTranscript(localIdentity, ackTranscript)
            )
            prefix = EphemeralCryptoManager.concatSensitive(packet.transcriptHash, ackTranscript)
            keys = EphemeralCryptoManager.deriveDirectionalHandshakeKeys(
                ephemeralPrivate,
                packet.senderEphemeralPublicKey,
                localIdentity.x25519PrivateKey,
                packet.senderStaticPublicKey,
                prefix,
                initiator = false
            )
            val session = HandshakeSessionEntity(
                sessionId = packet.sessionId.clone(),
                peerMasterId = peerIdentity.clone(),
                peerHashId = peerHashId.trim(),
                channelBindingHash = keys.transcriptHash.clone(),
                encryptedSendKey = byteArrayOf(),
                encryptedRecvKey = byteArrayOf(),
                status = HandshakeSessionState.INIT_HELD.name,
                generation = generation,
                peerIdentityPublicKey = packet.senderIdentityPublicKey.clone(),
                peerStaticPublicKey = packet.senderStaticPublicKey.clone(),
                isInitiator = false
            )
            val pending = PendingResponder(ack, session, keys)
            keys = null
            return pending
        } finally {
            EphemeralCryptoManager.safeShred(ephemeralPrivate, prefix, keys?.txKey, keys?.rxKey,
                keys?.transcriptHash, keys?.epochRoot)
        }
    }

    private fun verifyPacket(packet: HandshakePacket, previousTranscriptHash: ByteArray?): Boolean {
        val currentTime = nowMs()
        if (packet.protocolVersion != 1 || packet.sessionId.size != 32 || packet.nonce.size != 32 ||
            packet.timestampMs < 0 || currentTime < 0 || packet.transcriptHash.size != 32 ||
            packet.signature.size != 64 ||
            normalizeId(packet.senderHashId) != normalizeId(peerHashId) ||
            normalizeId(packet.peerHashId) != normalizeId(localHashId) ||
            !packet.senderIdentityPublicKey.contentEquals(peerIdentity) ||
            !packet.senderStaticPublicKey.contentEquals(peerStatic)
        ) return false
        if (packet.timestampMs > currentTime) {
            if (packet.timestampMs - currentTime > MAX_FUTURE_SKEW_MS) return false
        } else if (currentTime - packet.timestampMs > MAX_PACKET_AGE_MS) {
            return false
        }
        return try {
            EphemeralCryptoManager.validateX25519PublicKey(packet.senderEphemeralPublicKey)
            EphemeralCryptoManager.validateX25519PublicKey(packet.senderStaticPublicKey)
            val expectedHash = packet.calculateTranscriptHash(previousTranscriptHash)
            packet.transcriptHash.contentEquals(expectedHash) &&
                EphemeralCryptoManager.verifyHandshakeSignature(
                    packet.senderIdentityPublicKey,
                    packet.transcriptHash,
                    packet.signature
                )
        } catch (_: Exception) {
            false
        }
    }

    private fun protectKey(sessionId: ByteArray, direction: String, key: ByteArray): ByteArray {
        val sessionIdCopy = sessionId.clone()
        val keyCopy = key.clone()
        try {
            val protected = sessionKeyProtector(sessionIdCopy, direction, keyCopy)
            require(protected.isNotEmpty()) { "Session-key protector returned an empty value" }
            return protected
        } finally {
            EphemeralCryptoManager.safeShred(sessionIdCopy, keyCopy)
        }
    }

    private fun normalizeId(value: String): String = value.trim().removePrefix("#").lowercase()

    private fun isValidHashId(value: String): Boolean =
        Regex("^#[A-Za-z0-9_-]{1,63}$").matches(value.trim())

    private fun ByteArray.toHexKey(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private data class PendingInitiator(
        val packet: HandshakePacket,
        val ephemeralPrivate: ByteArray,
        val generation: Long,
        var awaitingAck: Boolean = false,
        var heldBySimultaneousInit: Boolean = false
    ) {
        fun destroy() = EphemeralCryptoManager.safeShred(ephemeralPrivate)
    }

    private data class PendingResponder(
        val ackPacket: HandshakePacket,
        val session: HandshakeSessionEntity,
        val keys: DirectionalHandshakeKeys
    ) {
        fun destroy() {
            EphemeralCryptoManager.safeShred(keys.txKey, keys.rxKey, keys.transcriptHash, keys.epochRoot)
        }
    }


    companion object {
        private const val MAX_PACKET_AGE_MS = 5 * 60 * 1000L
        private const val MAX_FUTURE_SKEW_MS = 60 * 1000L

        fun createForAndroid(
            context: Context,
            sessionDao: HandshakeSessionDao,
            localHashId: String,
            peerHashId: String,
            peerIdentityPublicKey: ByteArray,
            peerStaticPublicKey: ByteArray
        ): HandshakeCoordinator {
            val identity = EphemeralCryptoManager.ensureIdentityKeys(context)
            return HandshakeCoordinator(
                sessionDao = sessionDao,
                localHashId = localHashId,
                peerHashId = peerHashId,
                localIdentity = identity,
                trustedPeerIdentityPublicKey = peerIdentityPublicKey,
                trustedPeerStaticPublicKey = peerStaticPublicKey,
                sessionKeyProtector = { sessionId, direction, key ->
                    EphemeralCryptoManager.encryptHandshakeSessionKeyForStorage(
                        sessionId, direction, key
                    )
                }
            )
        }
    }
}
