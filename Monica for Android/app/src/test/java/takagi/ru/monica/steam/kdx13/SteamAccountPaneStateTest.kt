package takagi.ru.monica.steam.kdx13

import org.junit.Assert.assertEquals
import org.junit.Test
import takagi.ru.monica.steam.ui.SteamAccountPaneState
import takagi.ru.monica.steam.ui.steamAccountPaneState

class SteamAccountPaneStateTest {
    @Test
    fun `locked vault never falls through to the empty account state`() {
        val state = steamAccountPaneState(
            singleVault = true,
            vaultLocked = true,
            accountsEmpty = true,
            loading = false,
            contentSettled = false,
        )

        assertEquals(SteamAccountPaneState.LOCKED, state)
    }

    @Test
    fun `unsettled empty list shows loading instead of no accounts`() {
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
    fun `loading an empty list keeps the loading state`() {
        val state = steamAccountPaneState(
            singleVault = true,
            vaultLocked = false,
            accountsEmpty = true,
            loading = true,
            contentSettled = true,
        )

        assertEquals(SteamAccountPaneState.LOADING, state)
    }

    @Test
    fun `settled empty list shows the empty account state`() {
        val state = steamAccountPaneState(
            singleVault = true,
            vaultLocked = false,
            accountsEmpty = true,
            loading = false,
            contentSettled = true,
        )

        assertEquals(SteamAccountPaneState.EMPTY, state)
    }

    @Test
    fun `accounts always render content`() {
        val state = steamAccountPaneState(
            singleVault = true,
            vaultLocked = false,
            accountsEmpty = false,
            loading = true,
            contentSettled = false,
        )

        assertEquals(SteamAccountPaneState.CONTENT, state)
    }

    @Test
    fun `locked flag is ignored outside single vault mode`() {
        val state = steamAccountPaneState(
            singleVault = false,
            vaultLocked = true,
            accountsEmpty = true,
            loading = false,
            contentSettled = true,
        )

        assertEquals(SteamAccountPaneState.EMPTY, state)
    }
}
