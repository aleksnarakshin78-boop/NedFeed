package com.aleks.netfeed.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.aleks.netfeed.crypto.HandshakePacket

@Entity(
    tableName = "replay_registry",
    indices = [
        Index(value = ["handshakeSessionId"], unique = true)
    ]
)
data class ReplayRegistryEntity(
    @PrimaryKey
    @ColumnInfo(name = "registryKey", typeAffinity = ColumnInfo.BLOB)
    val registryKey: ByteArray,

    @ColumnInfo(name = "handshakeSessionId", typeAffinity = ColumnInfo.BLOB)
    val handshakeSessionId: ByteArray? = null,

    @ColumnInfo(name = "senderMasterId", typeAffinity = ColumnInfo.BLOB)
    val senderMasterId: ByteArray? = null,

    @ColumnInfo(name = "rawMessage1", typeAffinity = ColumnInfo.BLOB)
    val rawMessage1: ByteArray? = null,

    @ColumnInfo(name = "state")
    val state: String,

    @ColumnInfo(name = "ownerId")
    val ownerId: String? = null,

    @ColumnInfo(name = "fencingToken")
    val fencingToken: Long = 0L,

    @ColumnInfo(name = "leaseUntilElapsedMs")
    val leaseUntilElapsedMs: Long = 0L,

    @ColumnInfo(name = "bootId")
    val bootId: String? = null,

    @ColumnInfo(name = "responseMessage2", typeAffinity = ColumnInfo.BLOB)
    val responseMessage2: ByteArray? = null,

    @ColumnInfo(name = "encryptedSessionState", typeAffinity = ColumnInfo.BLOB)
    val encryptedSessionState: ByteArray? = null,

    @ColumnInfo(name = "createdAt")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updatedAt")
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        fun forHandshakePacket(
            packet: HandshakePacket,
            handshakeSessionId: ByteArray? = null,
            state: String = "HANDSHAKE_ACCEPTED"
        ): ReplayRegistryEntity = ReplayRegistryEntity(
            registryKey = packet.replayRegistryKey(),
            handshakeSessionId = handshakeSessionId?.clone(),
            senderMasterId = packet.senderIdentityPublicKey.clone(),
            rawMessage1 = packet.toJson().toByteArray(Charsets.UTF_8),
            state = state
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as ReplayRegistryEntity

        if (!registryKey.contentEquals(other.registryKey)) return false
        if (handshakeSessionId != null) {
            if (other.handshakeSessionId == null) return false
            if (!handshakeSessionId.contentEquals(other.handshakeSessionId)) return false
        } else if (other.handshakeSessionId != null) return false
        if (senderMasterId != null) {
            if (other.senderMasterId == null) return false
            if (!senderMasterId.contentEquals(other.senderMasterId)) return false
        } else if (other.senderMasterId != null) return false
        if (rawMessage1 != null) {
            if (other.rawMessage1 == null) return false
            if (!rawMessage1.contentEquals(other.rawMessage1)) return false
        } else if (other.rawMessage1 != null) return false
        if (state != other.state) return false
        if (ownerId != other.ownerId) return false
        if (fencingToken != other.fencingToken) return false
        if (leaseUntilElapsedMs != other.leaseUntilElapsedMs) return false
        if (bootId != other.bootId) return false
        if (responseMessage2 != null) {
            if (other.responseMessage2 == null) return false
            if (!responseMessage2.contentEquals(other.responseMessage2)) return false
        } else if (other.responseMessage2 != null) return false
        if (encryptedSessionState != null) {
            if (other.encryptedSessionState == null) return false
            if (!encryptedSessionState.contentEquals(other.encryptedSessionState)) return false
        } else if (other.encryptedSessionState != null) return false
        if (createdAt != other.createdAt) return false
        if (updatedAt != other.updatedAt) return false

        return true
    }

    override fun hashCode(): Int {
        var result = registryKey.contentHashCode()
        result = 31 * result + (handshakeSessionId?.contentHashCode() ?: 0)
        result = 31 * result + (senderMasterId?.contentHashCode() ?: 0)
        result = 31 * result + (rawMessage1?.contentHashCode() ?: 0)
        result = 31 * result + state.hashCode()
        result = 31 * result + (ownerId?.hashCode() ?: 0)
        result = 31 * result + fencingToken.hashCode()
        result = 31 * result + leaseUntilElapsedMs.hashCode()
        result = 31 * result + (bootId?.hashCode() ?: 0)
        result = 31 * result + (responseMessage2?.contentHashCode() ?: 0)
        result = 31 * result + (encryptedSessionState?.contentHashCode() ?: 0)
        result = 31 * result + createdAt.hashCode()
        result = 31 * result + updatedAt.hashCode()
        return result
    }
}
