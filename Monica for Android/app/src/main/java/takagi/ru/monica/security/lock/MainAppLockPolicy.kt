package takagi.ru.monica.security.lock

import android.app.KeyguardManager
import android.content.Context
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.security.SessionManager

/**
 * Single decision point for Monica main-process startup authentication.
 *
 * Allowed callers:
 * - MainActivity cold-start bootstrap
 * - MainActivity foreground restoration
 *
 * Main-app projection of the shared developer verification policy.
 */
object MainAppLockPolicy {

    fun resolveAccessState(
        securityManager: SecurityManager,
        context: Context,
        autoLockMinutes: Int,
        disablePasswordVerification: Boolean
    ): MainAppAccessState {
        val firstTime = try {
            !securityManager.isMasterPasswordSet()
        } catch (_: takagi.ru.monica.security.SecureStorageUnavailableException) {
            return storageChangedState()
        }
        if (ActiveVaultRuntime.hasActiveSession()) {
            // KDX-07 vault-first entry: the single active KDBX is the gate for
            // the main app, on fresh installs and on installs that still carry
            // a legacy app master password. The session itself is revoked by
            // the KDX-04 lock/lease rules; this never restores anything.
            return MainAppAccessState(
                isFirstTime = firstTime,
                bypassEnabled = false,
                canRestoreSession = true,
                isTemporaryKeyguardDenial = false,
                reason = "active_vault_session"
            )
        }

        if (firstTime) {
            return MainAppAccessState(
                isFirstTime = true,
                bypassEnabled = false,
                canRestoreSession = false,
                isTemporaryKeyguardDenial = false,
                reason = "first_time_setup_required"
            )
        }

        if (disablePasswordVerification) {
            return MainAppAccessState(
                isFirstTime = false,
                bypassEnabled = true,
                canRestoreSession = false,
                isTemporaryKeyguardDenial = false,
                reason = "startup_password_verification_disabled"
            )
        }

        // Single KDBX mode: without an active KDBX lease, normal content entry
        // is strictly locked. Legacy master password, session manager or developer
        // bypass cannot restore access to content without an active vault session.
        val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val isKeyguardLocked = keyguardManager?.isKeyguardLocked == true

        val isTemporaryKeyguardDenial = isKeyguardLocked &&
            SessionManager.isUnlocked.value &&
            !SessionManager.isSessionExpired()

        return MainAppAccessState(
            // firstTime already returned above; this path is strictly locked.
            isFirstTime = false,
            bypassEnabled = false,
            canRestoreSession = false,
            isTemporaryKeyguardDenial = isTemporaryKeyguardDenial,
            reason = "active_vault_locked"
        )
    }

    private fun storageChangedState() = MainAppAccessState(
        isFirstTime = false,
        bypassEnabled = false,
        canRestoreSession = false,
        reason = "secure_storage_changed",
    )
}
