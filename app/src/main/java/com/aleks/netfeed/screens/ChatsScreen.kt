package com.aleks.netfeed.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.aleks.netfeed.db.ContactEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aleks.netfeed.R
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.db.AppDatabase
import com.aleks.netfeed.security.PanicWipe
import com.aleks.netfeed.security.RedactedLog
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
import org.json.JSONArray
import org.json.JSONObject
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

private const val CONTACTS_FILE_NAME = "contacts.dat"
private val SELF_QR_HASH_ID_PATTERN = Regex("^#[A-Za-z0-9_-]{1,63}$")
private val SELF_QR_FINGERPRINT_PATTERN = Regex("^[A-F0-9]{24}$")

data class ChatItem(
    val id: String,
    val name: String,
    val hashId: String,
    val lastMessage: String,
    val time: String,
    val unreadCount: Int = 0,
    val identityEd25519: String? = null,
    val identityX25519: String? = null,
    val identityVerificationStatus: String = "UNVERIFIED"
)

data class IdentityContactPayload(
    val hashId: String,
    val identityEd25519: ByteArray,
    val identityX25519: ByteArray,
    val safetyFingerprint: String? = null
)

private sealed interface QrCodeState {
    object Loading : QrCodeState
    data class Ready(val bitmap: Bitmap) : QrCodeState
    data class Error(val message: String) : QrCodeState
}

fun parseIdentityQrPayload(rawValue: String): IdentityContactPayload? {
    val trimmed = rawValue.trim()
    if (trimmed.startsWith("{")) {
        return try {
            val payload = JSONObject(trimmed)
            if (payload.optInt("version", -1) != 1) return null
            val hashId = payload.optString("hashId", "").trim()
            if (!hashId.startsWith("#") || hashId.length !in 2..64) return null

            val ed25519 = payload.optString("identityEd25519", "").fromHexForIdentity(32) ?: return null
            val x25519 = payload.optString("identityX25519", "").fromHexForIdentity(32) ?: return null
            val fingerprint = payload.optString("safetyFingerprint", "").takeIf {
                Regex("^[A-F0-9]{24}$").matches(it)
            }

            IdentityContactPayload(
                hashId = hashId,
                identityEd25519 = ed25519,
                identityX25519 = x25519,
                safetyFingerprint = fingerprint
            )
        } catch (_: Exception) {
            null
        }
    }

    val base64Token = when {
        trimmed.startsWith("nf://id/", ignoreCase = true) -> trimmed.substring("nf://id/".length)
        trimmed.startsWith("NETFEED-v1:", ignoreCase = true) -> trimmed.substring("NETFEED-v1:".length)
        else -> trimmed
    }.trim()

    return try {
        val bytes = android.util.Base64.decode(base64Token, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
        if (bytes.size != 73) return null
        val buffer = java.nio.ByteBuffer.wrap(bytes)
        val version = buffer.get().toInt() and 0xFF
        if (version != 1) return null

        val hashBytes = ByteArray(8)
        buffer.get(hashBytes)
        val rawHashStr = String(hashBytes, Charsets.US_ASCII)
        val formattedHashId = "#$rawHashStr"

        val ed25519 = ByteArray(32)
        val x25519 = ByteArray(32)
        buffer.get(ed25519)
        buffer.get(x25519)

        IdentityContactPayload(
            hashId = formattedHashId,
            identityEd25519 = ed25519,
            identityX25519 = x25519,
            safetyFingerprint = null
        )
    } catch (_: Exception) {
        null
    }
}

private fun String.fromHexForIdentity(expectedLength: Int): ByteArray? {
    if (length != expectedLength * 2 ||
        !all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
    ) return null
    return ByteArray(expectedLength) { index ->
        substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }
}

private fun ByteArray.toQrHex(): String =
    joinToString("") { "%02x".format(it.toInt() and 0xff) }

private fun serializeChatsToJson(chats: List<ChatItem>): String {
    val array = org.json.JSONArray()
    chats.forEach { chat ->
        array.put(JSONObject().apply {
            put("id", chat.id)
            put("name", chat.name)
            put("hashId", chat.hashId)
            put("lastMessage", chat.lastMessage)
            put("time", chat.time)
            put("unreadCount", chat.unreadCount)
            put("identityEd25519", chat.identityEd25519 ?: "")
            put("identityX25519", chat.identityX25519 ?: "")
            put("identityVerificationStatus", chat.identityVerificationStatus)
        })
    }
    return array.toString()
}

/**
 * Высококонтрастная реактивная генерация QR-кода в памяти (RAM-only, 512x512 px)
 */
fun generateQrBitmap(
    hashId: String,
    size: Int = 512,
    identityEd25519: ByteArray? = null,
    identityX25519: ByteArray? = null,
    safetyFingerprint: String? = null
): Bitmap? {
    if (!SELF_QR_HASH_ID_PATTERN.matches(hashId) ||
        size !in 128..1024 ||
        identityEd25519?.size != 32 ||
        identityX25519?.size != 32 ||
        safetyFingerprint?.matches(SELF_QR_FINGERPRINT_PATTERN) != true
    ) {
        return null
    }

    var bitmap: Bitmap? = null
    return try {
        val rawPayload = JSONObject().apply {
            put("version", 1)
            put("hashId", hashId)
            put("identityEd25519", identityEd25519.toQrHex())
            put("identityX25519", identityX25519.toQrHex())
            put("safetyFingerprint", safetyFingerprint)
        }.toString()

        val matrix = QRCodeWriter().encode(rawPayload, BarcodeFormat.QR_CODE, size, size)
        val matrixWidth = matrix.width
        val matrixHeight = matrix.height
        if (matrixWidth !in 1..1024 || matrixHeight !in 1..1024) return null

        bitmap = Bitmap.createBitmap(matrixWidth, matrixHeight, Bitmap.Config.ARGB_8888)
        val row = IntArray(matrixWidth)
        for (y in 0 until matrixHeight) {
            for (x in 0 until matrixWidth) {
                row[x] = if (matrix[x, y]) AndroidColor.BLACK else AndroidColor.WHITE
            }
            bitmap.setPixels(row, 0, matrixWidth, 0, y, matrixWidth, 1)
        }
        bitmap
    } catch (e: OutOfMemoryError) {
        bitmap?.recycle()
        RedactedLog.e("NetFeedQR", "Недостаточно памяти для генерации QR-кода", e)
        null
    } catch (e: Exception) {
        bitmap?.recycle()
        RedactedLog.e("NetFeedQR", "Ошибка генерации QR-кода", e)
        null
    }
}

private fun hasActiveSession(): Boolean {
    val sessionKey = EphemeralCryptoManager.getSessionPinKey() ?: return false
    return try {
        sessionKey.isNotEmpty()
    } finally {
        sessionKey.fill(0)
    }
}

/**
 * Динамический запуск GMS QR-сканера (GmsBarcodeScanning.getClient(context).startScan())
 */
fun launchGmsQrScanner(
    context: Context,
    onSuccess: (String) -> Unit,
    onError: (String) -> Unit
) {
    try {
        val scannerClass = Class.forName("com.google.android.gms.code.scanner.GmsBarcodeScanning")
        val optionsClass = Class.forName("com.google.android.gms.code.scanner.GmsBarcodeScannerOptions\$Builder")
        val barcodeClass = Class.forName("com.google.android.gms.code.scanner.GmsBarcode")
        val formatField = barcodeClass.getField("FORMAT_QR_CODE")
        val formatQr = formatField.getInt(null)

        val builder = optionsClass.getConstructor().newInstance()
        val setFormatMethod = optionsClass.getMethod("setBarcodeFormats", Int::class.javaPrimitiveType, IntArray::class.java)
        setFormatMethod.invoke(builder, formatQr, intArrayOf())

        val buildMethod = optionsClass.getMethod("build")
        val options = buildMethod.invoke(builder)

        val getClientMethod = scannerClass.getMethod("getClient", Context::class.java, Class.forName("com.google.android.gms.code.scanner.GmsBarcodeScannerOptions"))
        val scanner = getClientMethod.invoke(null, context, options)

        val startScanMethod = scanner.javaClass.getMethod("startScan")
        val task = startScanMethod.invoke(scanner)

        val onSuccessListenerClass = Class.forName("com.google.android.gms.tasks.OnSuccessListener")
        val onFailureListenerClass = Class.forName("com.google.android.gms.tasks.OnFailureListener")

        val successProxy = java.lang.reflect.Proxy.newProxyInstance(
            context.classLoader,
            arrayOf(onSuccessListenerClass)
        ) { _, _, args ->
            val barcode = args[0]
            val getRawValueMethod = barcode.javaClass.getMethod("getRawValue")
            val rawValue = getRawValueMethod.invoke(barcode) as? String
            if (!rawValue.isNullOrBlank()) {
                onSuccess(rawValue.trim())
            }

            null
        }

        val addOnSuccessMethod = task.javaClass.getMethod("addOnSuccessListener", onSuccessListenerClass)
        addOnSuccessMethod.invoke(task, successProxy)

        val failureProxy = java.lang.reflect.Proxy.newProxyInstance(
            context.classLoader,
            arrayOf(onFailureListenerClass)
        ) { _, _, args ->
            val ex = args[0] as? Exception
            onError(ex?.localizedMessage ?: "Ошибка сканирования")
            null
        }
        val addOnFailureMethod = task.javaClass.getMethod("addOnFailureListener", onFailureListenerClass)
        addOnFailureMethod.invoke(task, failureProxy)
    } catch (e: Throwable) {
        onError("GMS QR-сканер недоступен: ${e.message}")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatsScreen(
    userHashId: String,
    onChatClick: (ChatItem) -> Unit
) {
    val context = LocalContext.current
    val chatsList = remember { mutableStateListOf<ChatItem>() }

    // Динамический Хэш-ID текущей сессии пользователя из локального постоянного хранилища
    var activeUserHashId by remember(userHashId) {
        mutableStateOf(EphemeralCryptoManager.getOrInitPersistentUserHashId(context))
    }

    // Отслеживание статуса подключения к серверу ntfy.sh
    var isServerConnected by remember { mutableStateOf(false) }

    // Отслеживание активности фонового стелс-флуда (StateFlow)
    val floodPulse by NetFeedNetworkService.floodPulseFlow.collectAsState()
    var targetAlpha by remember { mutableStateOf(0.3f) }
    LaunchedEffect(floodPulse) {
        if (floodPulse > 0L) {
            targetAlpha = 1.0f
            delay(300)
            targetAlpha = 0.3f
        }
    }
    val pulseAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = 300),
        label = "FloodPulseAnim"
    )

    val clipboardManager = LocalClipboardManager.current
    var showAddDialog by remember { mutableStateOf(false) }
    var contactNameInput by rememberSaveable { mutableStateOf("") }
    var hashIdInput by rememberSaveable { mutableStateOf("") }
    var pendingIdentityPayload by remember { mutableStateOf<IdentityContactPayload?>(null) }
    var addContactError by remember { mutableStateOf<String?>(null) }

    // Состояния диалогов меню ID, QR-кода и настроек сетевого шлюза
    var showBadgeMenuDialog by remember { mutableStateOf(false) }
    var showQrDialog by remember { mutableStateOf(false) }
    var showGatewayDialog by remember { mutableStateOf(false) }
    var gatewayUrlInput by remember { mutableStateOf(NetFeedNetworkService.currentGatewayUrl) }

    // Состояние для подтверждения удаления контакта при долгом нажатии
    var chatToDelete by remember { mutableStateOf<ChatItem?>(null) }

    // Состояние для экстренной зачистки данных
    var showPanicWipeDialog by remember { mutableStateOf(false) }
    var panicWipeResult by remember { mutableStateOf<String?>(null) }

    // Состояния диалога смены ПИН-кода
    var showChangePinDialog by remember { mutableStateOf(false) }
    var changePinStep by remember { mutableStateOf(1) }
    var oldPinInput by remember { mutableStateOf("") }
    var newPinInput by remember { mutableStateOf("") }
    var confirmPinInput by remember { mutableStateOf("") }
    var changePinError by remember { mutableStateOf<String?>(null) }
    var tempContactsJson by remember { mutableStateOf("") }

    DisposableEffect(showChangePinDialog) {
        onDispose {
            if (!showChangePinDialog) {
                oldPinInput = ""
                newPinInput = ""
                confirmPinInput = ""
                tempContactsJson = ""
            }
        }
    }

    val isAddEnabled = contactNameInput.isNotBlank() && hashIdInput.isNotBlank()

    val coroutineScope = rememberCoroutineScope()
    val contactDao = remember(context) { AppDatabase.getDatabase(context).contactDao() }
    val roomContacts by contactDao.observeAllContacts().collectAsState(initial = emptyList())

    // Фоновый опрос статуса подключения к ntfy.sh каждые 10 секунд
    LaunchedEffect(Unit) {
        while (true) {
            isServerConnected = NetFeedNetworkService.checkServerConnection()
            delay(10_000)
        }
    }

    // Реактивная синхронизация списка контактов из Room DB
    LaunchedEffect(roomContacts) {
        if (roomContacts.isNotEmpty()) {
            chatsList.clear()
            roomContacts.forEach { entity ->
                chatsList.add(
                    ChatItem(
                        id = entity.contactHashId,
                        name = entity.name,
                        hashId = entity.contactHashId,
                        lastMessage = if (entity.lastMessage.isBlank()) {
                            "Связь установлена. Контакт требует верификации."
                        } else entity.lastMessage,
                        time = if (entity.time.isBlank()) "Только что" else entity.time,
                        unreadCount = entity.unreadCount,
                        identityEd25519 = entity.identityEd25519,
                        identityX25519 = entity.identityX25519,
                        identityVerificationStatus = entity.identityVerificationStatus
                    )
                )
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
                        // 1. Слева: Красная тревожная кнопка экстренного удаления (Тревожная кнопка)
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

                        // 2. Справа: Вертикальная колонка с бейджем ID и индикаторами сети/стелс
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            // Верх: Бейдж с компактным 8-символьным личным Хэш-ID
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFF13182B),
                                border = androidx.compose.foundation.BorderStroke(
                                    width = 1.dp,
                                    color = NeonGreen.copy(alpha = 0.6f)
                                ),
                                modifier = Modifier.clickable { showBadgeMenuDialog = true }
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
                                        text = activeUserHashId,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 11.sp
                                        ),
                                        color = NeonGreen
                                    )
                                }
                            }

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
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
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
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

                                // Анимированный индикатор STEALTH флуд-активности
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color(0xFF13182B),
                                    border = androidx.compose.foundation.BorderStroke(
                                        width = 1.dp,
                                        color = NeonCyan.copy(alpha = 0.5f)
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(NeonCyan.copy(alpha = pulseAlpha))
                                                .drawBehind {
                                                    drawCircle(
                                                        color = NeonCyan.copy(alpha = pulseAlpha * 0.5f),
                                                        radius = size.minDimension * (1.2f + pulseAlpha)
                                                    )
                                                }
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = "STEALTH",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 8.sp
                                            ),
                                            color = NeonCyan
                                        )
                                    }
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

    // Меню действий над личным Хэш-ID при клике по бейджу
    if (showBadgeMenuDialog) {
        AlertDialog(
            onDismissRequest = { showBadgeMenuDialog = false },
            containerColor = Color(0xFF13182B).copy(alpha = 0.95f),
            title = {
                Text(
                    text = "Личный Хэш-ID",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = activeUserHashId,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp
                        ),
                        color = NeonGreen,
                        textAlign = TextAlign.Center
                    )

                    OutlinedButton(
                        onClick = {
                            clipboardManager.setText(AnnotatedString(activeUserHashId))
                            showBadgeMenuDialog = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, NeonSky.copy(alpha = 0.5f))
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = null, tint = NeonSky)
                        Spacer(Modifier.width(8.dp))
                        Text("Скопировать в буфер", color = NeonSky, fontWeight = FontWeight.SemiBold)
                    }

                    OutlinedButton(
                        onClick = {
                            // Явная перегенерация личного ID пользователем
                            val newHash = EphemeralCryptoManager.regenerateUserHashId(context)
                            activeUserHashId = newHash
                            showBadgeMenuDialog = false
                            showQrDialog = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, NeonCyan.copy(alpha = 0.5f))
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, tint = NeonCyan)
                        Spacer(Modifier.width(8.dp))
                        Text("Перегенерировать ID (8-симв)", color = NeonCyan, fontWeight = FontWeight.SemiBold)
                    }

                    OutlinedButton(
                        onClick = {
                            showBadgeMenuDialog = false
                            showQrDialog = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, NeonGreen.copy(alpha = 0.5f))
                    ) {
                        Icon(Icons.Default.QrCode, contentDescription = null, tint = NeonGreen)
                        Spacer(Modifier.width(8.dp))
                        Text("Показать QR-код", color = NeonGreen, fontWeight = FontWeight.SemiBold)
                    }

                    OutlinedButton(
                        onClick = {
                            showBadgeMenuDialog = false
                            gatewayUrlInput = NetFeedNetworkService.currentGatewayUrl
                            showGatewayDialog = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, NeonMagenta.copy(alpha = 0.5f))
                    ) {
                        Icon(Icons.Default.Dns, contentDescription = null, tint = NeonMagenta)
                        Spacer(Modifier.width(8.dp))
                        Text("Шлюз сети", color = NeonMagenta, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBadgeMenuDialog = false }) {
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

    // Диалог настройки сетевого шлюза (Gateway URL)
    if (showGatewayDialog) {
        AlertDialog(
            onDismissRequest = { showGatewayDialog = false },
            containerColor = Color(0xFF13182B).copy(alpha = 0.95f),
            title = {
                Text(
                    text = "Настройка шлюза сети",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Укажите URL сервера шлюза (ntfy / self-hosted instance):",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    OutlinedTextField(
                        value = gatewayUrlInput,
                        onValueChange = { gatewayUrlInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Gateway URL") },
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Color(0xFF0B0F19),
                            unfocusedContainerColor = Color(0xFF0B0F19),
                            focusedBorderColor = NeonCyan,
                            unfocusedBorderColor = Color(0xFF1E293B),
                            focusedLabelColor = NeonCyan,
                            unfocusedLabelColor = TextSecondary,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        )
                    )
                    TextButton(
                        onClick = { gatewayUrlInput = NetFeedNetworkService.DEFAULT_GATEWAY_URL },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text("Сбросить по умолчанию", color = NeonSky, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (gatewayUrlInput.isNotBlank()) {
                            NetFeedNetworkService.setGatewayUrl(context, gatewayUrlInput)
                        }
                        showGatewayDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = NeonCyan)
                ) {
                    Text("Сохранить", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showGatewayDialog = false }) {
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

    // 3. Реактивный диалог показа QR-кода личного Хэш-ID (512x512, контрастная белая подложка)
    if (showQrDialog) {
        val qrState by produceState<QrCodeState>(
            initialValue = QrCodeState.Loading,
            key1 = activeUserHashId,
            key2 = context
        ) {
            value = QrCodeState.Loading
            if (!hasActiveSession()) {
                value = QrCodeState.Error("Сессия заблокирована. Разблокируйте приложение.")
            } else {
                value = withContext(Dispatchers.Default) {
                    try {
                        if (!hasActiveSession()) {
                            return@withContext QrCodeState.Error("Сессия заблокирована. Разблокируйте приложение.")
                        }
                        val identity = EphemeralCryptoManager.ensureIdentityKeys(context)
                        if (!EphemeralCryptoManager.validateIdentityKeyPair(identity)) {
                            return@withContext QrCodeState.Error("Ключи профиля недоступны.")
                        }

                        val ed25519PublicKey = identity.ed25519PublicKey.clone()
                        val x25519PublicKey = identity.x25519PublicKey.clone()
                        try {
                            val fingerprint = EphemeralCryptoManager.identitySafetyFingerprint(
                                context = context,
                                peerEd25519 = ed25519PublicKey,
                                peerX25519 = x25519PublicKey
                            )
                            val bitmap = generateQrBitmap(
                                hashId = activeUserHashId,
                                size = 512,
                                identityEd25519 = ed25519PublicKey,
                                identityX25519 = x25519PublicKey,
                                safetyFingerprint = fingerprint
                            ) ?: return@withContext QrCodeState.Error(
                                "Не удалось сформировать QR-код. Проверьте ID и ключи профиля."
                            )

                            if (!hasActiveSession()) {
                                bitmap.recycle()
                                QrCodeState.Error("Сессия заблокирована. Разблокируйте приложение.")
                            } else {
                                QrCodeState.Ready(bitmap)
                            }
                        } finally {
                            ed25519PublicKey.fill(0)
                            x25519PublicKey.fill(0)
                        }
                    } catch (e: Exception) {
                        RedactedLog.e("NetFeedQR", "Не удалось подготовить данные QR-кода", e)
                        QrCodeState.Error("Не удалось загрузить ключи профиля для QR-кода.")
                    }
                }
            }
        }

        val qrBitmap = (qrState as? QrCodeState.Ready)?.bitmap
        val qrImageBitmap = remember(qrBitmap) { qrBitmap?.asImageBitmap() }
        DisposableEffect(qrBitmap) {
            onDispose {
                qrBitmap?.recycle()
            }
        }

        AlertDialog(
            onDismissRequest = { showQrDialog = false },
            containerColor = Color(0xFF13182B).copy(alpha = 0.95f),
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
                        imageVector = Icons.Default.QrCode,
                        contentDescription = null,
                        tint = NeonCyan
                    )
                }
            },
            title = {
                Text(
                    text = "Ваш QR-код Хэш-ID",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = TextPrimary,
                    textAlign = TextAlign.Center
                )
            },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Собеседник может отсканировать этот код для быстрого добавления контакта.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                        textAlign = TextAlign.Center
                    )

                    // Контрастная белая рамка 240x240 dp для мгновенного считывания камерой
                    Box(
                        modifier = Modifier
                            .size(240.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White)
                            .border(
                                width = 2.dp,
                                brush = Brush.linearGradient(listOf(NeonCyan, NeonMagenta)),
                                shape = RoundedCornerShape(16.dp)
                            )
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        when (val state = qrState) {
                            QrCodeState.Loading -> CircularProgressIndicator(
                                color = NeonCyan,
                                modifier = Modifier.size(36.dp)
                            )
                            is QrCodeState.Ready -> qrImageBitmap?.let { image ->
                                Image(
                                    bitmap = image,
                                    contentDescription = "QR-код $activeUserHashId",
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            is QrCodeState.Error -> Text(
                                text = state.message,
                                color = Color(0xFFB3261E),
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    Text(
                        text = activeUserHashId,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            letterSpacing = 1.sp
                        ),
                        color = NeonGreen,
                        textAlign = TextAlign.Center
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { showQrDialog = false },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.Transparent
                    ),
                    contentPadding = PaddingValues()
                ) {
                    Box(
                        modifier = Modifier
                            .background(
                                brush = Brush.horizontalGradient(listOf(NeonCyan, NeonMagenta)),
                                shape = RoundedCornerShape(12.dp)
                            )
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Закрыть", fontWeight = FontWeight.Bold, color = Color.White)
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

    // Диалог подтверждения полной экстренной зачистки данных (Тревожная кнопка)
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
                    text = "Будут остановлены фоновые сетевые задачи, удалены contacts.dat, netfeed_identity.bin, ключ Android Keystore и локальная база.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        coroutineScope.launch {
                            val failures = withContext(Dispatchers.IO) {
                                PanicWipe.execute(context).failures
                            }
                            chatsList.clear()
                            showPanicWipeDialog = false
                            panicWipeResult = if (failures.isEmpty()) {
                                "Зачистка выполнена: файлы, ключи и локальная база удалены; служба остановлена."
                            } else {
                                "Не удалось подтвердить удаление: ${failures.joinToString()}. " +
                                    "Не закрывайте приложение до повторной проверки."
                            }
                        }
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

    panicWipeResult?.let { result ->
        AlertDialog(
            onDismissRequest = { panicWipeResult = null },
            title = { Text("Результат экстренной зачистки") },
            text = { Text(result) },
            confirmButton = {
                TextButton(onClick = { panicWipeResult = null }) {
                    Text("Закрыть")
                }
            }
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
                            coroutineScope.launch(Dispatchers.IO) {
                                contactDao.deleteContact(target.hashId)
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
                oldPinInput = ""
                newPinInput = ""
                confirmPinInput = ""
                changePinError = null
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
                                val pin = oldPinInput.trim()
                                coroutineScope.launch {
                                    try {
                                        tempContactsJson = withContext(Dispatchers.IO) {
                                            val encryptedBytes = EphemeralCryptoManager.readContactsFile(context)
                                            EphemeralCryptoManager.decryptContactsFile(
                                                context,
                                                encryptedBytes,
                                                pin
                                            )
                                        }
                                        changePinStep = 2
                                        changePinError = null
                                    } catch (_: Exception) {
                                        changePinError = "Неверный старый ПИН-код или поврежден contacts.dat"
                                    }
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
                                    val pin = newPinInput.trim()
                                    val jsonToSave = tempContactsJson.takeIf { it.isNotBlank() }
                                        ?: serializeChatsToJson(chatsList)
                                    coroutineScope.launch {
                                        try {
                                            withContext(Dispatchers.IO) {
                                                EphemeralCryptoManager.encryptAndSaveContactsFile(
                                                    context,
                                                    jsonToSave,
                                                    pin
                                                )
                                            }
                                            tempContactsJson = ""
                                            showChangePinDialog = false
                                            oldPinInput = ""
                                            newPinInput = ""
                                            confirmPinInput = ""
                                            changePinError = null
                                        } catch (_: Exception) {
                                            changePinError = "Ошибка сохранения ПИН-кода"
                                        }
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
                        oldPinInput = ""
                        newPinInput = ""
                        confirmPinInput = ""
                        changePinError = null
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

    // 3. Диалоговое окно «Добавить контакт»: при закрытии или отмене принудительно очищает все поля
    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = {
                contactNameInput = ""
                hashIdInput = ""
                addContactError = null
                showAddDialog = false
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
                        placeholder = { Text("#N82X9A10", color = TextSecondary.copy(alpha = 0.5f)) },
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

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedButton(
                            onClick = {
                                val clipText = clipboardManager.getText()?.text
                                if (!clipText.isNullOrBlank()) {
                                    val trimmed = clipText.trim()
                                    val payload = parseIdentityQrPayload(trimmed)
                                    if (payload != null) {
                                        hashIdInput = payload.hashId
                                        pendingIdentityPayload = payload
                                        if (contactNameInput.isBlank()) {
                                            contactNameInput = "Контакт ${payload.hashId}"
                                        }
                                        addContactError = null
                                    } else {
                                        val hashPattern = Regex("^[#a-zA-Z0-9]{6,64}$")
                                        if (hashPattern.matches(trimmed)) {
                                            val formatted = if (trimmed.startsWith("#")) trimmed else "#$trimmed"
                                            hashIdInput = formatted
                                            if (contactNameInput.isBlank()) {
                                                contactNameInput = "Контакт $formatted"
                                            }
                                            pendingIdentityPayload = null
                                            addContactError = null
                                        } else {
                                            hashIdInput = ""
                                            addContactError = "В буфере нет корректного Хэш-ID или токена"
                                        }
                                    }
                                } else {
                                    hashIdInput = ""
                                    addContactError = "В буфере пустая строка"
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, NeonSky.copy(alpha = 0.5f))
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentPaste,
                                contentDescription = null,
                                tint = NeonSky,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Буфер",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = NeonSky
                            )
                        }

                        OutlinedButton(
                            onClick = {
                                hashIdInput = ""
                                addContactError = null

                                launchGmsQrScanner(
                                    context = context,
                                    onSuccess = { rawValue ->
                                        val payload = parseIdentityQrPayload(rawValue)
                                        if (payload == null) {
                                            addContactError = "QR-код не является поддерживаемым identity-контрактом"
                                        } else {
                                            hashIdInput = payload.hashId
                                            pendingIdentityPayload = payload
                                            if (contactNameInput.isBlank()) {
                                                contactNameInput = "Контакт ${payload.hashId}"
                                            }
                                            addContactError = null
                                        }
                                    },
                                    onError = { errorMsg ->
                                        addContactError = errorMsg
                                    }
                                )
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, NeonCyan.copy(alpha = 0.5f))
                        ) {
                            Icon(
                                imageVector = Icons.Default.QrCodeScanner,
                                contentDescription = null,
                                tint = NeonCyan,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Распоз...",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                color = NeonCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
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
                            val cleanUserHash = activeUserHashId.trim().replace("#", "").replace(" ", "").lowercase()
                            val cleanInputHash = trimmedHash.replace("#", "").replace(" ", "").lowercase()

                            if (cleanInputHash == cleanUserHash) {
                                addContactError = "Нельзя добавить свой собственный Хэш-ID"
                                return@Button
                            }

                            val formattedHash = if (trimmedHash.startsWith("#")) trimmedHash else "#$trimmedHash"
                            val ed25519Hex = pendingIdentityPayload?.identityEd25519?.joinToString("") {
                                "%02x".format(it.toInt() and 0xff)
                            }
                            val x25519Hex = pendingIdentityPayload?.identityX25519?.joinToString("") {
                                "%02x".format(it.toInt() and 0xff)
                            }

                            val newEntity = ContactEntity(
                                contactHashId = formattedHash,
                                name = trimmedName,
                                lastMessage = "Связь установлена. Сообщения защищены.",
                                time = "Только что",
                                identityEd25519 = ed25519Hex,
                                identityX25519 = x25519Hex,
                                identityVerificationStatus = "UNVERIFIED",
                                safetyFingerprint = pendingIdentityPayload?.safetyFingerprint
                            )

                            coroutineScope.launch(Dispatchers.IO) {
                                contactDao.upsertContact(newEntity)
                            }

                            contactNameInput = ""
                            hashIdInput = ""
                            pendingIdentityPayload = null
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
                                shape = RoundedCornerShape(16.dp)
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
                        contactNameInput = ""
                        hashIdInput = ""
                        addContactError = null
                        showAddDialog = false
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
