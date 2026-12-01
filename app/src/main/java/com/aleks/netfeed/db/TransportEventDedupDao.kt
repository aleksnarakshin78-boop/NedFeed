package com.aleks.netfeed.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface TransportEventDedupDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entity: TransportEventDedupEntity): Long

    @Query("DELETE FROM transport_event_dedup WHERE seenAt < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long)

    @Transaction
    suspend fun recordIfNew(
        eventKey: String,
        seenAt: Long,
        cleanupBefore: Long?
    ): Boolean {
        if (cleanupBefore != null) {
            deleteOlderThan(cleanupBefore)
        }
        return insertIfAbsent(TransportEventDedupEntity(eventKey, seenAt)) != -1L
    }
}
