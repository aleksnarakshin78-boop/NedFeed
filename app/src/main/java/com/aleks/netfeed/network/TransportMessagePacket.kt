package com.aleks.netfeed.network

internal data class SequencedMessage(
    val sequenceNumber: Long,
    val text: String
)

internal object TransportMessagePacket {
    private const val MESSAGE_MARKER = "NedFeed/Message/v1"
    private val validTopic = Regex("^[a-z0-9_-]{1,63}$")

    fun encode(sequenceNumber: Long, text: String): String {
        require(sequenceNumber > 0L)
        return "$MESSAGE_MARKER\n$sequenceNumber\n$text"
    }

    fun parse(plaintext: String): SequencedMessage? {
        val markerEnd = plaintext.indexOf('\n')
        if (markerEnd < 0 || plaintext.substring(0, markerEnd) != MESSAGE_MARKER) return null

        val sequenceEnd = plaintext.indexOf('\n', markerEnd + 1)
        if (sequenceEnd < 0) return null
        val sequence = plaintext.substring(markerEnd + 1, sequenceEnd).toLongOrNull()
            ?.takeIf { it > 0L } ?: return null

        return SequencedMessage(sequence, plaintext.substring(sequenceEnd + 1))
    }

    fun normalizeTopic(topic: String): String? {
        val normalized = topic.trim().removePrefix("#").lowercase()
        return normalized.takeIf(validTopic::matches)
    }

    fun unwrap(topic: String, payload: String): String? {
        val expectedTopic = normalizeTopic(topic) ?: return null
        val separator = payload.indexOf(':')
        if (separator <= 0) return null
        val envelopeTopic = normalizeTopic(payload.substring(0, separator)) ?: return null
        if (envelopeTopic != expectedTopic) return null
        return payload.substring(separator + 1).trim().takeIf(String::isNotEmpty)
    }
}
