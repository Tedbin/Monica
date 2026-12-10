package takagi.ru.monica.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import takagi.ru.monica.security.SessionManager

/**
 * Grouped local writes stay atomic.
 *
 * no-bitwarden: this branch has no 86→85 downgrade migration (`PasswordDatabase` is at a higher
 * version), so the upstream schema-85 downgrade cases cannot compile or run here. The file is kept
 * so upstream merges stay conflict-free; only the backend-independent case remains.
 */
class Schema85CompatibilityTest {
    private inline fun <T : androidx.room.RoomDatabase, R> T.use(block: (T) -> R): R = try { block(this) } finally { close() }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun failedCancelledAndLockedGroupedWritesRemainAtomicWithoutJournal() = runBlocking {
        val wasUnlocked=SessionManager.isUnlocked.value
        SessionManager.markUnlocked()
        Room.inMemoryDatabaseBuilder(context,PasswordDatabase::class.java).build().use { db ->
            try {
                suspend fun insert() = db.passwordEntryDao().insertPasswordEntry(PasswordEntry(title="rollback",username="",password="cipher",website=""))
                assertTrue(runCatching { db.passwordEntryDao().commitLocalPasswordSave { insert(); error("synthetic") } }.isFailure)
                assertTrue(db.passwordEntryDao().getAllPasswordEntriesSync().isEmpty())
                val job=launch { db.passwordEntryDao().commitLocalPasswordSave { insert(); throw CancellationException("synthetic") } }
                job.join()
                assertTrue(db.passwordEntryDao().getAllPasswordEntriesSync().isEmpty())
                assertTrue(runCatching { db.passwordEntryDao().commitLocalPasswordSave { insert(); SessionManager.markLocked() } }.isFailure)
                assertTrue(db.passwordEntryDao().getAllPasswordEntriesSync().isEmpty())
            } finally { if (wasUnlocked) SessionManager.markUnlocked() else SessionManager.markLocked() }
        }
    }
}
