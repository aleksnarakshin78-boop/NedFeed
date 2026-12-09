package com.aleks.netfeed.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface HandshakeSessionDao {

    /**
     * Вставка дочерней записи сессии. Стратегия при конфликте — ABORT.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSession(session: HandshakeSessionEntity)

    @Query("SELECT * FROM handshake_session WHERE sessionId = :sessionId")
    suspend fun getBySessionId(sessionId: ByteArray): HandshakeSessionEntity?

    @Query("""
        UPDATE handshake_session
        SET sendNonce = :nextSequence
        WHERE sessionId = :sessionId AND status = 'ACTIVE' AND sendNonce = :expectedSequence
    """)
    suspend fun advanceSendSequenceInternal(
        sessionId: ByteArray,
        expectedSequence: Long,
        nextSequence: Long
    ): Int

    @Transaction
    suspend fun reserveNextSendSequence(
        sessionId: ByteArray,
        highestQueuedSequence: Long
    ): Long {
        val session = getBySessionId(sessionId)
            ?: error("Handshake session does not exist")
        check(session.status == HandshakeSessionState.ACTIVE.name) {
            "Cannot reserve a sequence for an inactive session"
        }
        val nextSequence = Math.addExact(
            maxOf(session.sendNonce, highestQueuedSequence),
            1L
        )
        check(advanceSendSequenceInternal(sessionId, session.sendNonce, nextSequence) == 1) {
            "Could not reserve the next outgoing sequence"
        }
        return nextSequence
    }

    @Query("""
        UPDATE handshake_session
        SET recvNonce = :sequenceNumber
        WHERE sessionId = :sessionId
          AND status = 'ACTIVE'
          AND recvNonce < :sequenceNumber
    """)
    suspend fun acceptIncomingSequence(sessionId: ByteArray, sequenceNumber: Long): Int

    @Query("SELECT * FROM handshake_session WHERE peerMasterId = :peerMasterId AND status = 'ACTIVE' LIMIT 1")
    suspend fun getActiveForPeer(peerMasterId: ByteArray): HandshakeSessionEntity?

    @Query(
        """
        SELECT * FROM handshake_session
        WHERE peerHashId = :peerHashId AND status = 'ACTIVE'
        ORDER BY generation DESC LIMIT 1
        """
    )
    suspend fun getActiveForPeerHashId(peerHashId: String): HandshakeSessionEntity?

    @Query("""
        SELECT MAX(generation) FROM handshake_session
        WHERE peerMasterId = :peerMasterId
          AND length(encryptedSendKey) > 0
          AND length(encryptedRecvKey) > 0
          AND status IN ('ACTIVE', 'REVOKED')
    """)
    suspend fun getHighestEstablishedGeneration(peerMasterId: ByteArray): Long?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReplayInternal(entity: ReplayRegistryEntity): Long

    @Query("""
        UPDATE handshake_session SET status = :toStatus, updatedAt = :updatedAt
        WHERE sessionId = :sessionId AND status = :fromStatus AND generation = :generation
    """)
    suspend fun updateStateInternal(
        sessionId: ByteArray,
        fromStatus: String,
        toStatus: String,
        generation: Long,
        updatedAt: Long
    ): Int

    @Query("""
        UPDATE handshake_session SET status = 'REVOKED', updatedAt = :updatedAt
        WHERE sessionId = :sessionId AND status = :expectedStatus AND generation = :generation
    """)
    suspend fun revokePendingInternal(
        sessionId: ByteArray,
        expectedStatus: String,
        generation: Long,
        updatedAt: Long
    ): Int

    @Query("""
        UPDATE handshake_session SET status = 'REVOKED', updatedAt = :updatedAt
        WHERE peerMasterId = :peerMasterId AND status = 'ACTIVE' AND generation < :newGeneration
    """)
    suspend fun revokeOlderActiveInternal(
        peerMasterId: ByteArray,
        newGeneration: Long,
        updatedAt: Long
    ): Int

    @Query("""
        UPDATE handshake_session
        SET status = 'ACTIVE', encryptedSendKey = :encryptedSendKey,
            encryptedRecvKey = :encryptedRecvKey, channelBindingHash = :channelBindingHash,
            updatedAt = :updatedAt
        WHERE sessionId = :sessionId AND status = 'VERIFYING' AND generation = :generation
    """)
    suspend fun activateInternal(
        sessionId: ByteArray,
        generation: Long,
        encryptedSendKey: ByteArray,
        encryptedRecvKey: ByteArray,
        channelBindingHash: ByteArray,
        updatedAt: Long
    ): Int

    @Transaction
    suspend fun createOutgoingSession(
        replay: ReplayRegistryEntity,
        session: HandshakeSessionEntity
    ): Boolean {
        require(replay.handshakeSessionId?.contentEquals(session.sessionId) == true)
        require(replay.state == "OUTGOING_INIT")
        require(session.status == HandshakeSessionState.INIT_CREATED.name)
        if (!wasReplayInserted(insertReplayInternal(replay))) return false
        insertSession(session)
        return true
    }

    @Transaction
    suspend fun acceptVerifiedInit(
        replay: ReplayRegistryEntity,
        session: HandshakeSessionEntity,
        losingLocalSessionId: ByteArray? = null,
        updatedAt: Long = System.currentTimeMillis()
    ): Boolean {
        require(replay.handshakeSessionId?.contentEquals(session.sessionId) == true)
        require(replay.state == "HANDSHAKE_ACCEPTED")
        require(session.status == HandshakeSessionState.INIT_HELD.name)
        if (!wasReplayInserted(insertReplayInternal(replay))) return false

        if (losingLocalSessionId != null) {
            val losing = getBySessionId(losingLocalSessionId)
                ?: error("Simultaneous-init candidate is missing")
            check(losing.status in setOf(
                HandshakeSessionState.INIT_CREATED.name,
                HandshakeSessionState.INIT_SENT.name,
                HandshakeSessionState.AWAITING_ACK.name,
                HandshakeSessionState.INIT_HELD.name
            ))
            HandshakeSessionPolicy.requireAllowedTransition(losing.status, HandshakeSessionState.REVOKED.name)
            check(revokePendingInternal(
                losing.sessionId,
                losing.status,
                losing.generation,
                updatedAt
            ) == 1)
        }

        insertSession(session)
        HandshakeSessionPolicy.requireAllowedTransition(
            HandshakeSessionState.INIT_HELD.name,
            HandshakeSessionState.ACK_PENDING.name
        )
        check(updateStateInternal(
            session.sessionId,
            HandshakeSessionState.INIT_HELD.name,
            HandshakeSessionState.ACK_PENDING.name,
            session.generation,
            updatedAt
        ) == 1)
        return true
    }

    @Transaction
    suspend fun recordCompetingInitForLocalWinner(
        replay: ReplayRegistryEntity,
        localSessionId: ByteArray,
        updatedAt: Long = System.currentTimeMillis()
    ): Boolean {
        require(replay.handshakeSessionId == null)
        require(replay.state == "HANDSHAKE_ACCEPTED")
        if (!wasReplayInserted(insertReplayInternal(replay))) return false
        val local = getBySessionId(localSessionId)
            ?: error("Local simultaneous-init session is missing")
        if (local.status == HandshakeSessionState.INIT_HELD.name) return true
        HandshakeSessionPolicy.requireAllowedTransition(
            local.status,
            HandshakeSessionState.INIT_HELD.name
        )
        check(updateStateInternal(
            local.sessionId,
            local.status,
            HandshakeSessionState.INIT_HELD.name,
            local.generation,
            updatedAt
        ) == 1)
        return true
    }

    @Transaction
    suspend fun markInitAwaitingAck(
        sessionId: ByteArray,
        generation: Long,
        updatedAt: Long = System.currentTimeMillis()
    ): Boolean {
        check(updateStateInternal(
            sessionId,
            HandshakeSessionState.INIT_CREATED.name,
            HandshakeSessionState.INIT_SENT.name,
            generation,
            updatedAt
        ) == 1) { "Handshake INIT is not in INIT_CREATED state" }
        HandshakeSessionPolicy.requireAllowedTransition(
            HandshakeSessionState.INIT_SENT.name,
            HandshakeSessionState.AWAITING_ACK.name
        )
        check(updateStateInternal(
            sessionId,
            HandshakeSessionState.INIT_SENT.name,
            HandshakeSessionState.AWAITING_ACK.name,
            generation,
            updatedAt
        ) == 1)
        return true
    }

    @Transaction
    suspend fun failAckSend(
        sessionId: ByteArray,
        generation: Long,
        updatedAt: Long = System.currentTimeMillis()
    ): Boolean {
        HandshakeSessionPolicy.requireAllowedTransition(
            HandshakeSessionState.ACK_PENDING.name,
            HandshakeSessionState.FAILED.name
        )
        return updateStateInternal(
            sessionId,
            HandshakeSessionState.ACK_PENDING.name,
            HandshakeSessionState.FAILED.name,
            generation,
            updatedAt
        ) == 1
    }

    @Transaction
    suspend fun activateFromVerifiedAck(
        replay: ReplayRegistryEntity,
        sessionId: ByteArray,
        expectedStatus: String,
        encryptedSendKey: ByteArray,
        encryptedRecvKey: ByteArray,
        channelBindingHash: ByteArray,
        updatedAt: Long = System.currentTimeMillis()
    ): Boolean {
        require(replay.handshakeSessionId == null)
        require(replay.state == "HANDSHAKE_ACCEPTED")
        require(encryptedSendKey.isNotEmpty() && encryptedRecvKey.isNotEmpty())
        if (!wasReplayInserted(insertReplayInternal(replay))) return false
        return activateVerifiedSessionInternal(
            sessionId, expectedStatus, encryptedSendKey, encryptedRecvKey, channelBindingHash, updatedAt
        )
    }

    @Transaction
    suspend fun activateAfterAckSent(
        sessionId: ByteArray,
        expectedStatus: String,
        encryptedSendKey: ByteArray,
        encryptedRecvKey: ByteArray,
        channelBindingHash: ByteArray,
        updatedAt: Long = System.currentTimeMillis()
    ): Boolean {
        require(encryptedSendKey.isNotEmpty() && encryptedRecvKey.isNotEmpty())
        return activateVerifiedSessionInternal(
            sessionId, expectedStatus, encryptedSendKey, encryptedRecvKey, channelBindingHash, updatedAt
        )
    }

    private suspend fun activateVerifiedSessionInternal(
        sessionId: ByteArray,
        expectedStatus: String,
        encryptedSendKey: ByteArray,
        encryptedRecvKey: ByteArray,
        channelBindingHash: ByteArray,
        updatedAt: Long
    ): Boolean {
        val current = getBySessionId(sessionId) ?: return false
        check(current.status == expectedStatus)
        HandshakeSessionPolicy.requireAllowedTransition(current.status, HandshakeSessionState.VERIFYING.name)
        val active = getActiveForPeer(current.peerMasterId)
        val highestGeneration = getHighestEstablishedGeneration(current.peerMasterId) ?: 0L
        val candidateForPolicy = current.copy(
            status = HandshakeSessionState.VERIFYING.name,
            encryptedSendKey = encryptedSendKey,
            encryptedRecvKey = encryptedRecvKey,
            channelBindingHash = channelBindingHash
        )
        HandshakeSessionPolicy.requireActivationAllowed(candidateForPolicy, active, highestGeneration)

        check(updateStateInternal(
            current.sessionId,
            current.status,
            HandshakeSessionState.VERIFYING.name,
            current.generation,
            updatedAt
        ) == 1)
        if (active != null) {
            check(revokeOlderActiveInternal(current.peerMasterId, current.generation, updatedAt) >= 1)
        }
        check(activateInternal(
            current.sessionId,
            current.generation,
            encryptedSendKey,
            encryptedRecvKey,
            channelBindingHash,
            updatedAt
        ) == 1)
        return true
    }

    /**
     * Низкоуровневый SQL UPDATE для привязки handshakeSessionId в родительской таблице replay_registry.
     *
     * Обязательные условия в WHERE:
     * - registryKey = :registryKey
     * - state = 'RESPONSE_READY'
     * - ownerId = :ownerId
     * - fencingToken = :fencingToken
     * - responseMessage2 IS NOT NULL
     * - encryptedSessionState IS NOT NULL
     * - handshakeSessionId IS NULL
     *
     * @return 1 — обновление родительской записи прошло успешно; 0 — условия не совпали.
     */
    @Query("""
        UPDATE replay_registry 
        SET handshakeSessionId = :sessionId,
            updatedAt = :updatedAt
        WHERE registryKey = :registryKey 
          AND state = 'RESPONSE_READY'
          AND ownerId = :ownerId
          AND fencingToken = :fencingToken
          AND responseMessage2 IS NOT NULL
          AND encryptedSessionState IS NOT NULL
          AND handshakeSessionId IS NULL
    """)
    suspend fun updateParentHandshakeSessionIdInternal(
        registryKey: ByteArray,
        sessionId: ByteArray,
        ownerId: String,
        fencingToken: Long,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    /**
     * Атомарное создание HandshakeSessionEntity с привязкой к родительской записи replay_registry.
     *
     * Выполняется в единой транзакции @Transaction. Эта legacy-связка не может создать ACTIVE-сессию;
     * активация выполняется только через транзакционную проверку подтвержденного handshake.
     *
     * При любой ошибке (не совпали условия UPDATE или сбой вставки INSERT) вся транзакция откатывается.
     */
    @Transaction
    suspend fun createSessionWithParentUpdate(
        registryKey: ByteArray,
        ownerId: String,
        fencingToken: Long,
        session: HandshakeSessionEntity,
        updatedAt: Long = System.currentTimeMillis()
    ) {
        require(session.status != HandshakeSessionState.ACTIVE.name) {
            "Legacy session creation cannot activate a handshake"
        }
        require(session.sessionId.isNotEmpty()) { "session.sessionId must not be empty" }
        require(session.peerMasterId.isNotEmpty()) { "session.peerMasterId must not be empty" }
        require(session.channelBindingHash.isNotEmpty()) { "session.channelBindingHash must not be empty" }
        require(session.encryptedSendKey.isNotEmpty()) { "session.encryptedSendKey must not be empty" }
        require(session.encryptedRecvKey.isNotEmpty()) { "session.encryptedRecvKey must not be empty" }

        val updatedRows = updateParentHandshakeSessionIdInternal(
            registryKey = registryKey,
            sessionId = session.sessionId,
            ownerId = ownerId,
            fencingToken = fencingToken,
            updatedAt = updatedAt
        )

        check(updatedRows == 1) {
            "Failed to update parent replay_registry record: updated $updatedRows rows (expected 1)"
        }

        insertSession(session)
    }
}
