package takagi.ru.monica.keepass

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
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.PasswordDatabase

@RunWith(RobolectricTestRunner::class)
class KeePassProjectionIndexTest {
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
    fun projectionIndexRoundTripsAndCascadesWithDatabase() = runBlocking {
        val databaseId = database.localKeePassDatabaseDao().insertDatabase(
            LocalKeePassDatabase(name = "Vault", filePath = "vault.kdbx")
        )
        val kinds = setOf(KeePassProjectionKind.PASSWORD, KeePassProjectionKind.TOTP)
        database.keePassProjectionIndexDao().upsert(
            KeePassProjectionIndex(
                databaseId = databaseId,
                revisionToken = "revision-1",
                kinds = kinds.encodeProjectionKinds(),
                schemaVersion = 12,
                updatedAt = 1_000L
            )
        )

        val stored = database.keePassProjectionIndexDao().get(databaseId)
        assertEquals("revision-1", stored?.revisionToken)
        assertEquals(12, stored?.schemaVersion)
        assertEquals(kinds, stored?.kinds?.decodeProjectionKinds())

        database.localKeePassDatabaseDao().deleteDatabaseById(databaseId)
        assertNull(database.keePassProjectionIndexDao().get(databaseId))
    }

    @Test
    fun mergeKeepsKindsFromOneSidedRefreshes() = runBlocking {
        val databaseId = database.localKeePassDatabaseDao().insertDatabase(
            LocalKeePassDatabase(name = "Vault", filePath = "vault.kdbx")
        )
        val dao = database.keePassProjectionIndexDao()
        val schema = KeePassProjectionIndex.SCHEMA_VERSION

        dao.merge(
            KeePassProjectionIndex(
                databaseId = databaseId,
                revisionToken = "revision-1",
                kinds = setOf(KeePassProjectionKind.PASSWORD).encodeProjectionKinds(),
                schemaVersion = schema,
                updatedAt = 1_000L
            )
        )
        dao.merge(
            KeePassProjectionIndex(
                databaseId = databaseId,
                revisionToken = "revision-1",
                kinds = setOf(KeePassProjectionKind.TOTP).encodeProjectionKinds(),
                schemaVersion = schema,
                updatedAt = 2_000L
            )
        )
        assertEquals(
            setOf(KeePassProjectionKind.PASSWORD, KeePassProjectionKind.TOTP),
            dao.get(databaseId)?.kinds?.decodeProjectionKinds()
        )

        dao.merge(
            KeePassProjectionIndex(
                databaseId = databaseId,
                revisionToken = "revision-2",
                kinds = setOf(KeePassProjectionKind.PASSWORD).encodeProjectionKinds(),
                schemaVersion = schema,
                updatedAt = 3_000L
            )
        )
        assertEquals(
            setOf(KeePassProjectionKind.PASSWORD),
            dao.get(databaseId)?.kinds?.decodeProjectionKinds()
        )
    }

    @Test
    fun gateHydratesKindsOnlyForTheMatchingRevision() {
        val gate = KeePassProjectionIndexGate()
        gate.markIndexed(1L, "revision-1", setOf(KeePassProjectionKind.PASSWORD))

        assertEquals(setOf(KeePassProjectionKind.PASSWORD), gate.indexedKinds(1L, "revision-1"))
        assertNull(gate.indexedKinds(1L, "revision-2"))
        assertFalse(gate.needsRefresh(1L, "revision-1", KeePassProjectionKind.PASSWORD))
        assertTrue(gate.needsRefresh(1L, "revision-1", KeePassProjectionKind.TOTP))
        assertTrue(gate.needsRefresh(1L, "revision-2", KeePassProjectionKind.PASSWORD))
    }
}
