package takagi.ru.monica.steam.ui

/**
 * What the Steam account pane shows when no account is selected.
 *
 * An empty account list alone is not proof that the vault has no Steam
 * accounts: the list is also empty while a locked session is being rebound and
 * while the first load of a source is still running. Those states must not
 * surface the "add your first account" empty state.
 */
internal enum class SteamAccountPaneState {
    LOCKED,
    LOADING,
    EMPTY,
    CONTENT,
}

internal fun steamAccountPaneState(
    singleVault: Boolean,
    vaultLocked: Boolean,
    accountsEmpty: Boolean,
    loading: Boolean,
    contentSettled: Boolean,
): SteamAccountPaneState = when {
    singleVault && vaultLocked -> SteamAccountPaneState.LOCKED
    accountsEmpty && (loading || !contentSettled) -> SteamAccountPaneState.LOADING
    accountsEmpty -> SteamAccountPaneState.EMPTY
    else -> SteamAccountPaneState.CONTENT
}
