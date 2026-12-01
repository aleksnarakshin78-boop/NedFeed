package com.aleks.netfeed.network

import com.aleks.netfeed.db.HandshakeSessionDao
import com.aleks.netfeed.db.HandshakeSessionEntity
import com.aleks.netfeed.db.OutboxDao
import com.aleks.netfeed.db.OutboxEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OutboxProcessorTest {

    @Test
    fun outboxEntityDataMapping() {
        val outboxItem = OutboxEntity(
            messageId = "msg_1001",
            sessionId = byteArrayOf(1, 2, 3),
            sequenceNumber = 1L,
            ciphertextBlob = byteArrayOf(10, 20, 30),
            status = "PENDING_SEND"
        )

        assertEquals("msg_1001", outboxItem.messageId)
        assertEquals(1L, outboxItem.sequenceNumber)
        assertEquals("PENDING_SEND", outboxItem.status)
        assertTrue(outboxItem.ciphertextBlob.contentEquals(byteArrayOf(10, 20, 30)))
    }

    @Test
    fun outboxProcessorProcessesPendingMessagesToSent() = runBlocking {
        val outboxDao = FakeOutboxDao()
        val sessionDao = FakeHandshakeSessionDao()

        val session = HandshakeSessionEntity(
            sessionId = byteArrayOf(1, 2, 3),
            peerMasterId = "PEER_HASH".toByteArray(Charsets.UTF_8),
            channelBindingHash = byteArrayOf(4, 5, 6),
            encryptedSendKey = byteArrayOf(7),
            encryptedRecvKey = byteArrayOf(8)
        )
        sessionDao.insertSession(session)

        val item = OutboxEntity(
            messageId = "msg_1",
            sessionId = byteArrayOf(1, 2, 3),
            sequenceNumber = 1L,
            ciphertextBlob = byteArrayOf(65, 66, 67),
            status = "PENDING_SEND"
        )
        outboxDao.enqueueMessage(item)

        val processed = OutboxProcessor.processPendingOutbox(
            outboxDao = outboxDao,
            sessionDao = sessionDao,
            postMessage = { _, _ -> true }
        )

        assertEquals(1, processed)
        assertEquals("SENT", outboxDao.items["msg_1"]?.status)
    }

    @Test
    fun outboxProcessorRetriesPendingOnNetworkFailure() = runBlocking {
        val outboxDao = FakeOutboxDao()
        val sessionDao = FakeHandshakeSessionDao()

        val session = HandshakeSessionEntity(
            sessionId = byteArrayOf(1, 2, 3),
            peerMasterId = "PEER_HASH".toByteArray(Charsets.UTF_8),
            channelBindingHash = byteArrayOf(4, 5, 6),
            encryptedSendKey = byteArrayOf(7),
            encryptedRecvKey = byteArrayOf(8)
        )
        sessionDao.insertSession(session)

        val item = OutboxEntity(
            messageId = "msg_2",
            sessionId = byteArrayOf(1, 2, 3),
            sequenceNumber = 2L,
            ciphertextBlob = byteArrayOf(68, 69),
            status = "PENDING_SEND"
        )
        outboxDao.enqueueMessage(item)

        val processed = OutboxProcessor.processPendingOutbox(
            outboxDao = outboxDao,
            sessionDao = sessionDao,
            postMessage = { _, _ -> false }
        )

        assertEquals(0, processed)
        assertEquals("PENDING_SEND", outboxDao.items["msg_2"]?.status)
    }

    @Test
    fun outboxProcessorRepeatsIdempotentSequenceAndRecoversStuckSending() = runBlocking {
        val outboxDao = FakeOutboxDao()
        val sessionDao = FakeHandshakeSessionDao()
        val session = HandshakeSessionEntity(
            sessionId = byteArrayOf(1, 2, 3),
            peerMasterId = "PEER_HASH".toByteArray(Charsets.UTF_8),
            channelBindingHash = byteArrayOf(4, 5, 6),
            encryptedSendKey = byteArrayOf(7),
            encryptedRecvKey = byteArrayOf(8)
        )
        sessionDao.insertSession(session)

        val item = OutboxEntity(
            messageId = "msg_retry",
            sessionId = byteArrayOf(1, 2, 3),
            sequenceNumber = 7L,
            ciphertextBlob = byteArrayOf(77),
            status = "SENDING"
        )
        outboxDao.enqueueMessage(item)

        var attempts = 0
        val processed = OutboxProcessor.processPendingOutbox(
            outboxDao = outboxDao,
            sessionDao = sessionDao,
            postMessage = { _, payload ->
                attempts++
                assertTrue(payload.contains("seq=7"))
                attempts > 1
            }
        )

        assertEquals(0, processed)
        assertEquals("PENDING_SEND", outboxDao.items["msg_retry"]?.status)

        val retried = OutboxProcessor.processPendingOutbox(
            outboxDao = outboxDao,
            sessionDao = sessionDao,
            postMessage = { _, payload ->
                assertTrue(payload.contains("seq=7"))
                true
            }
        )
        assertEquals(1, retried)
        assertEquals("SENT", outboxDao.items["msg_retry"]?.status)
        assertEquals(
            listOf("PENDING_SEND", "SENDING", "PENDING_SEND", "SENDING", "SENT"),
            outboxDao.statusHistory["msg_retry"]
        )
    }

    @Test
    fun outboxProcessorMarksFailedWhenSessionMissing() = runBlocking {
        val outboxDao = FakeOutboxDao()
        val sessionDao = FakeHandshakeSessionDao()

        val item = OutboxEntity(
            messageId = "msg_3",
            sessionId = byteArrayOf(9, 9, 9),
            sequenceNumber = 3L,
            ciphertextBlob = byteArrayOf(70),
            status = "PENDING_SEND"
        )
        outboxDao.enqueueMessage(item)

        val processed = OutboxProcessor.processPendingOutbox(
            outboxDao = outboxDao,
            sessionDao = sessionDao,
            postMessage = { _, _ -> true }
        )

        assertEquals(0, processed)
        assertEquals("FAILED", outboxDao.items["msg_3"]?.status)
    }

    @Test
    fun outboxProcessorPropagatesCancellationException() = runBlocking {
        val outboxDao = FakeOutboxDao()
        val sessionDao = FakeHandshakeSessionDao()

        val session = HandshakeSessionEntity(
            sessionId = byteArrayOf(1, 2, 3),
            peerMasterId = "PEER_HASH".toByteArray(Charsets.UTF_8),
            channelBindingHash = byteArrayOf(4, 5, 6),
            encryptedSendKey = byteArrayOf(7),
            encryptedRecvKey = byteArrayOf(8)
        )
        sessionDao.insertSession(session)

        val item = OutboxEntity(
            messageId = "msg_4",
            sessionId = byteArrayOf(1, 2, 3),
            sequenceNumber = 4L,
            ciphertextBlob = byteArrayOf(71),
            status = "PENDING_SEND"
        )
        outboxDao.enqueueMessage(item)

        try {
            OutboxProcessor.processPendingOutbox(
                outboxDao = outboxDao,
                sessionDao = sessionDao,
                postMessage = { _, _ -> throw CancellationException("Cancelled test") }
            )
            fail("Should have thrown CancellationException")
        } catch (e: CancellationException) {
            assertEquals("Cancelled test", e.message)
        }
    }

    private class FakeOutboxDao : OutboxDao {
        val items = mutableMapOf<String, OutboxEntity>()
        val statusHistory = mutableMapOf<String, MutableList<String>>()

        override suspend fun getPendingOutboxMessages(): List<OutboxEntity> {
            return items.values.filter { it.status == "PENDING_SEND" }.sortedBy { it.createdAt }
        }

        override suspend fun resetStuckSendingMessages(): Int {
            var count = 0
            items.values.forEach {
                if (it.status == "SENDING") {
                    items[it.messageId] = it.copy(status = "PENDING_SEND")
                    statusHistory.getOrPut(it.messageId) { mutableListOf() }.add("PENDING_SEND")
                    count++
                }
            }
            return count
        }

        override suspend fun enqueueMessage(entity: OutboxEntity) {
            items[entity.messageId] = entity
        }

        override suspend fun updateStatus(messageId: String, status: String) {
            items[messageId]?.let {
                items[messageId] = it.copy(status = status)
                statusHistory.getOrPut(messageId) { mutableListOf() }.add(status)
            }
        }

        override suspend fun getOutboxForSession(sessionId: ByteArray): List<OutboxEntity> =
            items.values.filter { it.sessionId.contentEquals(sessionId) }.sortedBy { it.sequenceNumber }

        override suspend fun getHighestSequenceNumber(sessionId: ByteArray): Long =
            items.values
                .filter { it.sessionId.contentEquals(sessionId) }
                .maxOfOrNull { it.sequenceNumber } ?: 0L

        override suspend fun deleteMessage(messageId: String) {
            items.remove(messageId)
        }
    }

    private class FakeHandshakeSessionDao : HandshakeSessionDao {
        private val sessions = mutableListOf<HandshakeSessionEntity>()

        override suspend fun insertSession(session: HandshakeSessionEntity) {
            sessions.add(session)
        }

        override suspend fun getBySessionId(sessionId: ByteArray): HandshakeSessionEntity? {
            return sessions.find { it.sessionId.contentEquals(sessionId) }
        }

        override suspend fun getActiveForPeer(peerMasterId: ByteArray): HandshakeSessionEntity? {
            return sessions.find { it.peerMasterId.contentEquals(peerMasterId) && it.status == "ACTIVE" }
        }

        override suspend fun getHighestEstablishedGeneration(peerMasterId: ByteArray): Long? = null
        override suspend fun insertReplayInternal(entity: com.aleks.netfeed.db.ReplayRegistryEntity): Long = 1L
        override suspend fun updateStateInternal(sessionId: ByteArray, fromStatus: String, toStatus: String, generation: Long, updatedAt: Long): Int = 1
        override suspend fun revokePendingInternal(sessionId: ByteArray, expectedStatus: String, generation: Long, updatedAt: Long): Int = 1
        override suspend fun revokeOlderActiveInternal(peerMasterId: ByteArray, newGeneration: Long, updatedAt: Long): Int = 1
        override suspend fun activateInternal(sessionId: ByteArray, generation: Long, encryptedSendKey: ByteArray, encryptedRecvKey: ByteArray, channelBindingHash: ByteArray, updatedAt: Long): Int = 1
        override suspend fun updateParentHandshakeSessionIdInternal(registryKey: ByteArray, sessionId: ByteArray, ownerId: String, fencingToken: Long, updatedAt: Long): Int = 1
    }
}

