package com.aleks.netfeed.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import java.security.MessageDigest

@Dao
interface ContactDao {
    @Query("SELECT * FROM contacts ORDER BY createdAt DESC")
    fun observeAllContacts(): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contacts ORDER BY createdAt DESC")
    suspend fun getAllContacts(): List<ContactEntity>

    @Query("SELECT * FROM contacts WHERE contactHashId = :contactHashId LIMIT 1")
    suspend fun getContact(contactHashId: String): ContactEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrReplaceContact(contact: ContactEntity)

    @Transaction
    suspend fun upsertContact(contact: ContactEntity) {
        val existing = getContact(contact.contactHashId)
        val currentKeyHash = identityKeyHash(contact.identityEd25519, contact.identityX25519)
        val verifiedKeyStillMatches =
            existing?.identityVerificationStatus == "VERIFIED" &&
                existing.verifiedIdentityKeyHash != null &&
                existing.verifiedIdentityKeyHash == currentKeyHash

        val normalized = if (contact.identityVerificationStatus == "VERIFIED") {
            contact.copy(
                identityVerificationStatus = "VERIFIED",
                verifiedIdentityKeyHash = currentKeyHash
            )
        } else if (verifiedKeyStillMatches) {
            contact.copy(
                identityVerificationStatus = "VERIFIED",
                verifiedIdentityKeyHash = existing?.verifiedIdentityKeyHash
            )
        } else if (existing?.identityVerificationStatus == "VERIFIED" &&
            !verifiedKeyStillMatches
        ) {
            contact.copy(
                identityVerificationStatus = "UNVERIFIED",
                verifiedIdentityKeyHash = null
            )
        } else {
            contact.copy(
                identityVerificationStatus = "UNVERIFIED",
                verifiedIdentityKeyHash = null
            )
        }
        insertOrReplaceContact(normalized)
    }

    @Query("DELETE FROM contacts WHERE contactHashId = :contactHashId")
    suspend fun deleteContact(contactHashId: String)

    @Query("UPDATE contacts SET identityVerificationStatus = :status WHERE contactHashId = :contactHashId")
    suspend fun updateVerificationStatus(contactHashId: String, status: String)

    @Transaction
    suspend fun verifyContactIdentity(
        contactHashId: String,
        identityEd25519: String,
        identityX25519: String,
        safetyFingerprint: String
    ) {
        val contact = getContact(contactHashId)
            ?: return
        upsertContact(
            contact.copy(
                identityEd25519 = identityEd25519,
                identityX25519 = identityX25519,
                identityVerificationStatus = "VERIFIED",
                safetyFingerprint = safetyFingerprint,
                verifiedIdentityKeyHash = identityKeyHash(identityEd25519, identityX25519)
            )
        )
    }

    companion object {
        fun identityKeyHash(identityEd25519: String?, identityX25519: String?): String? {
            if (identityEd25519.isNullOrBlank() || identityX25519.isNullOrBlank()) return null
            val material = identityEd25519.lowercase().trim() + ":" +
                identityX25519.lowercase().trim()
            return MessageDigest.getInstance("SHA-256")
                .digest(material.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }
}
