package com.aleks.netfeed.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "handshake_session",
    indices = [
        Index(value = ["peerMasterId", "status", "generation"]),
        Index(value = ["peerHashId", "status"])
    ],
    foreignKeys = [
        ForeignKey(
            entity = ReplayRegistryEntity::class,
            parentColumns = ["handshakeSessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.RESTRICT
        )
    ]
)
data class HandshakeSessionEntity(
    @PrimaryKey
    @ColumnInfo(name = "sessionId", typeAffinity = ColumnInfo.BLOB)
    val sessionId: ByteArray,

    @ColumnInfo(name = "peerMasterId", typeAffinity = ColumnInfo.BLOB)
    val peerMasterId: ByteArray,

    @ColumnInfo(name = "peerHashId", defaultValue = "''")
    val peerHashId: String = "",

    @ColumnInfo(name = "channelBindingHash", typeAffinity = ColumnInfo.BLOB)
    val channelBindingHash: ByteArray,

    @ColumnInfo(name = "encryptedSendKey", typeAffinity = ColumnInfo.BLOB)
    val encryptedSendKey: ByteArray,

    @ColumnInfo(name = "encryptedRecvKey", typeAffinity = ColumnInfo.BLOB)
    val encryptedRecvKey: ByteArray,

    @ColumnInfo(name = "sendNonce")
    val sendNonce: Long = 0L,

    @ColumnInfo(name = "recvNonce")
    val recvNonce: Long = 0L,

    @ColumnInfo(name = "replayWindowMask", defaultValue = "0")
    val replayWindowMask: Long = 0L,

    @ColumnInfo(name = "status")
    val status: String = HandshakeSessionState.INIT_CREATED.name,

    @ColumnInfo(name = "generation", defaultValue = "0")
    val generation: Long = 0L,

    @ColumnInfo(name = "peerIdentityPublicKey", typeAffinity = ColumnInfo.BLOB, defaultValue = "X''")
    val peerIdentityPublicKey: ByteArray = byteArrayOf(),

    @ColumnInfo(name = "peerStaticPublicKey", typeAffinity = ColumnInfo.BLOB, defaultValue = "X''")
    val peerStaticPublicKey: ByteArray = byteArrayOf(),

    @ColumnInfo(name = "isInitiator", defaultValue = "0")
    val isInitiator: Boolean = false,

    @ColumnInfo(name = "createdAt")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updatedAt")
    val updatedAt: Long = System.currentTimeMillis()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as HandshakeSessionEntity

        if (!sessionId.contentEquals(other.sessionId)) return false
        if (!peerMasterId.contentEquals(other.peerMasterId)) return false
        if (peerHashId != other.peerHashId) return false
        if (!channelBindingHash.contentEquals(other.channelBindingHash)) return false
        if (!encryptedSendKey.contentEquals(other.encryptedSendKey)) return false
        if (!encryptedRecvKey.contentEquals(other.encryptedRecvKey)) return false
        if (sendNonce != other.sendNonce) return false
        if (recvNonce != other.recvNonce) return false
        if (replayWindowMask != other.replayWindowMask) return false
        if (status != other.status) return false
        if (generation != other.generation) return false
        if (!peerIdentityPublicKey.contentEquals(other.peerIdentityPublicKey)) return false
        if (!peerStaticPublicKey.contentEquals(other.peerStaticPublicKey)) return false
        if (isInitiator != other.isInitiator) return false
        if (createdAt != other.createdAt) return false
        if (updatedAt != other.updatedAt) return false

        return true
    }

    override fun hashCode(): Int {
        var result = sessionId.contentHashCode()
        result = 31 * result + peerMasterId.contentHashCode()
        result = 31 * result + peerHashId.hashCode()
        result = 31 * result + channelBindingHash.contentHashCode()
        result = 31 * result + encryptedSendKey.contentHashCode()
        result = 31 * result + encryptedRecvKey.contentHashCode()
        result = 31 * result + sendNonce.hashCode()
        result = 31 * result + recvNonce.hashCode()
        result = 31 * result + replayWindowMask.hashCode()
        result = 31 * result + status.hashCode()
        result = 31 * result + generation.hashCode()
        result = 31 * result + peerIdentityPublicKey.contentHashCode()
        result = 31 * result + peerStaticPublicKey.contentHashCode()
        result = 31 * result + isInitiator.hashCode()
        result = 31 * result + createdAt.hashCode()
        result = 31 * result + updatedAt.hashCode()
        return result
    }

    val parsedStatus: HandshakeSessionState
        get() = HandshakeSessionState.valueOf(status)
}

enum class HandshakeSessionState {
    NONE,
    INIT_CREATED,
    INIT_SENT,
    AWAITING_ACK,
    INIT_HELD,
    ACK_PENDING,
    VERIFYING,
    ACTIVE,
    REKEY_PENDING,
    REVOKED,
    FAILED;

    fun canTransitionTo(next: HandshakeSessionState): Boolean = when (this) {
        NONE -> next == INIT_CREATED || next == INIT_HELD
        INIT_CREATED -> next == INIT_SENT || next == INIT_HELD || next == REVOKED || next == FAILED
        INIT_SENT -> next == AWAITING_ACK || next == INIT_HELD || next == REVOKED || next == FAILED
        AWAITING_ACK -> next == INIT_HELD || next == VERIFYING || next == REVOKED || next == FAILED
        INIT_HELD -> next == AWAITING_ACK || next == ACK_PENDING || next == VERIFYING ||
            next == REVOKED || next == FAILED
        ACK_PENDING -> next == VERIFYING || next == REVOKED || next == FAILED
        VERIFYING -> next == ACTIVE || next == REVOKED || next == FAILED
        ACTIVE -> next == REKEY_PENDING || next == REVOKED
        REKEY_PENDING -> next == INIT_CREATED || next == INIT_SENT || next == AWAITING_ACK ||
            next == VERIFYING || next == REVOKED || next == FAILED
        REVOKED, FAILED -> false
    }
}

object HandshakeSessionPolicy {
    fun requireAllowedTransition(from: String, to: String) {
        val current = HandshakeSessionState.valueOf(from)
        val next = HandshakeSessionState.valueOf(to)
        check(current.canTransitionTo(next)) {
            "Illegal handshake state transition: $current -> $next"
        }
    }

    fun requireActivationAllowed(
        candidate: HandshakeSessionEntity,
        active: HandshakeSessionEntity?,
        highestEstablishedGeneration: Long
    ) {
        check(candidate.status == HandshakeSessionState.VERIFYING.name) {
            "Only a verified session can be activated"
        }
        check(candidate.generation > highestEstablishedGeneration) {
            "Handshake generation must increase monotonically"
        }
        check(candidate.encryptedSendKey.isNotEmpty() && candidate.encryptedRecvKey.isNotEmpty()) {
            "Active session requires protected directional keys"
        }
        check(candidate.peerMasterId.size == 32 && candidate.peerIdentityPublicKey.size == 32 &&
            candidate.peerStaticPublicKey.size == 32) {
            "Active session requires complete peer identity material"
        }
        if (active != null) {
            check(active.status == HandshakeSessionState.ACTIVE.name)
            check(candidate.peerMasterId.contentEquals(active.peerMasterId) &&
                candidate.peerIdentityPublicKey.contentEquals(active.peerIdentityPublicKey) &&
                candidate.peerStaticPublicKey.contentEquals(active.peerStaticPublicKey)) {
                "Cannot replace an active session with a different peer identity"
            }
        }
    }
}
