package takagi.ru.monica.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.model.StorageTarget
import java.util.Date

class BusinessStoragePolicyTest {

    @Test
    fun targetValidationRejectsMonicaLocalWhenDisabled() {
        val localTarget = StorageTarget.MonicaLocal(null)
        assertFalse(BusinessStoragePolicy.isAllowedBusinessStorageTarget(localTarget))

        val keepassTarget = StorageTarget.KeePass(1L, null)
        assertTrue(BusinessStoragePolicy.isAllowedBusinessStorageTarget(keepassTarget))

        val resultLocal = BusinessStoragePolicy.validateBusinessStorageTargets(listOf(localTarget))
        assertTrue(resultLocal.isFailure)

        val resultKp = BusinessStoragePolicy.validateBusinessStorageTargets(listOf(keepassTarget))
        assertTrue(resultKp.isSuccess)
    }

    @Test
    fun targetValidationRejectsBitwardenAndMdbxWhenDisabled() {
        val bwTarget = StorageTarget.Bitwarden(1L, null)
        assertFalse(BusinessStoragePolicy.isAllowedBusinessStorageTarget(bwTarget))

        val mdbxTarget = StorageTarget.Mdbx(1L)
        assertFalse(BusinessStoragePolicy.isAllowedBusinessStorageTarget(mdbxTarget))

        val mixed = listOf(StorageTarget.KeePass(1L, null), bwTarget)
        assertTrue(BusinessStoragePolicy.validateBusinessStorageTargets(mixed).isFailure)
    }

    @Test
    fun passwordValidationRequiresKeePassDatabase() {
        val localPassword = PasswordEntry(
            id = 1,
            title = "Local Secret",
            website = "https://example.com",
            username = "user",
            password = "pwd"
        )
        assertFalse(BusinessStoragePolicy.isAllowedBusinessEntry(localPassword))

        val keepassPassword = localPassword.copy(keepassDatabaseId = 42L)
        assertTrue(BusinessStoragePolicy.isAllowedBusinessEntry(keepassPassword))
    }

    @Test
    fun secureItemValidationRequiresKeePassDatabase() {
        val localItem = SecureItem(
            id = 1,
            title = "Secret Note",
            itemType = ItemType.NOTE,
            itemData = "{}",
            updatedAt = Date()
        )
        assertFalse(BusinessStoragePolicy.isAllowedBusinessItem(localItem))

        val keepassItem = localItem.copy(keepassDatabaseId = 100L)
        assertTrue(BusinessStoragePolicy.isAllowedBusinessItem(keepassItem))
    }

    @Test
    fun passkeyValidationRequiresKeePassDatabase() {
        val localPasskey = PasskeyEntry(
            credentialId = "cred-1",
            rpId = "example.com",
            rpName = "Example",
            userId = "user-1",
            userName = "alice",
            userDisplayName = "Alice",
            publicKeyAlgorithm = -7,
            publicKey = "pk",
            privateKeyAlias = "alias-1"
        )
        assertFalse(BusinessStoragePolicy.isAllowedBusinessPasskey(localPasskey))

        val keepassPasskey = localPasskey.copy(keepassDatabaseId = 55L)
        assertTrue(BusinessStoragePolicy.isAllowedBusinessPasskey(keepassPasskey))
    }

    @Test
    fun sqlFilterConstantsContainKeePassDatabaseRequirement() {
        assertTrue(KEEPASS_BUSINESS_PASSWORD_FILTER.contains("keepassDatabaseId IS NOT NULL"))
        assertTrue(KEEPASS_BUSINESS_SECURE_ITEM_FILTER.contains("keepass_database_id IS NOT NULL"))
        assertTrue(KEEPASS_BUSINESS_PASSKEY_FILTER.contains("keepass_database_id IS NOT NULL"))
    }
}
