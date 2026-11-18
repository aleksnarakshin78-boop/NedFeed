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

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContactEpoch(entity: ContactEpochEntity)

    @Query("UPDATE contact_epoch_state SET messageCounter = messageCounter + 1 WHERE contactId = :contactId")
    suspend fun incrementMessageCounter(contactId: String)

    @Query("UPDATE contact_epoch_state SET currentOutgoingTopic = :newTopic, epochNumber = :epochNumber WHERE contactId = :contactId")
    suspend fun updateOutgoingTopic(contactId: String, newTopic: String, epochNumber: Long)

    /**
     * Атомарный перевод следующего топика в активный с затиранием nextIncomingTopic
     */
    @Transaction
    suspend fun promoteNextTopicToActive(contactId: String) {
        val current = getContactEpoch(contactId) ?: return
        val nextTopic = current.nextIncomingTopic ?: return
        val updated = current.copy(
            currentIncomingTopic = nextTopic,
            nextIncomingTopic = null,
            epochState = EpochState.ACTIVE,
            messageCounter = 0,
            epochNumber = current.epochNumber + 1L,
            lastEpochTimestamp = System.currentTimeMillis()
        )
        upsertContactEpoch(updated)
    }
}
