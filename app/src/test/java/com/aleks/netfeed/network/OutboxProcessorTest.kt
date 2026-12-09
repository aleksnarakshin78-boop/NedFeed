package com.aleks.netfeed.network

import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.db.HandshakeSessionDao
import com.aleks.netfeed.db.HandshakeSessionEntity
import com.aleks.netfeed.db.OutboxDao
import com.aleks.netfeed.db.OutboxEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OutboxProcessorTest {

    @Test
    fun outboxProcessorSerializesParallelCalls() = runBlocking {
        val outboxDao = FakeOutboxDao()
        val sessionDao = FakeHandshakeSessionDao()
        val session = HandshakeSessionEntity(
            sessionId = byteArrayOf(1, 2, 3),
            peerMasterId = byteArrayOf(9, 8, 7),
            peerHashId = "#PEER_HASH",
            channelBindingHash = byteArrayOf(4, 5, 6),
            encryptedSendKey = byteArrayOf(7),
            encryptedRecvKey = byteArrayOf(8),
            status = "ACTIVE"
        )
        sessionDao.insertSession(session)
        outboxDao.enqueueMessage(
            OutboxEntity(
                messageId = "parallel_msg",
                sessionId = byteArrayOf(1, 2, 3),
                sequenceNumber = 1L,
                ciphertextBlob = byteArrayOf(1, 2, 3),
                status = "PENDING_SEND"
            )
        )

        var postCount = 0
        val first = async {
            OutboxProcessor.processPendingOutbox(
                outboxDao = outboxDao,
                sessionDao = sessionDao,
                resolveRecipientTopic = { "peer_topic" },
                postMessage = { _, _ ->
                    postCount++
                    true
                }
            )
        }
        val second = async {
            OutboxProcessor.processPendingOutbox(
                outboxDao = outboxDao,
                sessionDao = sessionDao,
                resolveRecipientTopic = { "peer_topic" },
                postMessage = { _, _ ->
                    postCount++
                    true
                }
            )
        }

        val totals = first.await() + second.await()
        assertEquals(1, totals)
        assertEquals(1, postCount)
        assertEquals("SENT", outboxDao.items["parallel_msg"]?.status)
    }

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
            peerMasterId = byteArrayOf(9, 8, 7),
            peerHashId = "#PEER_HASH",
            channelBindingHash = byteArrayOf(4, 5, 6),
            encryptedSendKey = byteArrayOf(7),
            encryptedRecvKey = byteArrayOf(8),
            status = "ACTIVE"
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
            resolveRecipientTopic = { session ->
                assertEquals("#PEER_HASH", session.peerHashId)
                "peer_topic"
            },
            postMessage = { topic, payload ->
                assertEquals("peer_topic", topic)
                assertTrue(EphemeralCryptoManager.steganographyDecode(payload)
                    .contentEquals(item.ciphertextBlob))
                assertFalse(payload.contains("seq="))
                true
            }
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
            peerMasterId = byteArrayOf(9, 8, 7),
            peerHashId = "#PEER_HASH",
            channelBindingHash = byteArrayOf(4, 5, 6),
            encryptedSendKey = byteArrayOf(7),
            encryptedRecvKey = byteArrayOf(8),
            status = "ACTIVE"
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
            resolveRecipientTopic = { "peer_topic" },
            postMessage = { _, _ -> false }
        )

        assertEquals(0, processed)
        assertEquals("PENDING_SEND", outboxDao.items["msg_2"]?.status)
    }

    @Test
    fun outboxProcessorRepeatsIdempotentSequenceAndRecoversStuckSending() = runBlocking {
        OutboxProcessor.resetStartupSendingRecoveryForTests()
        val outboxDao = FakeOutboxDao()
        val sessionDao = FakeHandshakeSessionDao()
        val session = HandshakeSessionEntity(
            sessionId = byteArrayOf(1, 2, 3),
            peerMasterId = byteArrayOf(9, 8, 7),
            peerHashId = "#PEER_HASH",
            channelBindingHash = byteArrayOf(4, 5, 6),
            encryptedSendKey = byteArrayOf(7),
            encryptedRecvKey = byteArrayOf(8),
            status = "ACTIVE"
        )
        sessionDao.insertSession(session)

        val item = OutboxEntity(
            messageId = "msg_retry",
            sessionId = byteArrayOf(1, 2, 3),
            sequenceNumber = 7L,
            ciphertextBlob = byteArrayOf(77),
            status = "SENDING",
            claimedAt = System.currentTimeMillis()
        )
        outboxDao.enqueueMessage(item)

        var attempts = 0
        val processed = OutboxProcessor.processPendingOutbox(
            outboxDao = outboxDao,
            sessionDao = sessionDao,
            resolveRecipientTopic = { "peer_topic" },
            postMessage = { _, payload ->
                attempts++
                assertTrue(TransportMessagePacket.unwrap("peer_topic", "peer_topic: $payload") != null)
                attempts > 1
            }
        )

        assertEquals(0, processed)
        assertEquals("PENDING_SEND", outboxDao.items["msg_retry"]?.status)

        val retried = OutboxProcessor.processPendingOutbox(
            outboxDao = outboxDao,
            sessionDao = sessionDao,
            resolveRecipientTopic = { "peer_topic" },
            postMessage = { _, payload ->
                assertTrue(TransportMessagePacket.unwrap("peer_topic", "peer_topic: $payload") != null)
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
            resolveRecipientTopic = { "peer_topic" },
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
            peerMasterId = byteArrayOf(9, 8, 7),
            peerHashId = "#PEER_HASH",
            channelBindingHash = byteArrayOf(4, 5, 6),
            encryptedSendKey = byteArrayOf(7),
            encryptedRecvKey = byteArrayOf(8),
            status = "ACTIVE"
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
                resolveRecipientTopic = { "peer_topic" },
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

        override suspend fun resetStuckSendingMessages(staleBefore: Long): Int {
            var count = 0
            items.values.forEach {
                if (it.status == "SENDING" &&
                    (it.claimedAt == 0L || it.claimedAt < staleBefore)
                ) {
                    items[it.messageId] = it.copy(status = "PENDING_SEND", claimedAt = 0)
                    statusHistory.getOrPut(it.messageId) { mutableListOf() }.add("PENDING_SEND")
                    count++
                }
            }
            return count
        }

        override suspend fun resetSendingMessagesAtProcessStart(): Int {
            var count = 0
            items.values.forEach {
                if (it.status == "SENDING" && it.claimedAt > 0L) {
                    items[it.messageId] = it.copy(status = "PENDING_SEND", claimedAt = 0)
                    statusHistory.getOrPut(it.messageId) { mutableListOf() }.add("PENDING_SEND")
                    count++
                }
            }
            return count
        }

        override suspend fun claimMessageForSending(messageId: String, claimedAt: Long): Int {
            val item = items[messageId] ?: return 0
            if (item.status != "PENDING_SEND") return 0
            items[messageId] = item.copy(status = "SENDING", claimedAt = claimedAt)
            statusHistory.getOrPut(messageId) { mutableListOf() }.add("SENDING")
            return 1
        }

        override suspend fun enqueueMessage(entity: OutboxEntity) {
            items[entity.messageId] = entity
        }

        override suspend fun updateStatus(messageId: String, status: String) {
            items[messageId]?.let {
                val claimedAt = if (status == "SENDING") it.claimedAt else 0L
                items[messageId] = it.copy(status = status, claimedAt = claimedAt)
                statusHistory.getOrPut(messageId) { mutableListOf() }.add(status)
            }
        }

        override suspend fun getOutboxForSession(sessionId: ByteArray): List<OutboxEntity> =
            items.values.filter { it.sessionId.contentEquals(sessionId) }.sortedBy { it.sequenceNumber }

        override suspend fun getOutboxPage(
            sessionId: ByteArray,
            limit: Int,
            offset: Int
        ): List<OutboxEntity> =
            items.values
                .filter { it.sessionId.contentEquals(sessionId) }
                .sortedByDescending { it.sequenceNumber }
                .drop(offset)
                .take(limit)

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

        override suspend fun advanceSendSequenceInternal(
            sessionId: ByteArray,
            expectedSequence: Long,
            nextSequence: Long
        ): Int {
            val index = sessions.indexOfFirst { it.sessionId.contentEquals(sessionId) }
            if (index < 0 || sessions[index].sendNonce != expectedSequence ||
                sessions[index].status != "ACTIVE"
            ) return 0
            sessions[index] = sessions[index].copy(sendNonce = nextSequence)
            return 1
        }

        override suspend fun acceptIncomingSequence(sessionId: ByteArray, sequenceNumber: Long): Int {
            val index = sessions.indexOfFirst { it.sessionId.contentEquals(sessionId) }
            if (index < 0 || sessions[index].recvNonce >= sequenceNumber ||
                sessions[index].status != "ACTIVE"
            ) return 0
            sessions[index] = sessions[index].copy(recvNonce = sequenceNumber)
            return 1
        }

        override suspend fun getActiveForPeer(peerMasterId: ByteArray): HandshakeSessionEntity? {
            return sessions.find { it.peerMasterId.contentEquals(peerMasterId) && it.status == "ACTIVE" }
        }

        override suspend fun getActiveForPeerHashId(peerHashId: String): HandshakeSessionEntity? {
            return sessions.find { it.peerHashId == peerHashId && it.status == "ACTIVE" }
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

