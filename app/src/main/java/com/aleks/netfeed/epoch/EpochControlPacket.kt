package com.aleks.netfeed.epoch

enum class PacketType {
    EPOCH_PROPOSE,
    EPOCH_ACK,
    USER_MESSAGE
}

data class EpochControlPacket(
    val type: PacketType,
    val topic: String,
    val epochNumber: Long,
    val senderContactId: String
) {
    fun toJson(): String {
        return """{"type":"${type.name}","topic":"$topic","epochNumber":$epochNumber,"senderContactId":"$senderContactId"}"""
    }

    companion object {
        fun parseFromJson(json: String): EpochControlPacket? {
            return try {
                if (!json.startsWith("{") || !json.contains("\"type\"")) return null
                val typeStr = json.substringAfter("\"type\":\"").substringBefore("\"")
                val topicStr = json.substringAfter("\"topic\":\"").substringBefore("\"")
                val epochNumStr = json.substringAfter("\"epochNumber\":").substringBefore(",").substringBefore("}")
                val senderId = json.substringAfter("\"senderContactId\":\"").substringBefore("\"")

                val type = PacketType.valueOf(typeStr)
                val epochNumber = epochNumStr.toLongOrNull() ?: 1L
                EpochControlPacket(
                    type = type,
                    topic = topicStr,
                    epochNumber = epochNumber,
                    senderContactId = senderId
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}
