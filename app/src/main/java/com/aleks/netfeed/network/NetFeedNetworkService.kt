package com.aleks.netfeed.network

import android.util.Log
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.db.TransportEventDedupDao
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

data class TransportEvent(
    val topic: String,
    val eventId: String,
    val payload: String
)

internal class TransportEventDeduplicator(
    private val maxMemoryEntries: Int = 2048,
    private val ttlMs: Long = 7L * 24 * 60 * 60 * 1000,
    private val cleanupIntervalMs: Long = 60_000L,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    private val lock = Any()
    private val recent = LinkedHashMap<String, Long>(16, 0.75f, true)
    private var lastCleanupAt: Long? = null

    init {
        require(maxMemoryEntries > 0)
        require(ttlMs > 0)
        require(cleanupIntervalMs > 0)
    }

    fun eventKey(topic: String, eventId: String, payload: String): String {
        val topicBytes = topic.trim().removePrefix("#").lowercase().toByteArray(Charsets.UTF_8)
        val (kind, identityBytes) = if (eventId.isNotBlank()) {
            "id" to eventId.trim().toByteArray(Charsets.UTF_8)
        } else {
            "payload" to MessageDigest.getInstance("SHA-256")
                .digest(payload.toByteArray(Charsets.UTF_8))
        }
        val fields = listOf(
            "NedFeed/TransportEventDedup/v1".toByteArray(Charsets.UTF_8),
            topicBytes,
            kind.toByteArray(Charsets.UTF_8),
            identityBytes
        )
        val digest = MessageDigest.getInstance("SHA-256")
        fields.forEach { field ->
            digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(field.size).array())
            digest.update(field)
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    suspend fun shouldProcess(
        topic: String,
        eventId: String,
        payload: String,
        recordPersistently: suspend (eventKey: String, seenAt: Long, cleanupBefore: Long?) -> Boolean
    ): Boolean {
        val now = nowMs()
        val key = eventKey(topic, eventId, payload)
        synchronized(lock) {
            val cachedAt = recent[key]
            if (cachedAt != null && now - cachedAt < ttlMs) return false
            if (cachedAt != null) recent.remove(key)
        }

        val cleanupBefore = synchronized(lock) {
            val previousCleanup = lastCleanupAt
            if (previousCleanup == null || now - previousCleanup >= cleanupIntervalMs) {
                lastCleanupAt = now
                now - ttlMs
            } else {
                null
            }
        }
        val inserted = recordPersistently(key, now, cleanupBefore)
        synchronized(lock) {
            recent[key] = now
            while (recent.size > maxMemoryEntries) {
                val oldestKey = recent.entries.iterator().next().key
                recent.remove(oldestKey)
            }
        }
        return inserted
    }

    fun clearMemory() {
        synchronized(lock) {
            recent.clear()
        }
    }
}

/**
 * NetFeedNetworkService
 * 
 * Модернизированный сервис анонимных P2P стелс-каналов на базе ntfy.sh для мессенджера NetFeed.
 * Поддерживает постоянное потоковое соединение с таймаутом чтения 75 секунд (для детекции тихого обрыва TCP сокета)
 * и автоматическим переподключением при сворачивании и разблокировке.
 */
object NetFeedNetworkService {

    private const val LOG_TAG = "NETFEED_MSG"
    private const val GATEWAY_URL = "https://ntfy.sh"

    // Локальный кэш стелс-канала для мгновенного обмена сообщениями при отсутствии связи
    private val deadDropCache = ConcurrentHashMap<String, String>()

    private val transportEventDeduplicator = TransportEventDeduplicator()

    @Volatile
    private var transportEventDedupDao: TransportEventDedupDao? = null

    // Потокобезопасная очередь исходящих реальных сообщений
    private val outgoingQueue = ConcurrentLinkedQueue<Pair<String, String>>()

    private val _floodPulseFlow = MutableStateFlow(0L)
    val floodPulseFlow: StateFlow<Long> = _floodPulseFlow.asStateFlow()

    private val _isFloodRunning = MutableStateFlow(false)
    val isFloodRunning: StateFlow<Boolean> = _isFloodRunning.asStateFlow()

    @Volatile
    private var floodJob: Job? = null

    private suspend fun fetchAttachmentText(urlStr: String): String = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val url = URL(urlStr)
            connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            if (connection.responseCode in 200..299) {
                connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else ""
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ""
        } finally {
            connection?.disconnect()
        }
    }

    fun configureTransportEventDeduplication(dao: TransportEventDedupDao) {
        transportEventDedupDao = dao
    }

    private suspend fun shouldProcessTransportEvent(topic: String, eventId: String, payload: String): Boolean {
        val dao = checkNotNull(transportEventDedupDao) {
            "Transport event deduplication DAO has not been configured"
        }
        return transportEventDeduplicator.shouldProcess(topic, eventId, payload) { key, seenAt, cleanupBefore ->
            dao.recordIfNew(key, seenAt, cleanupBefore)
        }
    }

    /**
     * Полная зачистка сетевого кэша и реестра ID в RAM (вызывается при панике)
     */
    fun clearNetworkCache() {
        deadDropCache.clear()
        transportEventDeduplicator.clearMemory()
        outgoingQueue.clear()
    }

    /**
     * Добавление сообщения в очередь отправки для флуд-воркера
     */
    fun enqueueStegoMessage(targetTag: String, payload: String) {
        outgoingQueue.add(Pair(targetTag, payload))
    }

    /**
     * Быстрая проверка сетевого соединения со шлюзом ntfy.sh
     */
    suspend fun checkServerConnection(): Boolean = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val url = URL(GATEWAY_URL)
            connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 3000
            connection.readTimeout = 3000
            val code = connection.responseCode
            code in 200..299
        } catch (e: Exception) {
            false
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Подписка транспорта ntfy на динамический список активных топиков через потоковое соединение
     */
    fun subscribeToActiveTopics(
        scope: CoroutineScope,
        topicsFlow: Flow<List<String>>,
        onIncomingMessages: suspend (topic: String, messagesText: String) -> Unit
    ): Job {
        return scope.launch(Dispatchers.IO) {
            topicsFlow.collectLatest { topics ->
                Log.d(LOG_TAG, "<-- [ПОДПИСКА ТОПИКОВ] Подключены активные топики ntfy: $topics")
                coroutineScope {
                    for (topic in topics) {
                        launch {
                            streamStegoMessages(topic) { messages ->
                                if (messages.isNotBlank()) {
                                    onIncomingMessages(topic, messages)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Потоковое прослушивание топика ntfy.sh (Streaming JSON: /json?since=60s без poll=1).
     * Использует readTimeout = 75_000 (75 секунд) для мгновенного детектирования молчаливого обрыва TCP сокета.
     */
    suspend fun streamStegoMessages(
        myTag: String,
        onMessageReceived: suspend (messagesText: String) -> Unit
    ) = streamTransportEvents(myTag) { event ->
        onMessageReceived(event.payload)
    }

    suspend fun streamTransportEvents(
        myTag: String,
        onEventReceived: suspend (TransportEvent) -> Unit
    ) = withContext(Dispatchers.IO) {
        val cleanTag = myTag.trim().replace("#", "").lowercase()
        val fullUrl = "$GATEWAY_URL/$cleanTag/json?since=60s"

        Log.d(LOG_TAG, "<-- [ПОТОКОВОЕ ПОДКЛЮЧЕНИЕ STREAMS] Топик: #$cleanTag | URL: $fullUrl")

        while (isActive) {
            // Проверяем локальный кэш веб-тайника
            val cachedContent = deadDropCache[cleanTag]
            if (!cachedContent.isNullOrBlank()) {
                Log.d(LOG_TAG, "<-- [ВХОДЯЩИЙ ПАКЕТ KESH] Сырой входящий текст: '${cachedContent.take(60)}...'")
                deadDropCache.remove(cleanTag)
                val cacheId = MessageDigest.getInstance("SHA-256")
                    .digest(cachedContent.toByteArray(Charsets.UTF_8))
                    .take(8)
                    .joinToString("") { "%02x".format(it) }
                val localEventId = "local-$cacheId"
                if (shouldProcessTransportEvent(cleanTag, localEventId, cachedContent)) {
                    onEventReceived(TransportEvent(cleanTag, localEventId, cachedContent))
                }
            }

            var connection: HttpURLConnection? = null
            try {
                val url = URL(fullUrl)
                connection = url.openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 10000
                connection.readTimeout = 75000 // 75 сек таймаут (keepalive от ntfy.sh приходит каждые ~40-45с)

                val responseCode = connection.responseCode

                if (responseCode == 429) {
                    Log.w(LOG_TAG, "Лимит ntfy.sh (429), пауза 20 сек...")
                    delay(20_000)
                    continue
                }

                if (responseCode in 200..299) {
                    var keepaliveCount = 0
                    connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        while (isActive) {
                            val line = reader.readLine() ?: break
                            val trimmed = line.trim()
                            if (trimmed.isEmpty()) continue

                            val parsedEvent = try {
                                val json = JSONObject(trimmed)
                                val eventType = json.optString("event")

                                if (eventType == "keepalive" || eventType == "open") {
                                    keepaliveCount++
                                    if (eventType == "open" || keepaliveCount % 3 == 1) {
                                        Log.d(LOG_TAG, "<-- [ПОТОК Ntfy KEEPALIVE] Подключение активно (#$cleanTag), пинг #$keepaliveCount")
                                    }
                                    null
                                } else if (eventType == "message") {
                                    val id = json.optString("id")
                                    var msg = json.optString("message")

                                    // Если ntfy создал файл-вложение attachment.txt, автоматически скачиваем текст напрямую
                                    if (json.has("attachment")) {
                                        val attachObj = json.optJSONObject("attachment")
                                        val attachUrl = attachObj?.optString("url") ?: ""
                                        if (attachUrl.startsWith("http")) {
                                            val downloadedText = fetchAttachmentText(attachUrl)
                                            if (downloadedText.isNotBlank()) {
                                                msg = downloadedText
                                            }
                                        }
                                    }

                                    if (msg.isNotBlank()) TransportEvent(cleanTag, id, msg) else null
                                } else {
                                    null
                                }
                            } catch (e: Exception) {
                                Log.w(LOG_TAG, "Пропущено невалидное событие ntfy: ${e.message}")
                                null
                            }
                            if (parsedEvent != null &&
                                shouldProcessTransportEvent(parsedEvent.topic, parsedEvent.eventId, parsedEvent.payload)
                            ) {
                                val eventId = parsedEvent.eventId.ifBlank {
                                    transportEventDeduplicator.eventKey(
                                        parsedEvent.topic,
                                        parsedEvent.eventId,
                                        parsedEvent.payload
                                    )
                                }
                                Log.d(LOG_TAG, "<-- [ПОТОКОВЫЙ ПАКЕТ Ntfy] Длина сообщения: ${parsedEvent.payload.length}")
                                onEventReceived(parsedEvent.copy(eventId = eventId))
                            }
                        }
                    }
                } else {
                    Log.w(LOG_TAG, "Ошибка ntfy.sh HTTP $responseCode, повтор через 3 сек...")
                    delay(3_000)
                }
            } catch (e: SocketTimeoutException) {
                if (isActive) {
                    Log.w(LOG_TAG, "Таймаут сокета 75с (нет keepalive), мгновенное переподключение к топику #$cleanTag...")
                    delay(1_000)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (isActive) {
                    Log.w(LOG_TAG, "Обрыв потокового соединения ntfy (#$cleanTag): ${e.message}, переподключение через 3 сек...")
                    delay(3_000)
                }
            } finally {
                connection?.disconnect()
            }
        }
    }

    /**
     * 1. postStegoMessage(targetTag: String, payload: String)
     * 
     * Публикация зашифрованного стегано-сообщения в открытый канал ntfy.sh через org.json.JSONObject.
     */
    suspend fun postStegoMessage(targetTag: String, payload: String): Boolean = withContext(Dispatchers.IO) {
        val cleanTag = targetTag.trim().replace("#", "").lowercase()
        val startTime = System.currentTimeMillis()

        val formattedPayload = if (payload.contains(":")) payload else "$cleanTag: $payload"
        val stegoPreview = formattedPayload.substringAfter(":").trim().take(50)

        Log.d(LOG_TAG, "--> [ОТПРАВКА СТАРТ] Получатель Tag: #$cleanTag | URL: $GATEWAY_URL | Стегано-текст: '$stegoPreview...'")

        var connection: HttpURLConnection? = null

        try {
            // Сохраняем в локальный кэш веб-тайника
            val existing = deadDropCache[cleanTag] ?: ""
            deadDropCache[cleanTag] = if (existing.isBlank()) formattedPayload else "$existing\n$formattedPayload"

            val jsonBody = JSONObject().apply {
                put("topic", cleanTag)
                put("message", formattedPayload)
            }.toString()

            // HTTPS POST запрос JSON к ntfy.sh
            val url = URL(GATEWAY_URL)
            connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("X-Firebase", "no")

            connection.outputStream.use { os ->
                os.write(jsonBody.toByteArray(Charsets.UTF_8))
            }

            val responseCode = connection.responseCode
            val elapsedTime = System.currentTimeMillis() - startTime
            val isOk = responseCode in 200..299

            Log.d(LOG_TAG, "<-- [ОТВЕТ SERVERS] HTTP $responseCode | Время: ${elapsedTime}ms | Топик: #$cleanTag")

            if (isOk) {
                _floodPulseFlow.value = System.currentTimeMillis()
            }
            isOk
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(LOG_TAG, " Ошибка при отправке: ${e.message}", e)
            false
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * 2. fetchStegoMessages(myTag: String) — Опрос одиночного пакета (совместимость)
     */
    suspend fun fetchStegoMessages(myTag: String): String = withContext(Dispatchers.IO) {
        val cleanTag = myTag.trim().replace("#", "").lowercase()
        val fullUrl = "$GATEWAY_URL/$cleanTag/json?since=60s"
        var connection: HttpURLConnection? = null

        try {
            val cachedContent = deadDropCache[cleanTag] ?: ""
            if (cachedContent.isNotBlank()) {
                deadDropCache.remove(cleanTag)
                return@withContext if (
                    shouldProcessTransportEvent(cleanTag, "", cachedContent)
                ) cachedContent else ""
            }

            val url = URL(fullUrl)
            connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 5000
            connection.readTimeout = 5000

            val responseCode = connection.responseCode
            if (responseCode in 200..299) {
                val responseText = connection.inputStream.bufferedReader().use { it.readText() }.trim()
                if (responseText.isNotBlank()) {
                    val sb = StringBuilder()
                    for (line in responseText.lines()) {
                        val trimmed = line.trim()
                        if (trimmed.isEmpty()) continue
                        val parsedEvent = try {
                            val json = JSONObject(trimmed)
                            if (json.optString("event") == "message") {
                                val id = json.optString("id")
                                val msg = json.optString("message")
                                if (msg.isNotBlank()) TransportEvent(cleanTag, id, msg) else null
                            } else {
                                null
                            }
                        } catch (e: Exception) {
                            Log.w(LOG_TAG, "Пропущено невалидное событие ntfy: ${e.message}")
                            null
                        }
                        if (parsedEvent != null &&
                            shouldProcessTransportEvent(parsedEvent.topic, parsedEvent.eventId, parsedEvent.payload)
                        ) {
                            if (sb.isNotEmpty()) sb.append("\n")
                            sb.append(parsedEvent.payload)
                        }
                    }
                    return@withContext sb.toString()
                }
            }
            ""
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(LOG_TAG, " Ошибка при вычитывании из ntfy: ${e.message}", e)
            ""
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * 3. Stealth Traffic Shaping (Фоновый шумовой флуд-воркер)
     */
    fun startFloodWorker(scope: CoroutineScope, targetChannelTag: String) {
        if (floodJob?.isActive == true) return
        _isFloodRunning.value = true
        floodJob = scope.launch(Dispatchers.IO) {
            try {
                while (isActive) {
                    val nextDelay = kotlin.random.Random.nextLong(45_000L, 60_000L)
                    delay(nextDelay)

                    val realMessage = outgoingQueue.poll()
                    if (realMessage != null) {
                        postStegoMessage(realMessage.first, realMessage.second)
                    } else {
                        val dummyBytes = ByteArray(48)
                        val noisePayload: String
                        try {
                            SecureRandom().nextBytes(dummyBytes)
                            noisePayload = EphemeralCryptoManager.steganographyEncode(dummyBytes)
                        } finally {
                            EphemeralCryptoManager.safeShred(dummyBytes)
                        }

                        if (noisePayload.isNotBlank()) {
                            val dummyTag = EphemeralCryptoManager.generateRecipientTag(targetChannelTag)
                            postStegoMessage(targetChannelTag, "$dummyTag: $noisePayload")
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(LOG_TAG, " Ошибка воркера флуда: ${e.message}")
            } finally {
                _isFloodRunning.value = false
            }
        }
    }

    fun stopFloodWorker() {
        floodJob?.cancel()
        floodJob = null
        _isFloodRunning.value = false
    }
}
