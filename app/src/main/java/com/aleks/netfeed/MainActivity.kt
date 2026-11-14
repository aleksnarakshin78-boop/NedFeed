package com.aleks.netfeed

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.aleks.netfeed.crypto.EphemeralCryptoManager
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
        val userHashId: String
    ) : Screen()
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            NetFeedTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    NetFeedNavigationApp()
                }
            }
        }
    }
}

@Composable
fun NetFeedNavigationApp() {
    var currentScreen by remember { mutableStateOf<Screen>(Screen.PinCode) }

    Crossfade(
        targetState = currentScreen,
        animationSpec = tween(durationMillis = 350),
        label = "ScreenNavigationTransition"
    ) { screen ->
        when (screen) {
            is Screen.PinCode -> {
                PinCodeScreen(
                    onPinVerified = {
                        val (newHashId, _) = EphemeralCryptoManager.initNewSessionKeys()
                        currentScreen = Screen.Chats(
                            userNickname = "Alex_Zero",
                            userHashId = newHashId
                        )
                    },
                    onSetupRequired = {
                        currentScreen = Screen.Login
                    }
                )
            }

            is Screen.Login -> {
                LoginScreen(
                    onContinue = { nickname, _ ->
                        val (newHashId, _) = EphemeralCryptoManager.initNewSessionKeys()
                        currentScreen = Screen.Chats(
                            userNickname = nickname,
                            userHashId = newHashId
                        )
                    }
                )
            }

            is Screen.Chats -> {
                ChatsScreen(
                    userHashId = screen.userHashId,
                    onChatClick = { chatItem ->
                        currentScreen = Screen.ChatDetail(
                            contactName = chatItem.name,
                            contactHashId = chatItem.hashId,
                            userNickname = screen.userNickname,
                            userHashId = screen.userHashId
                        )
                    }
                )
            }

            is Screen.ChatDetail -> {
                ChatDetailScreen(
                    contactName = screen.contactName,
                    contactHashId = screen.contactHashId,
                    userNickname = screen.userNickname,
                    userHashId = screen.userHashId,
                    onBackClick = {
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
