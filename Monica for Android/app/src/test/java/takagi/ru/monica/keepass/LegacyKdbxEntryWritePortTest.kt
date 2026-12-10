package takagi.ru.monica.keepass

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.utils.KeePassCustomFieldData

/**
 * The legacy editor keeps its own field mapping, but its KDBX writes cross one
 * typed port and a failed write always rolls the Room row back.
 */
@RunWith(RobolectricTestRunner::class)
class LegacyKdbxEntryWritePortTest {

    @Test
    fun createWritesKdbxAfterRoomAndRollsBackOnFailure() = runBlocking {
        val port = FakeLegacyPort(upsertResult = Result.failure(IllegalStateException("kdbx-down")))
        val executor = KeePassPasswordCreateExecutor(port)
        var rolledBack: Long? = null
        val entry = passwordEntry()

        val result = executor.create(
            localEntry = entry,
            syncEntry = entry,
            insertEntry = { 42L },
            rollbackEntry = { rolledBack = it },
            resolvePassword = { it.password },
            customFields = listOf(
                KeePassCustomFieldData(title = "field", value = "value", isProtected = false),
            ),
        )

        assertNull(result)
        assertEquals(1, port.upserts)
        assertEquals(42L, port.lastEntries.single().id)
        assertEquals(42L, port.lastCustomFields.keys.single())
        assertEquals(42L, rolledBack)
    }

    @Test
    fun createReturnsTheInsertedIdWhenKdbxSucceeds() = runBlocking {
        val port = FakeLegacyPort(upsertResult = Result.success(1))
        val executor = KeePassPasswordCreateExecutor(port)
        var rolledBack = false

        val result = executor.create(
            localEntry = passwordEntry(),
            syncEntry = passwordEntry(),
            insertEntry = { 7L },
            rollbackEntry = { rolledBack = true },
            resolvePassword = { it.password },
        )

        assertEquals(7L, result)
        assertFalse(rolledBack)
        assertEquals(1, port.upserts)
    }

    @Test
    fun updatePersistsRoomOnlyAfterKdbxSucceeds() = runBlocking {
        val port = FakeLegacyPort(updateResult = Result.success(Unit))
        val executor = KeePassPasswordUpdateExecutor(port)
        var persisted = false

        val result = executor.syncUpdatedEntry(
            existingEntry = passwordEntry(id = 3L),
            updatedEntry = passwordEntry(id = 3L),
            resolvePassword = { it.password },
            persistUpdate = { persisted = true },
        )

        assertTrue(result.isSuccess)
        assertEquals(1, port.updates)
        assertTrue(persisted)
    }

    @Test
    fun updateDoesNotPersistWhenKdbxFails() = runBlocking {
        val port = FakeLegacyPort(updateResult = Result.failure(IllegalStateException("kdbx-down")))
        val executor = KeePassPasswordUpdateExecutor(port)
        var persisted = false

        val result = executor.syncUpdatedEntry(
            existingEntry = passwordEntry(id = 3L),
            updatedEntry = passwordEntry(id = 3L),
            resolvePassword = { it.password },
            persistUpdate = { persisted = true },
        )

        assertTrue(result.isFailure)
        assertFalse(persisted)
    }

    @Test
    fun movingBetweenDatabasesDeletesTheOldEntry() = runBlocking {
        val port = FakeLegacyPort(updateResult = Result.success(Unit))
        val executor = KeePassPasswordUpdateExecutor(port)

        val result = executor.syncUpdatedEntry(
            existingEntry = passwordEntry(databaseId = 1L),
            updatedEntry = passwordEntry(databaseId = 2L),
            resolvePassword = { it.password },
        )

        assertTrue(result.isSuccess)
        assertEquals(2L, port.lastUpdateDatabaseId)
        assertEquals(1L, port.lastDeleteDatabaseId)
    }

    @Test
    fun passkeyRebindUsesTheCombinedPort() = runBlocking {
        val port = FakeLegacyPort()
        val executor = KeePassPasswordUpdateExecutor(port)

        val result = executor.syncUpdatedEntriesAndPasskey(
            updates = listOf(null to passwordEntry(databaseId = 1L)),
            passkey = PasskeyEntry(
                credentialId = "c1",
                rpId = "rp",
                rpName = "RP",
                userId = "u1",
                userName = "u",
                userDisplayName = "User",
                publicKeyAlgorithm = -7,
                publicKey = "pk",
                privateKeyAlias = "alias",
                keepassDatabaseId = 1L,
            ),
            resolvePassword = { it.password },
        )

        assertTrue(result.isSuccess)
        assertEquals(1, port.combinedUpserts)
        assertEquals(1, port.lastPasskeys.size)
    }

    private fun passwordEntry(
        id: Long = 0L,
        databaseId: Long? = 1L,
    ): PasswordEntry = PasswordEntry(
        id = id,
        title = "Example",
        website = "example.com",
        username = "user",
        password = "secret",
        keepassDatabaseId = databaseId,
        keepassGroupPath = "Root",
    )

    private class FakeLegacyPort(
        private val upsertResult: Result<Int> = Result.success(1),
        private val updateResult: Result<Unit> = Result.success(Unit),
    ) : LegacyKdbxEntryWritePort {
        var upserts = 0
        var updates = 0
        var deletes = 0
        var combinedUpserts = 0
        var lastEntries: List<PasswordEntry> = emptyList()
        var lastCustomFields: Map<Long, List<KeePassCustomFieldData>> = emptyMap()
        var lastUpdateDatabaseId: Long? = null
        var lastDeleteDatabaseId: Long? = null
        var lastPasskeys: List<PasskeyEntry> = emptyList()

        override suspend fun upsert(
            databaseId: Long,
            entries: List<PasswordEntry>,
            resolvePassword: (PasswordEntry) -> String,
            customFieldsByEntryId: Map<Long, List<KeePassCustomFieldData>>,
        ): Result<Int> {
            upserts++
            lastEntries = entries
            lastCustomFields = customFieldsByEntryId
            return upsertResult
        }

        override suspend fun update(
            databaseId: Long,
            entry: PasswordEntry,
            resolvePassword: (PasswordEntry) -> String,
            customFields: List<KeePassCustomFieldData>,
            otpIntent: KeePassOtpMutationIntent,
        ): Result<Unit> {
            updates++
            lastUpdateDatabaseId = databaseId
            return updateResult
        }

        override suspend fun upsertWithPasskeys(
            databaseId: Long,
            entries: List<PasswordEntry>,
            passkeys: List<PasskeyEntry>,
            resolvePassword: (PasswordEntry) -> String,
            customFieldsByEntryId: Map<Long, List<KeePassCustomFieldData>>,
        ): Result<Unit> {
            combinedUpserts++
            lastPasskeys = passkeys
            return Result.success(Unit)
        }

        override suspend fun delete(
            databaseId: Long,
            entries: List<PasswordEntry>,
        ): Result<Int> {
            deletes++
            lastDeleteDatabaseId = databaseId
            return Result.success(entries.size)
        }
    }
}
