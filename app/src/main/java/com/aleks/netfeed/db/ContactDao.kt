package com.aleks.netfeed.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ContactDao {
    @Query("SELECT * FROM contacts ORDER BY createdAt DESC")
    fun observeAllContacts(): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contacts ORDER BY createdAt DESC")
    suspend fun getAllContacts(): List<ContactEntity>

    @Query("SELECT * FROM contacts WHERE contactHashId = :contactHashId LIMIT 1")
    suspend fun getContact(contactHashId: String): ContactEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContact(contact: ContactEntity)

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
                safetyFingerprint = safetyFingerprint
            )
        )
    }
}
