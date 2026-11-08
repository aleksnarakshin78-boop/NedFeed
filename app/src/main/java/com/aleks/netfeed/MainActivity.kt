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
import com.aleks.netfeed.screens.ChatDetailScreen
import com.aleks.netfeed.screens.ChatsScreen
import com.aleks.netfeed.screens.LoginScreen
import com.aleks.netfeed.ui.theme.NetFeedTheme

/**
 * Иерархия состояний экранов и данных сессии анонимного мессенджера NetFeed
 */
sealed class Screen {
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
    // 1. Управление состоянием активного экрана через remember { mutableStateOf(...) }
    var currentScreen by remember { mutableStateOf<Screen>(Screen.Login) }

    // 2. Плавное анимационное переключение экранов (Crossfade)
    Crossfade(
        targetState = currentScreen,
        animationSpec = tween(durationMillis = 350),
        label = "ScreenNavigationTransition"
    ) { screen ->
        when (screen) {
            is Screen.Login -> {
                LoginScreen(
                    onContinue = { nickname, hashId ->
                        // После генерации Хеш-ID и никнейма открываем экран списков чатов
                        currentScreen = Screen.Chats(
                            userNickname = nickname,
                            userHashId = hashId
                        )
                    }
                )
            }

            is Screen.Chats -> {
                ChatsScreen(
                    userHashId = screen.userHashId,
                    onChatClick = { chatItem ->
                        // Переход на экран чата с выбранным контактом (передаем Имя и Хеш-ID)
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
                        // Нажатие стрелки "Назад" возвращает пользователя обратно в список чатов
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
