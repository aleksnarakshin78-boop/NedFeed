package com.aleks.netfeed.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface OutboxDao {
    @Query("SELECT * FROM outbox WHERE status = 'PENDING_SEND' ORDER BY createdAt ASC")
    suspend fun getPendingOutboxMessages(): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE sessionId = :sessionId ORDER BY sequenceNumber ASC")
    suspend fun getOutboxForSession(sessionId: ByteArray): List<OutboxEntity>

    @Query("""
        SELECT * FROM outbox
        WHERE sessionId = :sessionId
        ORDER BY sequenceNumber DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getOutboxPage(
        sessionId: ByteArray,
        limit: Int,
        offset: Int
    ): List<OutboxEntity>

    @Query("SELECT COALESCE(MAX(sequenceNumber), 0) FROM outbox WHERE sessionId = :sessionId")
    suspend fun getHighestSequenceNumber(sessionId: ByteArray): Long

    @Query("""
        UPDATE outbox
        SET status = 'PENDING_SEND', claimedAt = 0
        WHERE status = 'SENDING'
          AND (claimedAt = 0 OR claimedAt < :staleBefore)
    """)
    suspend fun resetStuckSendingMessages(staleBefore: Long): Int

    @Query("""
        UPDATE outbox
        SET status = 'PENDING_SEND', claimedAt = 0
        WHERE status = 'SENDING' AND claimedAt > 0
    """)
    suspend fun resetSendingMessagesAtProcessStart(): Int

    @Query("""
        UPDATE outbox
        SET status = 'SENDING', claimedAt = :claimedAt
        WHERE messageId = :messageId AND status = 'PENDING_SEND'
    """)
    suspend fun claimMessageForSending(messageId: String, claimedAt: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueueMessage(entity: OutboxEntity)

    @Query("""
        UPDATE outbox
        SET status = :status,
            claimedAt = CASE WHEN :status IN ('PENDING_SEND', 'SENT', 'FAILED') THEN 0 ELSE claimedAt END
        WHERE messageId = :messageId
    """)
    suspend fun updateStatus(messageId: String, status: String)

    @Query("DELETE FROM outbox WHERE messageId = :messageId")
    suspend fun deleteMessage(messageId: String)
}
