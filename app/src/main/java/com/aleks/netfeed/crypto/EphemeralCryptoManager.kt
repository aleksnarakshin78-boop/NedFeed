package com.aleks.netfeed.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import android.os.SystemClock
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.security.InvalidKeyException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.ProviderException
import java.security.PublicKey
import java.security.SecureRandom
import java.security.UnrecoverableEntryException
import java.security.UnrecoverableKeyException
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.KeyGenerator
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.SecretKey
import org.bouncycastle.crypto.PBEParametersGenerator
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.json.JSONArray
import org.json.JSONObject
import com.aleks.netfeed.security.PinAttemptPolicy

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

data class IdentityKeyPair(
    val ed25519PrivateKey: ByteArray,
    val ed25519PublicKey: ByteArray,
    val x25519PrivateKey: ByteArray,
    val x25519PublicKey: ByteArray
) {
    fun shred() {
        ed25519PrivateKey.fill(0)
        ed25519PublicKey.fill(0)
        x25519PrivateKey.fill(0)
        x25519PublicKey.fill(0)
    }
}

/**
 * Исключение доступности/сбоя Android Keystore ключа файла контактов.
 * Отделяет системный сбой Keystore от неверно введенного ПИН-кода.
 */
class ContactsKeystoreException(
    message: String,
    cause: Throwable? = null
) : SecurityException(message, cause)

data class DirectionalHandshakeKeys(
    val txKey: ByteArray,
    val rxKey: ByteArray,
    val transcriptHash: ByteArray,
    val epochRoot: ByteArray
)

data class PinAttemptStatus(
    val failureCount: Int,
    val lockoutUntilMillis: Long,
    val remainingMillis: Long,
    val hardLocked: Boolean
)

/**
 * EphemeralCryptoManager
 * 
 * Менеджер одноразовой ("призрачной") криптографии и лингвистической стеганографии для мессенджера NetFeed.
 * Работает исключительно в оперативной памяти (RAM) без сохранения сессионных ключей на диск/KeyStore.
 */
object EphemeralCryptoManager {

    private const val SAFE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val PREFS_NAME = "netfeed_user_prefs"
    private const val KEY_USER_HASH_ID = "user_hash_id"
    private const val KEY_PIN_FAILURE_COUNT = "pin_failure_count"
    private const val KEY_PIN_LOCKOUT_UNTIL = "pin_lockout_until"
    private const val KEY_PIN_UPTIME_LOCKOUT_UNTIL = "pin_uptime_lockout_until"
    private const val KEY_PIN_WALL_REFERENCE = "pin_wall_reference"
    private const val KEY_PIN_BOOT_ID = "pin_boot_id"
    private const val IDENTITY_FILE_NAME = "netfeed_identity.bin"
    private const val IDENTITY_KEYSTORE_ALIAS = "netfeed_identity_master_v1"
    private const val CONTACTS_PIN_KEYSTORE_ALIAS = "netfeed_contacts_pin_hmac_v1"
    private const val HKDF_INFO_HANDSHAKE = "NedFeed/Handshake/v1"
    private const val CONTACTS_FILE_NAME = "contacts.dat"
    private const val CONTACTS_KDF_ITERATIONS = 100_000
    private const val PREVIOUS_CONTACTS_KDF_ITERATIONS = 600_000
    private const val MIN_CONTACTS_KDF_ITERATIONS = 100_000
    private const val MAX_CONTACTS_KDF_ITERATIONS = 1_000_000
    private const val LEGACY_PIN_KDF_ITERATIONS = 10_000
    private const val PREVIOUS_CONTACTS_FORMAT_VERSION = 2
    private const val CONTACTS_FORMAT_VERSION = 3
    private const val CONTACTS_SALT_LENGTH = 16
    private const val CONTACTS_IV_LENGTH = 12
    private val CONTACTS_FILE_MAGIC = byteArrayOf(0x4e, 0x46, 0x43, 0x32)
    private const val CONTACTS_HEADER_LENGTH = 4 + 1 + 4 + CONTACTS_SALT_LENGTH
    private const val X25519_KEY_LENGTH = 32
    private const val ED25519_PUBLIC_KEY_LENGTH = 32
    private const val ED25519_PRIVATE_KEY_LENGTH = 32

    // Used only to unlock and migrate pre-v2 contacts.dat files.
    private val LEGACY_PIN_SALT = byteArrayOf(
        0x54, 0x68, 0x69, 0x73, 0x49, 0x73, 0x53, 0x61,
        0x6C, 0x74, 0x30, 0x31, 0x32, 0x33, 0x34, 0x35
    )

    @Volatile
    private var sessionPinKey: ByteArray? = null

    @Volatile
    private var duressPinHash: ByteArray? = null
    @Volatile
    private var duressPinSalt: ByteArray? = null
    @Volatile
    private var defaultDuressPinHash: ByteArray? = null

    @Volatile
    private var currentUserHashId: String? = null

    @Volatile
    private var currentKeyPair: EphemeralKeyPair? = null

    @Volatile
    private var identityKeyPair: IdentityKeyPair? = null

    // RAM-only хранилище сессионных ключей для каждого контакта: contactHashId -> ByteArray
    private val contactSessionKeys = ConcurrentHashMap<String, ByteArray>()

    fun initSessionPinKey(pin: String): ByteArray {
        val salt = ByteArray(CONTACTS_SALT_LENGTH).also(SecureRandom()::nextBytes)
        return try {
            val key = deriveKeyFromPin(pin, salt)
            setSessionPinKey(key)
            key
        } finally {
            salt.fill(0)
        }
    }

    @Synchronized
    internal fun setIdentityKeyPairInRam(identity: IdentityKeyPair) {
        identityKeyPair = identity
    }

    @Synchronized
    fun setSessionPinKey(key: ByteArray) {
        val previous = sessionPinKey
        sessionPinKey = key.clone()
        if (previous !== key) previous?.fill(0)
    }

    fun getSessionPinKey(): ByteArray? {
        return sessionPinKey?.clone()
    }

    @Synchronized
    fun clearSessionPinKey() {
        sessionPinKey?.fill(0)
        sessionPinKey = null
        clearSessionKeys()
    }

    @Synchronized
    fun setDuressPin(pin: String) {
        val salt = ensureDuressPinSalt()
        val key = deriveKeyFromPin(pin, salt)
        duressPinHash?.fill(0)
        duressPinHash = key.clone()
        key.fill(0)
    }

    @Synchronized
    fun isDuressPin(pin: String): Boolean {
        val salt = ensureDuressPinSalt()
        val candidate = deriveKeyFromPin(pin, salt)
        try {
            val expected = duressPinHash ?: defaultDuressPinHash ?: run {
                val defaultKey = deriveKeyFromPin("9999", salt)
                defaultDuressPinHash = defaultKey.clone()
                defaultKey.fill(0)
                checkNotNull(defaultDuressPinHash)
            }
            return MessageDigest.isEqual(candidate, expected)
        } finally {
            candidate.fill(0)
        }
    }

    private fun ensureDuressPinSalt(): ByteArray {
        duressPinSalt?.let { return it }
        return ByteArray(CONTACTS_SALT_LENGTH).also {
            SecureRandom().nextBytes(it)
            duressPinSalt = it
        }
    }

    // ----------------------------------------------------------------------
    // 1. Постоянный личный ID в SharedPreferences (с синхронным commit())
    // ----------------------------------------------------------------------
    fun getOrInitPersistentUserHashId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedId = prefs.getString(KEY_USER_HASH_ID, null)
        val userHashId = savedId?.takeIf { isValidPersistentUserHashId(it) }
            ?: generateShortHashId(8).also {
                prefs.edit().putString(KEY_USER_HASH_ID, it).commit()
            }
        currentUserHashId = userHashId
        return userHashId
    }

    private fun isValidPersistentUserHashId(hashId: String?): Boolean {
        if (hashId == null || hashId.length != 9 || hashId[0] != '#') return false
        return hashId.substring(1).all { it in SAFE_ALPHABET }
    }

    fun regenerateUserHashId(context: Context): String {
        val newId = generateShortHashId(8)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_USER_HASH_ID, newId).commit()
        currentUserHashId = newId
        return newId
    }

    /**
     * Вызывается СТРОГО только при нажатии «Тревожной кнопки» (Panic Button)
     */
    fun clearPersistentUserPrefs(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val committed = prefs.edit().clear().commit()
        return committed && prefs.all.isEmpty()
    }

    fun getPinAttemptStatus(
        context: Context,
        nowMillis: Long = System.currentTimeMillis(),
        uptimeMillis: Long = SystemClock.elapsedRealtime()
    ): PinAttemptStatus {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val failureCount = prefs.getInt(KEY_PIN_FAILURE_COUNT, 0)
            .coerceIn(0, PinAttemptPolicy.MAX_ATTEMPTS)
        var lockoutUntil = prefs.getLong(KEY_PIN_LOCKOUT_UNTIL, 0L).coerceAtLeast(0L)
        var uptimeLockoutUntil =
            prefs.getLong(KEY_PIN_UPTIME_LOCKOUT_UNTIL, 0L).coerceAtLeast(0L)
        val wallReference = prefs.getLong(KEY_PIN_WALL_REFERENCE, 0L)

        if (wallReference > 0L && nowMillis < wallReference - 5_000L) {
            val rollbackMillis = wallReference - nowMillis
            lockoutUntil += rollbackMillis
            prefs.edit()
                .putLong(KEY_PIN_LOCKOUT_UNTIL, lockoutUntil)
                .putLong(KEY_PIN_WALL_REFERENCE, nowMillis)
                .commit()
        } else if (wallReference != nowMillis) {
            prefs.edit().putLong(KEY_PIN_WALL_REFERENCE, nowMillis).apply()
        }

        val bootId = readBootId()
        val savedBootId = prefs.getString(KEY_PIN_BOOT_ID, null)
        if (bootId != null && savedBootId != null && savedBootId != bootId &&
            failureCount >= PinAttemptPolicy.MAX_ATTEMPTS
        ) {
            uptimeLockoutUntil = uptimeMillis + PinAttemptPolicy.HARD_LOCKOUT_MS
            prefs.edit()
                .putLong(KEY_PIN_UPTIME_LOCKOUT_UNTIL, uptimeLockoutUntil)
                .commit()
        }
        if (bootId != null && savedBootId != bootId) {
            prefs.edit().putString(KEY_PIN_BOOT_ID, bootId).apply()
        }

        val wallRemaining = (lockoutUntil - nowMillis).coerceAtLeast(0L)
        val uptimeRemaining = (uptimeLockoutUntil - uptimeMillis).coerceAtLeast(0L)
        val remaining = maxOf(wallRemaining, uptimeRemaining)
        return PinAttemptStatus(
            failureCount = failureCount,
            lockoutUntilMillis = lockoutUntil,
            remainingMillis = remaining,
            hardLocked = failureCount >= PinAttemptPolicy.MAX_ATTEMPTS && remaining > 0L
        )
    }

    fun recordFailedPinAttempt(
        context: Context,
        nowMillis: Long = System.currentTimeMillis(),
        uptimeMillis: Long = SystemClock.elapsedRealtime()
    ): PinAttemptStatus {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val current = getPinAttemptStatus(context, nowMillis, uptimeMillis)
        if (current.remainingMillis > 0L) return current

        val nextCount = (current.failureCount + 1).coerceAtMost(PinAttemptPolicy.MAX_ATTEMPTS)
        val delayMillis = PinAttemptPolicy.delayForAttempt(nextCount)
        val lockoutUntil = nowMillis + delayMillis
        val uptimeLockoutUntil = uptimeMillis + delayMillis
        val bootId = readBootId()
        val editor = prefs.edit()
            .putInt(KEY_PIN_FAILURE_COUNT, nextCount)
            .putLong(KEY_PIN_LOCKOUT_UNTIL, lockoutUntil)
            .putLong(KEY_PIN_UPTIME_LOCKOUT_UNTIL, uptimeLockoutUntil)
            .putLong(KEY_PIN_WALL_REFERENCE, nowMillis)
        if (bootId != null) {
            editor.putString(KEY_PIN_BOOT_ID, bootId)
        }
        check(editor.commit()) { "Не удалось сохранить ограничение попыток PIN" }
        return getPinAttemptStatus(context, nowMillis, uptimeMillis)
    }

    fun resetPinAttemptState(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val committed = prefs.edit()
            .remove(KEY_PIN_FAILURE_COUNT)
            .remove(KEY_PIN_LOCKOUT_UNTIL)
            .remove(KEY_PIN_UPTIME_LOCKOUT_UNTIL)
            .remove(KEY_PIN_WALL_REFERENCE)
            .remove(KEY_PIN_BOOT_ID)
            .commit()
        return committed &&
            prefs.getInt(KEY_PIN_FAILURE_COUNT, 0) == 0 &&
            prefs.getLong(KEY_PIN_LOCKOUT_UNTIL, 0L) == 0L
    }

    private fun readBootId(): String? = try {
        java.io.File("/proc/sys/kernel/random/boot_id")
            .takeIf { it.exists() }
            ?.readText(Charsets.US_ASCII)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }

    @Synchronized
    fun deletePersistentIdentity(context: Context): Boolean {
        val identityFile = context.getFileStreamPath(IDENTITY_FILE_NAME)
        val fileRemoved = try {
            (!identityFile.exists() || identityFile.delete()) && !identityFile.exists()
        } catch (_: Exception) {
            false
        }
        val keysRemoved = try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            listOf(IDENTITY_KEYSTORE_ALIAS, CONTACTS_PIN_KEYSTORE_ALIAS).forEach { alias ->
                if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
            }
            !keyStore.containsAlias(IDENTITY_KEYSTORE_ALIAS) &&
                !keyStore.containsAlias(CONTACTS_PIN_KEYSTORE_ALIAS)
        } catch (_: Exception) {
            false
        }

        identityKeyPair?.shred()
        identityKeyPair = null
        currentUserHashId = null
        return fileRemoved && keysRemoved
    }

    @Synchronized
    fun clearDuressPinState() {
        duressPinHash?.fill(0)
        duressPinHash = null
        duressPinSalt?.fill(0)
        duressPinSalt = null
        defaultDuressPinHash?.fill(0)
        defaultDuressPinHash = null
    }

    @Synchronized
    fun ensureIdentityKeys(context: Context): IdentityKeyPair {
        identityKeyPair?.let { return it }

        val identityFile = context.getFileStreamPath(IDENTITY_FILE_NAME)
        val encoded = if (identityFile.exists()) {
            loadEncryptedIdentityContainer(context)
                ?: throw SecurityException("Identity-файл поврежден или не читается")
        } else {
            null
        }
        val loaded = encoded?.let { decodeIdentityKeys(it) }
        if (encoded != null && loaded == null) {
            encoded.fill(0)
            throw SecurityException("Identity-файл содержит невалидные ключи")
        }
        val identity = loaded ?: createIdentityKeys()

        identityKeyPair = identity
        if (loaded == null) {
            val container = encodeIdentityKeys(identity)
            try {
                saveEncryptedIdentityContainer(context, container)
            } finally {
                container.fill(0)
            }
        }
        encoded?.fill(0)
        return identity
    }

    fun getIdentityPublicKeys(context: Context): Pair<ByteArray, ByteArray> {
        val identity = ensureIdentityKeys(context)
        return identity.ed25519PublicKey.clone() to identity.x25519PublicKey.clone()
    }

    fun identitySafetyFingerprint(context: Context, peerEd25519: ByteArray, peerX25519: ByteArray): String {
        val identity = ensureIdentityKeys(context)
        require(peerEd25519.size == ED25519_PUBLIC_KEY_LENGTH)
        require(peerX25519.size == X25519_KEY_LENGTH)
        validateX25519PublicKey(peerX25519)
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("NedFeed/SafetyNumber/v1".toByteArray(Charsets.UTF_8))
        val edPair = listOf(identity.ed25519PublicKey, peerEd25519)
            .sortedBy { it.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) } }
        val xPair = listOf(identity.x25519PublicKey, peerX25519)
            .sortedBy { it.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) } }
        edPair.forEach { digest.update(it) }
        xPair.forEach { digest.update(it) }
        return digest.digest().take(12).joinToString("") { "%02X".format(it.toInt() and 0xff) }
    }

    fun signHandshakeTranscript(context: Context, transcriptHash: ByteArray): ByteArray =
        signHandshakeTranscript(ensureIdentityKeys(context), transcriptHash)

    fun signHandshakeTranscript(identity: IdentityKeyPair, transcriptHash: ByteArray): ByteArray {
        require(transcriptHash.size == 32)
        require(identity.ed25519PrivateKey.size == ED25519_PRIVATE_KEY_LENGTH)
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(identity.ed25519PrivateKey, 0))
        signer.update(transcriptHash, 0, transcriptHash.size)
        return signer.generateSignature()
    }

    fun verifyHandshakeSignature(
        identityPublicKey: ByteArray,
        transcriptHash: ByteArray,
        signature: ByteArray
    ): Boolean {
        if (identityPublicKey.size != ED25519_PUBLIC_KEY_LENGTH ||
            transcriptHash.size != 32 ||
            signature.size != 64
        ) return false
        return try {
            val signer = Ed25519Signer()
            signer.init(false, Ed25519PublicKeyParameters(identityPublicKey, 0))
            signer.update(transcriptHash, 0, transcriptHash.size)
            signer.verifySignature(signature)
        } catch (_: Exception) {
            false
        }
    }

    fun deriveDirectionalHandshakeKeys(
        localEphemeralPrivate: ByteArray,
        remoteEphemeralPublic: ByteArray,
        localStaticPrivate: ByteArray,
        remoteStaticPublic: ByteArray,
        transcriptPrefix: ByteArray,
        initiator: Boolean
    ): DirectionalHandshakeKeys {
        validateX25519PublicKey(remoteEphemeralPublic)
        validateX25519PublicKey(remoteStaticPublic)
        require(localEphemeralPrivate.size == X25519_KEY_LENGTH)
        require(localStaticPrivate.size == X25519_KEY_LENGTH)
        require(!localEphemeralPrivate.all { it == 0.toByte() })
        require(!localStaticPrivate.all { it == 0.toByte() })

        val ee = ByteArray(X25519_KEY_LENGTH)
        val es = ByteArray(X25519_KEY_LENGTH)
        val se = ByteArray(X25519_KEY_LENGTH)
        val ss = ByteArray(X25519_KEY_LENGTH)
        var transcript: ByteArray? = null
        var ikm: ByteArray? = null
        var derived: ByteArray? = null
        var txSource: ByteArray? = null
        var rxSource: ByteArray? = null
        var epochSource: ByteArray? = null
        try {
            X25519Agreement().apply {
                init(X25519PrivateKeyParameters(localEphemeralPrivate, 0))
                calculateAgreement(
                    X25519PublicKeyParameters(remoteEphemeralPublic, 0),
                    ee,
                    0
                )
            }

            if (initiator) {
                X25519Agreement().apply {
                    init(X25519PrivateKeyParameters(localEphemeralPrivate, 0))
                    calculateAgreement(
                        X25519PublicKeyParameters(remoteStaticPublic, 0),
                        es,
                        0
                    )
                }
                X25519Agreement().apply {
                    init(X25519PrivateKeyParameters(localStaticPrivate, 0))
                    calculateAgreement(
                        X25519PublicKeyParameters(remoteEphemeralPublic, 0),
                        se,
                        0
                    )
                }
            } else {
                X25519Agreement().apply {
                    init(X25519PrivateKeyParameters(localStaticPrivate, 0))
                    calculateAgreement(
                        X25519PublicKeyParameters(remoteEphemeralPublic, 0),
                        es,
                        0
                    )
                }
                X25519Agreement().apply {
                    init(X25519PrivateKeyParameters(localEphemeralPrivate, 0))
                    calculateAgreement(
                        X25519PublicKeyParameters(remoteStaticPublic, 0),
                        se,
                        0
                    )
                }
            }

            X25519Agreement().apply {
                init(X25519PrivateKeyParameters(localStaticPrivate, 0))
                calculateAgreement(
                    X25519PublicKeyParameters(remoteStaticPublic, 0),
                    ss,
                    0
                )
            }

            transcript = transcriptPrefix.clone()
            ikm = concatSensitive(ee, es, se, ss)
            val hkdf = HKDFBytesGenerator(SHA256Digest())
            hkdf.init(
                HKDFParameters(
                    ikm,
                    transcript,
                    HKDF_INFO_HANDSHAKE.toByteArray(Charsets.UTF_8)
                )
            )
            derived = ByteArray(128)
            hkdf.generateBytes(derived, 0, derived.size)

            txSource = derived.copyOfRange(0, 32)
            rxSource = derived.copyOfRange(32, 64)
            epochSource = derived.copyOfRange(96, 128)
            val txKey = if (initiator) txSource!!.clone() else rxSource!!.clone()
            val rxKey = if (initiator) rxSource!!.clone() else txSource!!.clone()
            val epochRoot = epochSource!!.clone()
            val transcriptHash = sha256(
                "NedFeed/Handshake/Transcript/v1".toByteArray(Charsets.UTF_8) +
                    transcriptPrefix +
                    ikm!!
            )

            return DirectionalHandshakeKeys(
                txKey = txKey,
                rxKey = rxKey,
                transcriptHash = transcriptHash,
                epochRoot = epochRoot
            )
        } finally {
            ee.fill(0)
            es.fill(0)
            se.fill(0)
            ss.fill(0)
            transcript?.fill(0)
            ikm?.fill(0)
            derived?.fill(0)
            txSource?.fill(0)
            rxSource?.fill(0)
            epochSource?.fill(0)
        }
    }

    // ----------------------------------------------------------------------
    // RAM-Only Управление сессионными ключами контактов в ByteArray
    // ----------------------------------------------------------------------
    fun getContactSessionKey(contactHashId: String): ByteArray? {
        val clean = contactHashId.trim().replace("#", "").lowercase()
        val key = contactSessionKeys[clean] ?: return null
        if (key.all { it == 0.toByte() }) return null
        return key.clone()
    }

    fun storeContactSessionKey(contactHashId: String, key: ByteArray) {
        val clean = contactHashId.trim().replace("#", "").lowercase()
        val existing = contactSessionKeys[clean]
        existing?.fill(0)
        contactSessionKeys[clean] = key.clone()
    }

    fun clearContactSessionKey(contactHashId: String) {
        val clean = contactHashId.trim().replace("#", "").lowercase()
        val key = contactSessionKeys.remove(clean)
        key?.fill(0)
    }

    /**
     * 2. Очистка RAM (для обычного выхода или сворачивания):
     * Затирает нулями (fill(0)) все массивы ByteArray с перепиской, сессионными и Identity-ключами в RAM,
     * но НЕ удаляет личный ID и список контактов с диска.
     */
    @Synchronized
    fun shredAllRamKeys() {
        contactSessionKeys.values.forEach { it.fill(0) }
        contactSessionKeys.clear()
        currentKeyPair?.shred()
        currentKeyPair = null
        identityKeyPair?.shred()
        identityKeyPair = null
    }

    fun getIdentityKeyPairInRam(): IdentityKeyPair? = identityKeyPair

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
     * Инициализация новой сессии: пара ключей EphemeralKeyPair в RAM
     */
    fun initNewSessionKeys(): Pair<String, EphemeralKeyPair> {
        currentKeyPair?.shred()
        val newHash = currentUserHashId ?: generateShortHashId(8)
        val newKeyPair = generateEphemeralKeyPair()
        currentUserHashId = newHash
        currentKeyPair = newKeyPair
        return Pair(newHash, newKeyPair)
    }

    fun getCurrentUserHashId(): String {
        return currentUserHashId ?: generateShortHashId(8).also { currentUserHashId = it }
    }

    fun getCurrentKeyPair(): EphemeralKeyPair {
        return currentKeyPair ?: generateEphemeralKeyPair().also { currentKeyPair = it }
    }

    fun clearSessionKeys() {
        currentKeyPair?.shred()
        currentKeyPair = null
    }

    /**
     * Детерминированный ключ канала для симметричного шифрования переписки между двумя пользователями.
     * Нормализует Хэш-ID (.trim().replace("#", "").replace(" ", "").lowercase())
     * и вычисляет 256-битный SHA-256 хэш независимо от порядка аргументов.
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
    // Словари лингвистической стеганографии (4 категории по 16 слов с грамматическим согласованием)
    // ----------------------------------------------------------------------
    enum class Gender { M, F, N }

    data class StegoAdj(val m: String, val f: String, val n: String) {
        fun getForm(gender: Gender): String = when (gender) {
            Gender.M -> m
            Gender.F -> f
            Gender.N -> n
        }
    }

    data class StegoNoun(val word: String, val gender: Gender)

    private val stegoAdverbs = listOf(
        "Рассветом", "Ввечеру", "Полночью", "Осенью",
        "Весною", "Вчера", "Нынче", "Утром",
        "Днем", "Зимой", "Летом", "Порой",
        "Снова", "Вновь", "Давно", "Тихо"
    )

    private val stegoVerbs = listOf(
        "канет", "дремлет", "звенит", "манит",
        "плывет", "падет", "кружит", "поет",
        "блестит", "сходит", "гасит", "шепчет",
        "стонет", "тает", "мчит", "зовет"
    )

    private val stegoAdjectives = listOf(
        StegoAdj("нефритовый", "нефритовая", "нефритовое"),
        StegoAdj("алый", "алая", "алое"),
        StegoAdj("тихий", "тихая", "тихое"),
        StegoAdj("горный", "горная", "горное"),
        StegoAdj("ночной", "ночная", "ночное"),
        StegoAdj("ясный", "ясная", "ясное"),
        StegoAdj("белый", "белая", "белое"),
        StegoAdj("синий", "синяя", "синее"),
        StegoAdj("хладный", "хладная", "хладное"),
        StegoAdj("золотой", "золотая", "золотое"),
        StegoAdj("дымный", "дымная", "дымное"),
        StegoAdj("темный", "темная", "темное"),
        StegoAdj("быстрый", "быстрая", "быстрое"),
        StegoAdj("вечный", "вечная", "вечное"),
        StegoAdj("святой", "святая", "святое"),
        StegoAdj("лунный", "лунная", "лунное")
    )

    private val stegoNouns = listOf(
        StegoNoun("бамбук", Gender.M),
        StegoNoun("лотос", Gender.M),
        StegoNoun("туман", Gender.M),
        StegoNoun("журавль", Gender.M),
        StegoNoun("поток", Gender.M),
        StegoNoun("утес", Gender.M),
        StegoNoun("ветер", Gender.M),
        StegoNoun("месяц", Gender.M),
        StegoNoun("снег", Gender.M),
        StegoNoun("родник", Gender.M),
        StegoNoun("сосна", Gender.F),
        StegoNoun("облако", Gender.N),
        StegoNoun("ива", Gender.F),
        StegoNoun("тростник", Gender.M),
        StegoNoun("дождь", Gender.M),
        StegoNoun("ручей", Gender.M)
    )

    private val adverbLookupMap by lazy { stegoAdverbs.mapIndexed { idx, w -> w.lowercase() to idx }.toMap() }
    private val verbLookupMap by lazy { stegoVerbs.mapIndexed { idx, w -> w.lowercase() to idx }.toMap() }
    private val adjLookupMap by lazy {
        val map = HashMap<String, Int>()
        stegoAdjectives.forEachIndexed { idx, adj ->
            map[adj.m.lowercase()] = idx
            map[adj.f.lowercase()] = idx
            map[adj.n.lowercase()] = idx
        }
        map
    }
    private val nounLookupMap by lazy { stegoNouns.mapIndexed { idx, n -> n.word.lowercase() to idx }.toMap() }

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
     * Шифрование ChaCha20 с 96-битным nonce и 128-битным HMAC-SHA256.
     * Формат: nonce(12) + ciphertext + tag(16).
     */
    fun encryptMessage(text: String, sharedSecret: ByteArray): ByteArray {
        val textBytes = text.toByteArray(Charsets.UTF_8)
        var encKey: ByteArray? = null
        var macKey: ByteArray? = null
        var fullNonce: ByteArray? = null
        var fullMac: ByteArray? = null
        try {
            val md = MessageDigest.getInstance("SHA-256")
            encKey = md.digest(sharedSecret + "enc".toByteArray(Charsets.UTF_8))
            md.reset()
            macKey = md.digest(sharedSecret + "mac".toByteArray(Charsets.UTF_8))

            fullNonce = ByteArray(12)
            SecureRandom().nextBytes(fullNonce)

            val cipher = Cipher.getInstance("ChaCha20")
            val secretKeySpec = SecretKeySpec(encKey, "ChaCha20")
            val ivSpec = IvParameterSpec(fullNonce)

            cipher.init(Cipher.ENCRYPT_MODE, secretKeySpec, ivSpec)
            val ciphertext = cipher.doFinal(textBytes)

            val hmac = Mac.getInstance("HmacSHA256")
            hmac.init(SecretKeySpec(macKey, "HmacSHA256"))
            hmac.update(fullNonce)
            fullMac = hmac.doFinal(ciphertext)

            val tag = fullMac.copyOfRange(0, 16)

            val result = ByteArray(12 + ciphertext.size + 16)
            System.arraycopy(fullNonce, 0, result, 0, 12)
            System.arraycopy(ciphertext, 0, result, 12, ciphertext.size)
            System.arraycopy(tag, 0, result, 12 + ciphertext.size, 16)

            return result
        } finally {
            safeShred(textBytes, encKey, macKey, fullNonce, fullMac)
        }
    }

    /**
     * Дешифровка ChaCha20 + валидация усечённого HMAC-SHA256 в константном времени.
     * Безопасно оборачивает любые криптографические ошибки в контролируемый SecurityException.
     */
    fun decryptMessage(encryptedData: ByteArray, sharedSecret: ByteArray): String {
        if (encryptedData.size < 28) {
            throw SecurityException("Неверный размер зашифрованных данных")
        }

        val nonce = encryptedData.copyOfRange(0, 12)
        val tag = encryptedData.copyOfRange(encryptedData.size - 16, encryptedData.size)
        val ciphertext = encryptedData.copyOfRange(12, encryptedData.size - 16)

        var encKey: ByteArray? = null
        var macKey: ByteArray? = null
        var fullNonce: ByteArray? = null
        var expectedFullMac: ByteArray? = null
        var plaintextBytes: ByteArray? = null

        try {
            val md = MessageDigest.getInstance("SHA-256")
            encKey = md.digest(sharedSecret + "enc".toByteArray(Charsets.UTF_8))
            md.reset()
            macKey = md.digest(sharedSecret + "mac".toByteArray(Charsets.UTF_8))

            val hmac = Mac.getInstance("HmacSHA256")
            hmac.init(SecretKeySpec(macKey, "HmacSHA256"))
            hmac.update(nonce)
            expectedFullMac = hmac.doFinal(ciphertext)
            val expectedTag = expectedFullMac.copyOfRange(0, 16)

            if (!MessageDigest.isEqual(tag, expectedTag)) {
                throw SecurityException("Проверка MAC не пройдена: недействительный тег пакета")
            }

            fullNonce = nonce.clone()

            val cipher = Cipher.getInstance("ChaCha20")
            val secretKeySpec = SecretKeySpec(encKey, "ChaCha20")
            val ivSpec = IvParameterSpec(fullNonce)

            cipher.init(Cipher.DECRYPT_MODE, secretKeySpec, ivSpec)
            plaintextBytes = cipher.doFinal(ciphertext)

            return String(plaintextBytes, Charsets.UTF_8)
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            throw SecurityException("Ошибка дешифровки пакета: ${e.message}", e)
        } finally {
            safeShred(nonce, tag, ciphertext, encKey, macKey, fullNonce, expectedFullMac, plaintextBytes)
        }
    }

    /**
     * Кодек коротких четверостиший (2 байта на строку + 2-байтовый Big-Endian заголовок длины до 65 535 байт)
     */
    fun steganographyEncode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""

        val realLength = bytes.size
        require(realLength <= 65535) { "Размер пакета превышает 65535 байт" }

        val totalPayloadSize = 2 + realLength
        val paddedSize = if (totalPayloadSize % 2 != 0) totalPayloadSize + 1 else totalPayloadSize
        val paddedPayload = ByteArray(paddedSize)

        try {
            // 2-байтовый Big-Endian заголовок длины (до 65 535 байт)
            paddedPayload[0] = ((realLength ushr 8) and 0xFF).toByte()
            paddedPayload[1] = (realLength and 0xFF).toByte()
            System.arraycopy(bytes, 0, paddedPayload, 2, realLength)

            val totalLines = paddedSize / 2
            val sb = StringBuilder()

            for (lineIdx in 0 until totalLines) {
                val b0 = paddedPayload[lineIdx * 2].toInt() and 0xFF
                val b1 = paddedPayload[lineIdx * 2 + 1].toInt() and 0xFF

                val n0 = (b0 ushr 4) and 0x0F
                val n1 = b0 and 0x0F
                val n2 = (b1 ushr 4) and 0x0F
                val n3 = b1 and 0x0F

                val adverb = stegoAdverbs[n0]
                val verb = stegoVerbs[n1]
                val noun = stegoNouns[n3]
                val adj = stegoAdjectives[n2].getForm(noun.gender)

                if (lineIdx > 0 && lineIdx % 4 == 0) {
                    sb.append("\n\n")
                } else if (lineIdx > 0) {
                    sb.append("\n")
                }

                val lineStr = "${adverb.replaceFirstChar { it.uppercase() }} ${verb.lowercase()} ${adj.lowercase()} ${noun.word.lowercase()}"
                sb.append(lineStr)

                when (lineIdx % 4) {
                    0 -> sb.append(",")
                    1 -> sb.append(";")
                    2 -> sb.append(",")
                    3 -> sb.append(".")
                }
            }

            if (!sb.endsWith(".")) {
                sb.append(".")
            }

            val resultStr = sb.toString()
            return if (resultStr.length > 2000) {
                val b64 = android.util.Base64.encodeToString(
                    bytes,
                    android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP
                )
                "NF-STEGO:$b64"
            } else {
                resultStr
            }
        } finally {
            paddedPayload.fill(0)
        }
    }

    /**
     * Зеркальная дешифровка четверостиший в массив байт с чтением 2-байтового заголовка длины
     */
    fun steganographyDecode(stegoText: String): ByteArray {
        val trimmed = stegoText.trim()
        if (trimmed.isBlank()) return byteArrayOf()

        if (trimmed.startsWith("NF-STEGO:", ignoreCase = true)) {
            val b64 = trimmed.substring("NF-STEGO:".length).trim()
            return try {
                android.util.Base64.decode(
                    b64,
                    android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP
                )
            } catch (_: Exception) {
                byteArrayOf()
            }
        }

        val words = trimmed.replace(Regex("[.,!?;:]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }

        if (words.size < 4) return byteArrayOf()

        val totalLines = words.size / 4
        val paddedSize = totalLines * 2
        val paddedPayload = ByteArray(paddedSize)

        try {
            for (lineIdx in 0 until totalLines) {
                val w0 = words[lineIdx * 4].lowercase()
                val w1 = words[lineIdx * 4 + 1].lowercase()
                val w2 = words[lineIdx * 4 + 2].lowercase()
                val w3 = words[lineIdx * 4 + 3].lowercase()

                val n0 = adverbLookupMap[w0] ?: 0
                val n1 = verbLookupMap[w1] ?: 0
                val n2 = adjLookupMap[w2] ?: 0
                val n3 = nounLookupMap[w3] ?: 0

                val b0 = ((n0 shl 4) or n1).toByte()
                val b1 = ((n2 shl 4) or n3).toByte()

                paddedPayload[lineIdx * 2] = b0
                paddedPayload[lineIdx * 2 + 1] = b1
            }

            val realLength = ((paddedPayload[0].toInt() and 0xFF) shl 8) or (paddedPayload[1].toInt() and 0xFF)
            if (realLength == 0 || realLength > paddedSize - 2) {
                return byteArrayOf()
            }

            val result = ByteArray(realLength)
            System.arraycopy(paddedPayload, 2, result, 0, realLength)
            return result
        } finally {
            paddedPayload.fill(0)
        }
    }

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

    fun safeShred(vararg arrays: ByteArray?) {
        for (array in arrays) {
            if (array != null && array !== sessionPinKey) {
                array.fill(0)
            }
        }
    }

    fun deriveKeyFromPin(
        pin: String,
        salt: ByteArray,
        iterations: Int = CONTACTS_KDF_ITERATIONS
    ): ByteArray {
        require(pin.isNotBlank()) { "PIN must not be blank" }
        require(salt.size == CONTACTS_SALT_LENGTH) { "PIN salt must be 16 bytes" }
        require(iterations in MIN_CONTACTS_KDF_ITERATIONS..MAX_CONTACTS_KDF_ITERATIONS) {
            "PIN KDF iteration count is outside the supported range"
        }

        val password = pin.trim().toCharArray()
        var passwordBytes: ByteArray? = null
        return try {
            val encodedPassword = PBEParametersGenerator.PKCS5PasswordToUTF8Bytes(password)
            passwordBytes = encodedPassword
            val generator = PKCS5S2ParametersGenerator(SHA256Digest())
            generator.init(encodedPassword, salt, iterations)
            (generator.generateDerivedParameters(256) as KeyParameter).key
        } finally {
            password.fill('\u0000')
            passwordBytes?.fill(0)
        }
    }

    private fun deriveLegacyContactsKey(pin: String): ByteArray {
        val pinBytes = pin.trim().toByteArray(Charsets.UTF_8)
        var input = pinBytes + LEGACY_PIN_SALT
        var hash = try {
            MessageDigest.getInstance("SHA-256").digest(input)
        } finally {
            pinBytes.fill(0)
            input.fill(0)
        }
        repeat(LEGACY_PIN_KDF_ITERATIONS) {
            input = hash + LEGACY_PIN_SALT
            val nextHash = try {
                MessageDigest.getInstance("SHA-256").digest(input)
            } finally {
                input.fill(0)
            }
            hash.fill(0)
            hash = nextHash
        }
        return hash
    }

    fun encryptHandshakeSessionKeyForStorage(
        sessionId: ByteArray,
        direction: String,
        keyMaterial: ByteArray
    ): ByteArray {
        require(sessionId.size == 32 && keyMaterial.size == 32)
        require(direction == "send" || direction == "recv")
        return encryptProtectedKeyMaterial(sessionKeyAad(sessionId, direction), keyMaterial)
    }

    fun decryptHandshakeSessionKeyFromStorage(
        sessionId: ByteArray,
        direction: String,
        protectedKey: ByteArray
    ): ByteArray {
        require(sessionId.size == 32 && (direction == "send" || direction == "recv"))
        return decryptProtectedKeyMaterial(
            sessionKeyAad(sessionId, direction),
            protectedKey,
            "Invalid protected handshake key",
            "Invalid handshake key length"
        )
    }

    fun encryptEpochRootForStorage(contactId: String, epochRoot: ByteArray): ByteArray {
        require(contactId.isNotBlank() && epochRoot.size == 32)
        return encryptProtectedKeyMaterial(epochRootAad(contactId), epochRoot)
    }

    fun decryptEpochRootFromStorage(contactId: String, encryptedEpochRoot: ByteArray): ByteArray {
        require(contactId.isNotBlank())
        return decryptProtectedKeyMaterial(
            epochRootAad(contactId),
            encryptedEpochRoot,
            "Invalid protected epoch root",
            "Invalid epoch root length"
        )
    }

    private fun encryptProtectedKeyMaterial(aad: ByteArray, keyMaterial: ByteArray): ByteArray {
        require(keyMaterial.size == 32)
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        var ciphertext: ByteArray? = null
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateIdentityMasterKey(), GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            ciphertext = cipher.doFinal(keyMaterial)
            return byteArrayOf(1) + iv + ciphertext
        } finally {
            safeShred(aad, iv, ciphertext)
        }
    }

    private fun decryptProtectedKeyMaterial(
        aad: ByteArray,
        protectedKey: ByteArray,
        invalidBlobMessage: String,
        invalidLengthMessage: String
    ): ByteArray {
        if (protectedKey.size != 61 || protectedKey[0] != 1.toByte()) {
            safeShred(aad)
            throw SecurityException(invalidBlobMessage)
        }
        val iv = protectedKey.copyOfRange(1, 13)
        val ciphertext = protectedKey.copyOfRange(13, protectedKey.size)
        var plaintext: ByteArray? = null
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateIdentityMasterKey(), GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            plaintext = cipher.doFinal(ciphertext)
            if (plaintext.size != 32) throw SecurityException(invalidLengthMessage)
            return plaintext.clone()
        } catch (error: Exception) {
            throw SecurityException("Unable to decrypt protected key material", error)
        } finally {
            safeShred(aad, iv, ciphertext, plaintext)
        }
    }

    private fun sessionKeyAad(sessionId: ByteArray, direction: String): ByteArray =
        "NedFeed/SessionKey/v1/$direction".toByteArray(Charsets.UTF_8) + sessionId

    private fun epochRootAad(contactId: String): ByteArray {
        val normalizedId = contactId.trim().removePrefix("#").lowercase()
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalizedId.toByteArray(Charsets.UTF_8))
        val aad = "NedFeed/EpochRoot/v1".toByteArray(Charsets.UTF_8) + digest
        safeShred(digest)
        return aad
    }

    @Synchronized
    private fun getOrCreateIdentityMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!keyStore.containsAlias(IDENTITY_KEYSTORE_ALIAS)) {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(
                    IDENTITY_KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            generator.generateKey()
        }
        return keyStore.getKey(IDENTITY_KEYSTORE_ALIAS, null) as SecretKey
    }

    @Synchronized
    private fun getContactsPinHmacKey(createIfMissing: Boolean): SecretKey {
        return try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (!keyStore.containsAlias(CONTACTS_PIN_KEYSTORE_ALIAS)) {
                if (!createIfMissing) {
                    throw ContactsKeystoreException(
                        "Ключ Android Keystore для файла контактов отсутствует"
                    )
                }
                val generator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
                    "AndroidKeyStore"
                )
                generator.init(
                    KeyGenParameterSpec.Builder(
                        CONTACTS_PIN_KEYSTORE_ALIAS,
                        KeyProperties.PURPOSE_SIGN
                    )
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .setKeySize(256)
                        .build()
                )
                generator.generateKey()
            }
            val keyStoreAfterInit = if (createIfMissing) {
                KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            } else {
                keyStore
            }
            var key = keyStoreAfterInit.getKey(CONTACTS_PIN_KEYSTORE_ALIAS, null) as? SecretKey
            if (key == null && createIfMissing) {
                val reloadedKeyStore =
                    KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                key = reloadedKeyStore.getKey(
                    CONTACTS_PIN_KEYSTORE_ALIAS,
                    null
                ) as? SecretKey
            }
            val resolvedKey = key
                ?: throw ContactsKeystoreException(
                    "Ключ Android Keystore для файла контактов недоступен или повреждён"
                )
            resolvedKey
        } catch (e: ContactsKeystoreException) {
            throw e
        } catch (e: Exception) {
            val isKeystoreError = e is KeyPermanentlyInvalidatedException ||
                e is KeyStoreException ||
                e is ProviderException ||
                e is UnrecoverableKeyException ||
                e is UnrecoverableEntryException ||
                e is InvalidKeyException ||
                e is SecurityException

            if (isKeystoreError || !createIfMissing) {
                throw ContactsKeystoreException(
                    "Сбой аппаратного хранилища Android Keystore (${e.javaClass.simpleName}): ${e.message}",
                    e
                )
            } else {
                throw ContactsKeystoreException(
                    "Не удалось сгенерировать ключ в Android Keystore (${e.javaClass.simpleName}): ${e.message}",
                    e
                )
            }
        }
    }

    private fun deriveContactsFileKey(
        pinDerivedKey: ByteArray,
        authenticatedHeader: ByteArray,
        createKeystoreKey: Boolean
    ): ByteArray {
        val hmacKey = getContactsPinHmacKey(createKeystoreKey)
        val context = "NedFeed/ContactsFile/v3".toByteArray(Charsets.UTF_8)
        try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(hmacKey)
            mac.update(context)
            mac.update(authenticatedHeader)
            return mac.doFinal(pinDerivedKey)
        } catch (e: ContactsKeystoreException) {
            throw e
        } catch (e: Exception) {
            val isKeystoreError = e is KeyPermanentlyInvalidatedException ||
                e is KeyStoreException ||
                e is ProviderException ||
                e is UnrecoverableKeyException ||
                e is UnrecoverableEntryException ||
                e is InvalidKeyException ||
                e is SecurityException
            if (isKeystoreError) {
                throw ContactsKeystoreException(
                    "Сбой HMAC-операции Android Keystore (${e.javaClass.simpleName}): ${e.message}",
                    e
                )
            }
            throw e
        } finally {
            context.fill(0)
        }
    }

    private data class EncryptedContactsFile(
        val bytes: ByteArray,
        val key: ByteArray
    )

    fun encryptAndSaveContactsFile(
        context: Context,
        contactsJson: String,
        pin: String,
        onTiming: (stage: String, durationMillis: Long) -> Unit = { _, _ -> }
    ) {
        val encrypted = createEncryptedContactsFile(contactsJson, pin, onTiming)
        try {
            writeContactsFileAtomically(context, encrypted.bytes)
            setSessionPinKey(encrypted.key)
        } finally {
            safeShred(encrypted.bytes, encrypted.key)
        }
    }

    fun deleteContactsFile(context: Context): Boolean {
        val file = context.getFileStreamPath(CONTACTS_FILE_NAME)
        return try {
            AtomicFile(file).delete()
            !file.exists() &&
                !java.io.File("${file.path}.bak").exists() &&
                !java.io.File("${file.path}.new").exists()
        } catch (_: Exception) {
            false
        }
    }

    fun contactsFileExists(context: Context): Boolean {
        val file = context.getFileStreamPath(CONTACTS_FILE_NAME)
        return file.exists() ||
            java.io.File("${file.path}.bak").exists() ||
            java.io.File("${file.path}.new").exists()
    }

    fun readContactsFile(context: Context): ByteArray =
        AtomicFile(context.getFileStreamPath(CONTACTS_FILE_NAME)).openRead().use { it.readBytes() }

    fun decryptContactsFile(
        context: Context,
        encryptedData: ByteArray,
        pin: String,
        onTiming: (stage: String, durationMillis: Long) -> Unit = { _, _ -> }
    ): String {
        if (encryptedData.isEmpty()) {
            throw SecurityException("Файл контактов пуст")
        }
        if (hasContactsFileMagic(encryptedData)) {
            return decryptVersionedContactsFile(context, encryptedData, pin, onTiming)
        }
        return decryptAndMigrateLegacyContactsFile(context, encryptedData, pin, onTiming)
    }

    fun migrateContactsFileForUnlock(
        context: Context,
        pin: String,
        onTiming: (stage: String, durationMillis: Long) -> Unit = { _, _ -> }
    ): String {
        val encryptedData = readContactsFile(context)
        val contactsJson = decryptContactsFile(context, encryptedData, pin, onTiming)
        val migratedData = readContactsFile(context)
        if (getContactsFileFormatVersion(migratedData) != CONTACTS_FORMAT_VERSION) {
            throw SecurityException("Миграция файла контактов в формат v3 не завершена")
        }
        return contactsJson
    }

    fun getContactsFileFormatVersion(encryptedData: ByteArray): Int {
        if (!hasContactsFileMagic(encryptedData) || encryptedData.size < CONTACTS_HEADER_LENGTH) {
            return 1
        }
        return encryptedData[4].toInt() and 0xff
    }

    private fun hasContactsFileMagic(data: ByteArray): Boolean =
        data.size >= CONTACTS_FILE_MAGIC.size &&
            CONTACTS_FILE_MAGIC.indices.all { data[it] == CONTACTS_FILE_MAGIC[it] }

    private fun createEncryptedContactsFile(
        contactsJson: String,
        pin: String,
        onTiming: (stage: String, durationMillis: Long) -> Unit = { _, _ -> }
    ): EncryptedContactsFile {
        val validatedJson = validateContactsJson(contactsJson)
        val plaintext = validatedJson.toByteArray(Charsets.UTF_8)
        val salt = ByteArray(CONTACTS_SALT_LENGTH).also(SecureRandom()::nextBytes)
        val iv = ByteArray(CONTACTS_IV_LENGTH).also(SecureRandom()::nextBytes)
        var pinDerivedKey: ByteArray? = null
        var fileKey: ByteArray? = null
        var header: ByteArray? = null
        var ciphertext: ByteArray? = null
        try {
            val kdfStart = SystemClock.elapsedRealtime()
            val pinKey = deriveKeyFromPin(pin, salt, CONTACTS_KDF_ITERATIONS)
            pinDerivedKey = pinKey
            onTiming("kdf", SystemClock.elapsedRealtime() - kdfStart)
            val authenticatedHeader = ByteBuffer.allocate(CONTACTS_HEADER_LENGTH)
                .put(CONTACTS_FILE_MAGIC)
                .put(CONTACTS_FORMAT_VERSION.toByte())
                .putInt(CONTACTS_KDF_ITERATIONS)
                .put(salt)
                .array()
            header = authenticatedHeader
            val keystoreStart = SystemClock.elapsedRealtime()
            val key = deriveContactsFileKey(pinKey, authenticatedHeader, createKeystoreKey = true)
            fileKey = key
            onTiming("keystore_hmac", SystemClock.elapsedRealtime() - keystoreStart)
            val encryptStart = SystemClock.elapsedRealtime()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD(authenticatedHeader)
            val encryptedBody = cipher.doFinal(plaintext)
            ciphertext = encryptedBody
            val result = ByteArray(authenticatedHeader.size + iv.size + encryptedBody.size)
            authenticatedHeader.copyInto(result)
            iv.copyInto(result, authenticatedHeader.size)
            encryptedBody.copyInto(result, authenticatedHeader.size + iv.size)
            onTiming("encrypt", SystemClock.elapsedRealtime() - encryptStart)
            return EncryptedContactsFile(result, key)
        } catch (error: ContactsKeystoreException) {
            fileKey?.fill(0)
            throw error
        } catch (error: Exception) {
            fileKey?.fill(0)
            throw SecurityException("Не удалось зашифровать файл контактов", error)
        } finally {
            safeShred(plaintext, salt, iv, header, ciphertext, pinDerivedKey)
        }
    }

    private fun decryptVersionedContactsFile(
        context: Context,
        encryptedData: ByteArray,
        pin: String,
        onTiming: (stage: String, durationMillis: Long) -> Unit
    ): String {
        if (encryptedData.size < CONTACTS_HEADER_LENGTH + CONTACTS_IV_LENGTH + 16) {
            throw SecurityException("Файл контактов поврежден")
        }

        val header = encryptedData.copyOfRange(0, CONTACTS_HEADER_LENGTH)
        val salt = ByteArray(CONTACTS_SALT_LENGTH)
        val headerBuffer = ByteBuffer.wrap(header)
        val magic = ByteArray(CONTACTS_FILE_MAGIC.size).also { headerBuffer.get(it) }
        val version = headerBuffer.get().toInt() and 0xff
        val iterations = headerBuffer.int
        headerBuffer.get(salt)
        val isPreviousFormat = version == PREVIOUS_CONTACTS_FORMAT_VERSION &&
            iterations == PREVIOUS_CONTACTS_KDF_ITERATIONS
        val isCurrentFormat = version == CONTACTS_FORMAT_VERSION &&
            iterations in MIN_CONTACTS_KDF_ITERATIONS..MAX_CONTACTS_KDF_ITERATIONS
        if (!magic.contentEquals(CONTACTS_FILE_MAGIC) || (!isPreviousFormat && !isCurrentFormat)) {
            safeShred(header, salt, magic)
            throw SecurityException("Формат файла контактов не поддерживается")
        }

        val iv = encryptedData.copyOfRange(CONTACTS_HEADER_LENGTH, CONTACTS_HEADER_LENGTH + CONTACTS_IV_LENGTH)
        val ciphertext = encryptedData.copyOfRange(
            CONTACTS_HEADER_LENGTH + CONTACTS_IV_LENGTH,
            encryptedData.size
        )
        var pinKey: ByteArray? = null
        var key: ByteArray? = null
        var plaintext: ByteArray? = null
        var replacement: EncryptedContactsFile? = null
        try {
            val kdfStart = SystemClock.elapsedRealtime()
            pinKey = deriveKeyFromPin(pin, salt, iterations)
            onTiming("kdf", SystemClock.elapsedRealtime() - kdfStart)
            if (isCurrentFormat) {
                val keystoreStart = SystemClock.elapsedRealtime()
                key = deriveContactsFileKey(checkNotNull(pinKey), header, createKeystoreKey = false)
                onTiming("keystore_hmac", SystemClock.elapsedRealtime() - keystoreStart)
            } else {
                key = checkNotNull(pinKey).clone()
                onTiming("keystore_hmac", 0L)
            }
            val decryptStart = SystemClock.elapsedRealtime()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(checkNotNull(key), "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD(header)
            plaintext = cipher.doFinal(ciphertext)
            val contactsJson = decodeAndValidateContactsJson(plaintext)
            onTiming("decrypt_and_validate", SystemClock.elapsedRealtime() - decryptStart)
            if (isPreviousFormat) {
                replacement = createEncryptedContactsFile(contactsJson, pin, onTiming)
                writeContactsFileAtomically(context, replacement.bytes)
                setSessionPinKey(replacement.key)
            } else {
                setSessionPinKey(checkNotNull(key))
            }
            return contactsJson
        } catch (error: ContactsKeystoreException) {
            throw error
        } catch (error: Exception) {
            throw SecurityException("Неверный ПИН-код или поврежден файл контактов", error)
        } finally {
            safeShred(header, salt, magic, iv, ciphertext, pinKey, key, plaintext, replacement?.bytes, replacement?.key)
        }
    }

    private fun decryptAndMigrateLegacyContactsFile(
        context: Context,
        encryptedData: ByteArray,
        pin: String,
        onTiming: (stage: String, durationMillis: Long) -> Unit
    ): String {
        if (encryptedData.size < CONTACTS_IV_LENGTH + 16) {
            throw SecurityException("Файл контактов пуст или поврежден")
        }

        val iv = encryptedData.copyOfRange(0, CONTACTS_IV_LENGTH)
        val ciphertext = encryptedData.copyOfRange(CONTACTS_IV_LENGTH, encryptedData.size)
        val kdfStart = SystemClock.elapsedRealtime()
        val key = deriveLegacyContactsKey(pin)
        onTiming("legacy_kdf", SystemClock.elapsedRealtime() - kdfStart)
        var plaintext: ByteArray? = null
        var replacement: EncryptedContactsFile? = null
        try {
            val decryptStart = SystemClock.elapsedRealtime()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            plaintext = cipher.doFinal(ciphertext)
            val contactsJson = decodeAndValidateContactsJson(plaintext)
            onTiming("legacy_decrypt_and_validate", SystemClock.elapsedRealtime() - decryptStart)
            replacement = createEncryptedContactsFile(contactsJson, pin, onTiming)
            writeContactsFileAtomically(context, replacement.bytes)
            setSessionPinKey(replacement.key)
            return contactsJson
        } catch (error: ContactsKeystoreException) {
            throw error
        } catch (error: Exception) {
            throw SecurityException("Неверный ПИН-код или поврежден файл контактов", error)
        } finally {
            safeShred(iv, ciphertext, key, plaintext, replacement?.bytes, replacement?.key)
        }
    }

    private fun decodeAndValidateContactsJson(plaintext: ByteArray): String {
        val decoded = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(plaintext))
            .toString()
        return validateContactsJson(decoded)
    }

    private fun validateContactsJson(contactsJson: String): String {
        val trimmed = contactsJson.trim()
        if (trimmed.isEmpty()) throw SecurityException("Список контактов пуст или поврежден")
        val contacts = try {
            JSONArray(trimmed)
        } catch (error: Exception) {
            throw SecurityException("Файл контактов содержит некорректный JSON", error)
        }
        for (index in 0 until contacts.length()) {
            val contact = contacts.optJSONObject(index)
                ?: throw SecurityException("Файл контактов содержит некорректную запись")
            if (contact.optString("id").isBlank() ||
                contact.optString("name").isBlank() ||
                contact.optString("hashId").isBlank()
            ) {
                throw SecurityException("Файл контактов содержит неполную запись")
            }
        }
        return contacts.toString()
    }

    private fun writeContactsFileAtomically(context: Context, encryptedData: ByteArray) {
        val atomicFile = AtomicFile(context.getFileStreamPath(CONTACTS_FILE_NAME))
        var output: FileOutputStream? = null
        try {
            output = atomicFile.startWrite()
            output.write(encryptedData)
            atomicFile.finishWrite(output)
            output = null
        } catch (error: Exception) {
            output?.let(atomicFile::failWrite)
            throw error
        }
    }

    fun validateX25519PublicKey(publicKey: ByteArray) {
        require(publicKey.size == X25519_KEY_LENGTH) {
            "X25519 public key must be exactly 32 bytes"
        }
        val allZero = publicKey.all { it == 0.toByte() }
        val allOne = publicKey.all { it == 0xff.toByte() }
        require(!allZero && !allOne) {
            "X25519 public key is invalid"
        }
    }

    fun createX25519EphemeralPair(): Pair<ByteArray, ByteArray> {
        val random = SecureRandom()
        val privateKey = X25519PrivateKeyParameters(random)
        val publicKey = privateKey.generatePublicKey()
        return privateKey.encoded.clone() to publicKey.encoded.clone()
    }

    fun createIdentityKeys(): IdentityKeyPair {
        val random = SecureRandom()
        val edPrivate = Ed25519PrivateKeyParameters(random)
        val edPublic = edPrivate.generatePublicKey()
        val xPrivate = X25519PrivateKeyParameters(random)
        val xPublic = xPrivate.generatePublicKey()
        return IdentityKeyPair(
            ed25519PrivateKey = edPrivate.encoded.clone(),
            ed25519PublicKey = edPublic.encoded.clone(),
            x25519PrivateKey = xPrivate.encoded.clone(),
            x25519PublicKey = xPublic.encoded.clone()
        )
    }

    fun validateIdentityKeyPair(identity: IdentityKeyPair): Boolean {
        return try {
            if (identity.ed25519PrivateKey.size != ED25519_PRIVATE_KEY_LENGTH ||
                identity.ed25519PublicKey.size != ED25519_PUBLIC_KEY_LENGTH ||
                identity.x25519PrivateKey.size != X25519_KEY_LENGTH ||
                identity.x25519PublicKey.size != X25519_KEY_LENGTH
            ) {
                false
            } else {
                val edPublic = Ed25519PrivateKeyParameters(identity.ed25519PrivateKey, 0)
                    .generatePublicKey().encoded
                val xPublic = X25519PrivateKeyParameters(identity.x25519PrivateKey, 0)
                    .generatePublicKey().encoded
                edPublic.contentEquals(identity.ed25519PublicKey) &&
                    xPublic.contentEquals(identity.x25519PublicKey) &&
                    runCatching { validateX25519PublicKey(identity.x25519PublicKey) }.isSuccess
            }
        } catch (_: Exception) {
            false
        }
    }

    fun validateAndDeriveX25519PublicForTest(privateKey: ByteArray): ByteArray {
        require(privateKey.size == X25519_KEY_LENGTH)
        val publicKey = X25519PrivateKeyParameters(privateKey, 0).generatePublicKey()
        return publicKey.encoded.clone()
    }

    fun signHandshakeTranscriptForTest(identity: IdentityKeyPair, transcriptHash: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(identity.ed25519PrivateKey, 0))
        signer.update(transcriptHash, 0, transcriptHash.size)
        return signer.generateSignature()
    }

    fun encodeIdentityKeys(identity: IdentityKeyPair): ByteArray {
        val result = ByteArray(
            ED25519_PRIVATE_KEY_LENGTH +
                ED25519_PUBLIC_KEY_LENGTH +
                X25519_KEY_LENGTH +
                X25519_KEY_LENGTH
        )
        var offset = 0
        identity.ed25519PrivateKey.copyInto(result, offset)
        offset += ED25519_PRIVATE_KEY_LENGTH
        identity.ed25519PublicKey.copyInto(result, offset)
        offset += ED25519_PUBLIC_KEY_LENGTH
        identity.x25519PrivateKey.copyInto(result, offset)
        offset += X25519_KEY_LENGTH
        identity.x25519PublicKey.copyInto(result, offset)
        return result
    }

    fun decodeIdentityKeys(container: ByteArray): IdentityKeyPair? {
        if (container.size != 128) return null
        val edPrivate = container.copyOfRange(0, 32)
        val edPublic = container.copyOfRange(32, 64)
        val xPrivate = container.copyOfRange(64, 96)
        val xPublic = container.copyOfRange(96, 128)
        if (!Ed25519PublicKeyParameters(edPublic, 0).encoded.contentEquals(edPublic)) {
            edPrivate.fill(0)
            edPublic.fill(0)
            xPrivate.fill(0)
            xPublic.fill(0)
            return null
        }
        return try {
            val signer = Ed25519Signer()
            signer.init(true, Ed25519PrivateKeyParameters(edPrivate, 0))
            IdentityKeyPair(edPrivate, edPublic, xPrivate, xPublic)
        } catch (_: Exception) {
            edPrivate.fill(0)
            edPublic.fill(0)
            xPrivate.fill(0)
            xPublic.fill(0)
            null
        }
    }

    fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)

    fun concatSensitive(vararg arrays: ByteArray): ByteArray {
        val size = arrays.sumOf { it.size }
        val result = ByteArray(size)
        var offset = 0
        arrays.forEach { array ->
            array.copyInto(result, offset)
            offset += array.size
        }
        return result
    }

    private fun loadEncryptedIdentityContainer(context: Context): ByteArray? {
        val file = context.getFileStreamPath(IDENTITY_FILE_NAME)
        if (!file.exists()) return null
        var encrypted: ByteArray? = null
        return try {
            encrypted = file.readBytes()
            if (encrypted.size < 28) {
                encrypted.fill(0)
                return null
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val iv = encrypted.copyOfRange(0, 12)
            val ciphertext = encrypted.copyOfRange(12, encrypted.size)
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = keyStore.getKey(IDENTITY_KEYSTORE_ALIAS, null) as? SecretKey
                ?: throw SecurityException("Ключ identity отсутствует в Android Keystore")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            val plaintext = cipher.doFinal(ciphertext)
            encrypted.fill(0)
            iv.fill(0)
            ciphertext.fill(0)
            plaintext
        } catch (_: Exception) {
            encrypted?.fill(0)
            null
        }
    }

    private fun saveEncryptedIdentityContainer(context: Context, plaintext: ByteArray) {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!keyStore.containsAlias(IDENTITY_KEYSTORE_ALIAS)) {
            val generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                "AndroidKeyStore"
            )
            generator.init(
                KeyGenParameterSpec.Builder(
                    IDENTITY_KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            generator.generateKey()
        }

        val key = keyStore.getKey(IDENTITY_KEYSTORE_ALIAS, null) as SecretKey
        val iv = ByteArray(12)
        SecureRandom().nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(plaintext)
        val container = ByteArray(iv.size + ciphertext.size)
        iv.copyInto(container)
        ciphertext.copyInto(container, iv.size)
        val atomicFile = AtomicFile(context.getFileStreamPath(IDENTITY_FILE_NAME))
        var output: FileOutputStream? = null
        try {
            output = atomicFile.startWrite()
            output.write(container)
            atomicFile.finishWrite(output)
            output = null
        } catch (error: Exception) {
            output?.let(atomicFile::failWrite)
            throw error
        }
        iv.fill(0)
        ciphertext.fill(0)
        container.fill(0)
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
