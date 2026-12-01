package com.aleks.netfeed.epoch

import android.content.Context
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.db.ContactEpochDao
import com.aleks.netfeed.db.ContactEpochEntity
import com.aleks.netfeed.db.EpochState
import com.aleks.netfeed.network.NetFeedNetworkService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

object EpochManager {

    private const val ROTATION_MESSAGE_THRESHOLD = 20
    private const val ROTATION_TIME_THRESHOLD_MS = 24 * 60 * 60 * 1000L // 24 часа

    /**
     * Реактивный Flow<List<String>> всех непустых currentIncomingTopic и nextIncomingTopic
     * по всем контактам для подписки сетевого транспорта ntfy
     */
    fun observeAllActiveTopics(dao: ContactEpochDao): Flow<List<String>> {
        return dao.observeAllContactEpochs().map { list ->
            val topics = mutableListOf<String>()
            list.forEach { contact ->
                if (contact.currentIncomingTopic.isNotBlank()) {
                    topics.add(contact.currentIncomingTopic)
                }
                val next = contact.nextIncomingTopic
                if (!next.isNullOrBlank()) {
                    topics.add(next)
                }
            }
            topics.distinct()
        }
    }

    suspend fun onHandshakeSessionActivated(
        dao: ContactEpochDao,
        contactId: String,
        localHashId: String,
        peerHashId: String,
        epochRoot: ByteArray,
        isInitiator: Boolean
    ): Long {
        require(contactId.isNotBlank())
        require(epochRoot.size == 32)

        val existing = dao.getContactEpoch(contactId)
        val epochNumber = initialEpochNumberForHandshake()
        val encryptedEpochRoot = EphemeralCryptoManager.encryptEpochRootForStorage(contactId, epochRoot)
        try {
            val state = if (existing == null) {
                ContactEpochEntity(
                    contactId = contactId,
                    sharedSecret = "",
                    encryptedEpochRoot = encryptedEpochRoot,
                    currentIncomingTopic = localHashId.trim().removePrefix("#").lowercase(),
                    currentOutgoingTopic = peerHashId.trim().removePrefix("#").lowercase(),
                    epochNumber = epochNumber,
                    isInitiator = isInitiator
                )
            } else if (!shouldInitializeHandshakeEpoch(existing)) {
                return existing.epochNumber
            } else {
                existing.copy(
                    sharedSecret = "",
                    encryptedEpochRoot = encryptedEpochRoot,
                    nextIncomingTopic = null,
                    epochState = EpochState.ACTIVE,
                    messageCounter = 0,
                    epochNumber = epochNumber,
                    isInitiator = isInitiator,
                    lastEpochTimestamp = System.currentTimeMillis()
                )
            }
            check(dao.upsertContactEpoch(state)) {
                "Handshake epoch could not be activated for $contactId"
            }
            return epochNumber
        } finally {
            EphemeralCryptoManager.safeShred(encryptedEpochRoot)
        }
    }

    suspend fun decryptControlPacket(
        dao: ContactEpochDao,
        contactId: String,
        encryptedBytes: ByteArray
    ): EpochControlPacket? {
        val contactState = dao.getContactEpoch(contactId) ?: return null
        val encryptedEpochRoot = contactState.encryptedEpochRoot ?: return null
        val epochKey = EphemeralCryptoManager.decryptEpochRootFromStorage(contactId, encryptedEpochRoot)
        return try {
            val plaintext = EphemeralCryptoManager.decryptMessage(encryptedBytes, epochKey)
            EpochControlPacket.parseFromJson(plaintext)?.takeIf {
                it.type == PacketType.EPOCH_PROPOSE || it.type == PacketType.EPOCH_ACK
            }
        } catch (_: SecurityException) {
            null
        } finally {
            EphemeralCryptoManager.safeShred(epochKey)
        }
    }

    /**
     * Повторная отправка актуального EPOCH_PROPOSE из состояния ожидания подтверждения.
     */
    suspend fun resendPendingEpochProposeIfNeeded(
        dao: ContactEpochDao,
        contactId: String
    ) {
        val contactState = dao.getContactEpoch(contactId) ?: return

        if (isRetryablePendingEpochProposal(contactState)) {
            val nextTopic = contactState.nextIncomingTopic ?: return
            val proposePacket = EpochControlPacket(
                type = PacketType.EPOCH_PROPOSE,
                topic = nextTopic,
                epochNumber = contactState.epochNumber + 1L,
                senderContactId = EphemeralCryptoManager.getCurrentUserHashId()
            )

            var secretBytes: ByteArray? = null
            var encryptedBytes: ByteArray? = null
            val stegoPayload = try {
                secretBytes = decryptEpochRoot(contactId, contactState) ?: return
                encryptedBytes = EphemeralCryptoManager.encryptMessage(
                    text = proposePacket.toJson(),
                    sharedSecret = secretBytes
                )
                EphemeralCryptoManager.steganographyEncode(encryptedBytes)
            } finally {
                EphemeralCryptoManager.safeShred(secretBytes, encryptedBytes)
            }

            NetFeedNetworkService.postStegoMessage(contactState.currentOutgoingTopic, stegoPayload)
        }
    }

    /**
     * Проверка и инициация смены эпохи (Epoch Ratchet) с защищённым корнем текущей сессии.
     */
    suspend fun checkAndInitiateEpochRotation(
        context: Context,
        dao: ContactEpochDao,
        contactId: String
    ) {
        val contactState = dao.getContactEpoch(contactId) ?: return

        // Если уже в PENDING_CONFIRMATION, дублируем отправку EPOCH_PROPOSE
        if (contactState.isInitiator && contactState.epochState == EpochState.PENDING_CONFIRMATION) {
            resendPendingEpochProposeIfNeeded(dao, contactId)
            return
        }

        val now = System.currentTimeMillis()
        val isThresholdReached = contactState.messageCounter >= ROTATION_MESSAGE_THRESHOLD ||
                (now - contactState.lastEpochTimestamp) >= ROTATION_TIME_THRESHOLD_MS

        if (contactState.isInitiator && contactState.epochState == EpochState.ACTIVE &&
            isThresholdReached && contactState.epochNumber < Long.MAX_VALUE
        ) {
            val newProposedTopic = normalizeEpochTopic(
                EphemeralCryptoManager.generateShortHashId(8)
            )
            val updatedState = contactState.copy(
                nextIncomingTopic = newProposedTopic,
                epochState = EpochState.PENDING_CONFIRMATION
            )
            if (!dao.upsertContactEpoch(updatedState)) return
            val pendingState = dao.getContactEpoch(contactId)
            if (pendingState == null ||
                pendingState.epochState != EpochState.PENDING_CONFIRMATION ||
                pendingState.nextIncomingTopic != newProposedTopic
            ) return

            val proposePacket = EpochControlPacket(
                type = PacketType.EPOCH_PROPOSE,
                topic = newProposedTopic,
                epochNumber = contactState.epochNumber + 1L,
                senderContactId = EphemeralCryptoManager.getCurrentUserHashId()
            )

            var secretBytes: ByteArray? = null
            var encryptedBytes: ByteArray? = null
            val stegoPayload = try {
                secretBytes = decryptEpochRoot(contactId, contactState) ?: return
                encryptedBytes = EphemeralCryptoManager.encryptMessage(
                    text = proposePacket.toJson(),
                    sharedSecret = secretBytes
                )
                EphemeralCryptoManager.steganographyEncode(encryptedBytes)
            } finally {
                EphemeralCryptoManager.safeShred(secretBytes, encryptedBytes)
            }

            val sent = NetFeedNetworkService.postStegoMessage(
                contactState.currentOutgoingTopic,
                stegoPayload
            )
            if (!sent) return
        }
    }

    suspend fun onMessageReceived(
        dao: ContactEpochDao,
        senderContactId: String,
        receivedOnTopic: String
    ) {
        val contactState = dao.getContactEpoch(senderContactId) ?: return

        if (contactState.epochState == EpochState.ACTIVE &&
            normalizeEpochTopic(receivedOnTopic) == contactState.currentIncomingTopic
        ) {
            dao.incrementMessageCounter(senderContactId)
        }
    }

    /**
     * Обработка входящего EPOCH_PROPOSE (на стороне получателя) с ключом из защищённого epoch root.
     */
    suspend fun handleEpochPropose(
        dao: ContactEpochDao,
        senderContactId: String,
        packet: EpochControlPacket,
        receivedOnTopic: String
    ) {
        val contactState = dao.getContactEpoch(senderContactId) ?: return
        val proposalDisposition = classifyEpochProposal(
            contactState, senderContactId, packet, receivedOnTopic
        )
        if (proposalDisposition == EpochProposalDisposition.REJECT) return
        val isNewProposal = proposalDisposition == EpochProposalDisposition.NEW
        val isRetryOfPendingProposal = proposalDisposition == EpochProposalDisposition.RETRY_PENDING

        val ackPacket = EpochControlPacket(
            type = PacketType.EPOCH_ACK,
            topic = packet.topic,
            epochNumber = packet.epochNumber,
            senderContactId = EphemeralCryptoManager.getCurrentUserHashId()
        )

        var secretBytes: ByteArray? = null
        var encryptedBytes: ByteArray? = null
        val stegoPayload = try {
            secretBytes = decryptEpochRoot(senderContactId, contactState) ?: return
            encryptedBytes = EphemeralCryptoManager.encryptMessage(
                text = ackPacket.toJson(),
                sharedSecret = secretBytes
            )
            EphemeralCryptoManager.steganographyEncode(encryptedBytes)
        } finally {
            EphemeralCryptoManager.safeShred(secretBytes, encryptedBytes)
        }

        if (isNewProposal) {
            if (!dao.upsertContactEpoch(
                    contactState.copy(
                        nextIncomingTopic = packet.topic,
                        epochState = EpochState.PENDING_CONFIRMATION
                    )
                )
            ) return
            val pending = dao.getContactEpoch(senderContactId)
            if (pending == null ||
                pending.epochState != EpochState.PENDING_CONFIRMATION ||
                pending.nextIncomingTopic != packet.topic
            ) return
        }
        val sent = NetFeedNetworkService.postStegoMessage(packet.topic, stegoPayload)
        if (shouldPromoteResponderEpochAfterAckSent(
                sent,
                contactState,
                packet.topic,
                packet.epochNumber
            ) && (isNewProposal || isRetryOfPendingProposal)
        ) {
            dao.promoteResponderTopicAfterAckSent(
                contactId = senderContactId,
                expectedTopic = packet.topic,
                expectedEpochNumber = packet.epochNumber
            )
        }
    }

    /**
     * Обработка входящего EPOCH_ACK (на стороне инициатора).
     */
    suspend fun handleEpochAck(
        dao: ContactEpochDao,
        senderContactId: String,
        packet: EpochControlPacket,
        receivedOnTopic: String
    ) {
        val contactState = dao.getContactEpoch(senderContactId) ?: return
        if (!shouldPromoteEpochAck(contactState, senderContactId, packet, receivedOnTopic)) return

        dao.promoteNextTopicToActive(
            contactId = senderContactId,
            expectedTopic = packet.topic,
            expectedEpochNumber = packet.epochNumber
        )
    }

    private fun decryptEpochRoot(contactId: String, contactState: ContactEpochEntity): ByteArray? {
        val encryptedRoot = contactState.encryptedEpochRoot ?: return null
        return EphemeralCryptoManager.decryptEpochRootFromStorage(contactId, encryptedRoot)
    }
}

internal fun initialEpochNumberForHandshake(): Long = 1L

internal fun normalizeEpochTopic(topic: String): String =
    topic.trim().removePrefix("#").lowercase()

internal enum class EpochProposalDisposition {
    REJECT,
    NEW,
    RETRY_PENDING,
    COMMITTED_DUPLICATE
}

internal fun classifyEpochProposal(
    state: ContactEpochEntity,
    expectedSender: String,
    packet: EpochControlPacket,
    receivedOnTopic: String
): EpochProposalDisposition {
    val normalizedReceivedTopic = normalizeEpochTopic(receivedOnTopic)
    if (state.isInitiator ||
        packet.type != PacketType.EPOCH_PROPOSE ||
        normalizedReceivedTopic != state.currentIncomingTopic ||
        !isValidEpochControlSender(packet, expectedSender)
    ) return EpochProposalDisposition.REJECT

    if (state.epochState == EpochState.ACTIVE &&
        isExpectedEpochControlPacket(
            packet, PacketType.EPOCH_PROPOSE, expectedSender, state.epochNumber
        )
    ) return EpochProposalDisposition.NEW

    if (state.epochState == EpochState.PENDING_CONFIRMATION &&
        isExpectedEpochControlPacket(
            packet, PacketType.EPOCH_PROPOSE, expectedSender, state.epochNumber
        ) &&
        state.nextIncomingTopic == packet.topic
    ) return EpochProposalDisposition.RETRY_PENDING

    if (state.epochState == EpochState.ACTIVE &&
        packet.epochNumber == state.epochNumber &&
        packet.topic == state.currentOutgoingTopic
    ) return EpochProposalDisposition.COMMITTED_DUPLICATE

    return EpochProposalDisposition.REJECT
}

internal fun shouldPromoteEpochAck(
    state: ContactEpochEntity,
    expectedSender: String,
    packet: EpochControlPacket,
    receivedOnTopic: String
): Boolean {
    val normalizedReceivedTopic = normalizeEpochTopic(receivedOnTopic)
    return state.isInitiator &&
        state.epochState == EpochState.PENDING_CONFIRMATION &&
        state.nextIncomingTopic == packet.topic &&
        normalizedReceivedTopic == state.nextIncomingTopic &&
        isExpectedEpochControlPacket(
            packet, PacketType.EPOCH_ACK, expectedSender, state.epochNumber
        )
}

internal fun isRetryablePendingEpochProposal(state: ContactEpochEntity): Boolean =
    state.isInitiator &&
        state.epochState == EpochState.PENDING_CONFIRMATION &&
        !state.nextIncomingTopic.isNullOrBlank() &&
        state.epochNumber < Long.MAX_VALUE

internal fun shouldPromoteResponderEpochAfterAckSent(
    ackSent: Boolean,
    state: ContactEpochEntity,
    expectedTopic: String,
    expectedEpochNumber: Long
): Boolean =
    ackSent &&
        !state.isInitiator &&
        state.epochState == EpochState.PENDING_CONFIRMATION &&
        state.nextIncomingTopic == expectedTopic &&
        state.epochNumber < Long.MAX_VALUE &&
        expectedEpochNumber == state.epochNumber + 1L

internal fun shouldInitializeHandshakeEpoch(existing: ContactEpochEntity?): Boolean =
    existing == null || existing.epochState == EpochState.REVOKED
