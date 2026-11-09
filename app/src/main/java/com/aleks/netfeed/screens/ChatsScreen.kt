package com.aleks.netfeed.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.aleks.netfeed.ui.theme.AvatarColors
import com.aleks.netfeed.ui.theme.EmeraldAccent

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

    val clipboardManager = LocalClipboardManager.current
    var showAddDialog by remember { mutableStateOf(false) }
    var contactNameInput by remember { mutableStateOf("") }
    var hashIdInput by remember { mutableStateOf("") }

    // Состояния диалога смены ПИН-кода
    var showChangePinDialog by remember { mutableStateOf(false) }
    var changePinStep by remember { mutableStateOf(1) } // 1: Старый ПИН, 2: Новый ПИН, 3: Подтверждение
    var oldPinInput by remember { mutableStateOf("") }
    var newPinInput by remember { mutableStateOf("") }
    var confirmPinInput by remember { mutableStateOf("") }
    var changePinError by remember { mutableStateOf<String?>(null) }
    var tempContactsJson by remember { mutableStateOf("") }

    val isAddEnabled = contactNameInput.isNotBlank() && hashIdInput.isNotBlank()

    // Загрузка контактов с использованием сессионного ключа
    LaunchedEffect(Unit) {
        val sessionKey = EphemeralCryptoManager.getSessionPinKey()
        if (sessionKey != null && context.getFileStreamPath(CONTACTS_FILE_NAME)?.exists() == true) {
            try {
                val encryptedBytes = context.openFileInput(CONTACTS_FILE_NAME).use { it.readBytes() }
                EphemeralCryptoManager.decryptContactsFile(encryptedBytes, sessionKey)
            } catch (e: Exception) {
                // Игнорируем сбои чтения
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_shield_lock),
                                contentDescription = "NetFeed Logo",
                                tint = Color.Unspecified,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "NetFeed",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                },
                actions = {
                    // Кнопка вызова диалога смены ПИН-кода
                    IconButton(
                        onClick = {
                            showChangePinDialog = true
                            changePinStep = 1
                            oldPinInput = ""
                            newPinInput = ""
                            confirmPinInput = ""
                            changePinError = null
                            tempContactsJson = ""
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Сменить ПИН-код",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.padding(end = 16.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(EmeraldAccent)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = userHashId,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    contactNameInput = ""
                    hashIdInput = ""
                    showAddDialog = true
                },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = Color.White,
                shape = RoundedCornerShape(18.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "Добавить контакт",
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    ) { innerPadding ->
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            color = MaterialTheme.colorScheme.background
        ) {
            if (chatsList.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Нет активных чатов.\nНажмите +, чтобы добавить контакт.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                            onClick = { onChatClick(chat) }
                        )
                    }
                }
            }
        }
    }

    // 1. Пошаговое диалоговое окно безопасной смены ПИН-кода с верификацией
    if (showChangePinDialog) {
        AlertDialog(
            onDismissRequest = {
                showChangePinDialog = false
                tempContactsJson = ""
            },
            icon = {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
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
                    )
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
                        placeholder = { Text("••••") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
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
                                    // Проверка старого ПИН-кода считыванием базы contacts.dat
                                    oldKey = EphemeralCryptoManager.deriveKeyFromPin(oldPinInput.trim())
                                    if (context.getFileStreamPath(CONTACTS_FILE_NAME)?.exists() == true) {
                                        val encryptedBytes = context.openFileInput(CONTACTS_FILE_NAME).use { it.readBytes() }
                                        tempContactsJson = EphemeralCryptoManager.decryptContactsFile(encryptedBytes, oldKey)
                                    } else {
                                        tempContactsJson = serializeChatsToJson(chatsList)
                                    }
                                    // Успешно -> переход к шагу 2
                                    changePinStep = 2
                                    changePinError = null
                                } catch (e: Exception) {
                                    changePinError = "Неверный старый ПИН-код"
                                } finally {
                                    // 2. Очистка временного старого ключа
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
                                        // Перешифровываем контакты из RAM новым ключом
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
                                        // Очистка временных промежуточных массивов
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
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = if (changePinStep < 3) "Далее" else "Сохранить",
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showChangePinDialog = false
                        tempContactsJson = ""
                    }
                ) {
                    Text("Отмена")
                }
            },
            shape = RoundedCornerShape(24.dp)
        )
    }

    // Диалоговое окно добавления контакта
    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Default.PersonAdd,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = {
                Text(
                    text = "Добавить контакт",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold
                    )
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "Введите данные собеседника или скопируйте его Хеш-ID из буфера обмена.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    OutlinedTextField(
                        value = contactNameInput,
                        onValueChange = { contactNameInput = it },
                        label = { Text("Имя контакта") },
                        placeholder = { Text("Например: Анна") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Person,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = hashIdInput,
                        onValueChange = { hashIdInput = it },
                        label = { Text("Хеш-ID контакта") },
                        placeholder = { Text("#A8F3B91C") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Tag,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedButton(
                        onClick = {
                            val clipText = clipboardManager.getText()?.text
                            if (!clipText.isNullOrBlank()) {
                                val trimmed = clipText.trim()
                                hashIdInput = if (trimmed.startsWith("#")) trimmed else "#$trimmed"
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentPaste,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Вставить ID из буфера",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold
                            )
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
                            showAddDialog = false
                        }
                    },
                    enabled = isAddEnabled,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Добавить", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showAddDialog = false }
                ) {
                    Text("Отмена")
                }
            },
            shape = RoundedCornerShape(24.dp)
        )
    }
}

@Composable
fun ChatItemCard(
    chat: ChatItem,
    onClick: () -> Unit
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
            .clickable { onClick() },
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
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
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    Text(
                        text = chat.time,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                                .background(MaterialTheme.colorScheme.primary),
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
