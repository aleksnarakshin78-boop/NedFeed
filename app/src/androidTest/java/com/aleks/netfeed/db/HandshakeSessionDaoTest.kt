package com.aleks.netfeed.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HandshakeSessionDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var handshakeSessionDao: HandshakeSessionDao
    private lateinit var replayRegistryDao: ReplayRegistryDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        handshakeSessionDao = db.handshakeSessionDao()
        replayRegistryDao = db.replayRegistryDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun assertParentFieldsUnchanged(
        expected: ReplayRegistryEntity,
        actual: ReplayRegistryEntity?
    ) {
        assertNotNull("Actual parent entity must not be null", actual)
        actual!!
        assertArrayEquals("registryKey mismatch", expected.registryKey, actual.registryKey)
        if (expected.handshakeSessionId == null) {
            assertNull("handshakeSessionId must be null", actual.handshakeSessionId)
        } else {
            assertArrayEquals("handshakeSessionId mismatch", expected.handshakeSessionId, actual.handshakeSessionId)
        }
        if (expected.senderMasterId == null) {
            assertNull("senderMasterId must be null", actual.senderMasterId)
        } else {
            assertArrayEquals("senderMasterId mismatch", expected.senderMasterId, actual.senderMasterId)
        }
        if (expected.rawMessage1 == null) {
            assertNull("rawMessage1 must be null", actual.rawMessage1)
        } else {
            assertArrayEquals("rawMessage1 mismatch", expected.rawMessage1, actual.rawMessage1)
        }
        assertEquals("state mismatch", expected.state, actual.state)
        assertEquals("ownerId mismatch", expected.ownerId, actual.ownerId)
        assertEquals("fencingToken mismatch", expected.fencingToken, actual.fencingToken)
        assertEquals("leaseUntilElapsedMs mismatch", expected.leaseUntilElapsedMs, actual.leaseUntilElapsedMs)
        assertEquals("bootId mismatch", expected.bootId, actual.bootId)
        if (expected.responseMessage2 == null) {
            assertNull("responseMessage2 must be null", actual.responseMessage2)
        } else {
            assertArrayEquals("responseMessage2 mismatch", expected.responseMessage2, actual.responseMessage2)
        }
        if (expected.encryptedSessionState == null) {
            assertNull("encryptedSessionState must be null", actual.encryptedSessionState)
        } else {
            assertArrayEquals("encryptedSessionState mismatch", expected.encryptedSessionState, actual.encryptedSessionState)
        }
        assertEquals("createdAt mismatch", expected.createdAt, actual.createdAt)
    }

    @Test
    fun testCreateSessionWithParentUpdate_success() = runBlocking {
        val registryKey = ByteArray(32) { 0x01 }
        val rawMsg1 = ByteArray(216) { 0xAA.toByte() }
        val responseMsg2 = ByteArray(100) { 0xBB.toByte() }
        val sessionState = ByteArray(64) { 0xCC.toByte() }
        val ownerId = "worker_test_1"
        val fencingToken = 10L
        val bootId = "test_boot_id_uuid"

        val parent = ReplayRegistryEntity(
            registryKey = registryKey,
            handshakeSessionId = null,
            senderMasterId = null,
            rawMessage1 = rawMsg1,
            state = "RESPONSE_READY",
            ownerId = ownerId,
            fencingToken = fencingToken,
            leaseUntilElapsedMs = 999999L,
            bootId = bootId,
            responseMessage2 = responseMsg2,
            encryptedSessionState = sessionState
        )
        val rowId = replayRegistryDao.insertIgnore(parent)
        assertTrue("Parent insertion failed", rowId != -1L)

        val initialParent = replayRegistryDao.getByRegistryKey(registryKey)
        assertNotNull("Parent record must exist after insertIgnore", initialParent)

        val session = HandshakeSessionEntity(
            sessionId = ByteArray(16) { 0x02 },
            peerMasterId = ByteArray(32) { 0x03 },
            channelBindingHash = ByteArray(32) { 0x04 },
            encryptedSendKey = ByteArray(32) { 0x05 },
            encryptedRecvKey = ByteArray(32) { 0x06 }
        )

        handshakeSessionDao.createSessionWithParentUpdate(
            registryKey = registryKey,
            ownerId = ownerId,
            fencingToken = fencingToken,
            session = session
        )

        val savedSession = handshakeSessionDao.getBySessionId(session.sessionId)
        assertNotNull("Child session must be saved", savedSession)
        savedSession!!
        assertArrayEquals(session.sessionId, savedSession.sessionId)
        assertArrayEquals(session.peerMasterId, savedSession.peerMasterId)
        assertArrayEquals(session.channelBindingHash, savedSession.channelBindingHash)
        assertArrayEquals(session.encryptedSendKey, savedSession.encryptedSendKey)
        assertArrayEquals(session.encryptedRecvKey, savedSession.encryptedRecvKey)
        assertEquals(session.sendNonce, savedSession.sendNonce)
        assertEquals(session.recvNonce, savedSession.recvNonce)
        assertEquals(session.status, savedSession.status)

        val updatedParent = replayRegistryDao.getByRegistryKey(registryKey)
        assertNotNull("Updated parent must exist", updatedParent)
        assertNotNull("Parent handshakeSessionId must not be null", updatedParent?.handshakeSessionId)
        assertArrayEquals(session.sessionId, updatedParent?.handshakeSessionId)

        val expectedParentState = initialParent!!.copy(handshakeSessionId = session.sessionId)
        assertParentFieldsUnchanged(expectedParentState, updatedParent)
    }

    @Test
    fun testCreateSessionWithParentUpdate_invalidFencingToken() = runBlocking {
        val registryKey = ByteArray(32) { 0x01 }
        val ownerId = "worker_test_1"
        val fencingToken = 10L

        val parent = ReplayRegistryEntity(
            registryKey = registryKey,
            handshakeSessionId = null,
            senderMasterId = null,
            rawMessage1 = ByteArray(216) { 0xAA.toByte() },
            state = "RESPONSE_READY",
            ownerId = ownerId,
            fencingToken = fencingToken,
            leaseUntilElapsedMs = 999999L,
            bootId = "test_boot_id_uuid",
            responseMessage2 = ByteArray(100) { 0xBB.toByte() },
            encryptedSessionState = ByteArray(64) { 0xCC.toByte() }
        )
        val rowId = replayRegistryDao.insertIgnore(parent)
        assertTrue("Parent insertion failed", rowId != -1L)

        val initialParent = replayRegistryDao.getByRegistryKey(registryKey)
        assertNotNull("Parent record must exist after insertIgnore", initialParent)

        val session = HandshakeSessionEntity(
            sessionId = ByteArray(16) { 0x02 },
            peerMasterId = ByteArray(32) { 0x03 },
            channelBindingHash = ByteArray(32) { 0x04 },
            encryptedSendKey = ByteArray(32) { 0x05 },
            encryptedRecvKey = ByteArray(32) { 0x06 }
        )

        try {
            handshakeSessionDao.createSessionWithParentUpdate(
                registryKey = registryKey,
                ownerId = ownerId,
                fencingToken = 999L,
                session = session
            )
            fail("Expected IllegalStateException due to fencingToken mismatch")
        } catch (e: IllegalStateException) {
            assertTrue(e.message?.contains("Failed to update parent") == true)
        }

        val savedSession = handshakeSessionDao.getBySessionId(session.sessionId)
        assertNull("Child session must not be created", savedSession)

        val parentAfter = replayRegistryDao.getByRegistryKey(registryKey)
        assertParentFieldsUnchanged(initialParent!!, parentAfter)
    }

    @Test
    fun testCreateSessionWithParentUpdate_duplicateCall() = runBlocking {
        val registryKey = ByteArray(32) { 0x01 }
        val ownerId = "worker_test_1"
        val fencingToken = 10L

        val parent = ReplayRegistryEntity(
            registryKey = registryKey,
            handshakeSessionId = null,
            senderMasterId = null,
            rawMessage1 = ByteArray(216) { 0xAA.toByte() },
            state = "RESPONSE_READY",
            ownerId = ownerId,
            fencingToken = fencingToken,
            leaseUntilElapsedMs = 999999L,
            bootId = "test_boot_id_uuid",
            responseMessage2 = ByteArray(100) { 0xBB.toByte() },
            encryptedSessionState = ByteArray(64) { 0xCC.toByte() }
        )
        val rowId = replayRegistryDao.insertIgnore(parent)
        assertTrue("Parent insertion failed", rowId != -1L)

        val initialParent = replayRegistryDao.getByRegistryKey(registryKey)
        assertNotNull("Parent record must exist after insertIgnore", initialParent)

        val session1 = HandshakeSessionEntity(
            sessionId = ByteArray(16) { 0x02 },
            peerMasterId = ByteArray(32) { 0x03 },
            channelBindingHash = ByteArray(32) { 0x04 },
            encryptedSendKey = ByteArray(32) { 0x05 },
            encryptedRecvKey = ByteArray(32) { 0x06 }
        )

        handshakeSessionDao.createSessionWithParentUpdate(
            registryKey = registryKey,
            ownerId = ownerId,
            fencingToken = fencingToken,
            session = session1
        )

        val savedSession1 = handshakeSessionDao.getBySessionId(session1.sessionId)
        assertNotNull("First session must be saved", savedSession1)

        val parentAfterSession1 = replayRegistryDao.getByRegistryKey(registryKey)
        assertNotNull(parentAfterSession1)

        val session2 = HandshakeSessionEntity(
            sessionId = ByteArray(16) { 0x22 },
            peerMasterId = ByteArray(32) { 0x33 },
            channelBindingHash = ByteArray(32) { 0x44 },
            encryptedSendKey = ByteArray(32) { 0x55 },
            encryptedRecvKey = ByteArray(32) { 0x66 }
        )

        try {
            handshakeSessionDao.createSessionWithParentUpdate(
                registryKey = registryKey,
                ownerId = ownerId,
                fencingToken = fencingToken,
                session = session2
            )
            fail("Expected IllegalStateException due to parent already linked")
        } catch (e: IllegalStateException) {
            assertTrue(e.message?.contains("Failed to update parent") == true)
        }

        val savedSession1After = handshakeSessionDao.getBySessionId(session1.sessionId)
        assertNotNull("First session must still exist after rejected duplicate call", savedSession1After)
        savedSession1After!!
        assertArrayEquals("session1.sessionId mismatch", session1.sessionId, savedSession1After.sessionId)
        assertArrayEquals("session1.peerMasterId mismatch", session1.peerMasterId, savedSession1After.peerMasterId)
        assertArrayEquals("session1.channelBindingHash mismatch", session1.channelBindingHash, savedSession1After.channelBindingHash)
        assertArrayEquals("session1.encryptedSendKey mismatch", session1.encryptedSendKey, savedSession1After.encryptedSendKey)
        assertArrayEquals("session1.encryptedRecvKey mismatch", session1.encryptedRecvKey, savedSession1After.encryptedRecvKey)
        assertEquals("session1.sendNonce mismatch", session1.sendNonce, savedSession1After.sendNonce)
        assertEquals("session1.recvNonce mismatch", session1.recvNonce, savedSession1After.recvNonce)
        assertEquals("session1.status mismatch", session1.status, savedSession1After.status)

        val savedSession2 = handshakeSessionDao.getBySessionId(session2.sessionId)
        assertNull("Second session must not be created", savedSession2)

        val parentAfterSession2 = replayRegistryDao.getByRegistryKey(registryKey)
        assertParentFieldsUnchanged(parentAfterSession1!!, parentAfterSession2)
    }

    @Test
    fun testCreateSessionWithParentUpdate_forcedInsertErrorRollback() = runBlocking {
        val registryKey = ByteArray(32) { 0x01 }
        val ownerId = "worker_test_1"
        val fencingToken = 10L

        val parent = ReplayRegistryEntity(
            registryKey = registryKey,
            handshakeSessionId = null,
            senderMasterId = null,
            rawMessage1 = ByteArray(216) { 0xAA.toByte() },
            state = "RESPONSE_READY",
            ownerId = ownerId,
            fencingToken = fencingToken,
            leaseUntilElapsedMs = 999999L,
            bootId = "test_boot_id_uuid",
            responseMessage2 = ByteArray(100) { 0xBB.toByte() },
            encryptedSessionState = ByteArray(64) { 0xCC.toByte() }
        )
        val rowId = replayRegistryDao.insertIgnore(parent)
        assertTrue("Parent insertion failed", rowId != -1L)

        val initialParent = replayRegistryDao.getByRegistryKey(registryKey)
        assertNotNull("Parent record must exist after insertIgnore", initialParent)

        db.openHelper.writableDatabase.execSQL(
            """
            CREATE TRIGGER test_fail_handshake_insert
            BEFORE INSERT ON handshake_session
            BEGIN
                SELECT RAISE(ABORT, 'Forced INSERT failure');
            END;
            """.trimIndent()
        )

        val session = HandshakeSessionEntity(
            sessionId = ByteArray(16) { 0x02 },
            peerMasterId = ByteArray(32) { 0x03 },
            channelBindingHash = ByteArray(32) { 0x04 },
            encryptedSendKey = ByteArray(32) { 0x05 },
            encryptedRecvKey = ByteArray(32) { 0x06 }
        )

        var triggerCaught = false
        try {
            handshakeSessionDao.createSessionWithParentUpdate(
                registryKey = registryKey,
                ownerId = ownerId,
                fencingToken = fencingToken,
                session = session
            )
            fail("Expected Exception due to forced trigger failure")
        } catch (e: Throwable) {
            if (e is AssertionError) {
                throw e
            }
            var current: Throwable? = e
            var foundTriggerError = false
            while (current != null) {
                if (current.message?.contains("Forced INSERT failure") == true) {
                    foundTriggerError = true
                    break
                }
                current = current.cause
            }
            assertTrue(
                "Exception or cause chain must contain 'Forced INSERT failure', but was: $e",
                foundTriggerError
            )
            triggerCaught = true
        }

        assertTrue("Trigger exception must be caught", triggerCaught)

        val parentAfter = replayRegistryDao.getByRegistryKey(registryKey)
        assertParentFieldsUnchanged(initialParent!!, parentAfter)

        val savedSession = handshakeSessionDao.getBySessionId(session.sessionId)
        assertNull("Child session must not exist after rollback", savedSession)
    }
}
