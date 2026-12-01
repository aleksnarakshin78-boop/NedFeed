package com.aleks.netfeed.network

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aleks.netfeed.MainActivity
import com.aleks.netfeed.R
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.db.AppDatabase
import com.aleks.netfeed.epoch.EpochManager
import com.aleks.netfeed.epoch.PacketType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class NetFeedForegroundService : Service() {

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)

    @Volatile
    private var observationJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                startForegroundServiceInternal()
                startObservingTopics()
                return START_STICKY
            }
        }
    }

    private fun startForegroundServiceInternal() {
        val notification = createServiceNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createServiceNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_SERVICE_ID)
            .setContentTitle("NetFeed")
            .setContentText("Защищённый P2P-канал активен")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val serviceChannel = NotificationChannel(
                CHANNEL_SERVICE_ID,
                "Фоновая служба NetFeed",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Удерживание сетевого соединения для P2P-чатов"
            }

            val msgChannel = NotificationChannel(
                CHANNEL_MSG_ID,
                "Входящие сообщения NetFeed",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Оповещения о новых зашифрованных сообщениях"
                enableVibration(true)
            }

            manager.createNotificationChannel(serviceChannel)
            manager.createNotificationChannel(msgChannel)
        }
    }

    private fun startObservingTopics() {
        if (observationJob?.isActive == true) return
        val db = AppDatabase.getDatabase(applicationContext)
        val epochDao = db.contactEpochDao()

        observationJob = NetFeedNetworkService.subscribeToActiveTopics(
            scope = serviceScope,
            topicsFlow = EpochManager.observeAllActiveTopics(epochDao)
        ) { topic, messagesText ->
            handleIncomingBackgroundMessages(topic, messagesText)
        }
    }

    private fun handleIncomingBackgroundMessages(topic: String, rawText: String) {
        serviceScope.launch {
            try {
                val db = AppDatabase.getDatabase(applicationContext)
                val epochDao = db.contactEpochDao()

                val cleanMessage = rawText.trim()
                if (cleanMessage.isBlank()) return@launch

                val stegoBlock = if (cleanMessage.contains(":")) {
                    cleanMessage.substringAfter(":").trim()
                } else {
                    cleanMessage
                }
                if (stegoBlock.isBlank()) return@launch

                var decodedBytes: ByteArray? = null
                try {
                    decodedBytes = EphemeralCryptoManager.steganographyDecode(stegoBlock)

                    val allContacts = epochDao.getAllContactEpochs()
                    val matchingContact = allContacts.find {
                        it.currentIncomingTopic == topic || it.nextIncomingTopic == topic
                    }

                    if (matchingContact != null) {
                        val controlPacket = EpochManager.decryptControlPacket(
                            epochDao,
                            matchingContact.contactId,
                            decodedBytes
                        )
                        if (controlPacket != null) {
                            when (controlPacket.type) {
                                PacketType.EPOCH_PROPOSE ->
                                    EpochManager.handleEpochPropose(epochDao, matchingContact.contactId, controlPacket, topic)
                                PacketType.EPOCH_ACK ->
                                    EpochManager.handleEpochAck(epochDao, matchingContact.contactId, controlPacket, topic)
                                else -> Unit
                            }
                            return@launch
                        }

                        EpochManager.onMessageReceived(epochDao, matchingContact.contactId, topic)
                        notifyNewIncomingMessage(matchingContact.contactId)
                    }
                } finally {
                    EphemeralCryptoManager.safeShred(decodedBytes)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("NetFeedService", "Ошибка обработки фонового сообщения: ${e.message}")
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun notifyNewIncomingMessage(contactId: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
        }

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            contactId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        val notification = NotificationCompat.Builder(this, CHANNEL_MSG_ID)
            .setContentTitle("Сообщение $contactId")
            .setContentText("Получено зашифрованное сообщение")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setSound(soundUri)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        manager.notify(contactId.hashCode(), notification)
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    companion object {
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_SERVICE_ID = "netfeed_bg_service"
        private const val CHANNEL_MSG_ID = "netfeed_messages"
        const val ACTION_STOP_SERVICE = "com.aleks.netfeed.STOP_SERVICE"

        fun startService(context: Context) {
            val intent = Intent(context, NetFeedForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, NetFeedForegroundService::class.java).apply {
                action = ACTION_STOP_SERVICE
            }
            context.startService(intent)
        }
    }
}
