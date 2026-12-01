package com.aleks.netfeed.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ContactEpochEntity::class,
        ReplayRegistryEntity::class,
        HandshakeSessionEntity::class,
        DurableInboxEntity::class,
        OutboxEntity::class,
        TransportEventDedupEntity::class,
        ContactEntity::class
    ],
    version = 5,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun contactEpochDao(): ContactEpochDao
    abstract fun handshakeSessionDao(): HandshakeSessionDao
    abstract fun replayRegistryDao(): ReplayRegistryDao
    abstract fun transportEventDedupDao(): TransportEventDedupDao
    abstract fun contactDao(): ContactDao
    abstract fun outboxDao(): OutboxDao

    companion object {
        private const val DATABASE_NAME = "netfeed_epoch_db"

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE handshake_session ADD COLUMN generation INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE handshake_session ADD COLUMN peerIdentityPublicKey BLOB NOT NULL DEFAULT X''")
                db.execSQL("ALTER TABLE handshake_session ADD COLUMN peerStaticPublicKey BLOB NOT NULL DEFAULT X''")
                db.execSQL("ALTER TABLE handshake_session ADD COLUMN isInitiator INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE handshake_session SET status = 'REVOKED'")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_handshake_session_peerMasterId_status_generation " +
                        "ON handshake_session(peerMasterId, status, generation)"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE contact_epoch_state ADD COLUMN encryptedEpochRoot BLOB")
                db.execSQL(
                    "UPDATE contact_epoch_state SET sharedSecret = '', epochState = 'REVOKED', " +
                        "nextIncomingTopic = NULL"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS transport_event_dedup (" +
                        "eventKey TEXT NOT NULL, seenAt INTEGER NOT NULL, PRIMARY KEY(eventKey))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_transport_event_dedup_seenAt " +
                        "ON transport_event_dedup(seenAt)"
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS contacts (" +
                        "contactHashId TEXT NOT NULL PRIMARY KEY, " +
                        "name TEXT NOT NULL, " +
                        "lastMessage TEXT NOT NULL DEFAULT '', " +
                        "time TEXT NOT NULL DEFAULT '', " +
                        "unreadCount INTEGER NOT NULL DEFAULT 0, " +
                        "identityEd25519 TEXT, " +
                        "identityX25519 TEXT, " +
                        "identityVerificationStatus TEXT NOT NULL DEFAULT 'UNVERIFIED', " +
                        "safetyFingerprint TEXT, " +
                        "createdAt INTEGER NOT NULL DEFAULT 0)"
                )
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DATABASE_NAME
                ).addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).build()
                INSTANCE = instance
                instance
            }
        }

        fun clearDatabase(context: Context): Boolean = synchronized(this) {
            INSTANCE?.close()
            INSTANCE = null
            context.applicationContext.deleteDatabase(DATABASE_NAME)
        }
    }
}
