package com.aleks.netfeed

import android.os.Bundle
import android.view.WindowManager
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import com.aleks.netfeed.network.OutboxWorker
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.db.AppDatabase
import com.aleks.netfeed.network.NetFeedForegroundService
import com.aleks.netfeed.network.NetFeedNetworkService
import com.aleks.netfeed.screens.ChatDetailScreen
import com.aleks.netfeed.screens.ChatsScreen
import com.aleks.netfeed.screens.LoginScreen
import com.aleks.netfeed.screens.PinCodeScreen
import com.aleks.netfeed.ui.theme.NetFeedTheme

sealed class Screen {
    object PinCode : Screen()
    object Login : Screen()

    data class Chats(
        val userNickname: String,
        val userHashId: String
    ) : Screen()

    data class ChatDetail(
        val contactName: String,
        val contactHashId: String,
        val userNickname: String,
        val userHashId: String,
        val contactEd25519PublicKey: String? = null,
        val contactX25519PublicKey: String? = null,
        val contactIdentityVerificationStatus: String = "UNVERIFIED"
    ) : Screen()
}

val ScreenSaver: Saver<Screen, Any> = mapSaver(
    save = { screen ->
        when (screen) {
            is Screen.PinCode -> mapOf("type" to "PinCode")
            is Screen.Login -> mapOf("type" to "Login")
            is Screen.Chats -> mapOf(
                "type" to "Chats",
                "userNickname" to screen.userNickname,
                "userHashId" to screen.userHashId
            )
            is Screen.ChatDetail -> mapOf(
                "type" to "ChatDetail",
                "contactName" to screen.contactName,
                "contactHashId" to screen.contactHashId,
                "userNickname" to screen.userNickname,
                "userHashId" to screen.userHashId,
                "contactEd25519PublicKey" to screen.contactEd25519PublicKey,
                "contactX25519PublicKey" to screen.contactX25519PublicKey,
                "contactIdentityVerificationStatus" to screen.contactIdentityVerificationStatus
            )
        }
    },
    restore = { state ->
        if (EphemeralCryptoManager.getSessionPinKey() == null) {
            Screen.PinCode
        } else {
            when (state["type"] as? String) {
                "Login" -> Screen.Login
                "Chats" -> Screen.Chats(
                    userNickname = state["userNickname"] as? String ?: "Alex_Zero",
                    userHashId = state["userHashId"] as? String ?: ""
                )
                "ChatDetail" -> Screen.ChatDetail(
                    contactName = state["contactName"] as? String ?: "",
                    contactHashId = state["contactHashId"] as? String ?: "",
                    userNickname = state["userNickname"] as? String ?: "",
                    userHashId = state["userHashId"] as? String ?: "",
                    contactEd25519PublicKey = state["contactEd25519PublicKey"] as? String,
                    contactX25519PublicKey = state["contactX25519PublicKey"] as? String,
                    contactIdentityVerificationStatus = state["contactIdentityVerificationStatus"] as? String ?: "UNVERIFIED"
                )
                else -> Screen.PinCode
            }
        }
    }
)

internal fun isInactivityTimeout(
    lastInteractionTimeMs: Long,
    nowMs: Long,
    timeoutMs: Long = 120_000L
): Boolean = (nowMs - lastInteractionTimeMs) >= timeoutMs

class MainActivity : ComponentActivity() {

    @Volatile
    var lastInteractionTime: Long = System.currentTimeMillis()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            registerForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { /* Messages remain available without notification UI. */ }
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        // Защита от скриншотов, запись экрана и превью в Task Switcher (FLAG_SECURE)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        NetFeedNetworkService.initGatewayUrl(this)
        NetFeedNetworkService.configureTransportEventDeduplication(
            AppDatabase.getDatabase(this).transportEventDedupDao()
        )
        OutboxWorker.schedulePeriodic(this)
        enableEdgeToEdge()
        setContent {
            NetFeedTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    NetFeedNavigationApp(
                        getLastInteractionTime = { lastInteractionTime },
                        updateInteractionTime = { lastInteractionTime = System.currentTimeMillis() }
                    )
                }
            }
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        lastInteractionTime = System.currentTimeMillis()
    }
}

@Composable
fun NetFeedNavigationApp(
    getLastInteractionTime: () -> Long,
    updateInteractionTime: () -> Unit
) {
    var currentScreen by rememberSaveable(stateSaver = ScreenSaver) { mutableStateOf<Screen>(Screen.PinCode) }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Автоблокировка по таймауту неактивности при возобновлении (ON_RESUME)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val now = System.currentTimeMillis()
                val lastInteraction = getLastInteractionTime()
                if (currentScreen !is Screen.PinCode && currentScreen !is Screen.Login &&
                    isInactivityTimeout(lastInteraction, now)
                ) {
                    EphemeralCryptoManager.clearSessionPinKey()
                    EphemeralCryptoManager.shredAllRamKeys()
                    NetFeedForegroundService.stopService(context)
                    currentScreen = Screen.PinCode
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(currentScreen) {
        if (currentScreen is Screen.Chats || currentScreen is Screen.ChatDetail) {
            NetFeedForegroundService.startService(context)
        } else {
            NetFeedForegroundService.stopService(context)
        }
    }

    Crossfade(
        targetState = currentScreen,
        animationSpec = tween(durationMillis = 350),
        label = "ScreenNavigationTransition"
    ) { screen ->
        when (screen) {
            is Screen.PinCode -> {
                PinCodeScreen(
                    onPinVerified = {
                        val persistentId = EphemeralCryptoManager.getOrInitPersistentUserHashId(context)
                        updateInteractionTime()
                        currentScreen = Screen.Chats(
                            userNickname = "Alex_Zero",
                            userHashId = persistentId
                        )
                    },
                    onSetupRequired = {
                        updateInteractionTime()
                        currentScreen = Screen.Login
                    }
                )
            }

            is Screen.Login -> {
                LoginScreen(
                    onContinue = { nickname, hashId ->
                        val persistentId = if (hashId.isNotBlank()) {
                            EphemeralCryptoManager.regenerateUserHashId(context)
                        } else {
                            EphemeralCryptoManager.getOrInitPersistentUserHashId(context)
                        }
                        updateInteractionTime()
                        currentScreen = Screen.Chats(
                            userNickname = nickname,
                            userHashId = persistentId
                        )
                    }
                )
            }

            is Screen.Chats -> {
                ChatsScreen(
                    userHashId = screen.userHashId,
                    onChatClick = { chatItem ->
                        updateInteractionTime()
                        currentScreen = Screen.ChatDetail(
                            contactName = chatItem.name,
                            contactHashId = chatItem.hashId,
                            userNickname = screen.userNickname,
                            userHashId = screen.userHashId,
                            contactEd25519PublicKey = chatItem.identityEd25519,
                            contactX25519PublicKey = chatItem.identityX25519,
                            contactIdentityVerificationStatus = chatItem.identityVerificationStatus
                        )
                    }
                )
            }

            is Screen.ChatDetail -> {
                ChatDetailScreen(
                    contactName = screen.contactName,
                    contactHashId = screen.contactHashId,
                    userHashId = screen.userHashId,
                    contactEd25519PublicKey = screen.contactEd25519PublicKey,
                    contactX25519PublicKey = screen.contactX25519PublicKey,
                    contactIdentityVerificationStatus = screen.contactIdentityVerificationStatus,
                    onBackClick = {
                        updateInteractionTime()
                        currentScreen = Screen.Chats(
                            userNickname = screen.userNickname,
                            userHashId = screen.userHashId
                        )
                    }
                )
            }
        }
    }
}
