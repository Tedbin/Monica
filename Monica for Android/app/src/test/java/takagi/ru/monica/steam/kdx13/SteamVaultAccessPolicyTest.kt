package takagi.ru.monica.steam.kdx13

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import takagi.ru.monica.steam.data.SteamVaultAccessFailure
import takagi.ru.monica.steam.data.SteamVaultAccessPolicy
import takagi.ru.monica.steam.data.SteamVaultSessionState

class SteamVaultAccessPolicyTest {
    private val active = SteamVaultSessionState(live = true, databaseId = 42L, readOnly = false)
    private val readOnly = active.copy(readOnly = true)

    @Test
    fun `locked vault rejects load write and network before any port`() {
        val locked = SteamVaultSessionState.Locked

        assertEquals(SteamVaultAccessFailure.Locked, SteamVaultAccessPolicy.loadRejection(locked, 42L))
        assertEquals(SteamVaultAccessFailure.Locked, SteamVaultAccessPolicy.writeRejection(locked, 42L))
        assertEquals(SteamVaultAccessFailure.Locked, SteamVaultAccessPolicy.networkRejection(locked))
    }

    @Test
    fun `read only source allows browsing but rejects every business write`() {
        assertNull(SteamVaultAccessPolicy.loadRejection(readOnly, 42L))
        assertNull(SteamVaultAccessPolicy.networkRejection(readOnly))
        assertEquals(
            SteamVaultAccessFailure.ReadOnly,
            SteamVaultAccessPolicy.writeRejection(readOnly, 42L),
        )
    }

    @Test
    fun `read only source permits a non rotating token use but rejects refresh write back`() {
        assertNull(SteamVaultAccessPolicy.refreshRejection(readOnly, needsRefresh = false))
        assertEquals(
            SteamVaultAccessFailure.ReadOnly,
            SteamVaultAccessPolicy.refreshRejection(readOnly, needsRefresh = true),
        )
        assertNull(SteamVaultAccessPolicy.refreshRejection(active, needsRefresh = true))
    }

    @Test
    fun `a stale page database cannot write into the live vault`() {
        assertEquals(
            SteamVaultAccessFailure.CrossVaultRejected,
            SteamVaultAccessPolicy.writeRejection(active, expectedDatabaseId = 7L),
        )
        assertNull(SteamVaultAccessPolicy.writeRejection(active, expectedDatabaseId = 42L))
    }

    @Test
    fun `live session without a database id still fails closed`() {
        val inconsistent = SteamVaultSessionState(live = true, databaseId = null, readOnly = false)
        assertEquals(SteamVaultAccessFailure.Locked, SteamVaultAccessPolicy.loadRejection(inconsistent, null))
        assertEquals(SteamVaultAccessFailure.Locked, SteamVaultAccessPolicy.networkRejection(inconsistent))
    }
}
