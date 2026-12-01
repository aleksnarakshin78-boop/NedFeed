package com.aleks.netfeed.security

import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.isInactivityTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityInactivityTest {

    @Test
    fun inactivityTimeoutTriggersCorrectly() {
        val startTime = 1_000_000L

        // Active interaction within 1 minute -> no timeout
        assertFalse(isInactivityTimeout(startTime, startTime + 60_000L, 120_000L))

        // Interaction exactly at 2 minutes -> timeout triggered
        assertTrue(isInactivityTimeout(startTime, startTime + 120_000L, 120_000L))

        // Inactivity after 5 minutes -> timeout triggered
        assertTrue(isInactivityTimeout(startTime, startTime + 300_000L, 120_000L))
    }

    @Test
    fun shredAllRamKeysClearsIdentityAndSessionState() {
        EphemeralCryptoManager.initSessionPinKey("1234")
        val identity = EphemeralCryptoManager.createIdentityKeys()
        EphemeralCryptoManager.installIdentityKeyPairForTesting(identity)
        EphemeralCryptoManager.storeContactSessionKey("#PEER1", byteArrayOf(1, 2, 3, 4))

        EphemeralCryptoManager.shredAllRamKeys()

        assertNull(EphemeralCryptoManager.getIdentityKeyPairInRam())
        assertNull(EphemeralCryptoManager.getContactSessionKey("#PEER1"))
        assertTrue(identity.ed25519PrivateKey.all { it == 0.toByte() })
        assertTrue(identity.x25519PrivateKey.all { it == 0.toByte() })
        assertTrue(identity.ed25519PublicKey.all { it == 0.toByte() })
        assertTrue(identity.x25519PublicKey.all { it == 0.toByte() })
    }

    @Test
    fun shredThenRestoreIdentityProducesWorkingKeyPairInRam() {
        val first = EphemeralCryptoManager.createIdentityKeys()
        EphemeralCryptoManager.installIdentityKeyPairForTesting(first)
        EphemeralCryptoManager.shredAllRamKeys()

        assertNull(EphemeralCryptoManager.getIdentityKeyPairInRam())

        val restored = EphemeralCryptoManager.createIdentityKeys()
        EphemeralCryptoManager.installIdentityKeyPairForTesting(restored)

        val inRam = EphemeralCryptoManager.getIdentityKeyPairInRam()
        assertTrue(inRam != null)
        assertTrue(inRam!!.ed25519PrivateKey.isNotEmpty())
        assertTrue(inRam.ed25519PublicKey.isNotEmpty())
        assertTrue(inRam.x25519PrivateKey.isNotEmpty())
        assertTrue(inRam.x25519PublicKey.isNotEmpty())
    }
}

