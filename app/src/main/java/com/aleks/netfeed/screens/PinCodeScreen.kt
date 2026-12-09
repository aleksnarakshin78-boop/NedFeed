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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.aleks.netfeed.network.NetFeedForegroundService
import com.aleks.netfeed.security.PanicWipe
import com.aleks.netfeed.security.RedactedLog
import com.aleks.netfeed.ui.theme.CyberBackground
import com.aleks.netfeed.ui.theme.NeonCyan
import com.aleks.netfeed.ui.theme.NeonMagenta
import com.aleks.netfeed.ui.theme.TextPrimary
import com.aleks.netfeed.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun PinCodeScreen(
    onPinVerified: () -> Unit,
    onSetupRequired: () -> Unit
) {
    val context = LocalContext.current
    var pinInput by remember { mutableStateOf("") }
    
    // Переменные для режима смены/установки ПИН-кода
    var verifiedOldPin by remember { mutableStateOf<String?>(null) }
    var newPinAttempt by remember { mutableStateOf<String?>(null) }
    
    var isError by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("Неверный ПИН-код") }
    var isBusy by remember { mutableStateOf(false) }
    var isIdentityCorrupted by remember { mutableStateOf(false) }
    var showWipeConfirmDialog by remember { mutableStateOf(false) }
    var isWiping by remember { mutableStateOf(false) }
    var pinAttemptStatus by remember {
        mutableStateOf(EphemeralCryptoManager.getPinAttemptStatus(context))
    }
    var pinClockMillis by remember { mutableStateOf(System.currentTimeMillis()) }

    val shakeOffset = remember { Animatable(0f) }
    val coroutineScope = rememberCoroutineScope()
    var activeCryptoJob by remember { mutableStateOf<Job?>(null) }

    // Динамическая проверка наличия локального файла контактов на диске
    var fileExistsState by remember {
        mutableStateOf(EphemeralCryptoManager.contactsFileExists(context))
    }

    // Режимы экрана:
    // 0 — Обычный вход
    // 1 — Ввод СТАРОГО ПИН-кода для верификации смены
    // 2 — Ввод НОВОГО ПИН-кода
    // 3 — Подтверждение нового ПИН-кода
    var currentMode by remember {
        mutableStateOf(if (fileExistsState) 0 else 2)
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            pinClockMillis = System.currentTimeMillis()
            pinAttemptStatus = withContext(Dispatchers.IO) {
                EphemeralCryptoManager.getPinAttemptStatus(context, pinClockMillis)
            }
        }
    }

    LaunchedEffect(pinAttemptStatus.hardLocked) {
        if (pinAttemptStatus.hardLocked) {
            activeCryptoJob?.cancel()
            activeCryptoJob?.join()
            activeCryptoJob = null
            NetFeedForegroundService.stopService(context)
            withContext(Dispatchers.IO) {
                val stopDeadline = android.os.SystemClock.elapsedRealtime() + 1_500L
                while (android.os.SystemClock.elapsedRealtime() < stopDeadline &&
                    NetFeedForegroundService.isRunning(context)
                ) {
                    delay(25)
                }
            }
            EphemeralCryptoManager.clearSessionPinKey()
        }
    }

    val lockoutRemainingMillis =
        (pinAttemptStatus.lockoutUntilMillis - pinClockMillis).coerceAtLeast(0L)
    val requiresPinVerification = currentMode == 0 || currentMode == 1
    val keypadEnabled = !isBusy && !(requiresPinVerification && lockoutRemainingMillis > 0L)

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
    val visibleSubtitle = when {
        isBusy && requiresPinVerification -> "Проверка PIN…"
        isBusy -> "Сохранение PIN…"
        lockoutRemainingMillis > 0L -> {
            val seconds = (lockoutRemainingMillis + 999L) / 1_000L
            val duration = if (seconds >= 3_600L) {
                "${seconds / 3_600L} ч ${seconds % 3_600L / 60L} мин"
            } else if (seconds >= 60L) {
                "${seconds / 60L} мин ${seconds % 60L} сек"
            } else {
                "$seconds сек"
            }
            "Повторите ввод через $duration"
        }
        else -> subtitleText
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

    suspend fun authenticatePin(pin: String): String = withContext(Dispatchers.IO) {
        RedactedLog.i("NetFeedPinTiming", "read timing available")
        EphemeralCryptoManager.migrateContactsFileForUnlock(context, pin) { _, _ -> }
    }

    suspend fun handleAuthenticationFailure(message: String) {
        try {
            pinAttemptStatus = withContext(Dispatchers.IO) {
                EphemeralCryptoManager.recordFailedPinAttempt(context)
            }
            val visibleMessage = if (pinAttemptStatus.hardLocked) {
                "Слишком много попыток. Блокировка на 24 часа"
            } else {
                message
            }
            triggerErrorShake(visibleMessage)
        } catch (error: Exception) {
            RedactedLog.e("NetFeedPin", "Не удалось сохранить состояние попыток PIN", error)
            triggerErrorShake("Не удалось сохранить защиту PIN")
        }
    }

    fun processPinInput(digit: String) {
        if (isBusy || (requiresPinVerification && lockoutRemainingMillis > 0L)) return
        if (pinInput.length < 4) {
            pinInput += digit
            isError = false
        }

        if (pinInput.length == 4) {
            val enteredPin = pinInput.trim()
            when (currentMode) {
                0 -> {
                    isBusy = true
                    activeCryptoJob = coroutineScope.launch {
                        try {
                            authenticatePin(enteredPin)
                        } catch (error: com.aleks.netfeed.crypto.ContactsKeystoreException) {
                            RedactedLog.e("NetFeedPin", "Android Keystore key error", error)
                            EphemeralCryptoManager.clearSessionPinKey()
                            triggerErrorShake("Сбой аппаратного ключа Keystore")
                            isBusy = false
                            return@launch
                        } catch (_: Exception) {
                            RedactedLog.w("NetFeedPin", "PIN verification failed")
                            EphemeralCryptoManager.clearSessionPinKey()
                            handleAuthenticationFailure("Неверный ПИН-код")
                            isBusy = false
                            return@launch
                        }
                        try {
                            val reset = withContext(Dispatchers.IO) {
                                EphemeralCryptoManager.resetPinAttemptState(context)
                            }
                            check(reset) { "Не удалось сбросить счетчик попыток PIN" }
                            pinAttemptStatus = withContext(Dispatchers.IO) {
                                EphemeralCryptoManager.getPinAttemptStatus(context)
                            }
                            withContext(Dispatchers.IO) {
                                EphemeralCryptoManager.ensureIdentityKeys(context)
                            }
                            RedactedLog.i(
                                "NetFeedPinTiming",
                                "identity key initialization timing available"
                            )
                            pinInput = ""
                            verifiedOldPin = null
                            newPinAttempt = null
                            onPinVerified()
                        } catch (error: Exception) {
                            RedactedLog.e("NetFeedPin", "Failed to initialize unlocked session", error)
                            EphemeralCryptoManager.clearSessionPinKey()
                            val isIdentityIssue = error.message?.contains("Identity") == true ||
                                error.cause?.message?.contains("Identity") == true
                            if (isIdentityIssue) {
                                isIdentityCorrupted = true
                                triggerErrorShake("Identity повреждён. Требуется экстренная зачистка.")
                            } else {
                                triggerErrorShake("Не удалось открыть хранилище")
                            }
                        } finally {
                            isBusy = false
                        }
                    }
                }

                1 -> {
                    isBusy = true
                    activeCryptoJob = coroutineScope.launch {
                        val authenticated = try {
                            authenticatePin(enteredPin)
                            true
                        } catch (error: com.aleks.netfeed.crypto.ContactsKeystoreException) {
                            RedactedLog.e("NetFeedPin", "Current PIN verification failed due to Keystore error", error)
                            EphemeralCryptoManager.clearSessionPinKey()
                            triggerErrorShake("Сбой аппаратного ключа Keystore")
                            false
                        } catch (_: Exception) {
                            RedactedLog.w("NetFeedPin", "Current PIN verification failed")
                            EphemeralCryptoManager.clearSessionPinKey()
                            handleAuthenticationFailure("Старый ПИН-код неверен!")
                            false
                        }
                        if (authenticated) {
                            try {
                                val reset = withContext(Dispatchers.IO) {
                                    EphemeralCryptoManager.resetPinAttemptState(context)
                                }
                                check(reset) { "Не удалось сбросить счетчик попыток PIN" }
                                pinAttemptStatus = withContext(Dispatchers.IO) {
                                    EphemeralCryptoManager.getPinAttemptStatus(context)
                                }
                                EphemeralCryptoManager.clearSessionPinKey()
                                verifiedOldPin = enteredPin
                                pinInput = ""
                                currentMode = 2
                                isError = false
                            } catch (error: Exception) {
                                RedactedLog.e("NetFeedPin", "Could not reset PIN attempt state", error)
                                EphemeralCryptoManager.clearSessionPinKey()
                                triggerErrorShake("Не удалось открыть хранилище")
                            }
                        }
                        isBusy = false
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
                    if (enteredPin == newPinAttempt) {
                        isBusy = true
                        activeCryptoJob = coroutineScope.launch {
                            try {
                                if (!fileExistsState) {
                                    withContext(Dispatchers.IO) {
                                        EphemeralCryptoManager.encryptAndSaveContactsFile(
                                            context,
                                            "[]",
                                            enteredPin
                                        ) { _, _ -> }
                                    }
                                    pinInput = ""
                                    verifiedOldPin = null
                                    newPinAttempt = null
                                    onSetupRequired()
                                } else {
                                    val oldPin = verifiedOldPin
                                        ?: throw SecurityException("Старый ПИН-код не подтвержден")
                                    val decryptedJson = authenticatePin(oldPin)
                                    withContext(Dispatchers.IO) {
                                        EphemeralCryptoManager.encryptAndSaveContactsFile(
                                            context,
                                            decryptedJson,
                                            enteredPin
                                        ) { _, _ -> }
                                    }
                                    pinInput = ""
                                    verifiedOldPin = null
                                    newPinAttempt = null
                                    onPinVerified()
                                }
                            } catch (_: Exception) {
                                RedactedLog.e("NetFeedPin", "Failed to save PIN")
                                EphemeralCryptoManager.clearSessionPinKey()
                                triggerErrorShake("Ошибка сохранения ПИН-кода")
                            } finally {
                                isBusy = false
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
        if (!isBusy &&
            !(requiresPinVerification && lockoutRemainingMillis > 0L) &&
            pinInput.isNotEmpty()
        ) {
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
                    text = visibleSubtitle,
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

                    AnimatedVisibility(
                        visible = isIdentityCorrupted,
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Button(
                                enabled = !isWiping && !isBusy,
                                onClick = { showWipeConfirmDialog = true },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error
                                ),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                if (isWiping) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = Color.White,
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Зачистка...", fontWeight = FontWeight.Bold, color = Color.White)
                                } else {
                                    Text("Выполнить экстренную зачистку", fontWeight = FontWeight.Bold, color = Color.White)
                                }
                            }
                        }
                    }

                    if (fileExistsState) {
                        Spacer(modifier = Modifier.height(6.dp))
                        if (currentMode == 0) {
                            TextButton(
                                enabled = !isBusy,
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
                                enabled = !isBusy,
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
                                            .clickable(enabled = keypadEnabled) { removeDigit() },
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
                                            .clickable(enabled = keypadEnabled) { processPinInput(key) },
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

            if (showWipeConfirmDialog) {
                AlertDialog(
                    onDismissRequest = {
                        if (!isWiping) showWipeConfirmDialog = false
                    },
                    title = {
                        Text(
                            text = "Подтверждение зачистки",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary
                        )
                    },
                    text = {
                        Text(
                            text = "Вы действительно хотите безвозвратно удалить повреждённые данные идентичности, файлы контактов и локальную базу? Это действие нельзя отменить.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    },
                    confirmButton = {
                        Button(
                            enabled = !isWiping,
                            onClick = {
                                isWiping = true
                                activeCryptoJob = coroutineScope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        PanicWipe.execute(context)
                                    }
                                    if (!result.isComplete) {
                                        RedactedLog.e(
                                            "NetFeedPin",
                                            "Panic wipe incomplete: ${result.failures.joinToString()}"
                                        )
                                    }
                                    pinInput = ""
                                    verifiedOldPin = null
                                    newPinAttempt = null
                                    isError = false
                                    errorMessage = ""
                                    isIdentityCorrupted = false
                                    showWipeConfirmDialog = false
                                    isWiping = false
                                    fileExistsState = false
                                    currentMode = 2
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Экстренно затереть", fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    },
                    dismissButton = {
                        TextButton(
                            enabled = !isWiping,
                            onClick = { showWipeConfirmDialog = false }
                        ) {
                            Text("Отмена", color = TextSecondary)
                        }
                    },
                    containerColor = Color(0xFF13182B).copy(alpha = 0.95f),
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.border(
                        width = 1.5.dp,
                        brush = Brush.linearGradient(listOf(NeonCyan, NeonMagenta)),
                        shape = RoundedCornerShape(24.dp)
                    )
                )
            }
        }
    }
}
