package com.aleks.netfeed.screens

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aleks.netfeed.R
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
import kotlinx.coroutines.delay

private const val CONTACTS_FILE_NAME = "contacts.dat"

data class ChatItem(
    val id: String,
    val name: String,
    val hashId: String,
    val lastMessage: String,
    val time: String,
    val unreadCount: Int = 0
)

private fun serializeChatsToJson(chats: List<ChatItem>): String {
    val sb = StringBuilder()
    sb.append("[")
    chats.forEachIndexed { index, chat ->
        val safeName = chat.name.replace("\"", "\\\"")
        val safeHash = chat.hashId.replace("\"", "\\\"")
        val safeLastMsg = chat.lastMessage.replace("\"", "\\\"")
        val safeTime = chat.time.replace("\"", "\\\"")
        sb.append("""{"id":"${chat.id}","name":"$safeName","hashId":"$safeHash","lastMessage":"$safeLastMsg","time":"$safeTime","unreadCount":${chat.unreadCount}}""")
        if (index < chats.size - 1) sb.append(",")
    }
    sb.append("]")
    return sb.toString()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatsScreen(
    userHashId: String,
    onChatClick: (ChatItem) -> Unit
) {
    val context = LocalContext.current
    val chatsList = remember { mutableStateListOf<ChatItem>() }

    // Отслеживание статуса подключения к серверу ntfy.sh
    var isServerConnected by remember { mutableStateOf(false) }

    val clipboardManager = LocalClipboardManager.current
    var showAddDialog by remember { mutableStateOf(false) }
    var contactNameInput by remember { mutableStateOf("") }
    var hashIdInput by remember { mutableStateOf("") }
    var addContactError by remember { mutableStateOf<String?>(null) }

    // Состояние для подтверждения удаления контакта при долгом нажатии
    var chatToDelete by remember { mutableStateOf<ChatItem?>(null) }

    // Состояние для экстренной зачистки данных
    var showPanicWipeDialog by remember { mutableStateOf(false) }

    // Состояния диалога смены ПИН-кода
    var showChangePinDialog by remember { mutableStateOf(false) }
    var changePinStep by remember { mutableStateOf(1) }
    var oldPinInput by remember { mutableStateOf("") }
    var newPinInput by remember { mutableStateOf("") }
    var confirmPinInput by remember { mutableStateOf("") }
    var changePinError by remember { mutableStateOf<String?>(null) }
    var tempContactsJson by remember { mutableStateOf("") }

    val isAddEnabled = contactNameInput.isNotBlank() && hashIdInput.isNotBlank()

    // Фоновый опрос статуса подключения к ntfy.sh каждые 10 секунд
    LaunchedEffect(Unit) {
        while (true) {
            isServerConnected = NetFeedNetworkService.checkServerConnection()
            delay(10_000)
        }
    }

    // Загрузка и парсинг контактов с использованием сессионного ключа
    LaunchedEffect(Unit) {
        val sessionKey = EphemeralCryptoManager.getSessionPinKey()
        if (sessionKey != null && context.getFileStreamPath(CONTACTS_FILE_NAME)?.exists() == true) {
            try {
                val encryptedBytes = context.openFileInput(CONTACTS_FILE_NAME).use { it.readBytes() }
                val decryptedJson = EphemeralCryptoManager.decryptContactsFile(encryptedBytes, sessionKey)
                if (decryptedJson.isNotBlank() && decryptedJson.startsWith("[")) {
                    chatsList.clear()
                    val rawItems = decryptedJson.removePrefix("[").removeSuffix("]").split("},")
                    rawItems.forEach { rawItem ->
                        if (rawItem.isNotBlank()) {
                            val cleanItem = if (rawItem.endsWith("}")) rawItem else "$rawItem}"
                            val id = cleanItem.substringAfter("\"id\":\"").substringBefore("\"")
                            val name = cleanItem.substringAfter("\"name\":\"").substringBefore("\"")
                            val hashId = cleanItem.substringAfter("\"hashId\":\"").substringBefore("\"")
                            val lastMsg = cleanItem.substringAfter("\"lastMessage\":\"").substringBefore("\"")
                            val time = cleanItem.substringAfter("\"time\":\"").substringBefore("\"")
                            val unreadStr = cleanItem.substringAfter("\"unreadCount\":").substringBefore("}")
                            val unreadCount = unreadStr.toIntOrNull() ?: 0

                            if (id.isNotBlank() && name.isNotBlank() && hashId.isNotBlank()) {
                                chatsList.add(
                                    ChatItem(
                                        id = id,
                                        name = name,
                                        hashId = hashId,
                                        lastMessage = if (lastMsg.isBlank()) "Связь установлена. Сообщения защищены." else lastMsg,
                                        time = if (time.isBlank()) "Только что" else time,
                                        unreadCount = unreadCount
                                    )
                                )
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("NetFeedStorage", "Ошибка чтения контактов: ${e.message}")
            }
        }
    }

    Scaffold(
        containerColor = CyberBackground,
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Логотип в неоновой градиентной обводке
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF13182B))
                                .border(
                                    width = 1.5.dp,
                                    brush = Brush.linearGradient(listOf(NeonCyan, NeonMagenta)),
                                    shape = CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_shield_lock),
                                contentDescription = "NetFeed Logo",
                                tint = NeonCyan,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "NetFeed",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                                letterSpacing = 0.5.sp
                            ),
                            color = TextPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                },
                actions = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(end = 8.dp)
                    ) {
                        // 1. Слева: Красная тревожная кнопка экстренного удаления
                        IconButton(
                            onClick = { showPanicWipeDialog = true },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteForever,
                                contentDescription = "Экстренная зачистка",
                                tint = Color(0xFFFF3B30),
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        // 2. Справа: Вертикальная колонка с бейджем ID сверху и индикатором сети снизу
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            // Верх: Бейдж с личным Хэш-ID (#N82X9A10)
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFF13182B),
                                border = androidx.compose.foundation.BorderStroke(
                                    width = 1.dp,
                                    color = NeonGreen.copy(alpha = 0.6f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(NeonGreen)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = userHashId,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 10.sp
                                        ),
                                        color = NeonGreen
                                    )
                                }
                            }

                            // Низ: Индикатор сети ONLINE / OFFLINE
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFF13182B),
                                border = androidx.compose.foundation.BorderStroke(
                                    width = 1.dp,
                                    color = if (isServerConnected) NeonGreen.copy(alpha = 0.5f) else Color.Gray.copy(alpha = 0.3f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .then(
                                                if (isServerConnected) {
                                                    Modifier
                                                        .background(NeonGreen)
                                                        .drawBehind {
                                                            drawCircle(
                                                                color = NeonGreen.copy(alpha = 0.4f),
                                                                radius = size.minDimension * 1.1f
                                                            )
                                                        }
                                                } else {
                                                    Modifier.background(Color(0xFF555E75))
                                                }
                                            )
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (isServerConnected) "ONLINE" else "OFFLINE",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 9.sp
                                        ),
                                        color = if (isServerConnected) NeonGreen else TextSecondary
                                    )
                                }
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = CyberBackground
                )
            )
        },
        floatingActionButton = {
            // Кнопка добавления чата (FAB): скругленный квадрат (18.dp) с фирменным неоновым градиентом
            FloatingActionButton(
                onClick = {
                    contactNameInput = ""
                    hashIdInput = ""
                    addContactError = null
                    showAddDialog = true
                },
                containerColor = Color.Transparent,
                contentColor = Color.White,
                shape = RoundedCornerShape(18.dp),
                elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .background(
                            brush = Brush.horizontalGradient(listOf(NeonCyan, NeonMagenta)),
                            shape = RoundedCornerShape(18.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Добавить контакт",
                        tint = Color.White,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
        }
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
            if (chatsList.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Нет активных чатов.\nНажмите +, чтобы добавить контакт.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 12.dp, horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(
                        items = chatsList,
                        key = { it.id }
                    ) { chat ->
                        ChatItemCard(
                            chat = chat,
                            onClick = { onChatClick(chat) },
                            onLongClick = { chatToDelete = chat }
                        )
                    }
                }
            }
        }
    }

    // Диалог подтверждения полной экстренной зачистки данных
    if (showPanicWipeDialog) {
        AlertDialog(
            onDismissRequest = { showPanicWipeDialog = false },
            containerColor = Color(0xFF13182B).copy(alpha = 0.92f),
            icon = {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF13182B))
                        .border(
                            width = 1.5.dp,
                            color = Color(0xFFFF3B30),
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteForever,
                        contentDescription = null,
                        tint = Color(0xFFFF3B30)
                    )
                }
            },
            title = {
                Text(
                    text = "Экстренная зачистка?",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = TextPrimary
                )
            },
            text = {
                Text(
                    text = "Будет вызвана полная зачистка ключей в RAM, удален файл contacts.dat и очищен список контактов.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        try {
                            context.deleteFile(CONTACTS_FILE_NAME)
                        } catch (e: Exception) {
                            // Игнорируем
                        }
                        EphemeralCryptoManager.clearSessionPinKey()
                        chatsList.clear()
                        showPanicWipeDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFFF3B30)
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Экстренно затереть", fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showPanicWipeDialog = false }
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

    // 1. Диалог подтверждения удаления контакта при долгом нажатии
    if (chatToDelete != null) {
        AlertDialog(
            onDismissRequest = { chatToDelete = null },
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
                        imageVector = Icons.Default.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            },
            title = {
                Text(
                    text = "Удалить контакт?",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = TextPrimary
                )
            },
            text = {
                Text(
                    text = "Вы действительно хотите удалить ${chatToDelete!!.name} из списка контактов?",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val target = chatToDelete
                        if (target != null) {
                            chatsList.remove(target)
                            val sessionKey = EphemeralCryptoManager.getSessionPinKey()
                            if (sessionKey != null) {
                                try {
                                    val json = serializeChatsToJson(chatsList)
                                    val encryptedBytes = EphemeralCryptoManager.encryptContactsFile(json, sessionKey)
                                    context.openFileOutput(CONTACTS_FILE_NAME, Context.MODE_PRIVATE).use { output ->
                                        output.write(encryptedBytes)
                                    }
                                } catch (e: Exception) {
                                    android.util.Log.e("NetFeedStorage", "Ошибка сохранения при удалении: ${e.message}")
                                }
                            }
                        }
                        chatToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Удалить", fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { chatToDelete = null }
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

    // 2. Пошаговое диалоговое окно безопасной смены ПИН-кода с эффектом стекла
    if (showChangePinDialog) {
        AlertDialog(
            onDismissRequest = {
                showChangePinDialog = false
                tempContactsJson = ""
            },
            containerColor = Color(0xFF13182B).copy(alpha = 0.92f),
            icon = {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF13182B))
                        .border(
                            width = 1.5.dp,
                            brush = Brush.linearGradient(listOf(NeonCyan, NeonMagenta)),
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = NeonCyan
                    )
                }
            },
            title = {
                Text(
                    text = when (changePinStep) {
                        1 -> "Введите старый ПИН-код"
                        2 -> "Придумайте новый ПИН-код"
                        else -> "Подтвердите новый ПИН-код"
                    },
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = TextPrimary
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = when (changePinStep) {
                            1 -> "Для безопасности подтвердите ваш действующий 4-значный ПИН-код."
                            2 -> "Введите новый 4-значный ПИН-код для защиты локальной базы."
                            else -> "Введите новый ПИН-код ещё раз для подтверждения."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )

                    val currentInputValue = when (changePinStep) {
                        1 -> oldPinInput
                        2 -> newPinInput
                        else -> confirmPinInput
                    }

                    OutlinedTextField(
                        value = currentInputValue,
                        onValueChange = { input ->
                            val filtered = input.filter { it.isDigit() }.take(4)
                            changePinError = null
                            when (changePinStep) {
                                1 -> oldPinInput = filtered
                                2 -> newPinInput = filtered
                                else -> confirmPinInput = filtered
                            }
                        },
                        label = {
                            Text(
                                when (changePinStep) {
                                    1 -> "Старый ПИН-код"
                                    2 -> "Новый ПИН-код"
                                    else -> "Повторите ПИН-код"
                                }
                            )
                        },
                        placeholder = { Text("••••", color = TextSecondary.copy(alpha = 0.5f)) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Color(0xFF13182B).copy(alpha = 0.6f),
                            unfocusedContainerColor = Color(0xFF13182B).copy(alpha = 0.6f),
                            focusedBorderColor = NeonCyan,
                            unfocusedBorderColor = Color(0xFF1E293B),
                            focusedLabelColor = NeonCyan,
                            unfocusedLabelColor = TextSecondary,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        )
                    )

                    if (changePinError != null) {
                        Text(
                            text = changePinError!!,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        when (changePinStep) {
                            1 -> {
                                var oldKey: ByteArray? = null
                                try {
                                    oldKey = EphemeralCryptoManager.deriveKeyFromPin(oldPinInput.trim())
                                    if (context.getFileStreamPath(CONTACTS_FILE_NAME)?.exists() == true) {
                                        val encryptedBytes = context.openFileInput(CONTACTS_FILE_NAME).use { it.readBytes() }
                                        tempContactsJson = EphemeralCryptoManager.decryptContactsFile(encryptedBytes, oldKey)
                                    } else {
                                        tempContactsJson = serializeChatsToJson(chatsList)
                                    }
                                    changePinStep = 2
                                    changePinError = null
                                } catch (e: Exception) {
                                    changePinError = "Неверный старый ПИН-код"
                                } finally {
                                    EphemeralCryptoManager.safeShred(oldKey)
                                }
                            }
                            2 -> {
                                if (newPinInput.length == 4) {
                                    changePinStep = 3
                                    changePinError = null
                                } else {
                                    changePinError = "ПИН-код должен состоять из 4 цифр"
                                }
                            }
                            3 -> {
                                if (confirmPinInput == newPinInput) {
                                    var newKey: ByteArray? = null
                                    try {
                                        newKey = EphemeralCryptoManager.initSessionPinKey(newPinInput.trim())
                                        val jsonToSave = if (tempContactsJson.isNotBlank()) tempContactsJson else serializeChatsToJson(chatsList)
                                        val encryptedBytes = EphemeralCryptoManager.encryptContactsFile(jsonToSave, newKey)

                                        context.openFileOutput(CONTACTS_FILE_NAME, Context.MODE_PRIVATE).use { output ->
                                            output.write(encryptedBytes)
                                        }
                                        tempContactsJson = ""
                                        showChangePinDialog = false
                                    } catch (e: Exception) {
                                        changePinError = "Ошибка смены ПИН-кода"
                                    } finally {
                                        EphemeralCryptoManager.safeShred(newKey)
                                    }
                                } else {
                                    changePinError = "Новые ПИН-коды не совпадают"
                                }
                            }
                        }
                    },
                    enabled = when (changePinStep) {
                        1 -> oldPinInput.length == 4
                        2 -> newPinInput.length == 4
                        3 -> confirmPinInput.length == 4
                        else -> false
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.Transparent,
                        disabledContainerColor = Color.White.copy(alpha = 0.08f)
                    ),
                    contentPadding = PaddingValues()
                ) {
                    Box(
                        modifier = Modifier
                            .background(
                                brush = if (when (changePinStep) {
                                        1 -> oldPinInput.length == 4
                                        2 -> newPinInput.length == 4
                                        3 -> confirmPinInput.length == 4
                                        else -> false
                                    }) Brush.horizontalGradient(listOf(NeonCyan, NeonMagenta))
                                else Brush.horizontalGradient(listOf(Color(0xFF334155), Color(0xFF1E293B))),
                                shape = RoundedCornerShape(12.dp)
                            )
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (changePinStep < 3) "Далее" else "Сохранить",
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showChangePinDialog = false
                        tempContactsJson = ""
                    }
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

    // 3. Диалоговое окно «Добавить контакт»: защита от добавления самого себя
    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = Color(0xFF13182B).copy(alpha = 0.92f),
            icon = {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF13182B))
                        .border(
                            width = 1.5.dp,
                            brush = Brush.linearGradient(listOf(NeonCyan, NeonMagenta)),
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PersonAdd,
                        contentDescription = null,
                        tint = NeonCyan
                    )
                }
            },
            title = {
                Text(
                    text = "Добавить контакт",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = TextPrimary
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "Введите данные собеседника или скопируйте его Хеш-ID из буфера обмена.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )

                    OutlinedTextField(
                        value = contactNameInput,
                        onValueChange = {
                            contactNameInput = it
                            addContactError = null
                        },
                        label = { Text("Имя контакта") },
                        placeholder = { Text("Например: Анна", color = TextSecondary.copy(alpha = 0.5f)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Person,
                                contentDescription = null,
                                tint = NeonSky
                            )
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Color(0xFF13182B).copy(alpha = 0.6f),
                            unfocusedContainerColor = Color(0xFF13182B).copy(alpha = 0.6f),
                            focusedBorderColor = NeonCyan,
                            unfocusedBorderColor = Color(0xFF1E293B),
                            focusedLabelColor = NeonCyan,
                            unfocusedLabelColor = TextSecondary,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        )
                    )

                    OutlinedTextField(
                        value = hashIdInput,
                        onValueChange = {
                            hashIdInput = it
                            addContactError = null
                        },
                        label = { Text("Хеш-ID контакта") },
                        placeholder = { Text("#A8F3B91C", color = TextSecondary.copy(alpha = 0.5f)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Tag,
                                contentDescription = null,
                                tint = NeonSky
                            )
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Color(0xFF13182B).copy(alpha = 0.6f),
                            unfocusedContainerColor = Color(0xFF13182B).copy(alpha = 0.6f),
                            focusedBorderColor = NeonCyan,
                            unfocusedBorderColor = Color(0xFF1E293B),
                            focusedLabelColor = NeonCyan,
                            unfocusedLabelColor = TextSecondary,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        )
                    )

                    if (addContactError != null) {
                        Text(
                            text = addContactError!!,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            val clipText = clipboardManager.getText()?.text
                            if (!clipText.isNullOrBlank()) {
                                val trimmed = clipText.trim()
                                hashIdInput = if (trimmed.startsWith("#")) trimmed else "#$trimmed"
                                addContactError = null
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, NeonSky.copy(alpha = 0.5f))
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentPaste,
                            contentDescription = null,
                            tint = NeonSky,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Вставить ID из буфера",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = NeonSky
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmedName = contactNameInput.trim()
                        val trimmedHash = hashIdInput.trim()

                        if (trimmedName.isNotEmpty() && trimmedHash.isNotEmpty()) {
                            // Защита от добавления самого себя
                            val cleanUserHash = userHashId.trim().replace("#", "").replace(" ", "").lowercase()
                            val cleanInputHash = trimmedHash.replace("#", "").replace(" ", "").lowercase()

                            if (cleanInputHash == cleanUserHash) {
                                addContactError = "Нельзя добавить свой собственный Хэш-ID"
                                return@Button
                            }

                            val formattedHash = if (trimmedHash.startsWith("#")) trimmedHash else "#$trimmedHash"
                            val newChat = ChatItem(
                                id = System.currentTimeMillis().toString(),
                                name = trimmedName,
                                hashId = formattedHash,
                                lastMessage = "Связь установлена. Сообщения защищены.",
                                time = "Только что"
                            )
                            chatsList.add(0, newChat)

                            val sessionKey = EphemeralCryptoManager.getSessionPinKey()
                            if (sessionKey != null) {
                                try {
                                    val json = serializeChatsToJson(chatsList)
                                    val encryptedBytes = EphemeralCryptoManager.encryptContactsFile(json, sessionKey)
                                    context.openFileOutput(CONTACTS_FILE_NAME, Context.MODE_PRIVATE).use { output ->
                                        output.write(encryptedBytes)
                                    }
                                } catch (e: Exception) {
                                    // Игнорируем файловые сбои
                                }
                            }

                            contactNameInput = ""
                            hashIdInput = ""
                            addContactError = null
                            showAddDialog = false
                        }
                    },
                    enabled = isAddEnabled,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.Transparent,
                        disabledContainerColor = Color.White.copy(alpha = 0.08f)
                    ),
                    contentPadding = PaddingValues()
                ) {
                    Box(
                        modifier = Modifier
                            .background(
                                brush = if (isAddEnabled) Brush.horizontalGradient(listOf(NeonCyan, NeonMagenta))
                                else Brush.horizontalGradient(listOf(Color(0xFF334155), Color(0xFF1E293B))),
                                shape = RoundedCornerShape(12.dp)
                            )
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Добавить", fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showAddDialog = false
                        addContactError = null
                    }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatItemCard(
    chat: ChatItem,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
) {
    val colorIndex = remember(chat.name) {
        kotlin.math.abs(chat.name.hashCode()) % AvatarColors.size
    }
    val mainAvatarColor = AvatarColors[colorIndex]
    val secondaryAvatarColor = AvatarColors[(colorIndex + 2) % AvatarColors.size]
    val firstChar = chat.name.firstOrNull()?.uppercase() ?: "?"

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .border(
                width = 1.dp,
                color = Color.White.copy(alpha = 0.08f),
                shape = RoundedCornerShape(18.dp)
            ),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = Color(0xFF13182B).copy(alpha = 0.85f)
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            colors = listOf(mainAvatarColor, secondaryAvatarColor)
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = firstChar,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 22.sp
                    ),
                    color = Color.White
                )
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = chat.name,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    Text(
                        text = chat.time,
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = chat.lastMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    if (chat.unreadCount > 0) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.horizontalGradient(listOf(NeonCyan, NeonMagenta))
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = chat.unreadCount.toString(),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp
                                ),
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}
