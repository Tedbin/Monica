package takagi.ru.monica.authenticator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.ItemType
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.SecureItem
import takagi.ru.monica.data.model.TotpData

class AuthenticatorInventoryTest {
    private val otp = TotpData(secret = "{{SECRET_inventory}}")

    private fun owner(
        id: Long = 1,
        databaseId: Long? = 1,
        entryUuid: String? = "entry-a",
        hasOtp: Boolean = true,
        archived: Boolean = false,
        deleted: Boolean = false,
    ) = AuthenticatorOwner(
        id = id,
        keepassDatabaseId = databaseId,
        keepassEntryUuid = entryUuid,
        hasOtp = hasOtp,
        isArchived = archived,
        isDeleted = deleted,
    )

    private fun nativeRecord(
        id: Long = 10,
        databaseId: Long? = 1,
        entryUuid: String? = "entry-a",
        boundPasswordId: Long? = null,
        secret: String = otp.secret,
    ) = AuthenticatorRecord(
        id = id,
        kind = AuthenticatorRecordKind.NATIVE_PROJECTION,
        title = "Projection",
        keepassDatabaseId = databaseId,
        keepassEntryUuid = entryUuid,
        boundPasswordId = boundPasswordId,
        totpData = otp.copy(secret = secret, boundPasswordId = boundPasswordId),
    )

    private fun legacyRecord(
        id: Long = 11,
        boundPasswordId: Long? = 1,
        secret: String = otp.secret,
    ) = AuthenticatorRecord(
        id = id,
        kind = AuthenticatorRecordKind.LEGACY_PROJECTION,
        title = "Legacy projection",
        boundPasswordId = boundPasswordId,
        totpData = otp.copy(secret = secret, boundPasswordId = boundPasswordId),
    )

    private fun virtualRecord(
        ownerId: Long = 1,
        databaseId: Long? = 1,
        entryUuid: String? = "entry-a",
        secret: String = otp.secret,
    ) = AuthenticatorRecord(
        id = -ownerId,
        kind = AuthenticatorRecordKind.VIRTUAL_LOGIN,
        title = "Login",
        keepassDatabaseId = databaseId,
        keepassEntryUuid = entryUuid,
        boundPasswordId = ownerId,
        totpData = otp.copy(secret = secret, boundPasswordId = ownerId),
    )

    @Test
    fun nativeIdentityMatchesCaseInsensitivelyAndInactiveOwnersSuppressProjections() {
        val record = nativeRecord(entryUuid = "ENTRY-A")
        val active = AuthenticatorInventory.build(listOf(record), listOf(owner()))
        assertEquals(1L, active.ownerOf(record)?.id)
        assertEquals(listOf(10L), active.visible().map { it.record.id })

        val archived = AuthenticatorInventory.build(
            listOf(record),
            listOf(owner(archived = true)),
        )
        assertTrue(archived.visible().isEmpty())

        val deleted = AuthenticatorInventory.build(
            listOf(record),
            listOf(owner(deleted = true)),
        )
        assertTrue(deleted.visible().isEmpty())
    }

    @Test
    fun nativeRecordNeverFallsBackToAStaleLegacyBinding() {
        val record = nativeRecord(entryUuid = "entry-b", boundPasswordId = 1)
        val inventory = AuthenticatorInventory.build(listOf(record), listOf(owner()))
        assertNull(inventory.ownerOf(record))
        assertEquals(listOf(10L), inventory.visible().map { it.record.id })
    }

    @Test
    fun legacyProjectionCanResolveItsBoundNativeOwner() {
        val record = legacyRecord()
        val inventory = AuthenticatorInventory.build(listOf(record), listOf(owner()))
        assertEquals(1L, inventory.ownerOf(record)?.id)
        assertEquals(listOf(11L), inventory.visible().map { it.record.id })
    }

    @Test
    fun virtualLoginWinsAndCarriesOwnerMetadata() {
        val owner = owner().copy(
            categoryId = 7,
            keepassGroupPath = "Work",
            keepassGroupUuid = "group-uuid",
            isFavorite = true,
        )
        val inventory = AuthenticatorInventory.build(
            records = listOf(nativeRecord(), virtualRecord()),
            owners = listOf(owner),
        )

        val visible = inventory.visible().single()
        assertEquals(-1L, visible.record.id)
        assertEquals(AuthenticatorRecordKind.VIRTUAL_LOGIN, visible.record.kind)
        assertEquals(1L, visible.record.boundPasswordId)
        assertEquals(7L, visible.record.categoryId)
        assertEquals("Work", visible.record.keepassGroupPath)
        assertEquals("group-uuid", visible.record.keepassGroupUuid)
        assertTrue(visible.record.isFavorite)
        assertFalse(visible.hasConflict)
    }

    @Test
    fun conflictingSecretsAreReportedWhileOneRowRemainsVisible() {
        val inventory = AuthenticatorInventory.build(
            records = listOf(
                nativeRecord(id = 10, secret = "first-secret"),
                legacyRecord(id = 11, secret = "second-secret"),
            ),
            owners = listOf(owner()),
        )

        val visible = inventory.visible().single()
        assertEquals(10L, visible.record.id)
        assertTrue(visible.hasConflict)
        assertEquals(setOf(10L, 11L), visible.conflictingRecordIds)
    }

    @Test
    fun oneProjectionIsSelectedPerOwnerUsingKindThenId() {
        val inventory = AuthenticatorInventory.build(
            records = listOf(
                legacyRecord(id = 12),
                nativeRecord(id = 11),
            ),
            owners = listOf(owner()),
        )

        val visible = inventory.visible().single()
        assertEquals(11L, visible.record.id)
        assertEquals(AuthenticatorRecordKind.NATIVE_PROJECTION, visible.record.kind)
        assertFalse(visible.hasConflict)
    }

    @Test
    fun ownerWithoutOtpCannotDisplayAStoredProjection() {
        val inventory = AuthenticatorInventory.build(
            records = listOf(nativeRecord()),
            owners = listOf(owner(hasOtp = false)),
        )
        assertTrue(inventory.visible().isEmpty())
    }

    @Test
    fun deletedRecordsAndUnownedVirtualRowsAreNeverVisible() {
        val inventory = AuthenticatorInventory.build(
            records = listOf(
                nativeRecord().copy(isDeleted = true),
                virtualRecord(ownerId = 99, entryUuid = "missing"),
            ),
            owners = listOf(owner()),
        )
        assertTrue(inventory.visible().isEmpty())
    }

    @Test
    fun standaloneRecordsWithoutADatabaseRemainVisibleForAllScopeOnly() {
        val standalone = AuthenticatorRecord(
            id = 20,
            kind = AuthenticatorRecordKind.STANDALONE,
            title = "Standalone",
            totpData = otp,
        )
        val inventory = AuthenticatorInventory.build(listOf(standalone), emptyList())

        assertEquals(listOf(20L), inventory.visible(AuthenticatorScope.All).map { it.record.id })
        assertTrue(inventory.visible(AuthenticatorScope.KeePass(1)).isEmpty())
    }

    @Test
    fun identicalSecretsOnDifferentOwnersRemainIndependent() {
        val inventory = AuthenticatorInventory.build(
            records = listOf(
                virtualRecord(ownerId = 1, entryUuid = "entry-a"),
                virtualRecord(ownerId = 2, entryUuid = "entry-b"),
            ),
            owners = listOf(
                owner(id = 1, entryUuid = "entry-a"),
                owner(id = 2, entryUuid = "entry-b"),
            ),
        )

        assertEquals(setOf(-1L, -2L), inventory.visible().map { it.record.id }.toSet())
    }

    @Test
    fun visibleOrderFollowsTheOriginalRecordOrder() {
        val standaloneBefore = nativeRecord(id = 20, entryUuid = "standalone-before")
            .copy(kind = AuthenticatorRecordKind.STANDALONE)
        val standaloneAfter = nativeRecord(id = 30, entryUuid = "standalone-after")
            .copy(kind = AuthenticatorRecordKind.STANDALONE)
        val inventory = AuthenticatorInventory.build(
            records = listOf(standaloneBefore, nativeRecord(), standaloneAfter),
            owners = listOf(owner()),
        )

        assertEquals(listOf(20L, 10L, 30L), inventory.visible().map { it.record.id })
    }

    @Test
    fun projectionWithoutDatabaseUsesLegacyBindingInsteadOfNativeIdentity() {
        val item = SecureItem(
            id = 40,
            itemType = ItemType.TOTP,
            title = "Legacy",
            itemData = "",
            keepassEntryUuid = "entry-a",
        )
        val record = item.toAuthenticatorRecord(otp.copy(boundPasswordId = 1))
        assertEquals(AuthenticatorRecordKind.LEGACY_PROJECTION, record.kind)
    }

    @Test
    fun conversionPreservesReplicaGroupIdInBothDirections() {
        val originalItem = SecureItem(
            id = 50,
            itemType = ItemType.TOTP,
            title = "Replica Item",
            itemData = "",
            keepassDatabaseId = 1,
            replicaGroupId = "replica-group-123",
        )
        val record = originalItem.toAuthenticatorRecord(otp)
        assertEquals("replica-group-123", record.replicaGroupId)

        val restoredItem = record.toSecureItem()
        assertEquals("replica-group-123", restoredItem.replicaGroupId)
        assertEquals(originalItem.id, restoredItem.id)
        assertEquals(originalItem.keepassDatabaseId, restoredItem.keepassDatabaseId)
        assertEquals(ItemType.TOTP, restoredItem.itemType)
    }

    @Test
    fun standaloneReplicasAcrossDatabasesRetainReplicaGroupIdThroughInventory() {
        val replicaA = SecureItem(
            id = 101,
            itemType = ItemType.TOTP,
            title = "Replica A",
            itemData = "",
            keepassDatabaseId = 1,
            replicaGroupId = "shared-replica-group",
        )
        val replicaB = SecureItem(
            id = 102,
            itemType = ItemType.TOTP,
            title = "Replica B",
            itemData = "",
            keepassDatabaseId = 2,
            replicaGroupId = "shared-replica-group",
        )

        val records = listOf(
            replicaA.toAuthenticatorRecord(otp),
            replicaB.toAuthenticatorRecord(otp),
        )
        val inventory = AuthenticatorInventory.build(records, emptyList())
        val visible = inventory.visible(AuthenticatorScope.All)

        val restoredItems = visible.map { it.record.toSecureItem() }
        assertEquals(2, restoredItems.size)
        assertEquals("shared-replica-group", restoredItems[0].replicaGroupId)
        assertEquals("shared-replica-group", restoredItems[1].replicaGroupId)
        assertEquals(1L, restoredItems[0].keepassDatabaseId)
        assertEquals(2L, restoredItems[1].keepassDatabaseId)
    }

    @Test
    fun virtualLoginPreservesReplicaGroupId() {
        val password = PasswordEntry(
            id = 77,
            title = "Login with OTP",
            website = "",
            username = "user",
            password = "pwd",
            authenticatorKey = otp.secret,
            keepassDatabaseId = 1,
            replicaGroupId = "login-replica-group",
        )
        val record = password.toVirtualAuthenticatorRecord(totpData = otp)
        assertEquals("login-replica-group", record.replicaGroupId)

        val secureItem = record.toSecureItem()
        assertEquals("login-replica-group", secureItem.replicaGroupId)
        assertEquals(-77L, secureItem.id)
    }
}
