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
    fun toJson(): String =
        """{"type":${quoteJson(type.name)},"topic":${quoteJson(topic)},"epochNumber":$epochNumber,"senderContactId":${quoteJson(senderContactId)}}"""

    companion object {
        private val expectedFields = setOf("type", "topic", "epochNumber", "senderContactId")

        fun parseFromJson(json: String): EpochControlPacket? {
            if (json.length > MAX_PACKET_LENGTH) return null
            return try {
                val fields = FlatJsonObjectParser(json).parse()
                if (fields.keys != expectedFields) return null

                val typeName = fields["type"] as? String ?: return null
                val topic = fields["topic"] as? String ?: return null
                val epochNumber = (fields["epochNumber"] as? JsonNumber)
                    ?.value
                    ?.toLongOrNull()
                    ?: return null
                val senderContactId = fields["senderContactId"] as? String ?: return null
                val type = PacketType.valueOf(typeName)

                if (epochNumber <= 0L || !isValidTopic(topic) || !isValidContactId(senderContactId)) {
                    return null
                }
                EpochControlPacket(type, topic, epochNumber, senderContactId)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private const val MAX_PACKET_LENGTH = 8192
    }
}

internal fun isValidEpochControlSender(packet: EpochControlPacket, expectedSender: String): Boolean =
    isValidContactId(packet.senderContactId) &&
        isValidContactId(expectedSender) &&
        isValidTopic(packet.topic) &&
        packet.epochNumber > 0L &&
        normalizeContactId(packet.senderContactId) == normalizeContactId(expectedSender)

internal fun isExpectedEpochControlPacket(
    packet: EpochControlPacket,
    expectedType: PacketType,
    expectedSender: String,
    currentEpoch: Long
): Boolean =
    packet.type == expectedType &&
        isValidEpochControlSender(packet, expectedSender) &&
    currentEpoch > 0L &&
        currentEpoch < Long.MAX_VALUE &&
        packet.epochNumber == currentEpoch + 1L

private fun normalizeContactId(value: String): String =
    value.trim().removePrefix("#").lowercase()

private fun isValidContactId(value: String): Boolean =
    value.matches(Regex("^#[A-Za-z0-9_-]{1,64}$"))

private fun isValidTopic(value: String): Boolean =
    value.matches(Regex("^[A-Za-z0-9_-]{1,128}$")) && value == value.lowercase()

private data class JsonNumber(val value: String)

private class FlatJsonObjectParser(private val source: String) {
    private var position = 0

    fun parse(): Map<String, Any> {
        skipWhitespace()
        expect('{')
        skipWhitespace()
        val result = LinkedHashMap<String, Any>()
        if (consume('}')) {
            finish()
            return result
        }

        while (true) {
            skipWhitespace()
            val key = parseString()
            skipWhitespace()
            expect(':')
            skipWhitespace()
            val value: Any = if (peek() == '"') parseString() else JsonNumber(parseInteger())
            require(!result.containsKey(key)) { "Duplicate JSON key" }
            result[key] = value
            skipWhitespace()
            if (consume('}')) break
            expect(',')
        }
        finish()
        return result
    }

    private fun parseInteger(): String {
        val start = position
        while (position < source.length && source[position] !in charArrayOf(',', '}', ' ', '\t', '\n', '\r')) {
            position++
        }
        val value = source.substring(start, position)
        require(value.matches(Regex("-?(0|[1-9][0-9]*)"))) { "Invalid JSON value" }
        return value
    }

    private fun parseString(): String {
        expect('"')
        val result = StringBuilder()
        while (position < source.length) {
            val char = source[position++]
            when {
                char == '"' -> return result.toString()
                char == '\\' -> {
                    require(position < source.length) { "Invalid escape" }
                    when (val escaped = source[position++]) {
                        '"', '\\', '/' -> result.append(escaped)
                        'b' -> result.append('\b')
                        'f' -> result.append('\u000c')
                        'n' -> result.append('\n')
                        'r' -> result.append('\r')
                        't' -> result.append('\t')
                        'u' -> {
                            require(position + 4 <= source.length) { "Invalid unicode escape" }
                            val codeUnit = source.substring(position, position + 4).toIntOrNull(16)
                                ?: throw IllegalArgumentException("Invalid unicode escape")
                            result.append(codeUnit.toChar())
                            position += 4
                        }
                        else -> throw IllegalArgumentException("Invalid escape")
                    }
                }
                char.code < 0x20 -> throw IllegalArgumentException("Invalid control character")
                else -> result.append(char)
            }
        }
        throw IllegalArgumentException("Unterminated string")
    }

    private fun finish() {
        skipWhitespace()
        require(position == source.length) { "Trailing JSON data" }
    }

    private fun skipWhitespace() {
        while (position < source.length && source[position] in charArrayOf(' ', '\t', '\n', '\r')) {
            position++
        }
    }

    private fun peek(): Char? = source.getOrNull(position)

    private fun expect(expected: Char) {
        require(position < source.length && source[position] == expected) { "Invalid JSON structure" }
        position++
    }

    private fun consume(expected: Char): Boolean {
        if (position < source.length && source[position] == expected) {
            position++
            return true
        }
        return false
    }
}

private fun quoteJson(value: String): String = buildString {
    append('"')
    value.forEach { char ->
        when (char) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000c' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (char.code < 0x20) {
                append("\\u%04x".format(char.code))
            } else {
                append(char)
            }
        }
    }
    append('"')
}
