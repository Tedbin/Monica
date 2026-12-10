package takagi.ru.monica.keepass

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import takagi.ru.monica.data.ItemType
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.SecureItem
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Date

@RunWith(RobolectricTestRunner::class)
class KeePassWriteExecutorGuardTest {

    @Test
    fun passwordCreateExecutorRejectsNullKeePassDatabaseWithoutLocalFallback() = runBlocking {
        var insertCalled = false
        val executor = KeePassPasswordCreateExecutor(bridge = null)
        val entry = PasswordEntry(
            id = 0,
            title = "Test",
            website = "example.com",
            username = "u",
            password = "p",
            keepassDatabaseId = null
        )

        val result = executor.create(
            localEntry = entry,
            syncEntry = entry,
            insertEntry = {
                insertCalled = true
                1L
            },
            rollbackEntry = {},
            resolvePassword = { it.password },
            customFields = emptyList()
        )

        assertNull("Create must return null when keepassDatabaseId is null", result)
        assertFalse("insertEntry must not be called when KeePass target is missing", insertCalled)
    }

    @Test
    fun secureItemCreateExecutorRejectsNullKeePassDatabaseWithoutLocalFallback() = runBlocking {
        var insertCalled = false
        val executor = KeePassSecureItemCreateExecutor(bridge = null)
        val item = SecureItem(
            id = 0,
            title = "Note",
            itemType = ItemType.NOTE,
            itemData = "{}",
            keepassDatabaseId = null,
            updatedAt = Date()
        )

        val result = executor.create(
            item = item,
            insertItem = {
                insertCalled = true
                1L
            },
            rollbackItem = {}
        )

        assertNull("Create must return null when keepassDatabaseId is null", result)
        assertFalse("insertItem must not be called when KeePass target is missing", insertCalled)
    }

    @Test
    fun passkeyCreateExecutorRejectsNullKeePassDatabaseWithoutLocalFallback() = runBlocking {
        var insertCalled = false
        val executor = KeePassPasskeyCreateExecutor(bridge = null)
        val passkey = PasskeyEntry(
            credentialId = "c1",
            rpId = "rp",
            rpName = "RP",
            userId = "u1",
            userName = "u",
            userDisplayName = "User",
            publicKeyAlgorithm = -7,
            publicKey = "pk",
            privateKeyAlias = "alias",
            keepassDatabaseId = null
        )

        val result = executor.create(
            passkey = passkey,
            insertPasskey = { insertCalled = true },
            rollbackPasskey = {}
        )

        assertFalse("Create must return false when keepassDatabaseId is null", result)
        assertFalse("insertPasskey must not be called when KeePass target is missing", insertCalled)
    }

    @Test
    fun passwordUpdateExecutorRejectsMissingKeePassTarget() = runBlocking {
        var updateCalled = false
        val executor = KeePassPasswordUpdateExecutor(bridge = null)
        val entry = PasswordEntry(
            id = 1,
            title = "Test",
            website = "example.com",
            username = "u",
            password = "p",
            keepassDatabaseId = null
        )

        val result = executor.syncUpdatedEntry(
            existingEntry = entry,
            updatedEntry = entry,
            resolvePassword = { it.password },
            customFields = emptyList(),
            persistUpdate = { updateCalled = true }
        )

        assertFalse("Update must fail when keepassDatabaseId is null", result.isSuccess)
        assertFalse("updateEntry must not be called when KeePass target is missing", updateCalled)
    }

    @Test
    fun secureItemUpdateExecutorRejectsMissingKeePassTarget() = runBlocking {
        var updateCalled = false
        val executor = KeePassSecureItemUpdateExecutor(bridge = null)
        val item = SecureItem(
            id = 1,
            title = "Note",
            itemType = ItemType.NOTE,
            itemData = "{}",
            keepassDatabaseId = null,
            updatedAt = Date()
        )

        val result = executor.syncUpdatedItem(
            existingItem = item,
            updatedItem = item,
            persistUpdate = { updateCalled = true }
        )

        assertFalse("Update must fail when keepassDatabaseId is null", result.isSuccess)
        assertFalse("updateItem must not be called when KeePass target is missing", updateCalled)
    }

    @Test
    fun passkeyUpdateExecutorRejectsMissingKeePassTarget() = runBlocking {
        var updateCalled = false
        val executor = KeePassPasskeyUpdateExecutor(bridge = null)
        val passkey = PasskeyEntry(
            credentialId = "c1",
            rpId = "rp",
            rpName = "RP",
            userId = "u1",
            userName = "u",
            userDisplayName = "User",
            publicKeyAlgorithm = -7,
            publicKey = "pk",
            privateKeyAlias = "alias",
            keepassDatabaseId = null
        )

        val result = executor.update(
            existing = passkey,
            updated = passkey,
            persistUpdate = { updateCalled = true }
        )

        assertFalse("Update must fail when keepassDatabaseId is null", result.isSuccess)
        assertFalse("persistUpdate must not be called when KeePass target is missing", updateCalled)
    }
}
