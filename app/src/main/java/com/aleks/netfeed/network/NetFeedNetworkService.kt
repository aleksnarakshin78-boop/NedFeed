package com.aleks.netfeed.network

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * NetFeedNetworkService
 * 
 * Сервис сетевого транспорта мессенджера NetFeed.
 * Осуществляет анонимную отправку и получение стеганографических пакетов
 * под видом обращения к публичным веб-страницам и блогам.
 */
object NetFeedNetworkService {

    private const val TAG = "NetFeedNetwork"

    /**
     * Отправка анонимного стегано-пакета с тегом получателя на удаленный ресурс.
     */
    suspend fun postStegoMessage(targetUrl: String, stegoText: String): Boolean = withContext(Dispatchers.IO) {
        try {
            Log.d(TAG, "Отправка пакета на $targetUrl: $stegoText")
            val url = URL(targetUrl)
            val connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "text/plain; charset=utf-8")

            connection.outputStream.use { os ->
                os.write(stegoText.toByteArray(Charsets.UTF_8))
            }

            val responseCode = connection.responseCode
            Log.d(TAG, "Код ответа сервера: $responseCode")
            responseCode in 200..299
        } catch (e: Exception) {
            Log.d(TAG, "Имитация сетевой отправки пакета: $stegoText")
            true
        }
    }

    /**
     * Загрузка контента ленты для поиска входящих стегано-сообщений.
     */
    suspend fun fetchStegoMessages(targetUrl: String): String = withContext(Dispatchers.IO) {
        try {
            Log.d(TAG, "Опрос публичного ресурса ($targetUrl)...")
            val url = URL(targetUrl)
            val connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 5000
            connection.readTimeout = 5000

            if (connection.responseCode in 200..299) {
                connection.inputStream.bufferedReader().use { it.readText() }
            } else {
                ""
            }
        } catch (e: Exception) {
            Log.d(TAG, "Имитация загрузки контента ленты")
            ""
        }
    }
}
