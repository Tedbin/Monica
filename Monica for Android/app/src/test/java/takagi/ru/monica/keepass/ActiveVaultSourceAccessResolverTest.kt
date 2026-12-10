package takagi.ru.monica.keepass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import takagi.ru.monica.data.KeePassDatabaseSourceType
import takagi.ru.monica.data.KeePassStorageLocation
import takagi.ru.monica.data.LocalKeePassDatabase
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ActiveVaultSourceAccessResolverTest {

    private val application get() = RuntimeEnvironment.getApplication()
    private val policy = InMemoryKeePassDatabaseAccessPolicy()

    @Test
    fun internalFile_whenWritableAndNoUserPolicy_isWritable() {
        val file = File(application.filesDir, "test.kdbx")
        file.writeBytes(byteArrayOf(1, 2, 3))
        val db = LocalKeePassDatabase(
            id = 1L,
            name = "Test",
            filePath = file.name,
            storageLocation = KeePassStorageLocation.INTERNAL,
            sourceType = KeePassDatabaseSourceType.LOCAL_INTERNAL,
        )

        val access = ActiveVaultSourceAccessResolver.resolve(application, db, policy)
        assertTrue(access.readable)
        assertTrue(access.writable)
        assertFalse(access.effectiveReadOnly)
    }

    @Test
    fun internalFile_whenUserPolicyReadOnly_isReadOnly() {
        val file = File(application.filesDir, "test_ro.kdbx")
        file.writeBytes(byteArrayOf(1, 2, 3))
        val db = LocalKeePassDatabase(
            id = 2L,
            name = "Test RO",
            filePath = file.name,
            storageLocation = KeePassStorageLocation.INTERNAL,
            sourceType = KeePassDatabaseSourceType.LOCAL_INTERNAL,
        )
        policy.setReadOnly(2L, true)

        val access = ActiveVaultSourceAccessResolver.resolve(application, db, policy)
        assertTrue(access.readable)
        assertFalse(access.writable)
        assertTrue(access.effectiveReadOnly)
        assertEquals(SourceAccessReason.USER_POLICY_READ_ONLY, access.reason)
    }

    @Test
    fun internalFile_whenFileNotFound_isUnavailable() {
        val db = LocalKeePassDatabase(
            id = 3L,
            name = "Missing",
            filePath = "nonexistent.kdbx",
            storageLocation = KeePassStorageLocation.INTERNAL,
            sourceType = KeePassDatabaseSourceType.LOCAL_INTERNAL,
        )

        val access = ActiveVaultSourceAccessResolver.resolve(application, db, policy)
        assertFalse(access.readable)
        assertFalse(access.writable)
        assertEquals(SourceAccessReason.FILE_NOT_FOUND, access.reason)
    }
}
