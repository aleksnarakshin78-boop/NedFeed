package com.aleks.netfeed.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface DurableInboxDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReceivedInternal(entity: DurableInboxEntity): Long

    @Query(
        """
        SELECT * FROM handshake_session
        WHERE sessionId = :sessionId AND status = 'ACTIVE'
        LIMIT 1
        """
    )
    suspend fun getActiveSessionForUpdate(sessionId: ByteArray): HandshakeSessionEntity?

    @Query(
        """
        UPDATE handshake_session
        SET recvNonce = :nextRecvNonce,
            replayWindowMask = :nextMask,
            updatedAt = :updatedAt
        WHERE sessionId = :sessionId AND status = 'ACTIVE'
        """
    )
    suspend fun updateSlidingWindowInternal(
        sessionId: ByteArray,
        nextRecvNonce: Long,
        nextMask: Long,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query(
        """
        UPDATE handshake_session
        SET recvNonce = :sequenceNumber
        WHERE sessionId = :sessionId
          AND status = 'ACTIVE'
          AND recvNonce < :sequenceNumber
        """
    )
    suspend fun advanceIncomingSequenceInternal(
        sessionId: ByteArray,
        sequenceNumber: Long
    ): Int

    @Query(
        """
        UPDATE contact_epoch_state
        SET messageCounter = messageCounter + 1
        WHERE contactId = :contactId
          AND epochState = 'ACTIVE'
          AND currentIncomingTopic = :receivedOnTopic
        """
    )
    suspend fun incrementEpochMessageCounterInternal(
        contactId: String,
        receivedOnTopic: String
    ): Int

    @Query(
        """
        UPDATE durable_inbox
        SET status = 'PROCESSED'
        WHERE packetFingerprint = :packetFingerprint AND status = 'RECEIVED'
        """
    )
    suspend fun markProcessedInternal(packetFingerprint: ByteArray): Int

    @Query("SELECT * FROM durable_inbox WHERE sessionId = :sessionId ORDER BY sequenceNumber")
    fun observeForSession(sessionId: ByteArray): Flow<List<DurableInboxEntity>>

    @Query("""
        SELECT * FROM durable_inbox
        WHERE sessionId = :sessionId
        ORDER BY sequenceNumber DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getInboxPage(
        sessionId: ByteArray,
        limit: Int,
        offset: Int
    ): List<DurableInboxEntity>

    @Query("""
        SELECT * FROM durable_inbox
        WHERE sessionId = :sessionId
        ORDER BY sequenceNumber DESC
        LIMIT :limit
    """)
    fun observeRecentForSession(
        sessionId: ByteArray,
        limit: Int
    ): Flow<List<DurableInboxEntity>>

    @Transaction
    suspend fun acceptIncomingMessage(
        entity: DurableInboxEntity,
        contactId: String,
        receivedOnTopic: String
    ): Boolean {
        require(entity.sequenceNumber > 0L)
        require(entity.status == "RECEIVED")

        val session = getActiveSessionForUpdate(entity.sessionId) ?: return false
        val seq = entity.sequenceNumber
        val recvNonce = session.recvNonce
        val currentMask = session.replayWindowMask

        val (nextRecvNonce, nextMask) = when {
            recvNonce == 0L -> {
                seq to 1L
            }
            seq > recvNonce -> {
                val shift = seq - recvNonce
                if (shift >= 64) {
                    seq to 1L
                } else {
                    seq to ((currentMask shl shift.toInt()) or 1L)
                }
            }
            else -> {
                val offset = recvNonce - seq
                if (offset >= 64) {
                    // Пакет старше допустимого диапазона окна [recvNonce - 63, recvNonce] -> отклоняем
                    return false
                }
                val bit = 1L shl offset.toInt()
                if ((currentMask and bit) != 0L) {
                    // Пакет уже принят (бит дубликата в маске установлен) -> отклоняем
                    return false
                }
                recvNonce to (currentMask or bit)
            }
        }

        // Вставка в durable_inbox (вернет -1L при дублировании PRIMARY KEY или UNIQUE)
        if (insertReceivedInternal(entity) == -1L) {
            return false
        }

        // Атомарно обновляем скользящее окно в handshake_session
        check(updateSlidingWindowInternal(entity.sessionId, nextRecvNonce, nextMask) == 1) {
            "Failed to update sliding window in handshake_session"
        }

        incrementEpochMessageCounterInternal(contactId, receivedOnTopic)
        check(markProcessedInternal(entity.packetFingerprint) == 1) {
            "Incoming packet could not be marked as processed"
        }
        return true
    }
}
