package takagi.ru.monica.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import takagi.ru.monica.utils.AppLocaleStringResolver
import takagi.ru.monica.utils.RemoteKeePassSyncService

@RunWith(RobolectricTestRunner::class)
class KeepassRemoteSourceIsolationTest {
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
    fun remoteSourceAndSyncStateReadsStayEmptyWithoutDeletingStoredRows() = runBlocking {
        assertFalse(FeatureFlags.ENABLE_KEEPASS_REMOTE_SYNC)

        val remoteSourceDao = database.keepassRemoteSourceDao()
        val sourceId = remoteSourceDao.insertSource(
            KeepassRemoteSource(
                providerType = KeePassRemoteProviderType.WEBDAV,
                displayName = "Legacy source",
                remotePath = "/vault.kdbx"
            )
        )
        val databaseId = database.localKeePassDatabaseDao().insertDatabase(
            LocalKeePassDatabase(
                name = "Legacy remote database",
                filePath = "working.kdbx",
                sourceType = KeePassDatabaseSourceType.REMOTE_WEBDAV,
                sourceId = sourceId,
                openMode = KeePassOpenMode.WORKING_COPY,
                workingCopyPath = "working.kdbx"
            )
        )
        val syncStateDao = database.keepassRemoteSyncStateDao()
        syncStateDao.insertState(
            KeepassRemoteSyncState(
                databaseId = databaseId,
                syncPhase = KeePassSyncPhase.COMPARING
            )
        )

        assertEquals(emptyList<KeepassRemoteSource>(), remoteSourceDao.getAllSourcesSync())
        assertNull(remoteSourceDao.getSourceById(sourceId))
        assertEquals(emptyList<KeepassRemoteSource>(), remoteSourceDao.getSourcesByProvider(
            KeePassRemoteProviderType.WEBDAV
        ).first())
        assertEquals(emptyList<KeepassRemoteSyncState>(), syncStateDao.getAllStates().first())
        assertNull(syncStateDao.getState(databaseId))

        val storedSources = database.openHelper.readableDatabase.query(
            "SELECT id FROM keepass_remote_sources WHERE id = ?",
            arrayOf(sourceId.toString())
        ).use { cursor -> cursor.count }
        val storedStates = database.openHelper.readableDatabase.query(
            "SELECT database_id FROM keepass_remote_sync_states WHERE database_id = ?",
            arrayOf(databaseId.toString())
        ).use { cursor -> cursor.count }
        assertEquals(1, storedSources)
        assertEquals(1, storedStates)
    }

    @Test
    fun syncStateCoordinatorDoesNotPersistChangesWhenRemoteSyncIsDisabled() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val syncService = RemoteKeePassSyncService(
            databaseDao = database.localKeePassDatabaseDao(),
            remoteSourceDao = database.keepassRemoteSourceDao(),
            syncStateDao = database.keepassRemoteSyncStateDao(),
            strings = AppLocaleStringResolver(application)
        )

        syncService.ensureSyncState(41L)
        syncService.markLocalChanges(41L, "working-hash")
        syncService.markUploadInProgress(41L, "working-hash")

        val persistedStates = database.openHelper.readableDatabase.query(
            "SELECT database_id FROM keepass_remote_sync_states WHERE database_id = ?",
            arrayOf("41")
        ).use { cursor -> cursor.count }
        assertEquals(0, persistedStates)
    }
}
