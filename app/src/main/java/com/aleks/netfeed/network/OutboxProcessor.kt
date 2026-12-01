package com.aleks.netfeed.network

import android.content.Context
import android.util.Log
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.db.AppDatabase
import com.aleks.netfeed.db.HandshakeSessionDao
import com.aleks.netfeed.db.OutboxDao
import com.aleks.netfeed.db.OutboxEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object OutboxProcessor {

    private const val TAG = "NetFeedOutbox"

    suspend fun processPendingOutbox(
        outboxDao: OutboxDao,
        sessionDao: HandshakeSessionDao,
        postMessage: suspend (recipientTag: String, payload: String) -> Boolean = { tag, payload ->
            NetFeedNetworkService.postStegoMessage(tag, payload)
        }
    ): Int = withContext(Dispatchers.IO) {
        // Сброс зависших при краше или обрыве сообщений из статуса SENDING обратно в PENDING_SEND
        outboxDao.resetStuckSendingMessages()

        val pendingList: List<OutboxEntity> = outboxDao.getPendingOutboxMessages()
        var sentCount = 0

        for (item in pendingList) {
            try {
                outboxDao.updateStatus(item.messageId, "SENDING")
                val session = sessionDao.getBySessionId(item.sessionId)
                if (session == null) {
                    outboxDao.updateStatus(item.messageId, "FAILED")
                    continue
                }

                val stegoPayload = EphemeralCryptoManager.steganographyEncode(item.ciphertextBlob)
                val recipientTag = String(session.peerMasterId, Charsets.UTF_8)
                val sent = postMessage(
                    recipientTag,
                    "$recipientTag:seq=${item.sequenceNumber}:$stegoPayload"
                )

                if (sent) {
                    outboxDao.updateStatus(item.messageId, "SENT")
                    sentCount++
                } else {
                    outboxDao.updateStatus(item.messageId, "PENDING_SEND")
                }
            } catch (e: Exception) {
                if (e is CancellationException) {
                    outboxDao.updateStatus(item.messageId, "PENDING_SEND")
                    throw e
                }
                Log.w(TAG, "Ошибка обработки сообщения из Outbox ${item.messageId}: ${e.message}")
                outboxDao.updateStatus(item.messageId, "PENDING_SEND")
            }
        }
        sentCount
    }

    suspend fun processPendingOutbox(context: Context): Int {
        val db = AppDatabase.getDatabase(context)
        return processPendingOutbox(db.outboxDao(), db.handshakeSessionDao())
    }
}

