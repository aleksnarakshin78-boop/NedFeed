package com.aleks.netfeed.screens

import android.content.Context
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.ui.theme.CyberBackground
import com.aleks.netfeed.ui.theme.NeonCyan
import com.aleks.netfeed.ui.theme.NeonMagenta
import com.aleks.netfeed.ui.theme.TextPrimary
import com.aleks.netfeed.ui.theme.TextSecondary
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val CONTACTS_FILE_NAME = "contacts.dat"

@Composable
fun PinCodeScreen(
    onPinVerified: () -> Unit,
    onSetupRequired: () -> Unit
) {
    val context = LocalContext.current
    var pinInput by rememberSaveable { mutableStateOf("") }
    
    // Переменные для режима смены/установки ПИН-кода
    var verifiedOldPin by rememberSaveable { mutableStateOf<String?>(null) }
    var newPinAttempt by rememberSaveable { mutableStateOf<String?>(null) }
    
    var isError by rememberSaveable { mutableStateOf(false) }
    var errorMessage by rememberSaveable { mutableStateOf("Неверный ПИН-код") }

    val shakeOffset = remember { Animatable(0f) }
    val coroutineScope = rememberCoroutineScope()

    // Динамическая проверка наличия локального файла контактов на диске
    val fileExists = remember {
        context.getFileStreamPath(CONTACTS_FILE_NAME)?.exists() == true
    }

    // Режимы экрана:
    // 0 — Обычный вход
    // 1 — Ввод СТАРОГО ПИН-кода для верификации смены
    // 2 — Ввод НОВОГО ПИН-кода
    // 3 — Подтверждение нового ПИН-кода
    var currentMode by rememberSaveable {
        mutableStateOf(if (fileExists) 0 else 2)
    }

    DisposableEffect(Unit) {
        onDispose {
            pinInput = ""
            verifiedOldPin = null
            newPinAttempt = null
        }
    }

    // Динамические тексты заголовков
    val titleText = when (currentMode) {
        0 -> "Код доступа"
        1 -> "Введите СТАРЫЙ ПИН-код"
        2 -> "Придумайте новый ПИН-код"
        else -> "Подтвердите новый ПИН-код"
    }

    val subtitleText = when (currentMode) {
        0 -> "Введите 4-значный ПИН-код для расшифровки локального хранилища"
        1 -> "Для безопасности подтвердите ваш текущий ПИН-код"
        2 -> "Создайте 4-значный ПИН-код для защиты ваших контактов NetFeed"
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
            val enteredPin = pinInput.trim()
            when (currentMode) {
                0 -> {
                    // Обычный вход в приложение
                    coroutineScope.launch {
                        try {
                            val derivedKey = EphemeralCryptoManager.deriveKeyFromPin(enteredPin)
                            val encryptedData = context.openFileInput(CONTACTS_FILE_NAME).use { it.readBytes() }
                            EphemeralCryptoManager.decryptContactsFile(encryptedData, derivedKey)

                            // Успешный вход
                            EphemeralCryptoManager.initSessionPinKey(enteredPin)
                            EphemeralCryptoManager.ensureIdentityKeys(context)
                            pinInput = ""
                            verifiedOldPin = null
                            newPinAttempt = null
                            onPinVerified()
                        } catch (e: Exception) {
                            triggerErrorShake("Неверный ПИН-код")
                        }
                    }
                }

                1 -> {
                    // Шаг 1: Проверка старого ПИН-кода перед сменой
                    coroutineScope.launch {
                        try {
                            val derivedKey = EphemeralCryptoManager.deriveKeyFromPin(enteredPin)
                            val encryptedData = context.openFileInput(CONTACTS_FILE_NAME).use { it.readBytes() }
                            EphemeralCryptoManager.decryptContactsFile(encryptedData, derivedKey)

                            // Старый ПИН-код верен -> переходим к вводу нового
                            verifiedOldPin = enteredPin
                            pinInput = ""
                            currentMode = 2
                            isError = false
                        } catch (e: Exception) {
                            triggerErrorShake("Старый ПИН-код неверен!")
                        }
                    }
                }

                2 -> {
                    // Шаг 2: Ввод нового ПИН-кода
                    newPinAttempt = enteredPin
                    pinInput = ""
                    currentMode = 3
                    isError = false
                }

                3 -> {
                    // Шаг 3: Подтверждение нового ПИН-кода
                    if (enteredPin == newPinAttempt) {
                        coroutineScope.launch {
                            try {
                                if (!fileExists) {
                                    // Первичная установка при первом запуске
                                    val newKey = EphemeralCryptoManager.initSessionPinKey(enteredPin)
                                    val initialEncryptedBytes = EphemeralCryptoManager.encryptContactsFile("[]", newKey)
                                    context.openFileOutput(CONTACTS_FILE_NAME, Context.MODE_PRIVATE).use { output ->
                                        output.write(initialEncryptedBytes)
                                    }
                                    pinInput = ""
                                    verifiedOldPin = null
                                    newPinAttempt = null
                                    onSetupRequired()
                                } else {
                                    // Перешифрование существующей базы
                                    val oldKey = EphemeralCryptoManager.deriveKeyFromPin(verifiedOldPin!!)
                                    val encryptedData = context.openFileInput(CONTACTS_FILE_NAME).use { it.readBytes() }
                                    val decryptedJson = EphemeralCryptoManager.decryptContactsFile(encryptedData, oldKey)

                                    val newKey = EphemeralCryptoManager.initSessionPinKey(enteredPin)
                                    val newEncryptedBytes = EphemeralCryptoManager.encryptContactsFile(decryptedJson, newKey)

                                    context.openFileOutput(CONTACTS_FILE_NAME, Context.MODE_PRIVATE).use { output ->
                                        output.write(newEncryptedBytes)
                                    }
                                    pinInput = ""
                                    verifiedOldPin = null
                                    newPinAttempt = null
                                    onPinVerified()
                                }
                            } catch (e: Exception) {
                                triggerErrorShake("Ошибка сохранения ПИН-кода")
                            }
                        }
                    } else {
                        newPinAttempt = null
                        currentMode = 2
                        triggerErrorShake("ПИН-коды не совпадают")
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

    // Киберпанк фоновая обертка с мягким радиальным свечением
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CyberBackground)
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF3B0764).copy(alpha = 0.45f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.25f),
                        radius = size.width * 0.8f
                    )
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            NeonCyan.copy(alpha = 0.12f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.8f, size.height * 0.75f),
                        radius = size.width * 0.7f
                    )
                )
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Spacer(modifier = Modifier.height(30.dp))

            Column(
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Иконка замка: темный круг с неоновой градиентной обводкой и светящейся иконкой
                Box(
                    modifier = Modifier
                        .size(76.dp)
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
                        contentDescription = "ПИН-код",
                        tint = NeonCyan,
                        modifier = Modifier.size(38.dp)
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                Text(
                    text = titleText,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = TextPrimary
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )

                Spacer(modifier = Modifier.height(32.dp))

                // 4 индикатора ПИН-кода с неоновой обводкой и заливкой градиентом
                Row(
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.offset { IntOffset(shakeOffset.value.roundToInt(), 0) }
                ) {
                    for (i in 0 until 4) {
                        val isFilled = i < pinInput.length
                        val neonGradientBrush = Brush.horizontalGradient(listOf(NeonCyan, NeonMagenta))

                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .then(
                                    when {
                                        isError -> Modifier.background(MaterialTheme.colorScheme.error)
                                        isFilled -> Modifier.background(neonGradientBrush)
                                        else -> Modifier.background(Color.Transparent)
                                    }
                                )
                                .border(
                                    width = 1.5.dp,
                                    brush = if (isError) {
                                        SolidColor(MaterialTheme.colorScheme.error)
                                    } else {
                                        Brush.horizontalGradient(listOf(NeonCyan, NeonMagenta))
                                    },
                                    shape = CircleShape
                                )
                        )
                    }
                }

                // Сообщение об ошибке и кнопка переключения
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(top = 16.dp)
                ) {
                    AnimatedVisibility(
                        visible = isError,
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    if (fileExists) {
                        Spacer(modifier = Modifier.height(6.dp))
                        if (currentMode == 0) {
                            TextButton(
                                onClick = {
                                    currentMode = 1
                                    pinInput = ""
                                    isError = false
                                }
                            ) {
                                Text(
                                    text = "Сменить текущий ПИН-код",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = NeonCyan
                                )
                            }
                        } else {
                            TextButton(
                                onClick = {
                                    currentMode = 0
                                    pinInput = ""
                                    verifiedOldPin = null
                                    newPinAttempt = null
                                    isError = false
                                }
                            ) {
                                Text(
                                    text = "Отмена",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
            }

            // Неоновая цифровая клавиатура (0–9): полупрозрачные кнопки с тонкой границей
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 20.dp),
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
                                            .background(Color.White.copy(alpha = 0.04f))
                                            .border(
                                                width = 1.dp,
                                                color = Color.White.copy(alpha = 0.12f),
                                                shape = CircleShape
                                            )
                                            .clickable { removeDigit() },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.Backspace,
                                            contentDescription = "Стереть",
                                            tint = NeonCyan,
                                            modifier = Modifier.size(26.dp)
                                        )
                                    }
                                }
                                else -> {
                                    Box(
                                        modifier = Modifier
                                            .size(72.dp)
                                            .clip(CircleShape)
                                            .background(Color.White.copy(alpha = 0.06f))
                                            .border(
                                                width = 1.dp,
                                                color = Color.White.copy(alpha = 0.15f),
                                                shape = CircleShape
                                            )
                                            .clickable { processPinInput(key) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = key,
                                            style = MaterialTheme.typography.titleLarge.copy(
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 24.sp
                                            ),
                                            color = TextPrimary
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
