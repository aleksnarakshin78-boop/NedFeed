package com.aleks.netfeed.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

internal fun wasReplayInserted(rowId: Long): Boolean = rowId != -1L

@Dao
interface ReplayRegistryDao {

    /**
     * Низкоуровневая вставка записи с фоллбэком IGNORE.
     *
     * @return 1L (или rowID) при вставке, либо -1L если первичный ключ registryKey уже существует.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: ReplayRegistryEntity): Long

    /**
     * Получение записи из реестра повторов по побайтовому первичному ключу registryKey.
     */
    @Query("SELECT * FROM replay_registry WHERE registryKey = :registryKey")
    suspend fun getByRegistryKey(registryKey: ByteArray): ReplayRegistryEntity?

    /**
     * Атомарный SQL UPDATE для захвата аренды обработки (Durable Lease) в состоянии PROCESSING.
     *
     * Условия захвата:
     * 1. сырые байты rawMessage1 присутствуют (rawMessage1 IS NOT NULL); И
     * 2. (Запись находится в состоянии NEW; ИЛИ
     *    Запись находится в PROCESSING, но время аренды leaseUntilElapsedMs истекло; ИЛИ
     *    Запись находится в PROCESSING, но сохранённый bootId отличается от текущего bootId; ИЛИ
     *    Запись находится в PROCESSING, но сохранённый bootId равен NULL).
     *
     * @param bootId Обязательный не-null идентификатор загрузки текущей ОС.
     * @return Количество изменённых строк (1 — успешный захват, 0 — отказ в аренде).
     */
    @Query("""
        UPDATE replay_registry 
        SET state = 'PROCESSING',
            ownerId = :ownerId,
            bootId = :bootId,
            leaseUntilElapsedMs = :newLeaseUntilElapsedMs,
            fencingToken = fencingToken + 1,
            updatedAt = :updatedAt
        WHERE registryKey = :registryKey 
          AND rawMessage1 IS NOT NULL
          AND (
              state = 'NEW' 
              OR (state = 'PROCESSING' AND :currentElapsedRealtime >= leaseUntilElapsedMs)
              OR (state = 'PROCESSING' AND bootId IS NOT NULL AND bootId != :bootId)
              OR (state = 'PROCESSING' AND bootId IS NULL)
          )
    """)
    suspend fun tryAcquireProcessingLease(
        registryKey: ByteArray,
        ownerId: String,
        bootId: String,
        currentElapsedRealtime: Long,
        newLeaseUntilElapsedMs: Long,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    /**
     * Транзакционная безопасная регистрация первого входящего пакета Сообщения 1.
     *
     * Проверяет непустоту rawMessage1 и состояние NEW, выполняет вставку через IGNORE
     * и проверяет побайтовое совпадение исходных байт пакета при конфликтах ключей.
     */
    @Transaction
    suspend fun registerNewMessage1(entity: ReplayRegistryEntity): ReplayRegistryEntity {
        require(entity.state == "NEW") { "Registration state must be NEW" }
        val newBytes = requireNotNull(entity.rawMessage1) { "Registration rawMessage1 must not be null" }

        insertIgnore(entity)

        val existing = getByRegistryKey(entity.registryKey)
            ?: error("Failed to read entity from database after insert")

        val storedBytes = existing.rawMessage1
            ?: error("Stored rawMessage1 is null for registryKey")

        if (!storedBytes.contentEquals(newBytes)) {
            throw IllegalArgumentException("RegistryKey collision with differing rawMessage1 payload")
        }

        return existing
    }

    /**
     * Низкоуровневый атомарный SQL UPDATE для перевода записи из PROCESSING в RESPONSE_READY.
     *
     * Обязательные условия в WHERE:
     * - совпадает registryKey
     * - state = 'PROCESSING'
     * - совпадает ownerId
     * - совпадает fencingToken
     * - rawMessage1 IS NOT NULL
     * - responseMessage2 IS NULL
     * - encryptedSessionState IS NULL
     *
     * @return 1 — фиксация успешна; 0 — отказ (lease потерян, fencingToken устарел или коммит уже сделан).
     */
    @Query("""
        UPDATE replay_registry 
        SET state = 'RESPONSE_READY',
            responseMessage2 = :responseMessage2,
            encryptedSessionState = :encryptedSessionState,
            updatedAt = :updatedAt
        WHERE registryKey = :registryKey 
          AND state = 'PROCESSING'
          AND ownerId = :ownerId
          AND fencingToken = :fencingToken
          AND rawMessage1 IS NOT NULL
          AND responseMessage2 IS NULL
          AND encryptedSessionState IS NULL
    """)
    suspend fun commitResponseReadyInternal(
        registryKey: ByteArray,
        ownerId: String,
        fencingToken: Long,
        responseMessage2: ByteArray,
        encryptedSessionState: ByteArray,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    /**
     * Безопасная атомарная фиксация вычисленного Сообщения 2 и состояния сессии.
     *
     * Проверяет непустоту массивов responseMessage2 и encryptedSessionState перед вызовом SQL UPDATE.
     */
    @Transaction
    suspend fun commitResponseReady(
        registryKey: ByteArray,
        ownerId: String,
        fencingToken: Long,
        responseMessage2: ByteArray,
        encryptedSessionState: ByteArray,
        updatedAt: Long = System.currentTimeMillis()
    ): Int {
        require(responseMessage2.isNotEmpty()) { "responseMessage2 must not be empty" }
        require(encryptedSessionState.isNotEmpty()) { "encryptedSessionState must not be empty" }
        return commitResponseReadyInternal(
            registryKey = registryKey,
            ownerId = ownerId,
            fencingToken = fencingToken,
            responseMessage2 = responseMessage2,
            encryptedSessionState = encryptedSessionState,
            updatedAt = updatedAt
        )
    }
}
