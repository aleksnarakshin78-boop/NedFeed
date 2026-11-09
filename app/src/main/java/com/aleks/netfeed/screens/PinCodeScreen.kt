package com.aleks.netfeed.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.ui.theme.EmeraldAccent
import com.aleks.netfeed.ui.theme.IndigoPrimary
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val CONTACTS_FILE_NAME = "contacts.dat"
private val PIN_SALT = "NetFeedSalt2026".toByteArray(Charsets.UTF_8)

@Composable
fun PinCodeScreen(
    onPinVerified: () -> Unit,
    onSetupRequired: () -> Unit
) {
    val context = LocalContext.current
    var pinInput by remember { mutableStateOf("") }
    var firstPinAttempt by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("Неверный ПИН-код") }

    val shakeOffset = remember { Animatable(0f) }
    val coroutineScope = rememberCoroutineScope()

    // Динамическая проверка наличия локального файла контактов на диске
    val fileExists = remember {
        context.getFileStreamPath(CONTACTS_FILE_NAME)?.exists() == true
    }

    // Текстовое сопровождение в зависимости от режима (Вход или установка ПИН-кода)
    val titleText = when {
        fileExists -> "Код доступа"
        firstPinAttempt == null -> "Придумайте ПИН-код"
        else -> "Подтвердите ПИН-код"
    }

    val subtitleText = when {
        fileExists -> "Введите 4-значный ПИН-код для расшифровки локального хранилища"
        firstPinAttempt == null -> "Создайте 4-значный ПИН-код для защиты ваших контактов NetFeed"
        else -> "Введите созданный ПИН-код еще раз для подтверждения"
    }

    fun triggerErrorShake(msg: String) {
        isError = true
        errorMessage = msg
        coroutineScope.launch {
            repeat(3) {
                shakeOffset.animateTo(20f, tween(50))
                shakeOffset.animateTo(-20f, tween(50))
            }
            shakeOffset.animateTo(0f, tween(50))
        }
        pinInput = ""
    }

    fun processPinInput(digit: String) {
        if (pinInput.length < 4) {
            pinInput += digit
            isError = false
        }

        if (pinInput.length == 4) {
            if (!fileExists) {
                // 1. Установка нового ПИН-кода при первом запуске
                if (firstPinAttempt == null) {
                    firstPinAttempt = pinInput
                    pinInput = ""
                } else {
                    if (pinInput == firstPinAttempt) {
                        // ПИН-код подтвержден -> перенаправление на создание профиля
                        onSetupRequired()
                    } else {
                        firstPinAttempt = null
                        triggerErrorShake("ПИН-коды не совпадают")
                    }
                }
            } else {
                // 2. Реальная проверка через PBKDF2 + AES-256-GCM расшифровку контактов
                coroutineScope.launch {
                    var pinKey: ByteArray? = null
                    try {
                        pinKey = EphemeralCryptoManager.deriveKeyFromPin(pinInput, PIN_SALT)

                        val encryptedData = context.openFileInput(CONTACTS_FILE_NAME).use { it.readBytes() }
                        EphemeralCryptoManager.decryptContactsFile(encryptedData, pinKey)

                        // Успешная расшифровка
                        onPinVerified()
                    } catch (e: Exception) {
                        // Ошибка верификации (неверный ПИН-код)
                        triggerErrorShake("Неверный ПИН-код")
                    } finally {
                        EphemeralCryptoManager.safeShred(pinKey)
                    }
                }
            }
        }
    }

    fun removeDigit() {
        if (pinInput.isNotEmpty()) {
            pinInput = pinInput.dropLast(1)
            isError = false
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Spacer(modifier = Modifier.height(40.dp))

            Column(
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(IndigoPrimary),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "ПИН-код",
                        tint = Color.White,
                        modifier = Modifier.size(36.dp)
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))

                Text(
                    text = titleText,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.onBackground
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )

                Spacer(modifier = Modifier.height(32.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.offset { IntOffset(shakeOffset.value.roundToInt(), 0) }
                ) {
                    for (i in 0 until 4) {
                        val isFilled = i < pinInput.length
                        val dotColor = when {
                            isError -> MaterialTheme.colorScheme.error
                            isFilled -> EmeraldAccent
                            else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                        }

                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(if (isFilled || isError) dotColor else Color.Transparent)
                                .border(
                                    width = 2.dp,
                                    color = dotColor,
                                    shape = CircleShape
                                )
                        )
                    }
                }

                AnimatedVisibility(
                    visible = isError,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 16.dp)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                val keyMatrix = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9"),
                    listOf("", "0", "back")
                )

                for (row in keyMatrix) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        for (key in row) {
                            when (key) {
                                "" -> Spacer(modifier = Modifier.size(72.dp))
                                "back" -> {
                                    Box(
                                        modifier = Modifier
                                            .size(72.dp)
                                            .clip(CircleShape)
                                            .clickable { removeDigit() },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.Backspace,
                                            contentDescription = "Стереть",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(26.dp)
                                        )
                                    }
                                }
                                else -> {
                                    Box(
                                        modifier = Modifier
                                            .size(72.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
                                            .clickable { processPinInput(key) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = key,
                                            style = MaterialTheme.typography.titleLarge.copy(
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 24.sp
                                            ),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
