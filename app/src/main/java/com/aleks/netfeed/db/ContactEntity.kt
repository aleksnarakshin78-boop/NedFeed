package com.aleks.netfeed.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "contacts")
data class ContactEntity(
    @PrimaryKey
    val contactHashId: String,
    val name: String,
    val lastMessage: String = "",
    val time: String = "",
    val unreadCount: Int = 0,
    val identityEd25519: String? = null,
    val identityX25519: String? = null,
    val identityVerificationStatus: String = "UNVERIFIED",
    val safetyFingerprint: String? = null,
    val verifiedIdentityKeyHash: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)
