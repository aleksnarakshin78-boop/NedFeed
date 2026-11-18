package com.aleks.netfeed.epoch

import android.content.Context
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.db.ContactEpochDao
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

    /**
     * Проверка и инициация смены эпохи (Epoch Ratchet)
     * Если isInitiator == true, epochState == ACTIVE и messageCounter >= 20 (или прошло более 24 часов),
     * генерируем новый топик newTopic, сохраняем в nextIncomingTopic, переводим статус в PENDING_CONFIRMATION
     * и отправляем пакет EPOCH_PROPOSE в currentOutgoingTopic.
     */
    suspend fun checkAndInitiateEpochRotation(
        context: Context,
        dao: ContactEpochDao,
        contactId: String
    ) {
        val contactState = dao.getContactEpoch(contactId) ?: return

        val now = System.currentTimeMillis()
        val isThresholdReached = contactState.messageCounter >= ROTATION_MESSAGE_THRESHOLD ||
                (now - contactState.lastEpochTimestamp) >= ROTATION_TIME_THRESHOLD_MS

        if (contactState.isInitiator && contactState.epochState == EpochState.ACTIVE && isThresholdReached) {
            val newProposedTopic = EphemeralCryptoManager.generateShortHashId(8)
            val updatedState = contactState.copy(
                nextIncomingTopic = newProposedTopic,
                epochState = EpochState.PENDING_CONFIRMATION
            )
            dao.upsertContactEpoch(updatedState)

            val proposePacket = EpochControlPacket(
                type = PacketType.EPOCH_PROPOSE,
                topic = newProposedTopic,
                epochNumber = contactState.epochNumber + 1L,
                senderContactId = EphemeralCryptoManager.getCurrentUserHashId()
            )

            val encryptedBytes = EphemeralCryptoManager.encryptMessage(
                text = proposePacket.toJson(),
                sharedSecret = EphemeralCryptoManager.deriveChannelSecret(
                    EphemeralCryptoManager.getCurrentUserHashId(),
                    contactState.currentOutgoingTopic
                )
            )
            val stegoPayload = EphemeralCryptoManager.steganographyEncode(encryptedBytes)
            EphemeralCryptoManager.safeShred(encryptedBytes)

            NetFeedNetworkService.postStegoMessage(contactState.currentOutgoingTopic, stegoPayload)
        }
    }

    /**
     * Обработка входящего EPOCH_PROPOSE (на стороне получателя):
     * Если packet.epochNumber > currentEpochNumber, обновляем currentOutgoingTopic = packet.newTopic,
     * обновляем epochNumber и отправляем пакет EPOCH_ACK.
     * Идемпотентность: Если EPOCH_PROPOSE с тем же epochNumber пришёл повторно, заново отправляем EPOCH_ACK.
     */
    suspend fun handleEpochPropose(
        dao: ContactEpochDao,
        senderContactId: String,
        packet: EpochControlPacket
    ) {
        val contactState = dao.getContactEpoch(senderContactId) ?: return

        if (packet.epochNumber > contactState.epochNumber) {
            val updated = contactState.copy(
                currentOutgoingTopic = packet.topic,
                epochNumber = packet.epochNumber
            )
            dao.upsertContactEpoch(updated)
        }

        val ackPacket = EpochControlPacket(
            type = PacketType.EPOCH_ACK,
            topic = packet.topic,
            epochNumber = packet.epochNumber,
            senderContactId = EphemeralCryptoManager.getCurrentUserHashId()
        )

        val encryptedBytes = EphemeralCryptoManager.encryptMessage(
            text = ackPacket.toJson(),
            sharedSecret = EphemeralCryptoManager.deriveChannelSecret(
                EphemeralCryptoManager.getCurrentUserHashId(),
                packet.topic
            )
        )
        val stegoPayload = EphemeralCryptoManager.steganographyEncode(encryptedBytes)
        EphemeralCryptoManager.safeShred(encryptedBytes)

        NetFeedNetworkService.postStegoMessage(packet.topic, stegoPayload)
        if (contactState.currentOutgoingTopic.isNotBlank()) {
            NetFeedNetworkService.postStegoMessage(contactState.currentOutgoingTopic, stegoPayload)
        }
    }

    /**
     * Обработка входящего EPOCH_ACK (на стороне инициатора):
     * Атомарно переводим currentIncomingTopic = nextIncomingTopic, сбрасываем nextIncomingTopic = null,
     * обнуляем messageCounter = 0 и ставим статус ACTIVE через транзакцию Room.
     */
    suspend fun handleEpochAck(
        dao: ContactEpochDao,
        senderContactId: String,
        packet: EpochControlPacket
    ) {
        val contactState = dao.getContactEpoch(senderContactId) ?: return

        if (contactState.epochState == EpochState.PENDING_CONFIRMATION &&
            contactState.nextIncomingTopic == packet.topic
        ) {
            dao.promoteNextTopicToActive(senderContactId)
        }
    }
}
