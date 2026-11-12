package com.aleks.netfeed.screens

import android.content.Context
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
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
import com.aleks.netfeed.network.NetFeedNetworkService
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Message(
    val id: String,
    val text: String,
    val time: String,
    val isOutgoing: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatDetailScreen(
    contactName: String,
    contactHashId: String,
    userNickname: String = "",
    userHashId: String = "",
    onBackClick: () -> Unit
) {
    val context = LocalContext.current

    // Состояние видимости диалога управления RAM
    var showSecurityDialog by remember { mutableStateOf(false) }

    val messages = remember { mutableStateListOf<Message>() }
    val processedStegoLines = remember { mutableStateListOf<String>() }
    var inputText by remember { mutableStateOf("") }

    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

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

    // Фоновый прием и расшифровка сообщений (Polling)
    LaunchedEffect(Unit) {
        while (true) {
            delay(5000)
            try {
                val effectiveUserId = userHashId.ifBlank { contactHashId }.replace("#", "").trim()
                val expectedTag = EphemeralCryptoManager.generateRecipientTag(effectiveUserId)
                val rawContent = NetFeedNetworkService.fetchStegoMessages(effectiveUserId)

                if (rawContent.isNotBlank()) {
                    for (line in rawContent.lines()) {
                        val cleanLine = line.trim()
                        if (cleanLine.isEmpty() || processedStegoLines.contains(cleanLine)) continue

                        // Проверяем совпадение либо по суточному тегу, либо по прямому ID получателя
                        if (cleanLine.contains(expectedTag, ignoreCase = true) || cleanLine.contains(effectiveUserId, ignoreCase = true)) {
                            val stegoText = cleanLine.substringAfterLast(":").trim()
                            if (stegoText.isNotBlank()) {
                                processedStegoLines.add(cleanLine)

                                // 1. Звук и вибрация при приеме нового сообщения
                                try {
                                    val notificationUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                                    val ringtone = RingtoneManager.getRingtone(context, notificationUri)
                                    ringtone?.play()

                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                                        vibratorManager.defaultVibrator.vibrate(VibrationEffect.createOneShot(200, VibrationEffect.DEFAULT_AMPLITUDE))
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
                                } catch (e: Exception) {
                                    android.util.Log.e("NetFeedNotification", "Ошибка оповещения: ${e.message}")
                                }

                                // 2. Дешифровка с использованием effectiveUserId
                                var sharedSecret: ByteArray? = null
                                var encryptedBytes: ByteArray? = null

                                try {
                                    encryptedBytes = EphemeralCryptoManager.steganographyDecode(stegoText)
                                    sharedSecret = EphemeralCryptoManager.deriveChannelSecret(effectiveUserId, contactHashId)

                                    val decryptedText = EphemeralCryptoManager.decryptMessage(
                                        encryptedData = encryptedBytes,
                                        sharedSecret = sharedSecret
                                    )

                                    val currentTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                                    val incomingMessage = Message(
                                        id = System.currentTimeMillis().toString(),
                                        text = decryptedText,
                                        time = currentTime,
                                        isOutgoing = false
                                    )
                                    messages.add(incomingMessage)

                                } catch (e: Exception) {
                                    android.util.Log.e("NetFeedCrypto", "Ошибка дешифровки пакета: ${e.message}")
                                } finally {
                                    EphemeralCryptoManager.safeShred(sharedSecret, encryptedBytes)
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("NetFeedNetwork", "Ошибка сети при опросе: ${e.message}")
            }
        }
    }

    // Исправление sendMessage(): детерминированный ключ канала
    fun sendMessage() {
        val trimmed = inputText.trim()
        if (trimmed.isEmpty()) return

        val messageId = System.currentTimeMillis().toString()
        val currentTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        val effectiveUserId = userHashId.ifBlank { contactHashId }.replace("#", "").trim()

        coroutineScope.launch(Dispatchers.IO) {
            var sharedSecret: ByteArray? = null
            var encryptedBytes: ByteArray? = null

            try {
                sharedSecret = EphemeralCryptoManager.deriveChannelSecret(effectiveUserId, contactHashId)

                encryptedBytes = EphemeralCryptoManager.encryptMessage(
                    text = trimmed,
                    sharedSecret = sharedSecret
                )

                val stegoPayloadForNetwork = EphemeralCryptoManager.steganographyEncode(encryptedBytes)
                val recipientTag = EphemeralCryptoManager.generateRecipientTag(contactHashId)

                NetFeedNetworkService.postStegoMessage(contactHashId, "$recipientTag: $stegoPayloadForNetwork")

            } catch (e: Exception) {
                android.util.Log.e("NetFeedNetwork", "Сбой при отправке пакета: ${e.message}")
            } finally {
                EphemeralCryptoManager.safeShred(sharedSecret, encryptedBytes)
            }
        }

        messages.add(
            Message(
                id = messageId,
                text = trimmed,
                time = currentTime,
                isOutgoing = true
            )
        )
        inputText = ""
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
                                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(NeonGreen))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "P2P стелс-канал • #${contactHashId.replace("#", "")}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = NeonGreen
                                )
                            }
                        }
                    }
                },
                actions = {
                    // Вызов диалога управления RAM в TopAppBar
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
                        placeholder = { Text("Сообщение...", color = TextSecondary.copy(alpha = 0.5f)) },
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
                        enabled = inputText.trim().isNotEmpty(),
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(
                                if (inputText.trim().isNotEmpty()) Brush.horizontalGradient(listOf(NeonCyan, NeonMagenta))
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

    // Реализация AlertDialog (Material 3) управления RAM в неоновом киберпанк стиле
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
                    text = "Сессия: X25519 + AES-256-GCM\nRAM статус: Защищено\n\nВнимание: Экстренное затирание мгновенно уничтожит ключи текущей сессии в оперативной памяти. Переписка в этом окне будет заблокирована до перезапуска чата.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        EphemeralCryptoManager.clearSessionPinKey()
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
                TextButton(
                    onClick = { showSecurityDialog = false }
                ) {
                    Text("Отмена", color = TextSecondary)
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
            Text(
                text = message.time,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp)
            )
        }
    }
}
