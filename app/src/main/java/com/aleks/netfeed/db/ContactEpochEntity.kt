package com.aleks.netfeed.db

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.PrimaryKey

enum class EpochState {
    ACTIVE,
    PENDING_CONFIRMATION,
    REVOKED
}

@Entity(tableName = "contact_epoch_state")
data class ContactEpochEntity(
    @PrimaryKey
    val contactId: String,
    val sharedSecret: String,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB)
    val encryptedEpochRoot: ByteArray? = null,
    val currentIncomingTopic: String,
    val nextIncomingTopic: String? = null,
    val currentOutgoingTopic: String,
    val epochState: EpochState = EpochState.ACTIVE,
    val messageCounter: Int = 0,
    val epochNumber: Long = 1L,
    val isInitiator: Boolean = false,
    val lastEpochTimestamp: Long = System.currentTimeMillis()
)

internal fun isAllowedContactEpochTransition(
    existing: ContactEpochEntity,
    updated: ContactEpochEntity
): Boolean {
    if (existing.contactId != updated.contactId) return false

    fun sameProtectedMaterial(): Boolean =
        existing.sharedSecret == updated.sharedSecret &&
            existing.encryptedEpochRoot.contentEqualsOrBothNull(updated.encryptedEpochRoot) &&
            existing.isInitiator == updated.isInitiator
    fun sameTopics(): Boolean =
        existing.currentIncomingTopic == updated.currentIncomingTopic &&
            existing.currentOutgoingTopic == updated.currentOutgoingTopic
    val promotedIncomingTopic = if (existing.isInitiator) {
        existing.nextIncomingTopic
    } else {
        existing.currentIncomingTopic
    }
    val promotedOutgoingTopic = if (existing.isInitiator) {
        existing.currentOutgoingTopic
    } else {
        existing.nextIncomingTopic
    }

    if (existing.epochState == EpochState.ACTIVE &&
        updated.epochState == EpochState.PENDING_CONFIRMATION
    ) {
        return existing.epochNumber == updated.epochNumber &&
            existing.nextIncomingTopic == null &&
            !updated.nextIncomingTopic.isNullOrBlank() &&
            updated.nextIncomingTopic != existing.currentIncomingTopic &&
            updated.nextIncomingTopic != existing.currentOutgoingTopic &&
            updated.messageCounter == existing.messageCounter &&
            updated.lastEpochTimestamp == existing.lastEpochTimestamp &&
            sameProtectedMaterial() &&
            sameTopics()
    }

    if (existing.epochState == EpochState.PENDING_CONFIRMATION &&
        updated.epochState == EpochState.PENDING_CONFIRMATION
    ) {
        return existing.epochNumber == updated.epochNumber &&
            existing.nextIncomingTopic == updated.nextIncomingTopic &&
            updated.messageCounter == existing.messageCounter &&
            updated.lastEpochTimestamp == existing.lastEpochTimestamp &&
            sameProtectedMaterial() &&
            sameTopics()
    }

    if (existing.epochState == EpochState.PENDING_CONFIRMATION &&
        updated.epochState == EpochState.ACTIVE
    ) {
        return existing.epochNumber < Long.MAX_VALUE &&
            updated.epochNumber == existing.epochNumber + 1L &&
            !existing.nextIncomingTopic.isNullOrBlank() &&
            updated.nextIncomingTopic == null &&
            updated.messageCounter == 0 &&
            sameProtectedMaterial() &&
            updated.currentIncomingTopic == promotedIncomingTopic &&
            updated.currentOutgoingTopic == promotedOutgoingTopic
    }

    if (existing.epochState == EpochState.REVOKED &&
        updated.epochState == EpochState.ACTIVE
    ) {
        return updated.epochNumber == 1L &&
            updated.nextIncomingTopic == null &&
            updated.encryptedEpochRoot != null
    }

    return false
}

private fun ByteArray?.contentEqualsOrBothNull(other: ByteArray?): Boolean =
    if (this == null) other == null else other != null && contentEquals(other)
