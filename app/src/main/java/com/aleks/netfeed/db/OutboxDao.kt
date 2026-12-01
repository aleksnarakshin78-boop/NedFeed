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

    @Query("SELECT COALESCE(MAX(sequenceNumber), 0) FROM outbox WHERE sessionId = :sessionId")
    suspend fun getHighestSequenceNumber(sessionId: ByteArray): Long

    @Query("UPDATE outbox SET status = 'PENDING_SEND' WHERE status = 'SENDING'")
    suspend fun resetStuckSendingMessages(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueueMessage(entity: OutboxEntity)

    @Query("UPDATE outbox SET status = :status WHERE messageId = :messageId")
    suspend fun updateStatus(messageId: String, status: String)

    @Query("DELETE FROM outbox WHERE messageId = :messageId")
    suspend fun deleteMessage(messageId: String)
}
