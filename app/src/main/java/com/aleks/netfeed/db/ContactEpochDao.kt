package com.aleks.netfeed.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ContactEpochDao {
    @Query("SELECT * FROM contact_epoch_state WHERE contactId = :contactId LIMIT 1")
    suspend fun getContactEpoch(contactId: String): ContactEpochEntity?

    @Query("SELECT * FROM contact_epoch_state")
    suspend fun getAllContactEpochs(): List<ContactEpochEntity>

    @Query("SELECT * FROM contact_epoch_state")
    fun observeAllContactEpochs(): Flow<List<ContactEpochEntity>>

    /**
     * Ограниченная точка записи epoch-состояния: подтверждаются только переходы
     * текущего epoch-ratchet, а активный epoch/root нельзя заменить произвольной записью.
     */
    @Transaction
    suspend fun upsertContactEpoch(entity: ContactEpochEntity): Boolean {
        val existing = getContactEpoch(entity.contactId)
        if (existing != null && !isAllowedContactEpochTransition(existing, entity)) return false
        insertOrReplaceContactEpoch(entity)
        return true
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrReplaceContactEpoch(entity: ContactEpochEntity)

    @Query("UPDATE contact_epoch_state SET messageCounter = messageCounter + 1 WHERE contactId = :contactId")
    suspend fun incrementMessageCounter(contactId: String)

    /**
     * Атомарный перевод следующего топика в активный с затиранием nextIncomingTopic
     */
    @Transaction
    suspend fun promoteNextTopicToActive(
        contactId: String,
        expectedTopic: String,
        expectedEpochNumber: Long
    ): Boolean {
        val current = getContactEpoch(contactId) ?: return false
        val nextTopic = current.nextIncomingTopic ?: return false
        if (!current.isInitiator ||
            current.epochState != EpochState.PENDING_CONFIRMATION ||
            nextTopic != expectedTopic ||
            current.epochNumber == Long.MAX_VALUE ||
            expectedEpochNumber != current.epochNumber + 1L
        ) return false
        val updated = current.copy(
            currentIncomingTopic = nextTopic,
            nextIncomingTopic = null,
            epochState = EpochState.ACTIVE,
            messageCounter = 0,
            epochNumber = expectedEpochNumber,
            lastEpochTimestamp = System.currentTimeMillis()
        )
        if (!isAllowedContactEpochTransition(current, updated)) return false
        insertOrReplaceContactEpoch(updated)
        return true
    }

    @Transaction
    suspend fun promoteResponderTopicAfterAckSent(
        contactId: String,
        expectedTopic: String,
        expectedEpochNumber: Long
    ): Boolean {
        val current = getContactEpoch(contactId) ?: return false
        if (current.isInitiator ||
            current.epochState != EpochState.PENDING_CONFIRMATION ||
            current.nextIncomingTopic != expectedTopic ||
            current.epochNumber == Long.MAX_VALUE ||
            expectedEpochNumber != current.epochNumber + 1L
        ) return false
        val updated = current.copy(
            currentOutgoingTopic = expectedTopic,
            nextIncomingTopic = null,
            epochState = EpochState.ACTIVE,
            messageCounter = 0,
            epochNumber = expectedEpochNumber,
            lastEpochTimestamp = System.currentTimeMillis()
        )
        if (!isAllowedContactEpochTransition(current, updated)) return false
        insertOrReplaceContactEpoch(updated)
        return true
    }
}
