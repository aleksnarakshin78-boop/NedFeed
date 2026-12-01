package com.aleks.netfeed.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "transport_event_dedup",
    indices = [Index(value = ["seenAt"])]
)
data class TransportEventDedupEntity(
    @PrimaryKey
    val eventKey: String,
    val seenAt: Long
)
