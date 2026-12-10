package takagi.ru.monica.steam.kdx13

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import takagi.ru.monica.steam.data.SteamAccount
import takagi.ru.monica.steam.ui.SteamMaFileSteamIdRequestUi
import takagi.ru.monica.steam.ui.SteamUiState
import takagi.ru.monica.steam.ui.clearedForVaultLock

@RunWith(RobolectricTestRunner::class)
class SteamVaultUiStateTest {
    @Test
    fun `lock clears every plaintext account secret and pending import password`() {
        val account = SteamAccount(
            id = 1L,
            steamId = "76561198000000000",
            accountName = "tester",
            displayName = "tester",
            deviceId = "device",
            sharedSecret = "shared-secret",
            identitySecret = "identity-secret",
            revocationCode = "revocation",
            tokenGid = "gid",
            accessToken = "access-token",
            refreshToken = "refresh-token",
            steamLoginSecure = "76561198000000000||access-token",
            rawSteamGuardJson = "{\"shared_secret\":\"secret\"}",
            selected = true,
            sortOrder = 0,
            createdAt = 1L,
            updatedAt = 1L,
        )
        val state = SteamUiState(
            accounts = listOf(account),
            selectedAccountId = account.id,
            currentCode = "ABCDE",
            confirmations = emptyList(),
            pendingLogins = emptyList(),
            readOnly = true,
            pendingMaFileSteamIdRequest = SteamMaFileSteamIdRequestUi(
                maFileUri = Uri.parse("content://test/mafile"),
                manifestUri = null,
                password = "plaintext-password",
                displayName = "tester",
                fileName = "tester.maFile",
            ),
        )

        val cleared = state.clearedForVaultLock()

        assertTrue(cleared.accounts.isEmpty())
        assertNull(cleared.selectedAccountId)
        assertEquals("", cleared.currentCode)
        assertNull(cleared.pendingMaFileSteamIdRequest)
        assertFalse(cleared.readOnly)
        assertTrue(cleared.vaultLocked)
    }
}
