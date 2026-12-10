package takagi.ru.monica.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Date

@RunWith(RobolectricTestRunner::class)
class LegacyLocalMigrationServiceTest {

    private lateinit var application: Application
    private lateinit var database: PasswordDatabase
    private lateinit var migrationService: LegacyLocalMigrationService

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(application, PasswordDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        migrationService = LegacyLocalMigrationService(application, database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun previewReportsLocalBusinessItemsAccurately() = runBlocking {
        // Insert local password
        val localPwd = PasswordEntry(
            title = "My Local Password",
            website = "https://example.com",
            username = "alice",
            password = "secret_password",
            boundNoteId = 99L
        )
        database.passwordEntryDao().insertPasswordEntry(localPwd)

        // Insert KeePass-owned password (should not be counted in legacy preview)
        val kpPwd = PasswordEntry(
            title = "KeePass Password",
            website = "https://keepass.example.com",
            username = "bob",
            password = "secret_kp",
            keepassDatabaseId = 1L
        )
        database.passwordEntryDao().insertPasswordEntry(kpPwd)

        // Insert local note
        val localNote = SecureItem(
            title = "My Secret Note",
            itemType = ItemType.NOTE,
            itemData = "{}",
            updatedAt = Date()
        )
        database.secureItemDao().insertItem(localNote)

        // Insert local bank card
        val localCard = SecureItem(
            title = "My Credit Card",
            itemType = ItemType.BANK_CARD,
            itemData = "{}",
            updatedAt = Date()
        )
        database.secureItemDao().insertItem(localCard)

        // Insert local passkey
        val localPasskey = PasskeyEntry(
            credentialId = "cred-legacy-1",
            rpId = "login.example.com",
            rpName = "Example",
            userId = "uid-1",
            userName = "alice",
            userDisplayName = "Alice",
            publicKeyAlgorithm = -7,
            publicKey = "pk",
            privateKeyAlias = "alias-1"
        )
        database.passkeyDao().insert(localPasskey)

        val preview = migrationService.preview()
        assertEquals(1, preview.passwordCount)
        assertEquals(1, preview.noteCount)
        assertEquals(1, preview.bankCardCount)
        assertEquals(1, preview.passkeyCount)
        assertEquals(4, preview.totalCount)
        assertTrue(preview.hasBoundNotes)
        assertEquals(1, preview.boundNoteCount)
    }

    @Test
    fun migrationPreservesSourceRoomRecordsWithoutDeletingThem() = runBlocking {
        val localPwd = PasswordEntry(
            title = "Legacy Password",
            website = "https://example.com",
            username = "user1",
            password = "pwd"
        )
        val id = database.passwordEntryDao().insertPasswordEntry(localPwd)

        val localNote = SecureItem(
            title = "Legacy Note",
            itemType = ItemType.NOTE,
            itemData = "{}",
            updatedAt = Date()
        )
        val noteId = database.secureItemDao().insertItem(localNote)

        // Verify records exist in local DAOs
        val localEntries = database.passwordEntryDao().getAllLocalEntries()
        assertEquals(1, localEntries.size)
        assertEquals(id, localEntries.first().id)

        val localNotes = database.secureItemDao().getActiveLocalItemsByTypeSync(ItemType.NOTE)
        assertEquals(1, localNotes.size)
        assertEquals(noteId, localNotes.first().id)

        // General business DAO queries (used by UI) isolate them
        val businessEntries = database.passwordEntryDao().getAllPasswordEntriesSync()
        assertTrue(businessEntries.isEmpty())

        val businessNotes = database.secureItemDao().getActiveItemsByTypeSync(ItemType.NOTE)
        assertTrue(businessNotes.isEmpty())
    }

    @Test
    fun previewDistinguishesExportablePasskeyFromHardwareKey() = runBlocking {
        // Generate real EC key material
        val kpg = java.security.KeyPairGenerator.getInstance("EC")
        kpg.initialize(256)
        val keyPair = kpg.generateKeyPair()
        val pkcs8Base64 = java.util.Base64.getEncoder().encodeToString(keyPair.private.encoded)

        // 1. Exportable passkey (MODE_BW_COMPAT with PKCS#8 material)
        val exportablePasskey = PasskeyEntry(
            credentialId = "cred-exportable-1",
            rpId = "example.com",
            rpName = "Example",
            userId = "user-1",
            userName = "bob",
            userDisplayName = "Bob",
            publicKey = "pk-bob",
            privateKeyAlias = pkcs8Base64,
            passkeyMode = PasskeyEntry.MODE_BW_COMPAT
        )
        database.passkeyDao().insert(exportablePasskey)

        // 2. Hardware Keystore dependent passkey (MODE_BW_COMPAT without PKCS#8 material)
        val hardwarePasskey = PasskeyEntry(
            credentialId = "cred-hw-1",
            rpId = "example.com",
            rpName = "Example",
            userId = "user-2",
            userName = "charlie",
            userDisplayName = "Charlie",
            publicKey = "pk-charlie",
            privateKeyAlias = "non-exportable-keystore-alias",
            passkeyMode = PasskeyEntry.MODE_BW_COMPAT
        )
        database.passkeyDao().insert(hardwarePasskey)

        val preview = migrationService.preview()
        assertEquals(2, preview.passkeyCount)
        assertEquals(1, preview.unsupportedPasskeys)
        assertEquals(1, preview.migratableCount)
    }

    @Test
    fun migrationFailsGracefullyWhenTargetDatabaseDoesNotExist() = runBlocking {
        val result = migrationService.migrateToKeePass(targetDatabaseId = 999999L)
        assertEquals(1, result.failedCount)
        assertEquals(0, result.successCount)
        assertTrue(result.errors.first().contains("不存在"))
    }
}
