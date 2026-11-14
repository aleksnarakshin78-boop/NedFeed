package com.aleks.netfeed.crypto

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Одноразовая криптографическая пара ключей.
 * Хранится только в RAM и уничтожается после использования.
 */
data class EphemeralKeyPair(
    val privateKey: PrivateKey,
    val publicKey: PublicKey,
    val privateKeyBytes: ByteArray,
    val publicKeyBytes: ByteArray
) {
    /**
     * Безопасное уничтожение ключей из памяти
     */
    fun shred() {
        privateKeyBytes.fill(0)
        publicKeyBytes.fill(0)
    }
}

/**
 * EphemeralCryptoManager
 * 
 * Менеджер одноразовой ("призрачной") криптографии и лингвистической стеганографии для мессенджера NetFeed.
 * Работает исключительно в оперативной памяти (RAM) без сохранения ключей на диск/KeyStore.
 */
object EphemeralCryptoManager {

    private const val AES_GCM_IV_LENGTH = 12 // 96-bit IV
    private const val AES_GCM_TAG_LENGTH = 128 // 128-bit authentication tag
    private const val SAFE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    /**
     * Константная детерминированная соль для PBKDF2 / KDF (16 байт)
     */
    private val PIN_SALT = byteArrayOf(
        0x54, 0x68, 0x69, 0x73, 0x49, 0x73, 0x53, 0x61,
        0x6C, 0x74, 0x30, 0x31, 0x32, 0x33, 0x34, 0x35
    )

    @Volatile
    private var sessionPinKey: ByteArray? = null

    @Volatile
    private var duressPinHash: ByteArray? = null

    @Volatile
    private var currentUserHashId: String? = null

    @Volatile
    private var currentKeyPair: EphemeralKeyPair? = null

    fun initSessionPinKey(pin: String): ByteArray {
        val key = deriveKeyFromPin(pin, PIN_SALT)
        sessionPinKey = key.clone()
        return key
    }

    fun setSessionPinKey(key: ByteArray) {
        sessionPinKey = key.clone()
    }

    fun getSessionPinKey(): ByteArray? {
        return sessionPinKey
    }

    fun clearSessionPinKey() {
        sessionPinKey?.fill(0)
        sessionPinKey = null
        clearSessionKeys()
    }

    fun setDuressPin(pin: String) {
        val key = deriveKeyFromPin(pin, PIN_SALT)
        duressPinHash = key.clone()
    }

    fun isDuressPin(pin: String): Boolean {
        val testKey = deriveKeyFromPin(pin, PIN_SALT)
        val defaultDuressKey = deriveKeyFromPin("9999", PIN_SALT)
        return if (duressPinHash != null) {
            testKey.contentEquals(duressPinHash)
        } else {
            testKey.contentEquals(defaultDuressKey)
        }
    }

    /**
     * Генерирует компактный 8-символьный userHashId (например, #N82X9A10)
     * из безопасного алфавита без визуально похожих символов ("ABCDEFGHJKLMNPQRSTUVWXYZ23456789")
     */
    fun generateShortHashId(length: Int = 8): String {
        val randomBytes = ByteArray(length)
        val sb = StringBuilder("#")
        try {
            SecureRandom().nextBytes(randomBytes)
            for (b in randomBytes) {
                val index = (b.toInt() and 0xFF) % SAFE_ALPHABET.length
                sb.append(SAFE_ALPHABET[index])
            }
            return sb.toString()
        } finally {
            randomBytes.fill(0)
        }
    }

    /**
     * Инициализация новой сессии: новый компактный 8-символьный userHashId и пара ключей EphemeralKeyPair в RAM
     */
    fun initNewSessionKeys(): Pair<String, EphemeralKeyPair> {
        currentKeyPair?.shred()
        val newHash = generateShortHashId(8)
        val newKeyPair = generateEphemeralKeyPair()
        currentUserHashId = newHash
        currentKeyPair = newKeyPair
        return Pair(newHash, newKeyPair)
    }

    fun getCurrentUserHashId(): String {
        return currentUserHashId ?: initNewSessionKeys().first
    }

    fun getCurrentKeyPair(): EphemeralKeyPair {
        return currentKeyPair ?: initNewSessionKeys().second
    }

    fun clearSessionKeys() {
        currentKeyPair?.shred()
        currentKeyPair = null
        currentUserHashId = null
    }

    /**
     * Детерминированный ключ канала для симметричного шифрования переписки между двумя пользователями (AES-256-GCM).
     * Сортирует Хэш-ID собеседников по алфавиту и вычисляет 256-битный SHA-256 хэш.
     */
    fun deriveChannelSecret(id1: String, id2: String): ByteArray {
        val clean1 = id1.trim().replace("#", "").replace(" ", "").lowercase()
        val clean2 = id2.trim().replace("#", "").replace(" ", "").lowercase()
        val sortedInput = listOf(clean1, clean2).sorted().joinToString(":")
        return MessageDigest.getInstance("SHA-256").digest(sortedInput.toByteArray(Charsets.UTF_8))
    }

    /**
     * Преобразует Хэш-ID в 32-байтовый массив с использованием SHA-256
     */
    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim().replace("#", "").replace(" ", "").lowercase()
        return MessageDigest.getInstance("SHA-256").digest(clean.toByteArray(Charsets.UTF_8))
    }

    // ----------------------------------------------------------------------
    // Словари синонимов лингвистической стеганографии в стиле классической китайской пейзажной поэзии
    // (4 категории по 16 строго уникальных одиночных слов = 64 уникальных слова в нижнем регистре)
    // ----------------------------------------------------------------------
    private val stegoCategory0 = listOf(
        "Рассветом", "Ввечеру", "Полночью", "Осенью",
        "Весною", "Вчера", "Нынче", "Утром",
        "Зимой", "Летом", "Порой", "Снова",
        "Вновь", "Давно", "Ныне", "Тихо"
    )

    private val stegoCategory1 = listOf(
        "дремлет", "плывет", "падет", "кружит",
        "поет", "канет", "блестит", "звенит",
        "сходит", "гасит", "манит", "шепчет",
        "стонет", "тает", "мчит", "зовет"
    )

    private val stegoCategory2 = listOf(
        "нефритовый", "алый", "тихий", "горный",
        "ночной", "ясный", "белый", "синий",
        "хладный", "золотой", "дымный", "темный",
        "быстрый", "вечный", "святой", "лунный"
    )

    private val stegoCategory3 = listOf(
        "бамбук", "лотос", "туман", "журавль",
        "поток", "утес", "ветер", "месяц",
        "снег", "родник", "сосна", "облак",
        "ива", "тростник", "дождь", "ручей"
    )

    private val stegoCategories = listOf(
        stegoCategory0,
        stegoCategory1,
        stegoCategory2,
        stegoCategory3
    )

    // Обратная хэш-карта для дешифровки слов в биты: слово -> Pair(categoryIndex, nibbleValue)
    private val stegoWordLookupMap: Map<String, Pair<Int, Int>> by lazy {
        val map = HashMap<String, Pair<Int, Int>>()
        for (catIdx in stegoCategories.indices) {
            val category = stegoCategories[catIdx]
            for (wordIdx in category.indices) {
                map[category[wordIdx].lowercase()] = Pair(catIdx, wordIdx)
            }
        }
        map
    }

    /**
     * 1. generateEphemeralKeyPair()
     * 
     * Генерирует одноразовую пару ключей ECDH (X25519 с фоллбэком на EC secp256r1)
     * для текущей сессии. Существует только в RAM.
     */
    fun generateEphemeralKeyPair(): EphemeralKeyPair {
        val keyPairGenerator = try {
            KeyPairGenerator.getInstance("X25519")
        } catch (e: Exception) {
            try {
                KeyPairGenerator.getInstance("XDH")
            } catch (e2: Exception) {
                KeyPairGenerator.getInstance("EC").apply {
                    initialize(256)
                }
            }
        }

        val keyPair: KeyPair = keyPairGenerator.generateKeyPair()
        return EphemeralKeyPair(
            privateKey = keyPair.private,
            publicKey = keyPair.public,
            privateKeyBytes = keyPair.private.encoded,
            publicKeyBytes = keyPair.public.encoded
        )
    }

    /**
     * Получение X.509 байт публичного ключа получателя из его Хеш-ID (поддерживает 8-12 символьные компактные ID)
     */
    fun getPeerPublicKeyBytes(contactHashId: String): ByteArray {
        val cleanHash = contactHashId.trim().replace("#", "").replace(" ", "").lowercase()
        val seedBytes = MessageDigest.getInstance("SHA-256").digest(cleanHash.toByteArray(Charsets.UTF_8))
        return try {
            val sr = SecureRandom.getInstance("SHA1PRNG").apply {
                setSeed(seedBytes)
            }
            val kpg = KeyPairGenerator.getInstance("EC").apply {
                initialize(256, sr)
            }
            kpg.generateKeyPair().public.encoded
        } catch (e: Exception) {
            generateEphemeralKeyPair().publicKeyBytes
        } finally {
            seedBytes.fill(0)
        }
    }

    /**
     * 2. computeSharedSecret(privateKeyBytes: ByteArray, publicKeyBytes: ByteArray): ByteArray
     * 
     * Вычисляет общий секрет (Shared Secret) на основе нашего приватного ключа
     * и публичного ключа собеседника с помощью ECDH и хэширования SHA-256.
     */
    fun computeSharedSecret(privateKeyBytes: ByteArray, publicKeyBytes: ByteArray): ByteArray {
        val keyAgreementAlgorithm = try {
            KeyAgreement.getInstance("X25519")
            "X25519"
        } catch (e: Exception) {
            try {
                KeyAgreement.getInstance("XDH")
                "XDH"
            } catch (e2: Exception) {
                "ECDH"
            }
        }

        val keyFactoryAlgorithm = if (keyAgreementAlgorithm == "ECDH") "EC" else keyAgreementAlgorithm

        val keyFactory = KeyFactory.getInstance(keyFactoryAlgorithm)
        val privKeySpec = PKCS8EncodedKeySpec(privateKeyBytes)
        val pubKeySpec = X509EncodedKeySpec(publicKeyBytes)

        val privateKey = keyFactory.generatePrivate(privKeySpec)
        val publicKey = keyFactory.generatePublic(pubKeySpec)

        val keyAgreement = KeyAgreement.getInstance(keyAgreementAlgorithm)
        keyAgreement.init(privateKey)
        keyAgreement.doPhase(publicKey, true)

        val rawSecret = keyAgreement.generateSecret()
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            return digest.digest(rawSecret)
        } finally {
            rawSecret.fill(0)
        }
    }

    /**
     * 3. encryptMessage(text: String, sharedSecret: ByteArray): ByteArray
     * 
     * Шифрует открытый текст с помощью AES-256-GCM.
     * Возвращает сырой массив байт (IV + Ciphertext).
     */
    fun encryptMessage(text: String, sharedSecret: ByteArray): ByteArray {
        val textBytes = text.toByteArray(Charsets.UTF_8)
        try {
            val iv = ByteArray(AES_GCM_IV_LENGTH)
            SecureRandom().nextBytes(iv)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val secretKeySpec = SecretKeySpec(sharedSecret, "AES")
            val gcmParameterSpec = GCMParameterSpec(AES_GCM_TAG_LENGTH, iv)

            cipher.init(Cipher.ENCRYPT_MODE, secretKeySpec, gcmParameterSpec)
            val ciphertext = cipher.doFinal(textBytes)

            val encryptedBytes = ByteArray(iv.size + ciphertext.size)
            System.arraycopy(iv, 0, encryptedBytes, 0, iv.size)
            System.arraycopy(ciphertext, 0, encryptedBytes, iv.size, ciphertext.size)

            return encryptedBytes
        } finally {
            textBytes.fill(0)
        }
    }

    /**
     * Расшифровка сообщения AES-256-GCM из зашифрованных байт.
     */
    fun decryptMessage(encryptedData: ByteArray, sharedSecret: ByteArray): String {
        require(encryptedData.size > AES_GCM_IV_LENGTH) { "Неверный размер зашифрованных данных" }

        val iv = encryptedData.copyOfRange(0, AES_GCM_IV_LENGTH)
        val ciphertext = encryptedData.copyOfRange(AES_GCM_IV_LENGTH, encryptedData.size)

        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val secretKeySpec = SecretKeySpec(sharedSecret, "AES")
            val gcmParameterSpec = GCMParameterSpec(AES_GCM_TAG_LENGTH, iv)

            cipher.init(Cipher.DECRYPT_MODE, secretKeySpec, gcmParameterSpec)
            val plaintextBytes = cipher.doFinal(ciphertext)

            val resultText = String(plaintextBytes, Charsets.UTF_8)
            plaintextBytes.fill(0)
            return resultText
        } finally {
            iv.fill(0)
            ciphertext.fill(0)
        }
    }

    /**
     * 4. steganographyEncode(bytes: ByteArray): String
     * 
     * Кодирование зашифрованных байтов в классическую китайскую поэтическую лирику (строго однострочный формат без \n).
     * Каждые 4 слова оформляются с поэтической пунктуацией (каждые 4 строки образуют четверостишие с разделителями ", ", "; ", ". ").
     * Временный массив нибблов принудительно затирается нулями (nibbles.fill(0)) в блоке finally.
     */
    fun steganographyEncode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""

        val sb = StringBuilder()
        val totalNibbles = bytes.size * 2
        val nibbles = IntArray(totalNibbles)

        try {
            for (i in bytes.indices) {
                val byteInt = bytes[i].toInt() and 0xFF
                nibbles[i * 2] = (byteInt ushr 4) and 0x0F
                nibbles[i * 2 + 1] = byteInt and 0x0F
            }

            var wordCount = 0
            for (nibble in nibbles) {
                val categoryIndex = wordCount % 4
                val word = stegoCategories[categoryIndex][nibble]

                if (sb.isNotEmpty() && !sb.endsWith(" ")) {
                    sb.append(" ")
                }

                val formattedWord = if (categoryIndex == 0) {
                    word.replaceFirstChar { it.uppercase() }
                } else {
                    word.lowercase()
                }
                sb.append(formattedWord)

                wordCount++
                if (wordCount % 4 == 0) {
                    val lineInQuatrain = (wordCount / 4) % 4
                    when (lineInQuatrain) {
                        1 -> sb.append(",")
                        2 -> sb.append(";")
                        3 -> sb.append(",")
                        0 -> sb.append(".")
                    }
                }
            }

            val resultText = sb.toString().trim()
            return if (!resultText.endsWith(".")) "$resultText." else resultText
        } finally {
            nibbles.fill(0)
        }
    }

    /**
     * 5. steganographyDecode(stegoText: String): ByteArray
     * 
     * Зеркальная дешифровка стеганографического поэтического текста обратно в массив байт.
     */
    fun steganographyDecode(stegoText: String): ByteArray {
        if (stegoText.isBlank()) return byteArrayOf()

        val words = stegoText.replace(Regex("[.,!?;:]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }

        val nibbles = IntArray(words.size)
        var nibbleCount = 0

        for (word in words) {
            val cleanWord = word.lowercase()
            val entry = stegoWordLookupMap[cleanWord]
            if (entry != null) {
                nibbles[nibbleCount++] = entry.second and 0x0F
            }
        }

        val byteCount = nibbleCount / 2
        val resultBytes = ByteArray(byteCount)

        try {
            for (i in 0 until byteCount) {
                val highNibble = nibbles[i * 2] and 0x0F
                val lowNibble = nibbles[i * 2 + 1] and 0x0F
                resultBytes[i] = (((highNibble shl 4) or lowNibble) and 0xFF).toByte()
            }
            return resultBytes
        } finally {
            nibbles.fill(0)
        }
    }

    fun mockSteganographyEncode(bytes: ByteArray): String = steganographyEncode(bytes)
    fun mockSteganographyDecode(stegoText: String): ByteArray = steganographyDecode(stegoText)

    /**
     * 6. generateRecipientTag(recipientHashId: String): String
     * 
     * Генерирует одноразовый слепой анонимный ярлык получателя (Recipient Tag).
     */
    fun generateRecipientTag(recipientHashId: String): String {
        val cleanHashId = recipientHashId.trim().replace("#", "").replace(" ", "").lowercase()
        val currentDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val combinedInput = "$cleanHashId:$currentDate"

        val inputBytes = combinedInput.toByteArray(Charsets.UTF_8)
        var hashBytes: ByteArray? = null

        try {
            val digest = MessageDigest.getInstance("SHA-256")
            hashBytes = digest.digest(inputBytes)

            val sb = StringBuilder()
            for (b in hashBytes) {
                sb.append("%02X".format(b))
            }
            return sb.toString().take(16).uppercase()
        } finally {
            inputBytes.fill(0)
            hashBytes?.fill(0)
        }
    }

    /**
     * 7. extractMessageForMe(rawHtml: String, myCurrentTag: String): String?
     * 
     * Извлечение стеганографического пакета из веб-тайника.
     */
    fun extractMessageForMe(rawHtml: String, myCurrentTag: String): String? {
        if (rawHtml.isBlank() || myCurrentTag.isBlank()) return null
        val cleanTag = myCurrentTag.trim().replace("#", "").replace(" ", "").lowercase()

        for (line in rawHtml.lines()) {
            val trimmedLine = line.trim()
            if (trimmedLine.lowercase().startsWith(cleanTag)) {
                val payload = if (trimmedLine.indexOf(":") != trimmedLine.lastIndexOf(":")) {
                    trimmedLine.substringAfterLast(":").trim()
                } else if (trimmedLine.contains(":")) {
                    trimmedLine.substringAfter(":").trim()
                } else {
                    trimmedLine.substring(cleanTag.length).trim()
                }
                if (payload.isNotBlank()) return payload
            }
        }
        return null
    }

    /**
     * 8. safeShred(vararg arrays: ByteArray?)
     * 
     * Принудительно перезаписывает все переданные массивы байт нулями.
     */
    fun safeShred(vararg arrays: ByteArray?) {
        for (array in arrays) {
            if (array != null && array !== sessionPinKey) {
                array.fill(0)
            }
        }
    }

    /**
     * 9. deriveKeyFromPin(pin: String, salt: ByteArray): ByteArray
     */
    fun deriveKeyFromPin(pin: String, salt: ByteArray = PIN_SALT): ByteArray {
        val cleanPin = pin.trim()
        var hash = MessageDigest.getInstance("SHA-256").digest(cleanPin.toByteArray(Charsets.UTF_8) + salt)
        repeat(10000) {
            hash = MessageDigest.getInstance("SHA-256").digest(hash + salt)
        }
        return hash
    }

    /**
     * 10. encryptContactsFile(contactsJson: String, pinKey: ByteArray): ByteArray
     */
    fun encryptContactsFile(contactsJson: String, pinKey: ByteArray): ByteArray {
        val textBytes = contactsJson.toByteArray(Charsets.UTF_8)
        try {
            val iv = ByteArray(AES_GCM_IV_LENGTH)
            SecureRandom().nextBytes(iv)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val secretKeySpec = SecretKeySpec(pinKey, "AES")
            val gcmParameterSpec = GCMParameterSpec(AES_GCM_TAG_LENGTH, iv)

            cipher.init(Cipher.ENCRYPT_MODE, secretKeySpec, gcmParameterSpec)
            val ciphertext = cipher.doFinal(textBytes)

            val encryptedBytes = ByteArray(iv.size + ciphertext.size)
            System.arraycopy(iv, 0, encryptedBytes, 0, iv.size)
            System.arraycopy(ciphertext, 0, encryptedBytes, iv.size, ciphertext.size)

            return encryptedBytes
        } finally {
            textBytes.fill(0)
        }
    }

    /**
     * 11. decryptContactsFile(encryptedData: ByteArray, pinKey: ByteArray): String
     */
    fun decryptContactsFile(encryptedData: ByteArray, pinKey: ByteArray): String {
        if (encryptedData.isEmpty() || encryptedData.size <= AES_GCM_IV_LENGTH) {
            return "[]"
        }

        val iv = encryptedData.copyOfRange(0, AES_GCM_IV_LENGTH)
        val ciphertext = encryptedData.copyOfRange(AES_GCM_IV_LENGTH, encryptedData.size)
        var plaintextBytes: ByteArray? = null

        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val secretKeySpec = SecretKeySpec(pinKey, "AES")
            val gcmParameterSpec = GCMParameterSpec(AES_GCM_TAG_LENGTH, iv)

            cipher.init(Cipher.DECRYPT_MODE, secretKeySpec, gcmParameterSpec)
            plaintextBytes = cipher.doFinal(ciphertext)

            val result = String(plaintextBytes, Charsets.UTF_8).trim()
            return if (result.isEmpty()) "[]" else result
        } catch (e: Exception) {
            throw SecurityException("Неверный ПИН-код или поврежден файл контактов", e)
        } finally {
            safeShred(iv, ciphertext, plaintextBytes)
        }
    }
}
