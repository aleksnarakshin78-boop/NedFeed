package com.aleks.netfeed.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Входящие сетевые пакеты для гарантированной дедупликации и восстановления после сбоев.
 *
 * Состояния обработки (status):
 * - "RECEIVED": Пакет сохранён и ожидает обработки.
 * - "PROCESSING": Обработчик атомарно захватил пакет для расшифровки/валидации.
 * - "PROCESSED": Обработка успешно завершена, прикладное действие зафиксировано.
 *
 * Применение: При аварийном завершении процесса восстановление зависшего статуса "PROCESSING"
 * выполняется транзакционным механизмом DAO на этапе реализации логики обработки.
 */
@Entity(
    tableName = "durable_inbox",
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
data class DurableInboxEntity(
    @PrimaryKey
    @ColumnInfo(name = "packetFingerprint", typeAffinity = ColumnInfo.BLOB)
    val packetFingerprint: ByteArray,

    @ColumnInfo(name = "sessionId", typeAffinity = ColumnInfo.BLOB)
    val sessionId: ByteArray,

    @ColumnInfo(name = "sequenceNumber")
    val sequenceNumber: Long,

    @ColumnInfo(name = "rawPacketBlob", typeAffinity = ColumnInfo.BLOB)
    val rawPacketBlob: ByteArray,

    @ColumnInfo(name = "status")
    val status: String = "RECEIVED",

    @ColumnInfo(name = "createdAt")
    val createdAt: Long = System.currentTimeMillis()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as DurableInboxEntity

        if (!packetFingerprint.contentEquals(other.packetFingerprint)) return false
        if (!sessionId.contentEquals(other.sessionId)) return false
        if (sequenceNumber != other.sequenceNumber) return false
        if (!rawPacketBlob.contentEquals(other.rawPacketBlob)) return false
        if (status != other.status) return false
        if (createdAt != other.createdAt) return false

        return true
    }


    override fun hashCode(): Int {
        var result = packetFingerprint.contentHashCode()
        result = 31 * result + sessionId.contentHashCode()
        result = 31 * result + sequenceNumber.hashCode()
        result = 31 * result + rawPacketBlob.contentHashCode()
        result = 31 * result + status.hashCode()
        result = 31 * result + createdAt.hashCode()
        return result
    }
}
