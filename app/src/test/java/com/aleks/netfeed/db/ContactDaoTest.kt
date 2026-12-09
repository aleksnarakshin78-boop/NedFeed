package com.aleks.netfeed.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ContactDaoTest {

    @Test
    fun contactEntityDataMapping() {
        val contact = ContactEntity(
            contactHashId = "#HASH_123",
            name = "Bob",
            lastMessage = "Hello",
            time = "12:00",
            unreadCount = 1,
            identityEd25519 = "abcd1234",
            identityX25519 = "5678efgh",
            identityVerificationStatus = "VERIFIED",
            safetyFingerprint = "FINGERPRINT_123",
            verifiedIdentityKeyHash = "bound-key-hash"
        )

        assertEquals("#HASH_123", contact.contactHashId)
        assertEquals("Bob", contact.name)
        assertEquals("VERIFIED", contact.identityVerificationStatus)
        assertEquals("FINGERPRINT_123", contact.safetyFingerprint)
        assertEquals("bound-key-hash", contact.verifiedIdentityKeyHash)
    }

    @Test
    fun contactEntityDefaultValues() {
        val defaultContact = ContactEntity(
            contactHashId = "#HASH_DEF",
            name = "Alice"
        )

        assertEquals("", defaultContact.lastMessage)
        assertEquals("", defaultContact.time)
        assertEquals(0, defaultContact.unreadCount)
        assertNull(defaultContact.identityEd25519)
        assertNull(defaultContact.identityX25519)
        assertEquals("UNVERIFIED", defaultContact.identityVerificationStatus)
        assertNull(defaultContact.safetyFingerprint)
        assertNull(defaultContact.verifiedIdentityKeyHash)
    }

    @Test
    fun identityKeyHashChangesWhenEitherPublicKeyChanges() {
        val original = ContactDao.identityKeyHash("AA".repeat(32), "BB".repeat(32))
        val changedEd = ContactDao.identityKeyHash("CC".repeat(32), "BB".repeat(32))
        val changedX = ContactDao.identityKeyHash("AA".repeat(32), "DD".repeat(32))

        assertNotEquals(original, changedEd)
        assertNotEquals(original, changedX)
        assertEquals(original, ContactDao.identityKeyHash("aa".repeat(32), "bb".repeat(32)))
    }
}
