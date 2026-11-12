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

    /**
     * Константная детерминированная соль для PBKDF2 / KDF (16 байт)
     */
    private val PIN_SALT = byteArrayOf(
        0x54, 0x68, 0x69, 0x73, 0x49, 0x73, 0x53, 0x61,
        0x6C, 0x74, 0x30, 0x31, 0x32, 0x33, 0x34, 0x35
    )

    @Volatile
    private var sessionPinKey: ByteArray? = null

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
     * Преобразует hex-строку Хэш-ID в 32-байтовый массив.
     * Очистка и валидация длины (64 символа) для защиты от StringIndexOutOfBoundsException.
     */
    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim().replace("#", "").replace(" ", "").lowercase()
        if (clean.length != 64) {
            return ByteArray(32)
        }
        return try {
            val result = ByteArray(clean.length / 2)
            for (i in result.indices) {
                val index = i * 2
                val byteValue = clean.substring(index, index + 2).toInt(16)
                result[i] = byteValue.toByte()
            }
            result
        } catch (e: Exception) {
            ByteArray(32)
        }
    }

    // ----------------------------------------------------------------------
    // Словари синонимов для лингвистической стеганографии (по 16 слов = 4 бита)
    // ----------------------------------------------------------------------
    private val stegoCategory0 = listOf(
        "Сегодня", "Завтра", "Утром", "Днем",
        "Вечером", "Кстати", "Пожалуй", "Обычно",
        "Сейчас", "Здесь", "Скоро", "Всегда",
        "Иногда", "Недавно", "Кругом", "Везде"
    )

    private val stegoCategory1 = listOf(
        "принесут", "подают", "готовят", "заказывают",
        "выпекают", "хвалят", "советуют", "описывают",
        "создают", "рекомендуют", "привозят", "оценивают",
        "отмечают", "выбирают", "пробуют", "встречают"
    )

    private val stegoCategory2 = listOf(
        "свежий", "горячий", "ароматный", "вкусный",
        "фирменный", "утренний", "прохладный", "домашний",
        "летний", "авторский", "особый", "легкий",
        "насыщенный", "бодрящий", "традиционный", "вечерний"
    )

    private val stegoCategory3 = listOf(
        "кофе", "десерт", "чай", "напиток",
        "пирог", "завтрак", "обед", "ужин",
        "салат", "соус", "хлеб", "сет",
        "коктейль", "суп", "сыр", "торт"
    )

    private val stegoCategories = listOf(
        stegoCategory0,
        stegoCategory1,
        stegoCategory2,
        stegoCategory3
    )

    // Обратная хэш-карта для моментальной дешифровки слов в биты: слово -> Pair(categoryIndex, nibbleValue)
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
     * Получение X.509 байт публичного ключа получателя из его Хеш-ID
     */
    fun getPeerPublicKeyBytes(contactHashId: String): ByteArray {
        val cleanHash = contactHashId.trim().replace("#", "").replace(" ", "").lowercase()
        return if (cleanHash.length == 64) {
            hexToBytes(cleanHash)
        } else {
            val seedBytes = MessageDigest.getInstance("SHA-256").digest(cleanHash.toByteArray(Charsets.UTF_8))
            try {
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
            // Хэширование общего секрета с помощью SHA-256 для получения 256-битного AES-ключа
            val digest = MessageDigest.getInstance("SHA-256")
            return digest.digest(rawSecret)
        } finally {
            // Мгновенно стираем необработанный секрет из RAM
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
            // Затираем исходные байты текста из памяти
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
     * Лингвистическая стеганография:
     * 1. Разбивает зашифрованные байты на 4-битные нибблы.
     * 2. Выбирает соответствующие слова из категорий синонимов (0-3).
     * 3. Формирует естественные осмысленные предложения (отзыв/заметку).
     */
    fun steganographyEncode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""

        val sb = StringBuilder()
        var categoryIndex = 0

        for (b in bytes) {
            val byteInt = b.toInt() and 0xFF
            val highNibble = (byteInt ushr 4) and 0x0F
            val lowNibble = byteInt and 0x0F

            // Старший ниббл (4 бита)
            val word1 = stegoCategories[categoryIndex][highNibble]
            appendStegoWord(sb, word1, categoryIndex)
            categoryIndex = (categoryIndex + 1) % 4

            // Младший ниббл (4 бита)
            val word2 = stegoCategories[categoryIndex][lowNibble]
            appendStegoWord(sb, word2, categoryIndex)
            categoryIndex = (categoryIndex + 1) % 4
        }

        if (!sb.endsWith(".")) {
            sb.append(".")
        }

        return sb.toString()
    }

    private fun appendStegoWord(sb: StringBuilder, word: String, categoryIndex: Int) {
        if (sb.isNotEmpty() && !sb.endsWith(" ")) {
            sb.append(" ")
        }
        val formattedWord = if (categoryIndex == 0) {
            word.replaceFirstChar { it.uppercase() }
        } else {
            word.lowercase()
        }
        sb.append(formattedWord)

        if (categoryIndex == 3) {
            sb.append(".")
        }
    }

    /**
     * 5. steganographyDecode(stegoText: String): ByteArray
     * 
     * Зеркальная дешифровка стеганографического текста обратно в массив байт с защитой от знакового расширения (and 0xFF).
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
            // Затираем промежуточный массив нибблов из RAM
            nibbles.fill(0)
        }
    }

    // Совместимость с предыдущим API
    fun mockSteganographyEncode(bytes: ByteArray): String = steganographyEncode(bytes)
    fun mockSteganographyDecode(stegoText: String): ByteArray = steganographyDecode(stegoText)

    /**
     * 6. generateRecipientTag(recipientHashId: String): String
     * 
     * Генерирует одноразовый слепой анонимный ярлык получателя (Recipient Tag).
     * 1. Очищает Хеш-ID получателя от префикса '#'.
     * 2. Вычисляет SHA-256 хэш комбинации (recipientHashId + текущая дата "yyyy-MM-dd").
     * 3. Возвращает первые 16 символов хэша в формате UPPERCASE.
     * 4. Затирает промежуточные байтовые массивы в памяти.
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
     * Извлечение стеганографического пакета из веб-тайника (после двоеточия/второго двоеточия).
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
     * Принудительно перезаписывает все переданные массивы байт (ключи, секреты, промежуточные буферы)
     * нулями (array.fill(0)), гарантированно уничтожая следы криптографии в RAM.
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
     * 
     * Генерирует 256-битный (32-байтовый) симметричный ключ на основе введенного ПИН-кода и соли с помощью 10000 раундов SHA-256.
     * Использует фиксированную соль PIN_SALT.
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
     * 
     * Шифрует JSON-строку списка контактов по стандарту AES-256-GCM.
     * Возвращает сырой массив байт (случайный IV + шифротекст + аутентификационный тег GCM).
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
     * 
     * Расшифровывает данные из файла обратно в JSON-строку.
     * Если данные пустые (0 байт), возвращает "[]".
     * В случае неверного ПИН-кода выбрасывает контролируемое исключение SecurityException.
     * Гарантированно очищает промежуточные массивы в RAM через safeShred в блоке finally.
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
