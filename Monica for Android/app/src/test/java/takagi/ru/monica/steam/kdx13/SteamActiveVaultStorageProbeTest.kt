package takagi.ru.monica.steam.kdx13

import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAttachmentMetadata
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.steam.data.SteamAccount
import takagi.ru.monica.steam.data.SteamExternalMaFileContract
import takagi.ru.monica.steam.data.SteamKeePassAccountRecord
import takagi.ru.monica.steam.data.SteamVaultAccessFailure
import takagi.ru.monica.steam.data.SteamVaultAccountLoader
import takagi.ru.monica.steam.data.SteamVaultLoadResult
import takagi.ru.monica.steam.data.SteamVaultSessionState
import takagi.ru.monica.steam.data.SteamVaultWriteCoordinator
import takagi.ru.monica.steam.data.SteamVaultWritePayload
import takagi.ru.monica.steam.data.SteamVaultWritePort
import takagi.ru.monica.steam.data.SteamVaultWriteResult

class SteamActiveVaultStorageProbeTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val maFile = """
        {
          "shared_secret": "MTIzNDU2Nzg5MDEyMzQ1Njc4OTA=",
          "account_name": "tester",
          "steamid": "76561198000000000"
        }
    """.trimIndent().toByteArray()

    @Test
    fun `read only save leaves the vault source untouched and writes no local cache`() = runBlocking {
        val vault = temp.newFile("active.kdbx").apply { writeBytes("encrypted-vault-v1".toByteArray()) }
        val cache = temp.newFolder("cache")
        val port = FilePort(vault, cache)

        val result = coordinator(
            state = SteamVaultSessionState(live = true, databaseId = 42L, readOnly = true),
            port = port,
        ).upsert(payload())

        assertEquals(
            SteamVaultAccessFailure.ReadOnly,
            (result as SteamVaultWriteResult.Rejected).failure,
        )
        assertEquals(0, port.writes)
        assertEquals(0, port.localDatabaseWrites)
        assertArrayEquals("encrypted-vault-v1".toByteArray(), vault.readBytes())
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `locked save leaves the vault source untouched and writes no local cache`() = runBlocking {
        val vault = temp.newFile("active.kdbx").apply { writeBytes("encrypted-vault-v1".toByteArray()) }
        val cache = temp.newFolder("cache")
        val port = FilePort(vault, cache)

        val result = coordinator(SteamVaultSessionState.Locked, port)
            .upsert(payload())

        assertEquals(
            SteamVaultAccessFailure.Locked,
            (result as SteamVaultWriteResult.Rejected).failure,
        )
        assertEquals(0, port.writes)
        assertEquals(0, port.localDatabaseWrites)
        assertArrayEquals("encrypted-vault-v1".toByteArray(), vault.readBytes())
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `active save lands only in the active KDBX port`() = runBlocking {
        val vault = temp.newFile("active.kdbx").apply { writeBytes("encrypted-vault-v1".toByteArray()) }
        val cache = temp.newFolder("cache")
        val port = FilePort(vault, cache)

        val result = coordinator(
            state = SteamVaultSessionState(live = true, databaseId = 42L, readOnly = false),
            port = port,
        ).upsert(payload())

        assertTrue(result is SteamVaultWriteResult.Saved)
        assertEquals(1, port.writes)
        assertEquals(0, port.localDatabaseWrites)
        assertEquals("encrypted-vault-v2", vault.readText())
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `entering Steam streams maFile content without a cache or local database write`() {
        val cache = temp.newFolder("cache")
        val entry = ActiveVaultEntry(
            databaseId = 42L,
            uuid = UUID.randomUUID().toString(),
            title = "tester",
            userName = "tester",
            password = "",
            url = "",
            notes = "",
            customFields = mapOf(
                SteamExternalMaFileContract.MARKER_FIELD to SteamExternalMaFileContract.MARKER_VALUE
            ),
            groupPath = "Steam",
            attachments = listOf(
                ActiveVaultAttachmentMetadata(
                    attachmentId = "v1:abc:tester.maFile",
                    fileName = "tester.maFile",
                    mimeType = SteamExternalMaFileContract.MIME_TYPE,
                    sizeBytes = maFile.size.toLong(),
                    protected = true,
                )
            ),
        )

        val result = SteamVaultAccountLoader().load(
            databaseId = 42L,
            entries = listOf(entry),
            openAttachment = { _, _ -> ByteArrayInputStream(maFile) },
        )

        assertTrue(result is SteamVaultLoadResult.Loaded)
        assertTrue(cache.listFiles().orEmpty().isEmpty())
        assertFalse(File(cache, "steam_database").exists())
    }

    private fun coordinator(
        state: SteamVaultSessionState,
        port: SteamVaultWritePort,
    ) = SteamVaultWriteCoordinator(
        session = { state },
        expectedDatabaseId = { 42L },
        port = port,
    )

    private fun payload() = SteamVaultWritePayload(
        existingEntryUuid = null,
        groupPath = "Steam",
        account = SteamAccount(
            id = 0L,
            steamId = "76561198000000000",
            accountName = "tester",
            displayName = "tester",
            deviceId = "device",
            sharedSecret = "shared-secret",
            identitySecret = null,
            revocationCode = null,
            tokenGid = null,
            accessToken = "access-token",
            refreshToken = "refresh-token",
            steamLoginSecure = null,
            rawSteamGuardJson = "{}",
            selected = true,
            sortOrder = 0,
            createdAt = 1L,
            updatedAt = 1L,
        ),
    )

    private class FilePort(
        private val vault: File,
        private val cache: File,
    ) : SteamVaultWritePort {
        var writes = 0
        var localDatabaseWrites = 0

        override suspend fun upsert(
            databaseId: Long,
            payload: SteamVaultWritePayload,
        ): SteamVaultWriteResult {
            writes++
            tempArtifact().writeText("encrypted-vault-v2")
            val revision = "rev-2"
            return SteamVaultWriteResult.Saved(
                record = SteamKeePassAccountRecord(
                    account = payload.account.copy(id = -1L),
                    entryUuid = "entry-1",
                    groupPath = payload.groupPath,
                ),
                sourceRevision = revision,
            )
        }

        override suspend fun delete(
            databaseId: Long,
            entryUuid: String,
            groupPath: String?,
        ): SteamVaultWriteResult {
            writes++
            return SteamVaultWriteResult.Deleted(entryUuid = entryUuid, sourceRevision = "rev-2")
        }

        private fun tempArtifact(): File = vault
    }
}
