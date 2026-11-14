package com.aleks.netfeed.network

import android.util.Log
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * NetFeedNetworkService
 * 
 * Модернизированный сервис анонимных P2P стелс-каналов на базе ntfy.sh для мессенджера NetFeed.
 * Поддерживает Stealth Traffic Shaping (фоновый шумовой флуд), дедупликацию входящих пакетов (RAM-only)
 * и принудительное отключение сетевых соединений (Zero-Disk & strict RAM shredding).
 */
object NetFeedNetworkService {

    private const val TAG = "NetFeedNtfy"
    private const val GATEWAY_URL = "https://ntfy.sh"

    // Локальный кэш стелс-канала для мгновенного обмена сообщениями при отсутствии связи
    private val deadDropCache = ConcurrentHashMap<String, String>()

    // Потокобезопасное хранилище последних 200 обработанных ID сообщений в RAM
    private val processedMessageIds = ConcurrentHashMap.newKeySet<String>()

    // Потокобезопасная очередь исходящих реальных сообщений
    private val outgoingQueue = ConcurrentLinkedQueue<Pair<String, String>>()

    private val _floodPulseFlow = MutableStateFlow(0L)
    val floodPulseFlow: StateFlow<Long> = _floodPulseFlow.asStateFlow()

    private val _isFloodRunning = MutableStateFlow(false)
    val isFloodRunning: StateFlow<Boolean> = _isFloodRunning.asStateFlow()

    @Volatile
    private var floodJob: Job? = null

    /**
     * Потокобезопасное добавление ID сообщения с ограничением размера хранилища в 200 элементов
     */
    private fun addProcessedMessageId(id: String): Boolean {
        if (id.isBlank()) return false
        if (processedMessageIds.contains(id)) return false
        if (processedMessageIds.size >= 200) {
            val iterator = processedMessageIds.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
        return processedMessageIds.add(id)
    }

    /**
     * Полная зачистка сетевого кэша и реестра ID в RAM (вызывается при панике)
     */
    fun clearNetworkCache() {
        deadDropCache.clear()
        processedMessageIds.clear()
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
     * 1. postStegoMessage(targetTag: String, payload: String)
     * 
     * Публикация зашифрованного стегано-сообщения в открытый канал ntfy.sh по суточному тегу получателя.
     */
    suspend fun postStegoMessage(targetTag: String, payload: String): Boolean = withContext(Dispatchers.IO) {
        val cleanTag = targetTag.trim().replace("#", "").lowercase()
        val fullUrl = "$GATEWAY_URL/$cleanTag"

        val formattedPayload = if (payload.startsWith(cleanTag)) payload else "$cleanTag: $payload"
        var connection: HttpURLConnection? = null

        try {
            // Сохраняем в локальный кэш веб-тайника
            val existing = deadDropCache[cleanTag] ?: ""
            deadDropCache[cleanTag] = if (existing.isBlank()) formattedPayload else "$existing\n$formattedPayload"

            // HTTPS POST запрос к ntfy.sh без раскрытия URL в логах
            val url = URL(fullUrl)
            connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            connection.setRequestProperty("X-Firebase", "no")

            connection.outputStream.use { os ->
                os.write(formattedPayload.toByteArray(Charsets.UTF_8))
            }

            val responseCode = connection.responseCode
            val isOk = responseCode in 200..299
            if (isOk) {
                _floodPulseFlow.value = System.currentTimeMillis()
            }
            isOk
        } catch (e: Exception) {
            Log.e(TAG, "Сетевой сбой публикации пакета")
            false
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * 2. fetchStegoMessages(myTag: String)
     * 
     * Вычитывает свежие зашифрованные стего-сообщения по суточному тегу из ntfy.sh (/json?poll=1&since=60s).
     * Парсит и дедуплицирует по "id" и "message".
     */
    suspend fun fetchStegoMessages(myTag: String): String = withContext(Dispatchers.IO) {
        val cleanTag = myTag.trim().replace("#", "").lowercase()
        val fullUrl = "$GATEWAY_URL/$cleanTag/json?poll=1&since=60s"
        var connection: HttpURLConnection? = null

        try {
            // Проверяем локальный кэш веб-тайника
            val cachedContent = deadDropCache[cleanTag] ?: ""
            if (cachedContent.isNotBlank()) {
                deadDropCache.remove(cleanTag)
                return@withContext cachedContent
            }

            // HTTPS GET запрос к ntfy.sh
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
                        if (line.contains("\"message\":\"")) {
                            val id = line.substringAfter("\"id\":\"").substringBefore("\"")
                            val msg = line.substringAfter("\"message\":\"").substringBefore("\"")
                                .replace("\\n", " ")
                                .replace("\\\"", "\"")

                            if (id.isNotBlank() && addProcessedMessageId(id)) {
                                if (msg.isNotBlank()) {
                                    if (sb.isNotEmpty()) sb.append("\n")
                                    sb.append(msg)
                                }
                            }
                        }
                    }
                    return@withContext sb.toString()
                }
            }
            ""
        } catch (e: Exception) {
            Log.e(TAG, "Сбой при вычитывании пакетов")
            ""
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * 3. Stealth Traffic Shaping (Фоновый шумовой флуд-воркер)
     * 
     * Отправляет реальные сообщения из очереди outgoingQueue, либо генерирует поэтический шум (48 байт random).
     */
    fun startFloodWorker(scope: CoroutineScope, targetChannelTag: String) {
        if (floodJob?.isActive == true) return
        _isFloodRunning.value = true
        floodJob = scope.launch(Dispatchers.IO) {
            try {
                while (isActive) {
                    val nextDelay = kotlin.random.Random.nextLong(10_000L, 25_000L)
                    delay(nextDelay)

                    val realMessage = outgoingQueue.poll()
                    if (realMessage != null) {
                        postStegoMessage(realMessage.first, realMessage.second)
                    } else {
                        // Генерация 48 байт случайных данных для неотличимого по стилю поэтического шума
                        val dummyBytes = ByteArray(48)
                        var noisePayload = ""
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
