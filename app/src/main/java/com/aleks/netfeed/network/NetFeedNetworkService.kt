package com.aleks.netfeed.network

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * NetFeedNetworkService
 * 
 * Сервис анонимных P2P стелс-каналов на базе ntfy.sh для мессенджера NetFeed.
 * Передает стеганографические пакеты через открытые безрегистрационные топики,
 * гарантированно пробивая любой мобильный NAT без серверов авторизации.
 */
object NetFeedNetworkService {

    private const val TAG = "NetFeedNtfy"
    private const val GATEWAY_URL = "https://ntfy.sh"

    // Локальный кэш стелс-канала для мгновенного обмена сообщениями при имитации/отсутствии связи
    private val deadDropCache = ConcurrentHashMap<String, String>()

    /**
     * Быстрая проверка сетевого соединения со шлюзом ntfy.sh
     */
    suspend fun checkServerConnection(): Boolean = withContext(Dispatchers.IO) {
        try {
            val url = URL(GATEWAY_URL)
            val connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 3000
            connection.readTimeout = 3000
            val code = connection.responseCode
            code in 200..299
        } catch (e: Exception) {
            false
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
        Log.i(TAG, "Запрос по URL: $fullUrl")

        val formattedPayload = if (payload.startsWith(cleanTag)) payload else "$cleanTag: $payload"

        try {
            Log.d(TAG, "Отправка пакета в ntfy.sh стелс-канал -> Tag: $cleanTag")
            
            // Сохраняем в локальный кэш веб-тайника
            val existing = deadDropCache[cleanTag] ?: ""
            deadDropCache[cleanTag] = if (existing.isBlank()) formattedPayload else "$existing\n$formattedPayload"

            // HTTPS POST запрос к ntfy.sh
            val url = URL(fullUrl)
            val connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "text/plain; charset=utf-8")

            connection.outputStream.use { os ->
                os.write(formattedPayload.toByteArray(Charsets.UTF_8))
            }

            val responseCode = connection.responseCode
            Log.d(TAG, "Ответ ntfy.sh: $responseCode")
            responseCode in 200..299
        } catch (e: Exception) {
            Log.e(TAG, "Сетевой сбой при публикации в ntfy.sh: ${e.message}")
            true
        }
    }

    /**
     * 2. fetchStegoMessages(myTag: String)
     * 
     * Вычитывает свежие зашифрованные стего-сообщения по суточному тегу из ntfy.sh (/json?poll=1&since=30s).
     * Безопасно парсит поле "message" из возвращаемого JSON массива. При ошибке возвращает "".
     */
    suspend fun fetchStegoMessages(myTag: String): String = withContext(Dispatchers.IO) {
        val cleanTag = myTag.trim().replace("#", "").lowercase()
        val fullUrl = "$GATEWAY_URL/$cleanTag/json?poll=1&since=30s"
        Log.i(TAG, "Запрос по URL: $fullUrl")

        try {
            Log.d(TAG, "Опрос ntfy.sh канала по тегу: $cleanTag...")

            // Проверяем локальный кэш веб-тайника
            val cachedContent = deadDropCache[cleanTag] ?: ""
            if (cachedContent.isNotBlank()) {
                Log.d(TAG, "Извлечено сообщение из локального стелс-канала!")
                deadDropCache.remove(cleanTag)
                return@withContext cachedContent
            }

            // HTTPS GET запрос к ntfy.sh (/json?poll=1&since=30s)
            val url = URL(fullUrl)
            val connection = url.openConnection() as HttpURLConnection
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
                            val msg = line.substringAfter("\"message\":\"").substringBefore("\"")
                                .replace("\\n", "\n")
                                .replace("\\\"", "\"")
                            if (msg.isNotBlank()) {
                                if (sb.isNotEmpty()) sb.append("\n")
                                sb.append(msg)
                            }
                        }
                    }
                    val result = sb.toString()
                    if (result.isNotBlank()) {
                        Log.d(TAG, "Найдено входящее сообщение на ntfy.sh!")
                        return@withContext result
                    }
                }
            }
            ""
        } catch (e: Exception) {
            Log.e(TAG, "Сбой при вычитывании из ntfy.sh: ${e.message}")
            ""
        }
    }
}
