package takagi.ru.monica.steam.ui

/**
 * Publishes the active-vault read-only state without touching content.
 *
 * The Steam UI may keep showing TOTP codes and let the user browse a read-only
 * source; only writes are rejected by the vault bridge.
 */
internal fun SteamUiState.withVaultReadOnly(readOnly: Boolean): SteamUiState =
    copy(readOnly = readOnly)

/**
 * Drops every plaintext Steam secret and session-scoped network result.
 *
 * Used on lock, switch, expiry and any terminal authorization failure. The
 * pending maFile request carries a password, so it is cleared as well.
 */
internal fun SteamUiState.clearedForVaultLock(): SteamUiState = copy(
    accounts = emptyList(),
    selectedAccountId = null,
    currentCode = "",
    secondsRemaining = 30,
    periodProgress = 1f,
    confirmations = emptyList(),
    pendingLogins = emptyList(),
    authorizedDevices = emptyList(),
    selectedConfirmationIds = emptySet(),
    inventoryMarket = SteamInventoryMarketUiState(),
    pendingLoginChallenge = null,
    pendingQrLoginChallenge = null,
    pendingMaFileSteamIdRequest = null,
    pendingRevocationCodeNotice = null,
    loading = false,
    readOnly = false,
    vaultLocked = true,
    contentSettled = false,
)
