package com.aleks.netfeed.network

import android.content.Context
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.db.AppDatabase
import com.aleks.netfeed.db.HandshakeSessionDao
import com.aleks.netfeed.db.HandshakeSessionEntity
import com.aleks.netfeed.db.OutboxDao
import com.aleks.netfeed.db.OutboxEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.aleks.netfeed.security.RedactedLog

object OutboxProcessor {

    private const val TAG = "NetFeedOutbox"
    private const val STUCK_SENDING_TIMEOUT_MS = 5 * 60 * 1000L
    private val mutex = Mutex()
    private var startupSendingResetDone = false

    suspend fun processPendingOutbox(
        outboxDao: OutboxDao,
        sessionDao: HandshakeSessionDao,
        resolveRecipientTopic: suspend (session: HandshakeSessionEntity) -> String?,
        postMessage: suspend (recipientTopic: String, payload: String) -> Boolean = { topic, payload ->
            NetFeedNetworkService.postStegoMessage(topic, payload)
        }
    ): Int = mutex.withLock {
        withContext(Dispatchers.IO) {
            // Сброс после перезапуска процесса выполняется один раз и без таймаута давности.
            if (!startupSendingResetDone) {
                outboxDao.resetSendingMessagesAtProcessStart()
                startupSendingResetDone = true
            }

            // 1. Сброс зависших в уже активном процессе после таймаута.
            val now = System.currentTimeMillis()
            outboxDao.resetStuckSendingMessages(
                staleBefore = now - STUCK_SENDING_TIMEOUT_MS
            )

            val pendingList: List<OutboxEntity> = outboxDao.getPendingOutboxMessages()
                .sortedWith(
                    compareBy<OutboxEntity> { sessionKey(it.sessionId) }
                        .thenBy { it.sequenceNumber }
                )
            var sentCount = 0
            val blockedSessions = mutableSetOf<String>()

            for (item in pendingList) {
                val key = sessionKey(item.sessionId)
                if (key in blockedSessions) continue

                // 2. Атомарный захват записи на уровне БД (PENDING_SEND -> SENDING)
                val claimed = outboxDao.claimMessageForSending(item.messageId, now)
                if (claimed != 1) {
                    continue
                }

                try {
                    val session = sessionDao.getBySessionId(item.sessionId)
                    if (session == null ||
                        session.status != "ACTIVE" ||
                        session.peerHashId.isBlank()
                    ) {
                        outboxDao.updateStatus(item.messageId, "FAILED")
                        continue
                    }

                    val recipientTopic = resolveRecipientTopic(session)
                        ?.let(TransportMessagePacket::normalizeTopic)
                    if (recipientTopic == null) {
                        outboxDao.updateStatus(item.messageId, "PENDING_SEND")
                        blockedSessions += key
                        continue
                    }

                    val stegoPayload = EphemeralCryptoManager.steganographyEncode(item.ciphertextBlob)
                    val sent = postMessage(recipientTopic, stegoPayload)

                    if (sent) {
                        outboxDao.updateStatus(item.messageId, "SENT")
                        sentCount++
                    } else {
                        outboxDao.updateStatus(item.messageId, "PENDING_SEND")
                        blockedSessions += key
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) {
                        outboxDao.updateStatus(item.messageId, "PENDING_SEND")
                        throw e
                    }
                    RedactedLog.w(TAG, "Ошибка обработки сообщения из Outbox")
                    outboxDao.updateStatus(item.messageId, "PENDING_SEND")
                    blockedSessions += key
                }
            }
            sentCount
        }
    }

    suspend fun processPendingOutbox(context: Context): Int {
        val db = AppDatabase.getDatabase(context)
        val epochDao = db.contactEpochDao()
        return processPendingOutbox(
            outboxDao = db.outboxDao(),
            sessionDao = db.handshakeSessionDao(),
            resolveRecipientTopic = { session ->
                epochDao.getContactEpoch(session.peerHashId)?.currentOutgoingTopic
            }
        )
    }

    internal fun resetStartupSendingRecoveryForTests() {
        startupSendingResetDone = false
    }

    private fun sessionKey(sessionId: ByteArray): String =
        sessionId.joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

