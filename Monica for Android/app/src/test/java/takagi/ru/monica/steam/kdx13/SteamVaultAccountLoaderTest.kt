package takagi.ru.monica.steam.kdx13

import java.io.ByteArrayInputStream
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.keepass.ActiveVaultAttachmentMetadata
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.steam.data.SteamExternalMaFileContract
import takagi.ru.monica.steam.data.SteamVaultAccessFailure
import takagi.ru.monica.steam.data.SteamVaultAccessRevokedException
import takagi.ru.monica.steam.data.SteamVaultAccountLoader
import takagi.ru.monica.steam.data.SteamVaultLoadResult

class SteamVaultAccountLoaderTest {
    private val maFile = """
        {
          "shared_secret": "MTIzNDU2Nzg5MDEyMzQ1Njc4OTA=",
          "identity_secret": "YWJjZGVmZ2hpamtsbW5vcHFyc3Q=",
          "account_name": "tester",
          "steamid": "76561198000000000",
          "device_id": "android:device",
          "revocation_code": "R12345",
          "token_gid": "gid",
          "Session": {
            "OAuthToken": "access-token",
            "RefreshToken": "refresh-token",
            "SteamLoginSecure": "76561198000000000||access-token"
          }
        }
    """.trimIndent().toByteArray()

    @Test
    fun `marked entry maFile attachment becomes an account record`() {
        val entry = entry(marked = true, bytes = maFile)

        val result = SteamVaultAccountLoader().load(
            databaseId = 42L,
            entries = listOf(entry),
            openAttachment = { _, _ -> ByteArrayInputStream(maFile) },
        )

        val loaded = result as SteamVaultLoadResult.Loaded
        assertEquals(1, loaded.records.size)
        assertEquals("76561198000000000", loaded.records.single().account.steamId)
        assertEquals("tester", loaded.records.single().account.accountName)
        assertEquals(entry.uuid, loaded.records.single().entryUuid)
        assertEquals("Steam", loaded.records.single().groupPath)
        assertTrue(loaded.records.single().account.id < 0L)
    }

    @Test
    fun `unmarked entries are never shown even when they carry a maFile`() {
        val result = SteamVaultAccountLoader().load(
            databaseId = 42L,
            entries = listOf(entry(marked = false, bytes = maFile)),
            openAttachment = { _, _ -> ByteArrayInputStream(maFile) },
        )

        assertEquals(0, (result as SteamVaultLoadResult.Loaded).records.size)
    }

    @Test
    fun `oversized attachment is skipped without reading content`() {
        val entry = entry(
            marked = true,
            bytes = maFile,
            sizeOverride = SteamExternalMaFileContract.MAX_MAFILE_BYTES + 1L,
        )

        val result = SteamVaultAccountLoader().load(
            databaseId = 42L,
            entries = listOf(entry),
            openAttachment = { _, _ -> error("content must not be opened") },
        )

        assertEquals(0, (result as SteamVaultLoadResult.Loaded).records.size)
    }

    @Test
    fun `revoked attachment stream fails the whole load closed`() {
        val result = SteamVaultAccountLoader().load(
            databaseId = 42L,
            entries = listOf(entry(marked = true, bytes = maFile)),
            openAttachment = { _, _ ->
                throw SteamVaultAccessRevokedException(SteamVaultAccessFailure.Locked)
            },
        )

        assertEquals(
            SteamVaultAccessFailure.Locked,
            (result as SteamVaultLoadResult.Failure).failure,
        )
    }

    @Test
    fun `projected size mismatch rejects the attachment instead of truncating it`() {
        val entry = entry(
            marked = true,
            bytes = maFile,
            sizeOverride = (maFile.size - 1).toLong(),
        )

        val result = SteamVaultAccountLoader().load(
            databaseId = 42L,
            entries = listOf(entry),
            openAttachment = { _, _ -> ByteArrayInputStream(maFile) },
        )

        assertEquals(0, (result as SteamVaultLoadResult.Loaded).records.size)
    }

    @Test
    fun `invalid maFile attachment yields no record and no local fallback`() {
        val invalid = "not-json".toByteArray()
        val result = SteamVaultAccountLoader().load(
            databaseId = 42L,
            entries = listOf(entry(marked = true, bytes = invalid)),
            openAttachment = { _, _ -> ByteArrayInputStream(invalid) },
        )

        assertEquals(0, (result as SteamVaultLoadResult.Loaded).records.size)
    }

    private fun entry(
        marked: Boolean,
        bytes: ByteArray,
        sizeOverride: Long? = null,
    ): ActiveVaultEntry {
        val fileName = "tester.maFile"
        return ActiveVaultEntry(
            databaseId = 42L,
            uuid = UUID.randomUUID().toString(),
            title = "tester",
            userName = "tester",
            password = "",
            url = "",
            notes = "",
            customFields = if (marked) {
                mapOf(SteamExternalMaFileContract.MARKER_FIELD to SteamExternalMaFileContract.MARKER_VALUE)
            } else {
                emptyMap()
            },
            groupPath = "Steam",
            attachments = listOf(
                ActiveVaultAttachmentMetadata(
                    attachmentId = "v1:abc:$fileName",
                    fileName = fileName,
                    mimeType = SteamExternalMaFileContract.MIME_TYPE,
                    sizeBytes = sizeOverride ?: bytes.size.toLong(),
                    protected = true,
                )
            ),
        )
    }

}
