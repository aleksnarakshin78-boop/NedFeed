package com.aleks.netfeed.crypto

enum class HandshakeType {
    HANDSHAKE_INIT,
    HANDSHAKE_ACK
}

data class HandshakePacket(
    val type: HandshakeType,
    val senderHashId: String,
    val ephemeralPublicKeyHex: String
) {
    fun toJson(): String {
        return """{"type":"${type.name}","senderHashId":"$senderHashId","ephemeralPublicKeyHex":"$ephemeralPublicKeyHex"}"""
    }

    companion object {
        fun parseFromJson(json: String): HandshakePacket? {
            return try {
                if (!json.contains("HANDSHAKE_")) return null
                val typeStr = json.substringAfter("\"type\":\"").substringBefore("\"")
                val sender = json.substringAfter("\"senderHashId\":\"").substringBefore("\"")
                val pubKeyHex = json.substringAfter("\"ephemeralPublicKeyHex\":\"").substringBefore("\"")

                HandshakePacket(
                    type = HandshakeType.valueOf(typeStr),
                    senderHashId = sender,
                    ephemeralPublicKeyHex = pubKeyHex
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}
