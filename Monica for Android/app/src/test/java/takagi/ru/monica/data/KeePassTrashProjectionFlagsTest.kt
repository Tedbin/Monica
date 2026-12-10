package takagi.ru.monica.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Date

@RunWith(RobolectricTestRunner::class)
class KeePassTrashProjectionFlagsTest {
    private lateinit var database: PasswordDatabase

    @Before
    fun setUp() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        database = Room.inMemoryDatabaseBuilder(application, PasswordDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun passwordTrashFlagsUpdateWithoutTouchingOtherEntries() = runBlocking {
        val databaseId = database.localKeePassDatabaseDao().insertDatabase(
            LocalKeePassDatabase(name = "Vault", filePath = "vault.kdbx")
        )
        database.passwordEntryDao().insert(
            PasswordEntry(
                title = "active",
                website = "",
                username = "user",
                password = "",
                keepassDatabaseId = databaseId,
                keepassEntryUuid = "uuid-active"
            )
        )
        database.passwordEntryDao().insert(
            PasswordEntry(
                title = "trashed",
                website = "",
                username = "user",
                password = "",
                keepassDatabaseId = databaseId,
                keepassEntryUuid = "uuid-trashed"
            )
        )

        val firstDeletedAt = Date(1_000L)
        database.passwordEntryDao().markKeePassEntriesDeletedByUuid(
            databaseId = databaseId,
            entryUuids = listOf("uuid-trashed"),
            deletedAt = firstDeletedAt
        )

        val trashed = database.passwordEntryDao().findByKeePassEntryUuid(databaseId, "uuid-trashed")
        assertTrue(trashed?.isDeleted == true)
        assertEquals(firstDeletedAt, trashed?.deletedAt)
        assertFalse(
            database.passwordEntryDao().findByKeePassEntryUuid(databaseId, "uuid-active")?.isDeleted == true
        )

        database.passwordEntryDao().markKeePassEntriesDeletedByUuid(
            databaseId = databaseId,
            entryUuids = listOf("uuid-trashed"),
            deletedAt = Date(2_000L)
        )
        assertEquals(
            firstDeletedAt,
            database.passwordEntryDao().findByKeePassEntryUuid(databaseId, "uuid-trashed")?.deletedAt
        )

        database.passwordEntryDao().clearKeePassEntriesDeletedByUuid(
            databaseId = databaseId,
            entryUuids = listOf("uuid-trashed")
        )
        val restored = database.passwordEntryDao().findByKeePassEntryUuid(databaseId, "uuid-trashed")
        assertFalse(restored?.isDeleted == true)
        assertNull(restored?.deletedAt)
    }

    @Test
    fun archiveFavoriteAndProjectionDeleteFlagsFollowKeePassState() = runBlocking {
        val databaseId = database.localKeePassDatabaseDao().insertDatabase(
            LocalKeePassDatabase(name = "Vault", filePath = "vault.kdbx")
        )
        database.passwordEntryDao().insert(
            PasswordEntry(
                title = "one",
                website = "",
                username = "user",
                password = "",
                keepassDatabaseId = databaseId,
                keepassEntryUuid = "uuid-one"
            )
        )
        database.passwordEntryDao().insert(
            PasswordEntry(
                title = "two",
                website = "",
                username = "user",
                password = "",
                keepassDatabaseId = databaseId,
                keepassEntryUuid = "uuid-two"
            )
        )

        val archivedAt = Date(4_000L)
        database.passwordEntryDao().markKeePassEntriesArchivedByUuid(
            databaseId = databaseId,
            entryUuids = listOf("uuid-one"),
            archivedAt = archivedAt
        )
        database.passwordEntryDao().markKeePassEntriesFavoriteByUuid(
            databaseId = databaseId,
            entryUuids = listOf("uuid-two")
        )

        val archived = database.passwordEntryDao().findByKeePassEntryUuid(databaseId, "uuid-one")
        val favorite = database.passwordEntryDao().findByKeePassEntryUuid(databaseId, "uuid-two")
        assertTrue(archived?.isArchived == true)
        assertEquals(archivedAt, archived?.archivedAt)
        assertTrue(favorite?.isFavorite == true)
        assertFalse(archived?.isFavorite == true)
        assertFalse(favorite?.isArchived == true)

        database.passwordEntryDao().clearKeePassEntriesArchivedByUuid(databaseId, listOf("uuid-one"))
        database.passwordEntryDao().clearKeePassEntriesFavoriteByUuid(databaseId, listOf("uuid-two"))
        assertFalse(
            database.passwordEntryDao().findByKeePassEntryUuid(databaseId, "uuid-one")?.isArchived == true
        )
        assertFalse(
            database.passwordEntryDao().findByKeePassEntryUuid(databaseId, "uuid-two")?.isFavorite == true
        )

        database.passwordEntryDao().deleteKeePassEntriesByUuid(databaseId, listOf("uuid-one"))
        assertNull(database.passwordEntryDao().findByKeePassEntryUuid(databaseId, "uuid-one"))
    }

    @Test
    fun secureItemTrashFlagsUpdateWithoutTouchingOtherItems() = runBlocking {
        val databaseId = database.localKeePassDatabaseDao().insertDatabase(
            LocalKeePassDatabase(name = "Vault", filePath = "vault.kdbx")
        )
        database.secureItemDao().insertItem(
            SecureItem(
                itemType = ItemType.TOTP,
                title = "active",
                itemData = "{}",
                keepassDatabaseId = databaseId,
                keepassEntryUuid = "uuid-active"
            )
        )
        database.secureItemDao().insertItem(
            SecureItem(
                itemType = ItemType.TOTP,
                title = "trashed",
                itemData = "{}",
                keepassDatabaseId = databaseId,
                keepassEntryUuid = "uuid-trashed"
            )
        )

        val deletedAt = Date(3_000L)
        database.secureItemDao().markKeePassItemsDeletedByUuid(
            databaseId = databaseId,
            entryUuids = listOf("uuid-trashed"),
            deletedAt = deletedAt
        )

        val trashed = database.secureItemDao().findByKeePassEntryUuid(databaseId, "uuid-trashed")
        assertTrue(trashed?.isDeleted == true)
        assertEquals(deletedAt, trashed?.deletedAt)
        assertFalse(
            database.secureItemDao().findByKeePassEntryUuid(databaseId, "uuid-active")?.isDeleted == true
        )

        database.secureItemDao().clearKeePassItemsDeletedByUuid(
            databaseId = databaseId,
            entryUuids = listOf("uuid-trashed")
        )
        val restored = database.secureItemDao().findByKeePassEntryUuid(databaseId, "uuid-trashed")
        assertFalse(restored?.isDeleted == true)
        assertNull(restored?.deletedAt)

        database.secureItemDao().deleteKeePassItemsByUuid(databaseId, listOf("uuid-active"))
        assertNull(database.secureItemDao().findByKeePassEntryUuid(databaseId, "uuid-active"))
    }
}
