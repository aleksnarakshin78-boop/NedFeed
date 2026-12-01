package com.aleks.netfeed.screens

import android.content.Context
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.crypto.HandshakeCoordinator
import com.aleks.netfeed.crypto.HandshakeCoordinatorResult
import com.aleks.netfeed.crypto.HandshakePacket
import com.aleks.netfeed.crypto.HandshakeType
import com.aleks.netfeed.db.AppDatabase
import com.aleks.netfeed.db.HandshakeSessionEntity
import com.aleks.netfeed.db.HandshakeSessionState
import com.aleks.netfeed.db.OutboxEntity
import com.aleks.netfeed.epoch.EpochControlPacket
import com.aleks.netfeed.epoch.EpochManager
import com.aleks.netfeed.epoch.PacketType
import com.aleks.netfeed.network.NetFeedNetworkService
import com.aleks.netfeed.network.OutboxProcessor
import com.aleks.netfeed.network.TransportEvent
import com.aleks.netfeed.ui.theme.AvatarColors
import com.aleks.netfeed.ui.theme.CyberBackground
import com.aleks.netfeed.ui.theme.NeonCyan
import com.aleks.netfeed.ui.theme.NeonGreen
import com.aleks.netfeed.ui.theme.NeonMagenta
import com.aleks.netfeed.ui.theme.NeonSky
import com.aleks.netfeed.ui.theme.TextPrimary
import com.aleks.netfeed.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.CancellationException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val LOG_TAG = "NETFEED_MSG"
private const val PROTO_TAG = "NetFeedProto"

data class Message(
    val id: String,
    val text: String,
    val time: String,
    val isOutgoing: Boolean,
    val outboxStatus: String? = null
)

private fun fromHexIdentityKey(hex: String?): ByteArray? {
    if (hex == null || hex.length != 64) return null
    if (!hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
    return ByteArray(32) { index ->
        hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatDetailScreen(
    contactName: String,
    contactHashId: String,
    userNickname: String = "",
    userHashId: String = "",
    contactEd25519PublicKey: String? = null,
    contactX25519PublicKey: String? = null,
    contactIdentityVerificationStatus: String = "UNVERIFIED",
    onBackClick: () -> Unit
) {
    val context = LocalContext.current

    // Состояние видимости диалога управления RAM
    var showSecurityDialog by remember { mutableStateOf(false) }
    var showFingerprintDialog by remember { mutableStateOf(false) }
    var verificationStatus by remember(contactIdentityVerificationStatus) {
        mutableStateOf(contactIdentityVerificationStatus)
    }

    val messages = remember { mutableStateListOf<Message>() }
    val processedStegoLines = remember { mutableStateListOf<String>() }
    var inputText by remember { mutableStateOf("") }

    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    val myUserId = remember {
        userHashId.ifBlank { EphemeralCryptoManager.getOrInitPersistentUserHashId(context) }
    }
    val peerIdentityKey = remember(contactEd25519PublicKey) {
        fromHexIdentityKey(contactEd25519PublicKey)
    }
    val peerStaticKey = remember(contactX25519PublicKey) {
        fromHexIdentityKey(contactX25519PublicKey)
    }
    val safetyFingerprint = remember(context, peerIdentityKey, peerStaticKey) {
        if (peerIdentityKey != null && peerStaticKey != null) {
            try {
                EphemeralCryptoManager.identitySafetyFingerprint(
                    context,
                    peerIdentityKey,
                    peerStaticKey
                )
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
    }
    val sessionDao = remember(context) {
        AppDatabase.getDatabase(context).handshakeSessionDao()
    }
    val outboxDao = remember(context) {
        AppDatabase.getDatabase(context).outboxDao()
    }
    var handshakeCoordinator by remember(contactHashId) {
        mutableStateOf<HandshakeCoordinator?>(null)
    }
    var isSessionActive by remember(contactHashId) { mutableStateOf(false) }
    var handshakeStatus by remember(contactHashId) { mutableStateOf("Ожидание проверки identity") }
    var retryHandshakePacket by remember(contactHashId) {
        mutableStateOf<HandshakePacket?>(null)
    }

    suspend fun findActiveSession(): HandshakeSessionEntity? {
        val peerId = peerIdentityKey ?: return null
        val peerStatic = peerStaticKey ?: return null
        if (verificationStatus != "VERIFIED") return null
        val session = withContext(Dispatchers.IO) {
            sessionDao.getActiveForPeer(peerId)
        } ?: return null
        return session.takeIf {
            it.status == HandshakeSessionState.ACTIVE.name &&
                it.peerIdentityPublicKey.contentEquals(peerId) &&
                it.peerStaticPublicKey.contentEquals(peerStatic)
        }
    }

    suspend fun isEpochActive(): Boolean = withContext(Dispatchers.IO) {
        AppDatabase.getDatabase(context).contactEpochDao()
            .getContactEpoch(contactHashId)?.epochState ==
            com.aleks.netfeed.db.EpochState.ACTIVE
    }

    suspend fun readActiveDirectionalKey(direction: String): Pair<HandshakeSessionEntity, ByteArray>? {
        val session = findActiveSession() ?: return null
        if (!isEpochActive()) return null
        val protectedKey = when (direction) {
            "send" -> session.encryptedSendKey
            "recv" -> session.encryptedRecvKey
            else -> error("Unsupported session-key direction")
        }
        val key = withContext(Dispatchers.IO) {
            EphemeralCryptoManager.decryptHandshakeSessionKeyFromStorage(
                session.sessionId,
                direction,
                protectedKey
            )
        }
        return session to key
    }

    suspend fun reloadOutboxMessages() {
        val session = findActiveSession() ?: return
        val queued = withContext(Dispatchers.IO) {
            outboxDao.getOutboxForSession(session.sessionId)
        }
        var sendKey: ByteArray? = null
        try {
            sendKey = readActiveDirectionalKey("send")?.second
        } catch (_: Exception) {
            sendKey = null
        }
        queued.forEach { item ->
            val existingIndex = messages.indexOfFirst { it.id == item.messageId }
            val plaintext = try {
                sendKey?.let { EphemeralCryptoManager.decryptMessage(item.ciphertextBlob, it) }
            } catch (_: Exception) {
                null
            }
            val text = plaintext ?: "[Сообщение в очереди]"
            val formattedTime = SimpleDateFormat("HH:mm", Locale.getDefault())
                .format(Date(item.createdAt))
            val message = Message(
                id = item.messageId,
                text = text,
                time = formattedTime,
                isOutgoing = true,
                outboxStatus = item.status
            )
            if (existingIndex >= 0) messages[existingIndex] = message else messages.add(message)
        }
        EphemeralCryptoManager.safeShred(sendKey)
    }

    suspend fun applyEpochActivation(result: HandshakeCoordinatorResult.SessionActivated) {
        isSessionActive = false
        try {
            val epochNumber = withContext(Dispatchers.IO) {
                EpochManager.onHandshakeSessionActivated(
                    dao = AppDatabase.getDatabase(context).contactEpochDao(),
                    contactId = contactHashId,
                    localHashId = myUserId,
                    peerHashId = contactHashId,
                    epochRoot = result.epochRoot,
                    isInitiator = result.isInitiator
                )
            }
            val epochActive = withContext(Dispatchers.IO) {
                AppDatabase.getDatabase(context).contactEpochDao()
                    .getContactEpoch(contactHashId)?.epochState ==
                    com.aleks.netfeed.db.EpochState.ACTIVE
            }
            if (!epochActive) {
                throw IllegalStateException("Handshake epoch did not enter ACTIVE")
            }
            isSessionActive = true
            handshakeStatus = "Защищённая сессия активна • эпоха $epochNumber"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            isSessionActive = false
            handshakeStatus = "Сессия ACTIVE; не удалось обновить эпоху"
            Log.e(PROTO_TAG, "Epoch state initialization failed: ${error.message}", error)
        } finally {
            EphemeralCryptoManager.safeShred(result.epochRoot)
        }
    }

    suspend fun transmitHandshakePacket(
        coordinator: HandshakeCoordinator,
        packet: HandshakePacket
    ): Boolean {
        var packetBytes: ByteArray? = null
        var ackSendSucceeded = false
        try {
            packetBytes = packet.toJson().toByteArray(Charsets.UTF_8)
            val stegoPayload = EphemeralCryptoManager.steganographyEncode(packetBytes)
            val recipientTag = EphemeralCryptoManager.generateRecipientTag(contactHashId)
            val sent = withContext(Dispatchers.IO) {
                NetFeedNetworkService.postStegoMessage(
                    contactHashId,
                    "$recipientTag: $stegoPayload"
                )
            }
            if (!sent) {
                retryHandshakePacket = packet
                handshakeStatus = if (packet.type == HandshakeType.HANDSHAKE_ACK) {
                    "ACK не отправлен; сессия не активирована"
                } else {
                    "INIT не отправлен; доступен повтор"
                }
                if (packet.type == HandshakeType.HANDSHAKE_ACK) {
                    withContext(Dispatchers.IO) { coordinator.failAckSend(packet.sessionId) }
                }
                return false
            }

            when (packet.type) {
                HandshakeType.HANDSHAKE_INIT -> {
                    check(withContext(Dispatchers.IO) {
                        coordinator.markInitSent(packet.sessionId)
                    }) { "Handshake INIT could not enter awaiting-ACK state" }
                    handshakeStatus = "Ожидание подтверждения собеседника"
                }
                HandshakeType.HANDSHAKE_ACK -> {
                    ackSendSucceeded = true
                    val activation = withContext(Dispatchers.IO) {
                        coordinator.confirmAckSent(packet.sessionId)
                    }
                    applyEpochActivation(activation)
                }
            }
            retryHandshakePacket = null
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (packet.type == HandshakeType.HANDSHAKE_ACK && !ackSendSucceeded) {
                withContext(Dispatchers.IO) { coordinator.failAckSend(packet.sessionId) }
            }
            retryHandshakePacket = packet
            handshakeStatus = if (packet.type == HandshakeType.HANDSHAKE_ACK) {
                "ACK отправлен/подтверждение не завершено; сессия не активна"
            } else {
                "Ошибка рукопожатия; доступен повтор"
            }
            Log.w(PROTO_TAG, "Handshake transport/activation failed: ${error.message}")
            return false
        } finally {
            EphemeralCryptoManager.safeShred(packetBytes)
        }
    }

    suspend fun checkEpochRotationIfSessionActive() {
        val hasConfirmedSession = findActiveSession() != null
        isSessionActive = hasConfirmedSession && isEpochActive()
        if (isSessionActive) {
            handshakeStatus = "Защищённая сессия активна"
        }
        if (!hasConfirmedSession) return
        withContext(Dispatchers.IO) {
            EpochManager.checkAndInitiateEpochRotation(
                context,
                AppDatabase.getDatabase(context).contactEpochDao(),
                contactHashId
            )
        }
    }

    suspend fun processEpochControl(packet: EpochControlPacket, receivedOnTopic: String) {
        val dao = AppDatabase.getDatabase(context).contactEpochDao()
        when (packet.type) {
            PacketType.EPOCH_PROPOSE ->
                EpochManager.handleEpochPropose(dao, contactHashId, packet, receivedOnTopic)
            PacketType.EPOCH_ACK ->
                EpochManager.handleEpochAck(dao, contactHashId, packet, receivedOnTopic)
            else -> Unit
        }
        checkEpochRotationIfSessionActive()
    }

    suspend fun processTransportEvent(event: TransportEvent) {
        val cleanMessage = event.payload.trim()
        if (cleanMessage.isBlank() || processedStegoLines.contains(cleanMessage)) return
        processedStegoLines.add(cleanMessage)
        if (processedStegoLines.size > 200) processedStegoLines.removeAt(0)

        val firstLine = cleanMessage.substringBefore("\n")
        val stegoBlock = if (firstLine.contains(":")) {
            cleanMessage.substringAfter(":").trim()
        } else {
            cleanMessage
        }
        if (stegoBlock.isBlank()) return

        var decodedBytes: ByteArray? = null
        var receiveKey: ByteArray? = null
        try {
            decodedBytes = EphemeralCryptoManager.steganographyDecode(stegoBlock)
            val handshakePacket = HandshakePacket.parseFromJson(
                String(decodedBytes, Charsets.UTF_8)
            )
            if (handshakePacket != null) {
                val coordinator = handshakeCoordinator
                    ?: throw SecurityException("No coordinator for verified peer identity")
                when (handshakePacket.type) {
                    HandshakeType.HANDSHAKE_INIT -> {
                        Log.i(PROTO_TAG, "Received HANDSHAKE_INIT from ${handshakePacket.senderHashId}")
                        when (val result = coordinator.onIncomingInit(handshakePacket)) {
                            is HandshakeCoordinatorResult.AckReady ->
                                transmitHandshakePacket(coordinator, result.packet)
                            is HandshakeCoordinatorResult.LocalInitiatorWins ->
                                handshakeStatus = "Одновременное рукопожатие; ожидается ACK"
                            else -> Unit
                        }
                    }
                    HandshakeType.HANDSHAKE_ACK -> {
                        Log.i(PROTO_TAG, "Received HANDSHAKE_ACK from ${handshakePacket.senderHashId}")
                        when (val result = coordinator.onIncomingAck(handshakePacket)) {
                            is HandshakeCoordinatorResult.SessionActivated -> {
                                applyEpochActivation(result)
                            }
                            else -> Unit
                        }
                    }
                }
                return
            }

            val (_, key) = readActiveDirectionalKey("recv")
                ?: throw SecurityException("No active confirmed session for incoming message")
            receiveKey = key
            val epochDao = AppDatabase.getDatabase(context).contactEpochDao()
            val decryptedText = try {
                EphemeralCryptoManager.decryptMessage(decodedBytes, key)
            } catch (decryptError: SecurityException) {
                val controlPacket = EpochManager.decryptControlPacket(
                    epochDao,
                    contactHashId,
                    decodedBytes
                ) ?: throw decryptError
                processEpochControl(controlPacket, event.topic)
                return
            }
            val epochPacket = EpochControlPacket.parseFromJson(decryptedText)

            if (epochPacket != null &&
                (epochPacket.type == PacketType.EPOCH_PROPOSE ||
                    epochPacket.type == PacketType.EPOCH_ACK)
            ) {
                processEpochControl(epochPacket, event.topic)
                return
            }

            EpochManager.onMessageReceived(
                epochDao,
                contactHashId,
                event.topic
            )
            checkEpochRotationIfSessionActive()
            try {
                val notificationUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                RingtoneManager.getRingtone(context, notificationUri)?.play()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                    manager.defaultVibrator.vibrate(
                        VibrationEffect.createOneShot(200, VibrationEffect.DEFAULT_AMPLITUDE)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vibrator.vibrate(VibrationEffect.createOneShot(200, VibrationEffect.DEFAULT_AMPLITUDE))
                    } else {
                        @Suppress("DEPRECATION")
                        vibrator.vibrate(200)
                    }
                }
            } catch (error: Exception) {
                Log.e(LOG_TAG, "Ошибка оповещения: ${error.message}")
            }

            messages.add(
                Message(
                    id = "${event.topic}:${event.eventId}",
                    text = decryptedText,
                    time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()),
                    isOutgoing = false
                )
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("NetFeedCrypto", "Пропущен устаревший или чужой пакет: ${error.message}")
        } finally {
            EphemeralCryptoManager.safeShred(decodedBytes, receiveKey)
        }
    }

    // Автовызов системной клавиатуры
    LaunchedEffect(Unit) {
        delay(300)
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    // Автопрокрутка списка вниз к последнему сообщению
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    LaunchedEffect(
        contactHashId,
        myUserId,
        contactEd25519PublicKey,
        contactX25519PublicKey,
        verificationStatus
    ) {
        isSessionActive = false
        if (verificationStatus != "VERIFIED" ||
            peerIdentityKey == null || peerStaticKey == null
        ) {
            handshakeStatus = "Подтвердите identity контакта перед подключением"
            return@LaunchedEffect
        }
        try {
            val coordinator = withContext(Dispatchers.IO) {
                HandshakeCoordinator.createForAndroid(
                    context = context,
                    sessionDao = sessionDao,
                    localHashId = myUserId,
                    peerHashId = contactHashId,
                    peerIdentityPublicKey = peerIdentityKey,
                    peerStaticPublicKey = peerStaticKey
                )
            }
            handshakeCoordinator = coordinator
            val active = findActiveSession()
            if (active != null) {
                isSessionActive = isEpochActive()
                handshakeStatus = if (isSessionActive) {
                    "Защищённая сессия активна"
                } else {
                    "Ожидание активации эпохи"
                }
            } else {
                handshakeStatus = "Установка защищённой сессии"
                val init = withContext(Dispatchers.IO) { coordinator.createInit() }
                transmitHandshakePacket(coordinator, init.packet)
            }
            val epochRetryJob = launch {
                while (true) {
                    try {
                        checkEpochRotationIfSessionActive()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w(PROTO_TAG, "Epoch proposal retry failed: ${error.message}", error)
                    }
                    delay(60_000)
                }
            }
            try {
                NetFeedNetworkService.streamTransportEvents(myUserId.replace("#", "").trim()) {
                    processTransportEvent(it)
                }
            } finally {
                epochRetryJob.cancel()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handshakeStatus = "Не удалось запустить рукопожатие"
            Log.e(PROTO_TAG, "Handshake setup failed: ${error.message}", error)
        }
    }

    DisposableEffect(handshakeCoordinator) {
        onDispose { handshakeCoordinator?.destroyPendingSecrets() }
    }

    LaunchedEffect(isSessionActive) {
        if (isSessionActive) reloadOutboxMessages()
    }

    fun retryHandshake() {
        val packet = retryHandshakePacket ?: return
        val coordinator = handshakeCoordinator ?: return
        coroutineScope.launch { transmitHandshakePacket(coordinator, packet) }
    }

    fun sendMessage() {
        val trimmed = inputText.trim()
        if (trimmed.isEmpty() || !isSessionActive) return
        val messageId = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}"
        val currentTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

        coroutineScope.launch {
            var sendKey: ByteArray? = null
            var encryptedBytes: ByteArray? = null
            try {
                val (session, key) = readActiveDirectionalKey("send")
                    ?: throw SecurityException("No active confirmed session")
                sendKey = key
                encryptedBytes = withContext(Dispatchers.IO) {
                    EphemeralCryptoManager.encryptMessage(trimmed, key)
                }
                val sequenceNumber = withContext(Dispatchers.IO) {
                    outboxDao.getHighestSequenceNumber(session.sessionId) + 1L
                }
                val ciphertextCopy = encryptedBytes.copyOf()
                withContext(Dispatchers.IO) {
                    outboxDao.enqueueMessage(
                        OutboxEntity(
                            messageId = messageId,
                            sessionId = session.sessionId.copyOf(),
                            sequenceNumber = sequenceNumber,
                            ciphertextBlob = ciphertextCopy,
                            status = "PENDING_SEND"
                        )
                    )
                }
                messages.add(
                    Message(
                        id = messageId,
                        text = trimmed,
                        time = currentTime,
                        isOutgoing = true,
                        outboxStatus = "PENDING_SEND"
                    )
                )
                isSessionActive = session.status == HandshakeSessionState.ACTIVE.name
                inputText = ""
                withContext(Dispatchers.IO) {
                    OutboxProcessor.processPendingOutbox(context)
                }
                reloadOutboxMessages()
                checkEpochRotationIfSessionActive()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                isSessionActive = false
                handshakeStatus = "Нет активной подтверждённой сессии"
                Log.e(LOG_TAG, "Ошибка при отправке: ${e.message}", e)
            } finally {
                EphemeralCryptoManager.safeShred(sendKey, encryptedBytes)
            }
        }
    }

    val avatarColorIndex = remember(contactName) {
        val hash = contactName.hashCode()
        if (hash == Int.MIN_VALUE) 0 else kotlin.math.abs(hash) % AvatarColors.size
    }

    Scaffold(
        containerColor = CyberBackground,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Назад",
                            tint = NeonCyan
                        )
                    }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.linearGradient(
                                        colors = listOf(
                                            AvatarColors[avatarColorIndex],
                                            AvatarColors[(avatarColorIndex + 2) % AvatarColors.size]
                                        )
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = contactName.take(1).uppercase(),
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(text = contactName, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = TextPrimary)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier.size(6.dp).clip(CircleShape).background(
                                        if (isSessionActive) NeonGreen else TextSecondary
                                    )
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isSessionActive) "Защищено • ACTIVE"
                                    else handshakeStatus,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSessionActive) NeonGreen else TextSecondary,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                },
                actions = {
                    if (retryHandshakePacket != null) {
                        TextButton(onClick = { retryHandshake() }) {
                            Text("Повторить", color = NeonCyan)
                        }
                    }
                    IconButton(onClick = { showSecurityDialog = true }) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Статус безопасности",
                            tint = NeonCyan
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = CyberBackground
                )
            )
        },
        bottomBar = {
            Surface(
                color = Color(0xFF13182B),
                tonalElevation = 8.dp,
                modifier = Modifier.fillMaxWidth().navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        enabled = isSessionActive,
                        placeholder = {
                            Text(
                                if (isSessionActive) "Сообщение..." else handshakeStatus,
                                color = TextSecondary.copy(alpha = 0.5f)
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp)
                            .focusRequester(focusRequester),
                        shape = RoundedCornerShape(24.dp),
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { sendMessage() }),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Color(0xFF13182B).copy(alpha = 0.6f),
                            unfocusedContainerColor = Color(0xFF13182B).copy(alpha = 0.6f),
                            focusedBorderColor = NeonCyan,
                            unfocusedBorderColor = Color(0xFF1E293B),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        )
                    )
                    IconButton(
                        onClick = { sendMessage() },
                        enabled = inputText.trim().isNotEmpty() && isSessionActive,
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(
                                if (inputText.trim().isNotEmpty() && isSessionActive) Brush.horizontalGradient(listOf(NeonCyan, NeonMagenta))
                                else Brush.horizontalGradient(listOf(Color(0xFF334155), Color(0xFF1E293B)))
                            )
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Отправить",
                            tint = if (inputText.trim().isNotEmpty()) Color.White
                            else TextSecondary.copy(alpha = 0.5f)
                        )
                    }
                }
            }
        },
        modifier = Modifier.imePadding()
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(CyberBackground)
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color(0xFF3B0764).copy(alpha = 0.45f),
                                Color.Transparent
                            ),
                            center = Offset(size.width * 0.5f, size.height * 0.3f),
                            radius = size.width * 0.8f
                        )
                    )
                }
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 16.dp, horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(messages, key = { it.id }) { message ->
                    AnimatedVisibility(
                        visible = true,
                        enter = fadeIn(animationSpec = tween(durationMillis = 300)) +
                                slideInVertically(initialOffsetY = { it / 2 }, animationSpec = tween(durationMillis = 300))
                    ) {
                        MessageBubble(message = message)
                    }
                }
            }
        }
    }

    // Диалог управления RAM
    if (showSecurityDialog) {
        AlertDialog(
            onDismissRequest = { showSecurityDialog = false },
            containerColor = Color(0xFF13182B).copy(alpha = 0.92f),
            icon = {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF13182B))
                        .border(
                            width = 1.5.dp,
                            color = MaterialTheme.colorScheme.error,
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            },
            title = {
                Text(
                    text = "Криптографический статус",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = TextPrimary
                )
            },
            text = {
                Text(
                    text = "Статус рукопожатия: $handshakeStatus\n" +
                        "Отправка сообщений доступна только при ACTIVE.\n\n" +
                        "Экстренное затирание очищает ключи, удерживаемые в RAM.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        EphemeralCryptoManager.shredAllRamKeys()
                        messages.clear()
                        inputText = ""
                        showSecurityDialog = false
                        onBackClick()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Экстренно затереть RAM", fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showSecurityDialog = false }) {
                        Text("Отмена", color = TextSecondary)
                    }
                    TextButton(
                        onClick = {
                            showSecurityDialog = false
                            showFingerprintDialog = true
                        },
                        enabled = safetyFingerprint != null
                    ) {
                        Text("Проверить ключ", color = NeonCyan)
                    }
                }
            },
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.border(
                width = 1.5.dp,
                brush = Brush.linearGradient(listOf(NeonCyan, NeonMagenta)),
                shape = RoundedCornerShape(24.dp)
            )
        )
    }

    if (showFingerprintDialog) {
        val formattedFingerprint = safetyFingerprint
            ?.chunked(4)
            ?.joinToString("  ")
            ?: "Fingerprint недоступен"
        AlertDialog(
            onDismissRequest = { showFingerprintDialog = false },
            containerColor = Color(0xFF13182B).copy(alpha = 0.96f),
            title = {
                Text(
                    text = "Safety Fingerprint",
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Сравните 24 символа с отпечатком собеседника по надёжному каналу:",
                        color = TextSecondary
                    )
                    Text(
                        text = formattedFingerprint,
                        color = NeonCyan,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Статус ключа: $verificationStatus",
                        color = TextSecondary
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val ed = contactEd25519PublicKey
                        val x = contactX25519PublicKey
                        val fp = safetyFingerprint
                        if (ed != null && x != null && fp != null) {
                            coroutineScope.launch {
                                withContext(Dispatchers.IO) {
                                    AppDatabase.getDatabase(context).contactDao()
                                        .verifyContactIdentity(
                                            contactHashId = contactHashId,
                                            identityEd25519 = ed,
                                            identityX25519 = x,
                                            safetyFingerprint = fp
                                        )
                                }
                                verificationStatus = "VERIFIED"
                                handshakeStatus = "Identity подтверждён вручную"
                                showFingerprintDialog = false
                            }
                        }
                    },
                    enabled = safetyFingerprint != null &&
                        contactEd25519PublicKey != null &&
                        contactX25519PublicKey != null,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Подтвердить отпечаток")
                }
            },
            dismissButton = {
                TextButton(onClick = { showFingerprintDialog = false }) {
                    Text("Позже", color = TextSecondary)
                }
            },
            shape = RoundedCornerShape(24.dp)
        )
    }
}

@Composable
fun MessageBubble(message: Message) {
    val alignment = if (message.isOutgoing) Alignment.CenterEnd else Alignment.CenterStart
    val bubbleColor = if (message.isOutgoing) {
        Brush.horizontalGradient(listOf(Color(0xFF311B92), Color(0xFF4A148C)))
    } else {
        Brush.horizontalGradient(listOf(Color(0xFF13182B), Color(0xFF1E2640)))
    }

    val bubbleShape = if (message.isOutgoing) {
        RoundedCornerShape(18.dp, 18.dp, 2.dp, 18.dp)
    } else {
        RoundedCornerShape(18.dp, 18.dp, 18.dp, 2.dp)
    }

    val bubbleBorder = if (message.isOutgoing) {
        Brush.horizontalGradient(listOf(NeonCyan.copy(alpha = 0.6f), NeonMagenta.copy(alpha = 0.6f)))
    } else {
        Brush.horizontalGradient(listOf(Color(0xFF334155), Color(0xFF1E293B)))
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = alignment
    ) {
        Column(horizontalAlignment = if (message.isOutgoing) Alignment.End else Alignment.Start) {
            Surface(
                shape = bubbleShape,
                color = Color.Transparent,
                shadowElevation = 4.dp,
                modifier = Modifier
                    .widthIn(max = 280.dp)
                    .clip(bubbleShape)
                    .background(bubbleColor)
                    .border(width = 1.dp, brush = bubbleBorder, shape = bubbleShape)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (message.isOutgoing) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Зашифровано",
                            tint = NeonCyan,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(text = message.text, color = TextPrimary, style = MaterialTheme.typography.bodyMedium)
                }
            }
            val statusLabel = if (message.isOutgoing) {
                when (message.outboxStatus) {
                    "PENDING_SEND" -> " • Ожидает отправки"
                    "SENDING" -> " • Отправляется"
                    "FAILED" -> " • Ошибка отправки"
                    "SENT" -> " • Отправлено"
                    else -> ""
                }
            } else ""
            Text(
                text = message.time + statusLabel,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp)
            )
        }
    }
}
