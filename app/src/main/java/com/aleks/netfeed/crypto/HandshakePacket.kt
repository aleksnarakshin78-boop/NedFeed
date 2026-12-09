package com.aleks.netfeed.crypto

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

enum class HandshakeType { HANDSHAKE_INIT, HANDSHAKE_ACK }

data class HandshakePacket(
    val protocolVersion: Int,
    val type: HandshakeType,
    val sessionId: ByteArray,
    val nonce: ByteArray,
    val timestampMs: Long,
    val senderHashId: String,
    val peerHashId: String,
    val senderEphemeralPublicKey: ByteArray,
    val senderIdentityPublicKey: ByteArray,
    val senderStaticPublicKey: ByteArray,
    val peerEphemeralPublicKey: ByteArray?,
    val peerIdentityPublicKey: ByteArray?,
    val peerStaticPublicKey: ByteArray?,
    val transcriptHash: ByteArray,
    val signature: ByteArray
) {
    fun calculateTranscriptHash(previousTranscriptHash: ByteArray? = null): ByteArray {
        require(previousTranscriptHash == null || previousTranscriptHash.size == 32)
        return hashFields(
            "NedFeed/Handshake/Transcript/v1",
            listOf(
                previousTranscriptHash,
                ByteBuffer.allocate(Int.SIZE_BYTES).putInt(protocolVersion).array(),
                type.name.toByteArray(Charsets.UTF_8),
                sessionId,
                nonce,
                ByteBuffer.allocate(Long.SIZE_BYTES).putLong(timestampMs).array(),
                senderHashId.toByteArray(Charsets.UTF_8),
                peerHashId.toByteArray(Charsets.UTF_8),
                senderEphemeralPublicKey,
                senderIdentityPublicKey,
                senderStaticPublicKey,
                peerEphemeralPublicKey,
                peerIdentityPublicKey,
                peerStaticPublicKey
            )
        )
    }

    fun replayRegistryKey(): ByteArray {
        require(sessionId.size == 32 && nonce.size == 32 && transcriptHash.size == 32)
        return hashFields(
            "NedFeed/Handshake/Replay/v1",
            listOf(
                type.name.toByteArray(Charsets.UTF_8),
                sessionId,
                nonce,
                transcriptHash
            )
        )
    }

    fun toJson(): String = buildString {
        append('{')
        appendJsonNumber("v", protocolVersion.toString())
        appendJsonString("t", type.name)
        appendJsonString("sid", sessionId.toHex())
        appendJsonString("n", nonce.toHex())
        appendJsonNumber("ts", timestampMs.toString())
        appendJsonString("src", senderHashId)
        appendJsonString("dst", peerHashId)
        appendJsonString("eA", senderEphemeralPublicKey.toHex())
        appendJsonString("iA", senderIdentityPublicKey.toHex())
        appendJsonString("sA", senderStaticPublicKey.toHex())
        peerEphemeralPublicKey?.let { appendJsonString("eB", it.toHex()) }
        peerIdentityPublicKey?.let { appendJsonString("iB", it.toHex()) }
        peerStaticPublicKey?.let { appendJsonString("sB", it.toHex()) }
        appendJsonString("th", transcriptHash.toHex())
        appendJsonString("sig", signature.toHex())
        append('}')
    }

    private fun StringBuilder.appendJsonString(name: String, value: String) {
        if (last() != '{') append(',')
        appendJsonQuoted(name)
        append(':')
        appendJsonQuoted(value)
    }

    private fun StringBuilder.appendJsonNumber(name: String, value: String) {
        if (last() != '{') append(',')
        appendJsonQuoted(name)
        append(':')
        append(value)
    }

    private fun StringBuilder.appendJsonQuoted(value: String) {
        append('"')
        for (char in value) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000c' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char.code < 0x20) {
                    append("\\u")
                    append(char.code.toString(16).padStart(4, '0'))
                } else {
                    append(char)
                }
            }
        }
        append('"')
    }

    companion object {
        private fun hashFields(domain: String, fields: List<ByteArray?>): ByteArray {
            val encoded = ByteArrayOutputStream()
            DataOutputStream(encoded).use { output ->
                val domainBytes = domain.toByteArray(Charsets.UTF_8)
                output.writeInt(domainBytes.size)
                output.write(domainBytes)
                output.writeInt(fields.size)
                fields.forEach { field ->
                    if (field == null) {
                        output.writeInt(-1)
                    } else {
                        output.writeInt(field.size)
                        output.write(field)
                    }
                }
            }
            return MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray())
        }

        private val expectedFields = setOf(
            "protocolVersion",
            "type",
            "sessionId",
            "nonce",
            "timestampMs",
            "senderHashId",
            "peerHashId",
            "senderEphemeralPublicKey",
            "senderIdentityPublicKey",
            "senderStaticPublicKey",
            "peerEphemeralPublicKey",
            "peerIdentityPublicKey",
            "peerStaticPublicKey",
            "transcriptHash",
            "signature"
        )

        fun parseFromJson(
            json: String,
            nowMs: Long = System.currentTimeMillis(),
            maxPacketAgeMs: Long = 24 * 60 * 60 * 1000L
        ): HandshakePacket? {
            return try {
                val fields = StrictJsonObjectParser(json).parse()

                if (fields.getAnyNumber("v", "protocolVersion") != "1") return null
                val type = when (fields.getAnyString("t", "type")) {
                    "HANDSHAKE_INIT" -> HandshakeType.HANDSHAKE_INIT
                    "HANDSHAKE_ACK" -> HandshakeType.HANDSHAKE_ACK
                    else -> return null
                }
                val sessionId = fields.getAnyString("sid", "sessionId").fromHexOrNull(32) ?: return null
                val nonce = fields.getAnyString("n", "nonce").fromHexOrNull(32) ?: return null
                val timestampText = fields.getAnyNumber("ts", "timestampMs")
                if (!timestampText.isCanonicalInteger()) return null
                val timestampMs = timestampText.toLongOrNull() ?: return null
                if (timestampMs < 0 || nowMs < 0 || maxPacketAgeMs < 0) return null
                if (timestampMs > nowMs) {
                    if (timestampMs - nowMs > 12 * 60 * 60 * 1000L) return null
                } else if (nowMs - timestampMs > maxPacketAgeMs) {
                    return null
                }

                val senderHashId = fields.getAnyString("src", "senderHashId").trim()
                val peerHashId = fields.getAnyString("dst", "peerHashId").trim()
                if (!senderHashId.startsWith("#") || !peerHashId.startsWith("#")) return null

                val senderEphemeral = fields.getAnyString("eA", "senderEphemeralPublicKey")
                    .fromHexOrNull(32) ?: return null
                val senderIdentity = fields.getAnyString("iA", "senderIdentityPublicKey")
                    .fromHexOrNull(32) ?: return null
                val senderStatic = fields.getAnyString("sA", "senderStaticPublicKey")
                    .fromHexOrNull(32) ?: return null

                val peerEphemeralText = fields.getAnyOptionalString("eB", "peerEphemeralPublicKey") ?: ""
                val peerIdentityText = fields.getAnyOptionalString("iB", "peerIdentityPublicKey") ?: ""
                val peerStaticText = fields.getAnyOptionalString("sB", "peerStaticPublicKey") ?: ""
                val peerEphemeral = if (peerEphemeralText.isEmpty()) null
                    else peerEphemeralText.fromHexOrNull(32) ?: return null
                val peerIdentity = if (peerIdentityText.isEmpty()) null
                    else peerIdentityText.fromHexOrNull(32) ?: return null
                val peerStatic = if (peerStaticText.isEmpty()) null
                    else peerStaticText.fromHexOrNull(32) ?: return null

                val transcriptHash = fields.getAnyString("th", "transcriptHash")
                    .fromHexOrNull(32) ?: return null
                val signature = fields.getAnyString("sig", "signature")
                    .fromHexOrNull(64) ?: return null

                when (type) {
                    HandshakeType.HANDSHAKE_INIT -> {
                        if (peerEphemeral != null || peerIdentity != null || peerStatic != null) return null
                    }
                    HandshakeType.HANDSHAKE_ACK -> {
                        if (peerEphemeral == null || peerIdentity == null || peerStatic == null) return null
                    }
                }

                HandshakePacket(
                    protocolVersion = 1,
                    type = type,
                    sessionId = sessionId,
                    nonce = nonce,
                    timestampMs = timestampMs,
                    senderHashId = senderHashId,
                    peerHashId = peerHashId,
                    senderEphemeralPublicKey = senderEphemeral,
                    senderIdentityPublicKey = senderIdentity,
                    senderStaticPublicKey = senderStatic,
                    peerEphemeralPublicKey = peerEphemeral,
                    peerIdentityPublicKey = peerIdentity,
                    peerStaticPublicKey = peerStatic,
                    transcriptHash = transcriptHash,
                    signature = signature
                )
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun Map<String, StrictJsonValue>.getAnyString(vararg names: String): String =
            names.firstNotNullOfOrNull { (get(it) as? StrictJsonValue.StringValue)?.value }
                ?: throw IllegalArgumentException("Expected string field from: ${names.joinToString()}")

        private fun Map<String, StrictJsonValue>.getAnyNumber(vararg names: String): String =
            names.firstNotNullOfOrNull { (get(it) as? StrictJsonValue.NumberValue)?.value }
                ?: throw IllegalArgumentException("Expected number field from: ${names.joinToString()}")

        private fun Map<String, StrictJsonValue>.getAnyOptionalString(vararg names: String): String? =
            names.firstNotNullOfOrNull { (get(it) as? StrictJsonValue.StringValue)?.value }

        private fun String.isCanonicalInteger(): Boolean {
            if (isEmpty()) return false
            val digits = if (first() == '-') drop(1) else this
            return digits.isNotEmpty() && digits.all { it in '0'..'9' } &&
                (digits == "0" || digits.first() != '0') && this != "-0"
        }

        private fun ByteArray.toHex(): String = buildString(size * 2) {
            for (byte in this@toHex) {
                val value = byte.toInt() and 0xff
                append(HEX[value ushr 4])
                append(HEX[value and 0x0f])
            }
        }

        private fun String.fromHexOrNull(expectedLength: Int): ByteArray? {
            if (length != expectedLength * 2) return null
            val result = ByteArray(expectedLength)
            for (index in result.indices) {
                val high = this[index * 2].hexValue() ?: return null
                val low = this[index * 2 + 1].hexValue() ?: return null
                result[index] = ((high shl 4) or low).toByte()
            }
            return result
        }

        private fun Char.hexValue(): Int? = when (this) {
            in '0'..'9' -> this - '0'
            in 'a'..'f' -> this - 'a' + 10
            in 'A'..'F' -> this - 'A' + 10
            else -> null
        }

        private const val HEX = "0123456789abcdef"
    }
}

private sealed class StrictJsonValue {
    data class StringValue(val value: String) : StrictJsonValue()
    data class NumberValue(val value: String) : StrictJsonValue()
}

private class StrictJsonObjectParser(private val source: String) {
    private var position = 0

    fun parse(): Map<String, StrictJsonValue> {
        skipWhitespace()
        expect('{')
        skipWhitespace()
        val fields = LinkedHashMap<String, StrictJsonValue>()
        if (consume('}')) {
            skipWhitespace()
            require(position == source.length) { "Trailing JSON content" }
            return fields
        }

        while (true) {
            skipWhitespace()
            val key = parseString()
            skipWhitespace()
            expect(':')
            skipWhitespace()
            val value = when (peek()) {
                '"' -> StrictJsonValue.StringValue(parseString())
                '-', in '0'..'9' -> StrictJsonValue.NumberValue(parseNumber())
                else -> throw IllegalArgumentException("Unsupported JSON value")
            }
            require(!fields.containsKey(key)) { "Duplicate JSON field" }
            fields[key] = value
            skipWhitespace()
            if (consume('}')) break
            expect(',')
        }

        skipWhitespace()
        require(position == source.length) { "Trailing JSON content" }
        return fields
    }

    private fun parseString(): String {
        expect('"')
        return buildString {
            while (position < source.length) {
                val char = source[position++]
                when {
                    char == '"' -> return@buildString
                    char == '\\' -> {
                        require(position < source.length) { "Incomplete escape" }
                        when (val escaped = source[position++]) {
                            '"', '\\', '/' -> append(escaped)
                            'b' -> append('\b')
                            'f' -> append('\u000c')
                            'n' -> append('\n')
                            'r' -> append('\r')
                            't' -> append('\t')
                            'u' -> append(parseUnicodeEscape())
                            else -> throw IllegalArgumentException("Invalid escape")
                        }
                    }
                    char.code < 0x20 -> throw IllegalArgumentException("Unescaped control character")
                    else -> append(char)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }
    }

    private fun parseUnicodeEscape(): Char {
        require(position + 4 <= source.length) { "Incomplete unicode escape" }
        var value = 0
        repeat(4) {
            val digit = source[position++].digitToIntOrNull(16)
                ?: throw IllegalArgumentException("Invalid unicode escape")
            value = (value shl 4) or digit
        }
        return value.toChar()
    }

    private fun parseNumber(): String {
        val start = position
        consume('-')
        require(position < source.length) { "Incomplete number" }
        if (consume('0')) {
            require(position >= source.length || source[position] !in '0'..'9') { "Leading zero" }
        } else {
            require(source[position] in '1'..'9') { "Invalid number" }
            while (position < source.length && source[position] in '0'..'9') position++
        }
        if (consume('.')) {
            require(position < source.length && source[position] in '0'..'9') { "Invalid fraction" }
            while (position < source.length && source[position] in '0'..'9') position++
        }
        if (position < source.length && source[position] in "eE") {
            position++
            if (position < source.length && source[position] in "+-") position++
            require(position < source.length && source[position] in '0'..'9') { "Invalid exponent" }
            while (position < source.length && source[position] in '0'..'9') position++
        }
        return source.substring(start, position)
    }

    private fun skipWhitespace() {
        while (position < source.length && source[position] in " \t\r\n") position++
    }

    private fun expect(char: Char) {
        require(consume(char)) { "Expected '$char'" }
    }

    private fun consume(char: Char): Boolean {
        if (position < source.length && source[position] == char) {
            position++
            return true
        }
        return false
    }

    private fun peek(): Char? = source.getOrNull(position)
}
