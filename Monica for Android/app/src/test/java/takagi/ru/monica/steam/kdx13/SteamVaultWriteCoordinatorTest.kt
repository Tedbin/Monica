package takagi.ru.monica.steam.kdx13

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.steam.data.SteamAccount
import takagi.ru.monica.steam.data.SteamKeePassAccountRecord
import takagi.ru.monica.steam.data.SteamVaultAccessFailure
import takagi.ru.monica.steam.data.SteamVaultSessionState
import takagi.ru.monica.steam.data.SteamVaultWriteCoordinator
import takagi.ru.monica.steam.data.SteamVaultWritePayload
import takagi.ru.monica.steam.data.SteamVaultWritePort
import takagi.ru.monica.steam.data.SteamVaultWriteResult

class SteamVaultWriteCoordinatorTest {
    private val account = SteamAccount(
        id = 0L,
        steamId = "76561198000000000",
        accountName = "tester",
        displayName = "tester",
        deviceId = "android:device",
        sharedSecret = "secret",
        identitySecret = null,
        revocationCode = null,
        tokenGid = null,
        accessToken = "access",
        refreshToken = "refresh",
        steamLoginSecure = null,
        rawSteamGuardJson = "{}",
        selected = true,
        sortOrder = 0,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private class RecordingPort : SteamVaultWritePort {
        var upserts = 0
        var deletes = 0
        var databaseIds = mutableListOf<Long>()
        var roomWrites = 0
        var result: SteamVaultWriteResult = SteamVaultWriteResult.Saved(
            record = SteamKeePassAccountRecord(account = account(), entryUuid = "uuid", groupPath = null),
            sourceRevision = "rev-2",
        )
        var failure: Throwable? = null

        override suspend fun upsert(
            databaseId: Long,
            payload: SteamVaultWritePayload,
        ): SteamVaultWriteResult {
            upserts++
            databaseIds += databaseId
            failure?.let { throw it }
            return result
        }

        override suspend fun delete(
            databaseId: Long,
            entryUuid: String,
            groupPath: String?,
        ): SteamVaultWriteResult {
            deletes++
            databaseIds += databaseId
            failure?.let { throw it }
            return result
        }

        companion object {
            fun account() = SteamAccount(
                id = 0L,
                steamId = "76561198000000000",
                accountName = "tester",
                displayName = "tester",
                deviceId = "android:device",
                sharedSecret = "secret",
                identitySecret = null,
                revocationCode = null,
                tokenGid = null,
                accessToken = "access",
                refreshToken = "refresh",
                steamLoginSecure = null,
                rawSteamGuardJson = "{}",
                selected = true,
                sortOrder = 0,
                createdAt = 1L,
                updatedAt = 1L,
            )
        }
    }

    private fun coordinator(
        state: SteamVaultSessionState,
        expectedDatabaseId: Long,
        port: SteamVaultWritePort,
    ) = SteamVaultWriteCoordinator(
        session = { state },
        expectedDatabaseId = { expectedDatabaseId },
        port = port,
    )

    @Test
    fun `read only rejection never invokes the writer`() = runBlocking {
        val port = RecordingPort()
        val result = coordinator(
            state = SteamVaultSessionState(live = true, databaseId = 42L, readOnly = true),
            expectedDatabaseId = 42L,
            port = port,
        ).upsert(SteamVaultWritePayload(null, null, account))

        assertEquals(SteamVaultAccessFailure.ReadOnly, (result as SteamVaultWriteResult.Rejected).failure)
        assertEquals(0, port.upserts)
        assertEquals(0, port.deletes)
        assertEquals(0, port.roomWrites)
    }

    @Test
    fun `locked and stale database rejections never invoke the writer`() = runBlocking {
        val lockedPort = RecordingPort()
        val locked = coordinator(SteamVaultSessionState.Locked, 42L, lockedPort)
            .delete("uuid", null)
        assertEquals(
            SteamVaultAccessFailure.Locked,
            (locked as SteamVaultWriteResult.Rejected).failure,
        )
        assertEquals(0, lockedPort.deletes)

        val stalePort = RecordingPort()
        val stale = coordinator(
            SteamVaultSessionState(live = true, databaseId = 42L, readOnly = false),
            expectedDatabaseId = 7L,
            port = stalePort,
        ).upsert(SteamVaultWritePayload(null, null, account))
        assertEquals(
            SteamVaultAccessFailure.CrossVaultRejected,
            (stale as SteamVaultWriteResult.Rejected).failure,
        )
        assertEquals(0, stalePort.upserts)
    }

    @Test
    fun `active session writes once through the vault port with the active database`() = runBlocking {
        val port = RecordingPort()
        val result = coordinator(
            state = SteamVaultSessionState(live = true, databaseId = 42L, readOnly = false),
            expectedDatabaseId = 42L,
            port = port,
        ).upsert(SteamVaultWritePayload(null, "Steam", account))

        assertTrue(result is SteamVaultWriteResult.Saved)
        assertEquals(1, port.upserts)
        assertEquals(listOf(42L), port.databaseIds)
        assertEquals(0, port.roomWrites)
    }

    @Test
    fun `writer failure is reported without a local fallback success`() = runBlocking {
        val port = RecordingPort().apply { failure = IllegalStateException("kdbx write failed") }
        val result = coordinator(
            state = SteamVaultSessionState(live = true, databaseId = 42L, readOnly = false),
            expectedDatabaseId = 42L,
            port = port,
        ).upsert(SteamVaultWritePayload(null, null, account))

        assertEquals(
            SteamVaultAccessFailure.WriteFailed,
            (result as SteamVaultWriteResult.Rejected).failure,
        )
        assertEquals(1, port.upserts)
        assertEquals(0, port.roomWrites)
    }
}
