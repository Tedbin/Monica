package takagi.ru.monica.ui.lock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLockState

class GlobalVaultUnlockOverlayStateTest {

    @Test
    fun `locked vault shows the blocking surface after an in-task unlock`() {
        val locked = ActiveVaultLockState.Locked(ActiveVaultFailure.Expired, 7L)
        assertTrue(shouldShowVaultUnlockOverlay(locked, true, false, false))
    }

    @Test
    fun `idle and unlocked states never show the overlay`() {
        assertFalse(shouldShowVaultUnlockOverlay(ActiveVaultLockState.Idle, true, false, false))
        assertFalse(
            shouldShowVaultUnlockOverlay(
                ActiveVaultLockState.Unlocked(7L),
                sawUnlockedVault = true,
                dismissed = false,
                isOnAuthRoute = false,
            )
        )
    }

    @Test
    fun `cold start dismissal and auth routes suppress the overlay`() {
        val locked = ActiveVaultLockState.Locked(ActiveVaultFailure.Locked, 7L)
        assertFalse(shouldShowVaultUnlockOverlay(locked, false, false, false))
        assertFalse(shouldShowVaultUnlockOverlay(locked, true, true, false))
        assertFalse(shouldShowVaultUnlockOverlay(locked, true, false, true))
    }
}
