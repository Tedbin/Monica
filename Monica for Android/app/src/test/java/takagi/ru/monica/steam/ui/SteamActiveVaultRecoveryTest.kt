package takagi.ru.monica.steam.ui

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.keepass.ActiveVaultAttachmentMetadata
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.steam.data.SteamExternalMaFileContract
import takagi.ru.monica.steam.data.SteamVaultAccessFailure
import takagi.ru.monica.steam.data.SteamVaultAccountLoader
import takagi.ru.monica.steam.data.SteamVaultLoadResult

class SteamActiveVaultRecoveryTest {

    private fun shouldRecover(
        isSingleVault: Boolean = true,
        storageDatabaseId: Long? = 7L,
        boundDatabaseId: Long? = 7L,
        loadedDatabaseId: Long? = null,
        accountsEmpty: Boolean = true,
        loading: Boolean = false,
        nowMillis: Long = 10_000L,
        nextAttemptAtMillis: Long = 0L,
    ): Boolean = shouldRecoverActiveVaultList(
        isSingleVault = isSingleVault,
        storageDatabaseId = storageDatabaseId,
        boundDatabaseId = boundDatabaseId,
        loadedDatabaseId = loadedDatabaseId,
        accountsEmpty = accountsEmpty,
        loading = loading,
        nowMillis = nowMillis,
        nextAttemptAtMillis = nextAttemptAtMillis,
    )

    @Test
    fun `retries a live session that never completed a successful load`() {
        assertTrue(shouldRecover())
    }

    @Test
    fun `retries again after a previous attempt`() {
        assertTrue(shouldRecover(loadedDatabaseId = null, nextAttemptAtMillis = 1_000L))
        assertFalse(shouldRecover(nextAttemptAtMillis = 20_000L))
    }

    @Test
    fun `successful empty load is not retried in a loop`() {
        assertFalse(shouldRecover(loadedDatabaseId = 7L))
    }

    @Test
    fun `does not retry while accounts are present or a load is running`() {
        assertFalse(shouldRecover(accountsEmpty = false))
        assertFalse(shouldRecover(loading = true))
    }

    @Test
    fun `does not retry when the binding is absent or points at another vault`() {
        assertFalse(shouldRecover(boundDatabaseId = null))
        assertFalse(shouldRecover(boundDatabaseId = 8L))
        assertFalse(shouldRecover(storageDatabaseId = null))
    }

    @Test
    fun `does not retry outside single vault mode`() {
        assertFalse(shouldRecover(isSingleVault = false))
    }

    @Test
    fun `backoff doubles from two seconds and caps at one minute`() {
        assertEquals(2_000L, activeVaultRecoveryDelayMillis(0))
        assertEquals(4_000L, activeVaultRecoveryDelayMillis(1))
        assertEquals(8_000L, activeVaultRecoveryDelayMillis(2))
        assertEquals(16_000L, activeVaultRecoveryDelayMillis(3))
        assertEquals(32_000L, activeVaultRecoveryDelayMillis(4))
        assertEquals(60_000L, activeVaultRecoveryDelayMillis(5))
        assertEquals(60_000L, activeVaultRecoveryDelayMillis(20))
    }

    @Test
    fun `unsettled empty list stays in loading state instead of claiming no accounts`() {
        val state = steamAccountPaneState(
            singleVault = true,
            vaultLocked = false,
            accountsEmpty = true,
            loading = false,
            contentSettled = false,
        )
        assertEquals(SteamAccountPaneState.LOADING, state)
    }

    @Test
    fun `loader reports unavailable failure when marked steam attachment read throws IOException`() {
        val loader = SteamVaultAccountLoader()
        val markedEntry = ActiveVaultEntry(
            databaseId = 7L,
            uuid = "11111111-1111-1111-1111-111111111111",
            title = "SteamAccount",
            userName = "",
            password = "",
            url = "",
            notes = "",
            customFields = mapOf(
                SteamExternalMaFileContract.MARKER_FIELD to SteamExternalMaFileContract.MARKER_VALUE,
            ),
            groupPath = "Root",
            attachments = listOf(
                ActiveVaultAttachmentMetadata(
                    attachmentId = "v1:deadbeef:76561198000000001.maFile",
                    fileName = "76561198000000001.maFile",
                    mimeType = SteamExternalMaFileContract.MIME_TYPE,
                    sizeBytes = 128L,
                    protected = true,
                ),
            ),
        )
        val ioResult = loader.load(
            databaseId = 7L,
            entries = listOf(markedEntry),
            openAttachment = { _, _ -> throw IOException("transient stream read error") },
        )
        assertEquals(
            SteamVaultLoadResult.Failure(SteamVaultAccessFailure.Unavailable),
            ioResult,
        )

        val nullStreamResult = loader.load(
            databaseId = 7L,
            entries = listOf(markedEntry),
            openAttachment = { _, _ -> null },
        )
        assertEquals(
            SteamVaultLoadResult.Failure(SteamVaultAccessFailure.Unavailable),
            nullStreamResult,
        )

        val genuinelyEmptyResult = loader.load(
            databaseId = 7L,
            entries = emptyList(),
            openAttachment = { _, _ -> null },
        )
        assertTrue(genuinelyEmptyResult is SteamVaultLoadResult.Loaded)
        assertTrue((genuinelyEmptyResult as SteamVaultLoadResult.Loaded).records.isEmpty())
    }
}
