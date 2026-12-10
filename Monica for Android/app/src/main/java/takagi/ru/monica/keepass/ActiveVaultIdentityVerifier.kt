package takagi.ru.monica.keepass

import android.content.Context
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import takagi.ru.monica.keepass.biometric.VaultBiometricCredentialProvider
import takagi.ru.monica.keepass.biometric.VaultUnlockCoordinator
import takagi.ru.monica.security.SecurityManager

/**
 * Single-KDBX identity verifier for sensitive actions (data export, deletion, developer options).
 *
 * Verifies against the live KDBX credential rather than an obsolete application master password.
 */
internal object ActiveVaultIdentityVerifier {

    /**
     * Authorizes a sensitive action against the credential actually in force.
     *
     * While a KDBX session is active only the live database password is accepted; otherwise
     * only a configured legacy application master password is accepted. The whole KDBX file
     * is read and decrypted on [Dispatchers.IO], and a missing credential configuration is
     * rejected instead of failing open.
     */
    suspend fun authorize(
        context: Context,
        password: String,
        vault: VaultKdbxAccess = ActiveVaultRuntime,
    ): Boolean = withContext(Dispatchers.IO) {
        if (vault.hasActiveSession()) {
            ActiveVaultBackupBridge.verifyMasterPassword(password, vault)
        } else {
            val sm = SecurityManager(context.applicationContext)
            sm.isMasterPasswordSet() && sm.verifyMasterPassword(password)
        }
    }

    /**
     * Verifies the provided password against the active KDBX database on [Dispatchers.IO].
     * Returns false when no database session is active.
     */
    suspend fun verifyActiveVaultPassword(
        password: String,
        vault: VaultKdbxAccess = ActiveVaultRuntime,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!vault.hasActiveSession()) return@withContext false
        ActiveVaultBackupBridge.verifyMasterPassword(password, vault)
    }

    /**
     * Blocking variant. Prefer [verifyActiveVaultPassword]; this reads and decrypts the whole
     * vault and must never run on the main thread.
     */
    fun verifyPassword(
        password: String,
        vault: VaultKdbxAccess = ActiveVaultRuntime,
    ): Boolean {
        if (!vault.hasActiveSession()) {
            return false
        }
        return ActiveVaultBackupBridge.verifyMasterPassword(password, vault)
    }

    /**
     * Checks whether biometric authentication is available and enrolled for the active database.
     */
    fun isBiometricAvailable(
        context: Context,
        vault: VaultKdbxAccess = ActiveVaultRuntime,
    ): Boolean {
        val session = vault.currentSessionSnapshot() ?: return false
        return VaultBiometricCredentialProvider.isEnrolled(context, session.databaseId)
    }

    /**
     * Prompts biometric verification for sensitive operations on the active database.
     *
     * The recovered credential is re-verified against the live KDBX on an IO dispatcher
     * before the action is authorized.
     */
    fun promptBiometricVerification(
        activity: FragmentActivity,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        onCancel: () -> Unit,
        vault: VaultKdbxAccess = ActiveVaultRuntime,
    ) {
        val session = vault.currentSessionSnapshot()
        if (session == null) {
            onError("No active vault session")
            return
        }
        val databaseName = vault.registeredDatabase(session.databaseId)?.row?.name ?: ""
        VaultUnlockCoordinator.promptBiometricUnlock(
            activity = activity,
            databaseId = session.databaseId,
            databaseName = databaseName,
            onSuccess = { recoveredPassword ->
                activity.lifecycleScope.launch {
                    if (verifyActiveVaultPassword(recoveredPassword, vault)) {
                        onSuccess()
                    } else {
                        onError("Recovered credential failed vault verification")
                    }
                }
            },
            onError = onError,
            onCancel = onCancel,
        )
    }
}
