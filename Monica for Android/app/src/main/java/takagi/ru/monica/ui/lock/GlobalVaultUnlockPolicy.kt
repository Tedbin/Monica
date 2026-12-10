package takagi.ru.monica.ui.lock

import takagi.ru.monica.keepass.ActiveVaultLockState

/**
 * Visibility of the app-wide blocking unlock surface.
 *
 * It only appears for a vault that was actually unlocked during this task, so a
 * cold start or a developer-bypass session still lands on its own start screen.
 * Auth routes own the unlock UI themselves, and a dismissed lock stays
 * dismissed until the vault is unlocked again.
 */
internal fun shouldShowVaultUnlockOverlay(
    lockState: ActiveVaultLockState,
    sawUnlockedVault: Boolean,
    dismissed: Boolean,
    isOnAuthRoute: Boolean,
): Boolean = lockState is ActiveVaultLockState.Locked &&
    sawUnlockedVault &&
    !dismissed &&
    !isOnAuthRoute
