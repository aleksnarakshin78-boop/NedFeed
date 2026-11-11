package com.aleks.netfeed.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.crypto.EphemeralKeyPair
import com.aleks.netfeed.network.NetFeedNetworkService
import com.aleks.netfeed.ui.theme.AvatarColors
import com.aleks.netfeed.ui.theme.EmeraldAccent
import com.aleks.netfeed.ui.theme.IndigoPrimaryDark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val GATEWAY_URL = "https://httpbin.org/anything"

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
    // Состояние видимости диалога управления RAM
    var showSecurityDialog by remember { mutableStateOf(false) }

    val messages = remember { mutableStateListOf<Message>() }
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
                val myCurrentTag = EphemeralCryptoManager.generateRecipientTag(userHashId)
                val rawContent = NetFeedNetworkService.fetchStegoMessages(GATEWAY_URL)

                if (rawContent.isNotBlank()) {
                    for (line in rawContent.lines()) {
                        val stegoText = EphemeralCryptoManager.extractMessageForMe(line, myCurrentTag)
                        if (!stegoText.isNullOrBlank()) {
                            val encryptedBytes = EphemeralCryptoManager.steganographyDecode(stegoText)
                            val myKeyPair = EphemeralCryptoManager.generateEphemeralKeyPair()

                            val peerPublicKeyBytes = contactHashId.trim().removePrefix("#").toByteArray(Charsets.UTF_8)
                            var sharedSecret: ByteArray? = null

                            try {
                                sharedSecret = EphemeralCryptoManager.computeSharedSecret(
                                    privateKeyBytes = myKeyPair.privateKeyBytes,
                                    publicKeyBytes = peerPublicKeyBytes
                                )

                                val decryptedText = EphemeralCryptoManager.decryptMessage(
                                    encryptedData = encryptedBytes,
                                    sharedSecret = sharedSecret
                                )

                                val currentTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                                messages.add(
                                    Message(
                                        id = System.currentTimeMillis().toString(),
                                        text = decryptedText,
                                        time = currentTime,
                                        isOutgoing = false
                                    )
                                )
                            } catch (e: Exception) {
                                android.util.Log.e("NetFeedCrypto", "Ошибка дешифровки пакета: ${e.message}")
                            } finally {
                                EphemeralCryptoManager.safeShred(myKeyPair.privateKeyBytes, myKeyPair.publicKeyBytes, sharedSecret, encryptedBytes)
                                myKeyPair.shred()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("NetFeedNetwork", "Ошибка сети при опросе: ${e.message}")
            }
        }
    }

    // 2. Исправление sendMessage(): полная асинхронность и изоляция ошибок
    fun sendMessage() {
        val trimmed = inputText.trim()
        if (trimmed.isEmpty()) return

        val messageId = System.currentTimeMillis().toString()
        val currentTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

        // 1. Асинхронное выполнение всей цепочки шифрования и сетевой отправки на Dispatchers.IO
        coroutineScope.launch(Dispatchers.IO) {
            var myKeyPair: EphemeralKeyPair? = null
            var sharedSecret: ByteArray? = null
            var encryptedBytes: ByteArray? = null

            try {
                myKeyPair = EphemeralCryptoManager.generateEphemeralKeyPair()
                val peerPublicKeyBytes = EphemeralCryptoManager.getPeerPublicKeyBytes(contactHashId)

                sharedSecret = EphemeralCryptoManager.computeSharedSecret(
                    privateKeyBytes = myKeyPair.privateKeyBytes,
                    publicKeyBytes = peerPublicKeyBytes
                )

                encryptedBytes = EphemeralCryptoManager.encryptMessage(
                    text = trimmed,
                    sharedSecret = sharedSecret
                )

                val stegoPayloadForNetwork = EphemeralCryptoManager.steganographyEncode(encryptedBytes)
                val recipientTag = EphemeralCryptoManager.generateRecipientTag(contactHashId)

                NetFeedNetworkService.postStegoMessage(GATEWAY_URL, "$recipientTag: $stegoPayloadForNetwork")

            } catch (e: Exception) {
                android.util.Log.e("NetFeedNetwork", "Сбой при отправке пакета: ${e.message}")
            } finally {
                if (myKeyPair != null) {
                    EphemeralCryptoManager.safeShred(myKeyPair.privateKeyBytes, myKeyPair.publicKeyBytes, sharedSecret, encryptedBytes)
                    myKeyPair.shred()
                }
            }
        }

        // 2. Мгновенная отрисовка сообщения в UI вне корутины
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
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Назад"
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
                                            AvatarColors[avatarColorIndex].copy(alpha = 0.7f)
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
                            Text(text = contactName, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(EmeraldAccent))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "в сети • #$contactHashId",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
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
                            tint = EmeraldAccent
                        )
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 8.dp,
                modifier = Modifier.fillMaxWidth().navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        placeholder = { Text("Сообщение...") },
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp)
                            .focusRequester(focusRequester),
                        shape = RoundedCornerShape(24.dp),
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { sendMessage() }),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = Color.Transparent
                        )
                    )
                    IconButton(
                        onClick = { sendMessage() },
                        enabled = inputText.trim().isNotEmpty(),
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(
                                if (inputText.trim().isNotEmpty()) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            )
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Отправить",
                            tint = if (inputText.trim().isNotEmpty()) Color.White
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        )
                    }
                }
            }
        },
        modifier = Modifier.imePadding()
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background),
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

    // Реализация AlertDialog (Material 3) управления RAM
    if (showSecurityDialog) {
        AlertDialog(
            onDismissRequest = { showSecurityDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = {
                Text(
                    text = "Криптографический статус",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold
                    )
                )
            },
            text = {
                Text(
                    text = "Сессия: X25519 + AES-256-GCM\nRAM статус: Защищено\n\nВнимание: Экстренное затирание мгновенно уничтожит ключи текущей сессии в оперативной памяти. Переписка в этом окне будет заблокирована до перезапуска чата.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        // а) Принудительное уничтожение локальных массивов байт ключей текущей сессии
                        EphemeralCryptoManager.clearSessionPinKey()

                        // б) Полная очистка списка сообщений
                        messages.clear()

                        // в) Сброс текста и закрытие диалога
                        inputText = ""
                        showSecurityDialog = false

                        // г) Возврат в список контактов
                        onBackClick()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Экстренно затереть RAM", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showSecurityDialog = false }
                ) {
                    Text("Отмена")
                }
            },
            shape = RoundedCornerShape(24.dp)
        )
    }
}

@Composable
fun MessageBubble(message: Message) {
    val alignment = if (message.isOutgoing) Alignment.CenterEnd else Alignment.CenterStart
    val bubbleColor = if (message.isOutgoing) IndigoPrimaryDark else MaterialTheme.colorScheme.surfaceVariant
    val textColor = if (message.isOutgoing) Color.White else MaterialTheme.colorScheme.onSurface
    val shape = if (message.isOutgoing) RoundedCornerShape(16.dp, 16.dp, 2.dp, 16.dp)
    else RoundedCornerShape(16.dp, 16.dp, 16.dp, 2.dp)
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = alignment
    ) {
        Column(horizontalAlignment = if (message.isOutgoing) Alignment.End else Alignment.Start) {
            Surface(
                color = bubbleColor,
                shape = shape,
                shadowElevation = 1.dp,
                modifier = Modifier.widthIn(max = 280.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (message.isOutgoing) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Зашифровано",
                            tint = Color.White.copy(alpha = 0.6f),
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(text = message.text, color = textColor, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text(
                text = message.time,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp)
            )
        }
    }
}
