package com.aleks.netfeed.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "outbox",
    indices = [
        Index(value = ["sessionId", "sequenceNumber"], unique = true)
    ],
    foreignKeys = [
        ForeignKey(
            entity = HandshakeSessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.RESTRICT
        )
    ]
)
data class OutboxEntity(
    @PrimaryKey
    @ColumnInfo(name = "messageId")
    val messageId: String,

    @ColumnInfo(name = "sessionId", typeAffinity = ColumnInfo.BLOB)
    val sessionId: ByteArray,

    @ColumnInfo(name = "sequenceNumber")
    val sequenceNumber: Long,

    @ColumnInfo(name = "ciphertextBlob", typeAffinity = ColumnInfo.BLOB)
    val ciphertextBlob: ByteArray,

    @ColumnInfo(name = "status")
    val status: String = "PENDING_SEND",

    @ColumnInfo(name = "createdAt")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "claimedAt")
    val claimedAt: Long = 0L
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as OutboxEntity

        if (messageId != other.messageId) return false
        if (!sessionId.contentEquals(other.sessionId)) return false
        if (sequenceNumber != other.sequenceNumber) return false
        if (!ciphertextBlob.contentEquals(other.ciphertextBlob)) return false
        if (status != other.status) return false
        if (createdAt != other.createdAt) return false

        return true
    }

    override fun hashCode(): Int {
        var result = messageId.hashCode()
        result = 31 * result + sessionId.contentHashCode()
        result = 31 * result + sequenceNumber.hashCode()
        result = 31 * result + ciphertextBlob.contentHashCode()
        result = 31 * result + status.hashCode()
        result = 31 * result + createdAt.hashCode()
        return result
    }
}
