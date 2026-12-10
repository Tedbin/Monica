package takagi.ru.monica.data

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeePassWriteRecoveryMigrationTest {
    @Test
    fun migration78To79CreatesLedgerOutboxAndCascadeOwnership() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(78) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                },
            )
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(configuration)
        val database = helper.writableDatabase
        try {
            database.execSQL("PRAGMA foreign_keys = ON")
            database.execSQL(
                """
                CREATE TABLE local_keepass_databases (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL
                )
                """.trimIndent(),
            )
            database.execSQL("INSERT INTO local_keepass_databases(id) VALUES (7)")

            PasswordDatabase.MIGRATION_78_79.migrate(database)

            assertTrue("keepass_write_intents" in tableNames(database))
            assertTrue("keepass_remote_upload_outbox" in tableNames(database))
            assertTrue(
                "index_keepass_write_intents_idempotency_key" in
                    indexNames(database, "keepass_write_intents"),
            )
            assertTrue(
                "index_keepass_remote_upload_outbox_database_id_state_next_attempt_at" in
                    indexNames(database, "keepass_remote_upload_outbox"),
            )

            database.execSQL(
                """
                INSERT INTO keepass_write_intents (
                    transaction_id, database_id, base_revision_hash, base_revision_size,
                    candidate_revision_hash, candidate_revision_size, projection_kind,
                    projection_state, remote_state, commit_state, idempotency_key,
                    created_at, updated_at
                ) VALUES (
                    'tx-1', 7, 'base', 10, 'candidate', 20, 'ENTRY_COUNT',
                    'PENDING', 'WAITING_COMMIT', 'INTENT', 'upload-1', 1, 1
                )
                """.trimIndent(),
            )
            database.execSQL(
                """
                INSERT INTO keepass_remote_upload_outbox (
                    idempotency_key, transaction_id, database_id, base_revision_hash,
                    base_revision_size, candidate_revision_hash, candidate_revision_size,
                    payload_json, state, attempt_count, created_at, updated_at
                ) VALUES (
                    'upload-1', 'tx-1', 7, 'base', 10, 'candidate', 20,
                    '{}', 'WAITING_COMMIT', 0, 1, 1
                )
                """.trimIndent(),
            )
            database.execSQL("DELETE FROM local_keepass_databases WHERE id = 7")
            assertEquals(0L, count(database, "keepass_write_intents"))
            assertEquals(0L, count(database, "keepass_remote_upload_outbox"))
        } finally {
            helper.close()
        }
    }

    @Test
    fun migration79To80AddsPasswordGroupColumnWithoutLosingEntries() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(79) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                },
            )
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(configuration)
        val database = helper.writableDatabase
        try {
            database.execSQL(
                "CREATE TABLE password_entries (id INTEGER PRIMARY KEY NOT NULL, title TEXT NOT NULL)",
            )
            database.execSQL("INSERT INTO password_entries(id, title) VALUES (1, 'existing')")

            PasswordDatabase.MIGRATION_79_80.migrate(database)

            val columns = buildSet {
                database.query("PRAGMA table_info(password_entries)").use { cursor ->
                    val nameIndex = cursor.getColumnIndexOrThrow("name")
                    while (cursor.moveToNext()) add(cursor.getString(nameIndex))
                }
            }
            assertTrue("password_group_id" in columns)
            assertEquals(
                "existing",
                database.query("SELECT title FROM password_entries WHERE id = 1").use { cursor ->
                    check(cursor.moveToFirst())
                    cursor.getString(0)
                },
            )
        } finally {
            helper.close()
        }
    }

    private fun tableNames(database: androidx.sqlite.db.SupportSQLiteDatabase): Set<String> = buildSet {
        database.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
            while (cursor.moveToNext()) add(cursor.getString(0))
        }
    }

    private fun indexNames(
        database: androidx.sqlite.db.SupportSQLiteDatabase,
        table: String,
    ): Set<String> = buildSet {
        database.query("PRAGMA index_list(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) add(cursor.getString(nameIndex))
        }
    }

    private fun count(database: androidx.sqlite.db.SupportSQLiteDatabase, table: String): Long {
        return database.query("SELECT COUNT(*) FROM `$table`").use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
        }
    }
}
