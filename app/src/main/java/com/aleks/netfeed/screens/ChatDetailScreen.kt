package com.aleks.netfeed.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.network.NetFeedNetworkService
import com.aleks.netfeed.ui.theme.AvatarColors
import com.aleks.netfeed.ui.theme.EmeraldAccent
import com.aleks.netfeed.ui.theme.IndigoPrimaryDark
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// 1. Реальный URL-тайник (публичный сетевой шлюз)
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
    // Демонстрационные сообщения сессии
    val messages = remember {
        mutableStateListOf(
            Message(
                id = "1",
                text = "Привет! Как продвигается разработка NetFeed?",
                time = "14:30",
                isOutgoing = false
            ),
            Message(
                id = "2",
                text = "Привет, $contactName! Всё отлично, создаем современный UI с надежным шифрованием.",
                time = "14:31",
                isOutgoing = true
            ),
            Message(
                id = "3",
                text = "Замечательно! Выглядит очень премиально и стильно 🚀",
                time = "14:32",
                isOutgoing = false
            )
        )
    }

    var inputText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    // 1. Автоматический вызов клавиатуры при входе в чат
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    // Прокрутка списка вниз при добавлении сообщений
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    // Фоновый прием сообщений (Polling каждые 5 секунд)
    LaunchedEffect(Unit) {
        while (true) {
            delay(5000)
            try {
                // Генерируем наш собственный текущий слепой тег
                val myCurrentTag = EphemeralCryptoManager.generateRecipientTag(userHashId)

                // Загружаем контент из сетевого шлюза
                val rawContent = NetFeedNetworkService.fetchStegoMessages(GATEWAY_URL)

                if (rawContent.isNotBlank()) {
                    // Проходимся по строкам контента
                    for (line in rawContent.lines()) {
                        // Извлекаем стеганографию через Regex
                        val stegoText = EphemeralCryptoManager.extractMessageForMe(line, myCurrentTag)

                        if (!stegoText.isNullOrBlank()) {
                            // а) Декодируем камуфляжные предложения в ByteArray
                            val encryptedBytes = EphemeralCryptoManager.steganographyDecode(stegoText)

                            val myKeyPair = EphemeralCryptoManager.generateEphemeralKeyPair()
                            val peerPublicKeyBytes = EphemeralCryptoManager.getPeerPublicKeyBytes(contactHashId)
                            var sharedSecret: ByteArray? = null

                            try {
                                // б) Вычисляем общий секрет и расшифровываем сообщение
                                sharedSecret = EphemeralCryptoManager.computeSharedSecret(
                                    privateKeyBytes = myKeyPair.privateKeyBytes,
                                    publicKeyBytes = peerPublicKeyBytes
                                )

                                val decryptedText = EphemeralCryptoManager.decryptMessage(
                                    encryptedData = encryptedBytes,
                                    sharedSecret = sharedSecret
                                )

                                // в) Добавляем открытый текст в входящие баблы UI
                                val currentTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                                val incomingMessage = Message(
                                    id = System.currentTimeMillis().toString(),
                                    text = decryptedText,
                                    time = currentTime,
                                    isOutgoing = false
                                )
                                messages.add(incomingMessage)
                                listState.animateScrollToItem(messages.size - 1)

                            } finally {
                                // Затирание RAM после расшифровки
                                EphemeralCryptoManager.safeShred(
                                    myKeyPair.privateKeyBytes,
                                    myKeyPair.publicKeyBytes,
                                    peerPublicKeyBytes,
                                    sharedSecret,
                                    encryptedBytes
                                )
                                myKeyPair.shred()
                            }
                            break
                        }
                    }
                }
            } catch (e: Exception) {
                // Игнорируем сетевые сбои опроса
            }
        }
    }

    /**
     * Полное снятие заглушек в sendMessage():
     * - Использование РЕАЛЬНОГО публичного ключа получателя из contactHashId.
     * - Отправка сформированного пакета "ТЕГ: Стеганография" на GATEWAY_URL.
     * - Добавление текста в UI и мгновенная очистка RAM в finally (safeShred).
     */
    fun sendMessage() {
        val trimmed = inputText.trim()
        if (trimmed.isEmpty()) return

        // 1. Генерация одноразовой пары ключей отправляющего сеанса (ECDH)
        val myKeyPair = EphemeralCryptoManager.generateEphemeralKeyPair()

        // 2. Получение РЕАЛЬНОГО публичного ключа получателя из карточки контакта
        val peerPublicKeyBytes = EphemeralCryptoManager.getPeerPublicKeyBytes(contactHashId)

        var sharedSecret: ByteArray? = null
        var encryptedBytes: ByteArray? = null

        try {
            // Вычисление общего секрета
            sharedSecret = EphemeralCryptoManager.computeSharedSecret(
                privateKeyBytes = myKeyPair.privateKeyBytes,
                publicKeyBytes = peerPublicKeyBytes
            )

            // Шифрование (AES-256-GCM)
            encryptedBytes = EphemeralCryptoManager.encryptMessage(
                text = trimmed,
                sharedSecret = sharedSecret
            )

            // Лингвистическая стеганография
            val stegoPayloadForNetwork = EphemeralCryptoManager.steganographyEncode(encryptedBytes)

            // Генерация слепого тега для получателя
            val recipientTag = EphemeralCryptoManager.generateRecipientTag(contactHashId)

            // Реальная отправка в сетевой шлюз GATEWAY_URL
            coroutineScope.launch {
                NetFeedNetworkService.postStegoMessage(
                    targetUrl = GATEWAY_URL,
                    stegoText = "$recipientTag: $stegoPayloadForNetwork"
                )
            }

            // Добавление открытого текста в UI-бабл для себя
            val currentTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            val newMessage = Message(
                id = System.currentTimeMillis().toString(),
                text = trimmed,
                time = currentTime,
                isOutgoing = true
            )
            messages.add(newMessage)
            inputText = ""

            coroutineScope.launch {
                listState.animateScrollToItem(messages.size - 1)
            }

        } finally {
            // Очистка RAM через safeShred
            EphemeralCryptoManager.safeShred(
                myKeyPair.privateKeyBytes,
                myKeyPair.publicKeyBytes,
                peerPublicKeyBytes,
                sharedSecret,
                encryptedBytes
            )
            myKeyPair.shred()
        }
    }

    val avatarColorIndex = remember(contactName) {
        kotlin.math.abs(contactName.hashCode()) % AvatarColors.size
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Назад",
                            tint = MaterialTheme.colorScheme.onSurface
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
                                text = contactName.firstOrNull()?.uppercase() ?: "?",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                color = Color.White
                            )
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column {
                            Text(
                                text = contactName,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = EmeraldAccent,
                                    modifier = Modifier.size(10.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "E2E Зашифровано",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EmeraldAccent
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 8.dp,
                shadowElevation = 8.dp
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
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                            .focusRequester(focusRequester),
                        placeholder = { Text("Сообщение...") },
                        singleLine = false,
                        maxLines = 4,
                        shape = RoundedCornerShape(24.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { sendMessage() })
                    )

                    IconButton(
                        onClick = { sendMessage() },
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(
                                if (inputText.isNotBlank()) IndigoPrimaryDark
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Отправить",
                            tint = if (inputText.isNotBlank()) Color.White
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            color = MaterialTheme.colorScheme.background
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 16.dp, horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(
                    items = messages,
                    key = { it.id }
                ) { message ->
                    // 2. Анимация появления сообщений (fadeIn + slideInVertically)
                    AnimatedVisibility(
                        visible = true,
                        enter = fadeIn(animationSpec = tween(300)) + slideInVertically(
                            animationSpec = tween(300),
                            initialOffsetY = { it / 2 }
                        )
                    ) {
                        MessageBubble(message = message)
                    }
                }
            }
        }
    }
}

@Composable
fun MessageBubble(message: Message) {
    val alignment = if (message.isOutgoing) Alignment.CenterEnd else Alignment.CenterStart
    val bubbleColor = if (message.isOutgoing) {
        IndigoPrimaryDark
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }

    val textColor = if (message.isOutgoing) Color.White else MaterialTheme.colorScheme.onSurface
    val timeColor = if (message.isOutgoing) Color.White.copy(alpha = 0.7f) else MaterialTheme.colorScheme.onSurfaceVariant

    val bubbleShape = if (message.isOutgoing) {
        RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 4.dp)
    } else {
        RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 4.dp, bottomEnd = 20.dp)
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = alignment
    ) {
        Surface(
            shape = bubbleShape,
            color = bubbleColor,
            tonalElevation = 1.dp,
            shadowElevation = 1.dp,
            modifier = Modifier.widthIn(max = 280.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = textColor
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = message.time,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = timeColor,
                    modifier = Modifier.align(Alignment.End)
                )
            }
        }
    }
}
