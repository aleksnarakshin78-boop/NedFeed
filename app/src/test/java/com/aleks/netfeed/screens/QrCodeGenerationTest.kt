package com.aleks.netfeed.screens

import org.junit.Assert.assertNull
import org.junit.Test

class QrCodeGenerationTest {

    @Test
    fun rejectsInvalidQrInputBeforeAllocatingBitmap() {
        val publicKey = ByteArray(32) { 1 }
        val fingerprint = "0123456789ABCDEF01234567"

        assertNull(
            generateQrBitmap(
                "",
                identityEd25519 = publicKey,
                identityX25519 = publicKey,
                safetyFingerprint = fingerprint
            )
        )
        assertNull(
            generateQrBitmap(
                "invalid",
                identityEd25519 = publicKey,
                identityX25519 = publicKey,
                safetyFingerprint = fingerprint
            )
        )
        assertNull(
            generateQrBitmap(
                "#ABC12345",
                size = 0,
                identityEd25519 = publicKey,
                identityX25519 = publicKey,
                safetyFingerprint = fingerprint
            )
        )
        assertNull(
            generateQrBitmap(
                "#ABC12345",
                identityEd25519 = ByteArray(31),
                identityX25519 = publicKey,
                safetyFingerprint = fingerprint
            )
        )
        assertNull(
            generateQrBitmap(
                "#ABC12345",
                identityEd25519 = publicKey,
                identityX25519 = publicKey,
                safetyFingerprint = "invalid"
            )
        )
    }
}
