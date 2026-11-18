package com.aleks.netfeed.db

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class EpochState {
    ACTIVE,
    PENDING_CONFIRMATION
}

@Entity(tableName = "contact_epoch_state")
data class ContactEpochEntity(
    @PrimaryKey
    val contactId: String,
    val currentIncomingTopic: String,
    val nextIncomingTopic: String? = null,
    val currentOutgoingTopic: String,
    val epochState: EpochState = EpochState.ACTIVE,
    val messageCounter: Int = 0,
    val epochNumber: Long = 1L,
    val isInitiator: Boolean = false,
    val lastEpochTimestamp: Long = System.currentTimeMillis()
)
