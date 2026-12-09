package com.aleks.netfeed.db

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {

    @Test
    fun migration8To9AddsClaimTimestampAndRecoversSendingOutbox() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "migration-8-9-test.db"
        context.deleteDatabase(databaseName)
        val factory = FrameworkSQLiteOpenHelperFactory()
        val version8Helper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(8) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE outbox (" +
                                "messageId TEXT NOT NULL PRIMARY KEY, " +
                                "sessionId BLOB NOT NULL, " +
                                "sequenceNumber INTEGER NOT NULL, " +
                                "ciphertextBlob BLOB NOT NULL, " +
                                "status TEXT NOT NULL, " +
                                "createdAt INTEGER NOT NULL)"
                        )
                        db.execSQL(
                            "INSERT INTO outbox " +
                                "(messageId, sessionId, sequenceNumber, ciphertextBlob, status, createdAt) " +
                                "VALUES ('stuck', X'01', 1, X'02', 'SENDING', 1)"
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        version8Helper.writableDatabase
        version8Helper.close()

        val migratedHelper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(9) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        assertEquals(8, oldVersion)
                        assertEquals(9, newVersion)
                        AppDatabase.MIGRATION_8_9.migrate(db)
                    }
                })
                .build()
        )

        try {
            val db = migratedHelper.writableDatabase
            db.query(
                "SELECT status, claimedAt FROM outbox WHERE messageId = 'stuck'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("PENDING_SEND", cursor.getString(0))
                assertEquals(0L, cursor.getLong(1))
            }
        } finally {
            migratedHelper.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun migration6To7RevokesExistingVerificationAndAddsKeyBinding() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "migration-6-7-test.db"
        context.deleteDatabase(databaseName)
        val factory = FrameworkSQLiteOpenHelperFactory()
        val version6Helper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE contacts (" +
                                "contactHashId TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, " +
                                "lastMessage TEXT NOT NULL DEFAULT '', time TEXT NOT NULL DEFAULT '', " +
                                "unreadCount INTEGER NOT NULL DEFAULT 0, identityEd25519 TEXT, " +
                                "identityX25519 TEXT, " +
                                "identityVerificationStatus TEXT NOT NULL DEFAULT 'UNVERIFIED', " +
                                "safetyFingerprint TEXT, createdAt INTEGER NOT NULL DEFAULT 0)"
                        )
                        db.execSQL(
                            "INSERT INTO contacts " +
                                "(contactHashId, name, identityVerificationStatus) " +
                                "VALUES ('#A', 'Alice', 'VERIFIED')"
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        version6Helper.writableDatabase
        version6Helper.close()

        val migratedHelper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(7) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        assertEquals(6, oldVersion)
                        assertEquals(7, newVersion)
                        AppDatabase.MIGRATION_6_7.migrate(db)
                    }
                })
                .build()
        )
        try {
            val db = migratedHelper.writableDatabase
            db.query(
                "SELECT identityVerificationStatus, verifiedIdentityKeyHash " +
                    "FROM contacts WHERE contactHashId = '#A'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("UNVERIFIED", cursor.getString(0))
                assertTrue(cursor.isNull(1))
            }
        } finally {
            migratedHelper.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun migration4To5CreatesMessageTablesWithIndexesAndForeignKeys() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "migration-4-5-test.db"
        context.deleteDatabase(databaseName)

        val factory = FrameworkSQLiteOpenHelperFactory()
        val version4Helper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE handshake_session (" +
                                "sessionId BLOB NOT NULL PRIMARY KEY)"
                        )
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) = Unit
                })
                .build()
        )
        version4Helper.writableDatabase
        version4Helper.close()

        val migratedHelper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) {
                        assertEquals(4, oldVersion)
                        assertEquals(5, newVersion)
                        AppDatabase.MIGRATION_4_5.migrate(db)
                    }
                })
                .build()
        )

        try {
            val db = migratedHelper.writableDatabase
            assertTableExists(db, "outbox")
            assertTableExists(db, "durable_inbox")
            assertIndexIsUnique(db, "outbox", "index_outbox_sessionId_sequenceNumber")
            assertIndexIsUnique(db, "durable_inbox", "index_durable_inbox_sessionId_sequenceNumber")
            assertSessionForeignKey(db, "outbox")
            assertSessionForeignKey(db, "durable_inbox")

            db.execSQL("PRAGMA foreign_keys = ON")
            var orphanInsertRejected = false
            try {
                db.execSQL(
                    "INSERT INTO outbox " +
                        "(messageId, sessionId, sequenceNumber, ciphertextBlob, status, createdAt) " +
                        "VALUES (?, ?, ?, ?, ?, ?)",
                    arrayOf("orphan", byteArrayOf(1), 1L, byteArrayOf(2), "PENDING_SEND", 1L)
                )
            } catch (_: SQLiteConstraintException) {
                orphanInsertRejected = true
            }
            assertTrue("Outbox must reject rows without a handshake session", orphanInsertRejected)
        } finally {
            migratedHelper.close()
            context.deleteDatabase(databaseName)
        }
    }

    private fun assertTableExists(db: SupportSQLiteDatabase, tableName: String) {
        db.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(tableName)
        ).use { cursor ->
            assertTrue("Missing table $tableName", cursor.moveToFirst())
        }
    }

    private fun assertIndexIsUnique(
        db: SupportSQLiteDatabase,
        tableName: String,
        indexName: String
    ) {
        db.query("PRAGMA index_list($tableName)").use { cursor ->
            val nameColumn = cursor.getColumnIndexOrThrow("name")
            val uniqueColumn = cursor.getColumnIndexOrThrow("unique")
            while (cursor.moveToNext()) {
                if (cursor.getString(nameColumn) == indexName) {
                    assertEquals(1, cursor.getInt(uniqueColumn))
                    return
                }
            }
        }
        throw AssertionError("Missing unique index $indexName")
    }

    private fun assertSessionForeignKey(db: SupportSQLiteDatabase, tableName: String) {
        db.query("PRAGMA foreign_key_list($tableName)").use { cursor ->
            val tableColumn = cursor.getColumnIndexOrThrow("table")
            val fromColumn = cursor.getColumnIndexOrThrow("from")
            val toColumn = cursor.getColumnIndexOrThrow("to")
            val onDeleteColumn = cursor.getColumnIndexOrThrow("on_delete")
            while (cursor.moveToNext()) {
                if (cursor.getString(tableColumn) == "handshake_session") {
                    assertEquals("sessionId", cursor.getString(fromColumn))
                    assertEquals("sessionId", cursor.getString(toColumn))
                    assertEquals("RESTRICT", cursor.getString(onDeleteColumn))
                    return
                }
            }
        }
        throw AssertionError("$tableName must reference handshake_session")
    }
}
