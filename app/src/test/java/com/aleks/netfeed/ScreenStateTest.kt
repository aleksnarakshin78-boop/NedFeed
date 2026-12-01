package com.aleks.netfeed

import androidx.compose.runtime.saveable.SaverScope
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ScreenStateTest {

    private val dummyScope = SaverScope { true }

    @Before
    fun setUp() {
        EphemeralCryptoManager.initSessionPinKey("1234")
    }

    @After
    fun tearDown() {
        EphemeralCryptoManager.clearSessionPinKey()
    }

    @Test
    fun screenSaverPreservesChatsAndChatDetailStateAcrossConfigChanges() {
        val chatScreen: Screen = Screen.Chats("Alex", "#USER123")
        val savedBundle = with(ScreenSaver) { dummyScope.save(chatScreen) }
        val restoredChat = ScreenSaver.restore(savedBundle!!)

        assertTrue(restoredChat is Screen.Chats)
        assertEquals("Alex", (restoredChat as Screen.Chats).userNickname)
        assertEquals("#USER123", restoredChat.userHashId)

        val detailScreen: Screen = Screen.ChatDetail(
            contactName = "Anna",
            contactHashId = "#ANNA_HASH",
            userNickname = "Alex",
            userHashId = "#USER123",
            contactEd25519PublicKey = "ed25519key",
            contactX25519PublicKey = "x25519key",
            contactIdentityVerificationStatus = "VERIFIED"
        )

        val savedDetailBundle = with(ScreenSaver) { dummyScope.save(detailScreen) }
        val restoredDetail = ScreenSaver.restore(savedDetailBundle!!)

        assertTrue(restoredDetail is Screen.ChatDetail)
        val detail = restoredDetail as Screen.ChatDetail
        assertEquals("Anna", detail.contactName)
        assertEquals("#ANNA_HASH", detail.contactHashId)
        assertEquals("VERIFIED", detail.contactIdentityVerificationStatus)
    }

    @Test
    fun screenSaverForcesPinCodeOnNullSessionPinKey() {
        EphemeralCryptoManager.clearSessionPinKey()
        val chatScreen: Screen = Screen.Chats("Alex", "#USER123")
        val savedBundle = with(ScreenSaver) { dummyScope.save(chatScreen) }
        val restoredChat = ScreenSaver.restore(savedBundle!!)

        assertTrue(restoredChat is Screen.PinCode)
    }

    @Test
    fun screenSaverDefaultsToPinCodeScreenOnUnknownBundle() {
        val restored = ScreenSaver.restore(emptyList<Any>())
        assertTrue(restored is Screen.PinCode)
    }
}

