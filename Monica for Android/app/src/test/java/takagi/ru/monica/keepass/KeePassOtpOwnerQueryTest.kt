package takagi.ru.monica.keepass

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import takagi.ru.monica.authenticator.AuthenticatorInventory
import takagi.ru.monica.authenticator.toAuthenticatorOwner
import takagi.ru.monica.authenticator.toAuthenticatorRecord
import takagi.ru.monica.authenticator.toVirtualAuthenticatorRecord
import takagi.ru.monica.data.*

@RunWith(RobolectricTestRunner::class)
class KeePassOtpOwnerQueryTest {
    @Test fun archivedAndDeletedOwnersFilterProjectionsButNeverProduceVisibleOtp() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val database = Room.inMemoryDatabaseBuilder(application, PasswordDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val databaseId = database.localKeePassDatabaseDao().insertDatabase(
                LocalKeePassDatabase(name = "Vault", filePath = "vault.kdbx")
            )
            val owner = PasswordEntry(id = 1, title = "Login", username = "alice", password = "",
                website = "", keepassDatabaseId = databaseId, keepassEntryUuid = "login")
            val dao = database.passwordEntryDao()
            dao.insertPasswordEntries(listOf(
                owner.copy(isArchived = true),
                owner.copy(id = 2, keepassEntryUuid = "deleted", isDeleted = true, authenticatorKey = "stale-otp"),
                owner.copy(id = 3, keepassDatabaseId = databaseId, keepassEntryUuid = "active-otp", authenticatorKey = "local-otp"),
                owner.copy(id = 4, keepassDatabaseId = null, isDeleted = true, authenticatorKey = "deleted-local-otp"),
                owner.copy(id = 5, keepassDatabaseId = null),
            ))
            val owners = dao.getActiveAuthenticatorEntries().first()
            assertEquals(setOf(1L, 2L, 3L), owners.map { it.id }.toSet())
            val imeOwners = dao.getImeAuthenticatorOwnerRows()
            assertEquals(setOf(1L, 2L, 3L), imeOwners.map { it.id }.toSet())
            assertEquals(true, imeOwners.first { it.id == 3L }.hasOtp)
            assertEquals(false, imeOwners.first { it.id == 1L }.hasOtp)
            val projections = listOf("LOGIN", "deleted").mapIndexed { index, uuid ->
                SecureItem(id = index + 10L, itemType = ItemType.TOTP, title = "Stale OTP",
                    itemData = "", keepassDatabaseId = databaseId, keepassEntryUuid = uuid)
            }
            val visible = AuthenticatorInventory.build(
                records = projections.map { it.toAuthenticatorRecord(totpData = null) } +
                    owners.first { it.id == 3L }.toVirtualAuthenticatorRecord(totpData = null),
                owners = imeOwners.map { it.toAuthenticatorOwner() },
            ).visible()
            assertEquals(listOf(-3L), visible.map { it.record.id })
        } finally {
            database.close()
        }
    }
}
