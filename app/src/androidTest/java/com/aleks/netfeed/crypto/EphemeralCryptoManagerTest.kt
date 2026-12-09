package com.aleks.netfeed.crypto

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import com.aleks.netfeed.security.PinAttemptPolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EphemeralCryptoManagerTest {

    @Test
    fun contactsBackupUsesFreshSaltAndRejectsEmptyOrMalformedData() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val testDirectory = File(baseContext.cacheDir, "contacts-test-${UUID.randomUUID()}")
        assertTrue(testDirectory.mkdirs())
        val testContext = object : ContextWrapper(baseContext) {
            override fun getFileStreamPath(name: String): File = File(testDirectory, name)
        }

        try {
            EphemeralCryptoManager.encryptAndSaveContactsFile(testContext, "[]", "1234")
            val first = testContext.getFileStreamPath("contacts.dat").readBytes()
            EphemeralCryptoManager.encryptAndSaveContactsFile(testContext, "[]", "1234")
            val second = testContext.getFileStreamPath("contacts.dat").readBytes()

            assertEquals(3, second[4].toInt() and 0xff)
            assertEquals(100_000, ByteBuffer.wrap(second, 5, 4).int)
            assertFalse(
                first.copyOfRange(9, 25).contentEquals(second.copyOfRange(9, 25))
            )
            assertEquals(
                "[]",
                EphemeralCryptoManager.decryptContactsFile(testContext, second, "1234")
            )
            assertThrows(SecurityException::class.java) {
                EphemeralCryptoManager.decryptContactsFile(testContext, byteArrayOf(), "1234")
            }
            assertThrows(SecurityException::class.java) {
                EphemeralCryptoManager.decryptContactsFile(testContext, byteArrayOf(1, 2, 3), "1234")
            }
            val encryptedEmptyJson = createVersion2File("", "1234")
            assertThrows(SecurityException::class.java) {
                EphemeralCryptoManager.decryptContactsFile(testContext, encryptedEmptyJson, "1234")
            }
            assertThrows(SecurityException::class.java) {
                EphemeralCryptoManager.decryptContactsFile(testContext, second, "9999")
            }
            val tamperedHeader = second.clone().also { it[8] = (it[8].toInt() xor 1).toByte() }
            assertThrows(SecurityException::class.java) {
                EphemeralCryptoManager.decryptContactsFile(testContext, tamperedHeader, "1234")
            }
            assertThrows(SecurityException::class.java) {
                EphemeralCryptoManager.encryptAndSaveContactsFile(testContext, "not-json", "1234")
            }
            assertArrayEquals(second, testContext.getFileStreamPath("contacts.dat").readBytes())
        } finally {
            EphemeralCryptoManager.clearSessionPinKey()
            EphemeralCryptoManager.deleteContactsFile(testContext)
            testDirectory.deleteRecursively()
        }
    }

    @Test
    fun previousFormatsMigrateToCurrentKeystoreBoundFormat() {
        val context = isolatedContext("format-migration")
        val json = """[{"id":"id-1","name":"Alice","hashId":"#alice"}]"""
        try {
            val previousFormat = createVersion2File(json, "1234")
            context.getFileStreamPath("contacts.dat").writeBytes(previousFormat)
            assertEquals(json, EphemeralCryptoManager.migrateContactsFileForUnlock(context, "1234"))
            assertCurrentVersion(context.getFileStreamPath("contacts.dat").readBytes())
            assertEquals(3, EphemeralCryptoManager.getContactsFileFormatVersion(
                context.getFileStreamPath("contacts.dat").readBytes()
            ))

            val legacyFormat = createLegacyFile(json, "5678")
            context.getFileStreamPath("contacts.dat").writeBytes(legacyFormat)
            assertEquals(json, EphemeralCryptoManager.migrateContactsFileForUnlock(context, "5678"))
            assertCurrentVersion(context.getFileStreamPath("contacts.dat").readBytes())
        } finally {
            EphemeralCryptoManager.clearSessionPinKey()
            EphemeralCryptoManager.deleteContactsFile(context)
            context.getFileStreamPath("contacts.dat").parentFile?.deleteRecursively()
        }
    }

    @Test
    fun coldUnlockAcceptsValidPinFirstAndRejectsInvalidPin() {
        val context = isolatedContext("cold-unlock")
        val json = """[{"id":"id-1","name":"Alice","hashId":"#alice"}]"""
        try {
            val previousFormat = createVersion2File(json, "1234")
            context.getFileStreamPath("contacts.dat").writeBytes(previousFormat)

            EphemeralCryptoManager.clearSessionPinKey()
            assertEquals(
                json,
                EphemeralCryptoManager.migrateContactsFileForUnlock(context, "1234")
            )
            assertTrue(EphemeralCryptoManager.getSessionPinKey()?.isNotEmpty() == true)
            assertCurrentVersion(context.getFileStreamPath("contacts.dat").readBytes())

            EphemeralCryptoManager.clearSessionPinKey()
            assertThrows(SecurityException::class.java) {
                EphemeralCryptoManager.migrateContactsFileForUnlock(context, "9999")
            }

            EphemeralCryptoManager.clearSessionPinKey()
            assertEquals(
                json,
                EphemeralCryptoManager.migrateContactsFileForUnlock(context, "1234")
            )
        } finally {
            EphemeralCryptoManager.clearSessionPinKey()
            EphemeralCryptoManager.deleteContactsFile(context)
            context.getFileStreamPath("contacts.dat").parentFile?.deleteRecursively()
        }
    }

    @Test
    fun pinAttemptCounterPersistsBackoffAndHardLockout() {
        val context = isolatedContext("pin-attempts")
        try {
            var now = 1_000_000L
            var uptime = 10_000L
            for (attempt in 1..10) {
                val status = EphemeralCryptoManager.recordFailedPinAttempt(context, now, uptime)
                assertEquals(attempt, status.failureCount)
                now = status.lockoutUntilMillis
                uptime += (status.remainingMillis.coerceAtMost(PinAttemptPolicy.HARD_LOCKOUT_MS))
            }

            val locked = EphemeralCryptoManager.getPinAttemptStatus(context, now - 1L, uptime)
            assertTrue(locked.hardLocked)
            assertTrue(locked.remainingMillis > 0L)
            assertTrue(
                EphemeralCryptoManager.getPinAttemptStatus(context, now + 1L, uptime).hardLocked
            )
            assertFalse(
                EphemeralCryptoManager.getPinAttemptStatus(
                    context,
                    now + PinAttemptPolicy.HARD_LOCKOUT_MS,
                    uptime + PinAttemptPolicy.HARD_LOCKOUT_MS
                ).hardLocked
            )
            assertTrue(EphemeralCryptoManager.resetPinAttemptState(context))
            assertEquals(0, EphemeralCryptoManager.getPinAttemptStatus(context, now).failureCount)
        } finally {
            EphemeralCryptoManager.resetPinAttemptState(context)
            context.getFileStreamPath("contacts.dat").parentFile?.deleteRecursively()
        }
    }

    private fun isolatedContext(name: String): ContextWrapper {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val testDirectory = File(baseContext.cacheDir, "$name-${UUID.randomUUID()}")
        assertTrue(testDirectory.mkdirs())
        val prefsSuffix = UUID.randomUUID().toString()
        return object : ContextWrapper(baseContext) {
            override fun getFileStreamPath(name: String): File = File(testDirectory, name)

            override fun getSharedPreferences(name: String, mode: Int) =
                baseContext.getSharedPreferences("$name-$prefsSuffix", mode)
        }
    }

    private fun assertCurrentVersion(data: ByteArray) {
        assertEquals(3, data[4].toInt() and 0xff)
        assertEquals(100_000, ByteBuffer.wrap(data, 5, 4).int)
    }

    private fun createVersion2File(json: String, pin: String): ByteArray {
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val header = ByteBuffer.allocate(25)
            .put(byteArrayOf(0x4e, 0x46, 0x43, 0x32))
            .put(2)
            .putInt(600_000)
            .put(salt)
            .array()
        val key = EphemeralCryptoManager.deriveKeyFromPin(pin, salt, 600_000)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD(header)
            val ciphertext = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
            return header + iv + ciphertext
        } finally {
            key.fill(0)
        }
    }

    private fun createLegacyFile(json: String, pin: String): ByteArray {
        val salt = byteArrayOf(
            0x54, 0x68, 0x69, 0x73, 0x49, 0x73, 0x53, 0x61,
            0x6c, 0x74, 0x30, 0x31, 0x32, 0x33, 0x34, 0x35
        )
        val digest = MessageDigest.getInstance("SHA-256")
        var key = digest.digest(pin.toByteArray(Charsets.UTF_8) + salt)
        repeat(10_000) {
            val input = key + salt
            val next = digest.digest(input)
            input.fill(0)
            key.fill(0)
            key = next
        }
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            return iv + cipher.doFinal(json.toByteArray(Charsets.UTF_8))
        } finally {
            key.fill(0)
        }
    }
}
