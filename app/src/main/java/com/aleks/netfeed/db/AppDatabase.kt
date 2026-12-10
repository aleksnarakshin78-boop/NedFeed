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
    version = 10,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun contactEpochDao(): ContactEpochDao
    abstract fun handshakeSessionDao(): HandshakeSessionDao
    abstract fun replayRegistryDao(): ReplayRegistryDao
    abstract fun transportEventDedupDao(): TransportEventDedupDao
    abstract fun contactDao(): ContactDao
    abstract fun durableInboxDao(): DurableInboxDao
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
                createMessageStorageTables(db)
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE handshake_session ADD COLUMN peerHashId TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    """
                    UPDATE handshake_session
                    SET peerHashId = (
                        SELECT contactHashId FROM contacts
                        WHERE lower(identityEd25519) = lower(hex(handshake_session.peerIdentityPublicKey))
                        LIMIT 1
                    )
                    WHERE EXISTS (
                        SELECT 1 FROM contacts
                        WHERE lower(identityEd25519) = lower(hex(handshake_session.peerIdentityPublicKey))
                    )
                    """.trimIndent()
                )
                createMessageStorageTables(db)
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE contacts ADD COLUMN verifiedIdentityKeyHash TEXT"
                )
                db.execSQL(
                    "UPDATE contacts SET identityVerificationStatus = 'UNVERIFIED', " +
                        "verifiedIdentityKeyHash = NULL"
                )
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE handshake_session ADD COLUMN replayWindowMask INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE outbox ADD COLUMN claimedAt INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "UPDATE outbox SET status = 'PENDING_SEND', claimedAt = 0 " +
                        "WHERE status = 'SENDING'"
                )
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_handshake_session_peerHashId_status " +
                        "ON handshake_session(peerHashId, status)"
                )
                db.execSQL(
                    "UPDATE outbox SET status = 'PENDING_SEND' WHERE status = 'SENDING'"
                )
            }
        }

        private fun createMessageStorageTables(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS outbox (
                    messageId TEXT NOT NULL PRIMARY KEY,
                    sessionId BLOB NOT NULL,
                    sequenceNumber INTEGER NOT NULL,
                    ciphertextBlob BLOB NOT NULL,
                    status TEXT NOT NULL,
                    createdAt INTEGER NOT NULL,
                    claimedAt INTEGER NOT NULL DEFAULT 0,
                    FOREIGN KEY(sessionId) REFERENCES handshake_session(sessionId)
                        ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS index_outbox_sessionId_sequenceNumber " +
                    "ON outbox(sessionId, sequenceNumber)"
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS durable_inbox (
                    packetFingerprint BLOB NOT NULL PRIMARY KEY,
                    sessionId BLOB NOT NULL,
                    sequenceNumber INTEGER NOT NULL,
                    rawPacketBlob BLOB NOT NULL,
                    status TEXT NOT NULL,
                    createdAt INTEGER NOT NULL,
                    FOREIGN KEY(sessionId) REFERENCES handshake_session(sessionId)
                        ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS index_durable_inbox_sessionId_sequenceNumber " +
                    "ON durable_inbox(sessionId, sequenceNumber)"
            )
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DATABASE_NAME
                ).addMigrations(
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                    MIGRATION_9_10
                )
                .fallbackToDestructiveMigration(true)
                .build()
                INSTANCE = instance
                instance
            }
        }

        fun clearDatabase(context: Context): Boolean = synchronized(this) {
            try {
                INSTANCE?.close()
            } catch (_: Exception) {}
            INSTANCE = null
            val deletedDb = context.applicationContext.deleteDatabase(DATABASE_NAME)
            val walFile = context.applicationContext.getDatabasePath("$DATABASE_NAME-wal")
            val shmFile = context.applicationContext.getDatabasePath("$DATABASE_NAME-shm")
            if (walFile.exists()) walFile.delete()
            if (shmFile.exists()) shmFile.delete()
            deletedDb && !walFile.exists() && !shmFile.exists()
        }
    }
}
