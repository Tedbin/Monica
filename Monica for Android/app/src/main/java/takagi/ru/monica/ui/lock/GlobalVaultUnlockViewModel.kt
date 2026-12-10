package takagi.ru.monica.ui.lock

import android.app.Application
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import takagi.ru.monica.R
import takagi.ru.monica.keepass.ActiveVaultCredentialResult
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultStartBridge
import takagi.ru.monica.keepass.VaultContentReads
import takagi.ru.monica.keepass.biometric.VaultBiometricCredentialProvider
import takagi.ru.monica.keepass.biometric.VaultUnlockCoordinator

internal data class GlobalVaultUnlockUiState(
    val databaseId: Long? = null,
    val databaseName: String = "",
    val requiresKeyFile: Boolean = false,
    val biometricAvailable: Boolean = false,
    val isUnlocking: Boolean = false,
    val errorMessage: String? = null,
)

/**
 * Unlocks the vault that was locked underneath the main UI.
 *
 * The password is only a parameter of one attempt and is never stored. Opening
 * goes through the same explicit-credential bridge as the KDX-07 start screen,
 * so there is no stored-password or bypass path here either.
 */
internal class GlobalVaultUnlockViewModel(
    application: Application,
) : AndroidViewModel(application) {

    private val app = application
    private val _state = MutableStateFlow(GlobalVaultUnlockUiState())
    val state: StateFlow<GlobalVaultUnlockUiState> = _state.asStateFlow()

    private var loadGeneration = 0L
    private var biometricInFlight = false
    private val autoPromptGate = VaultAutoPromptGate()

    fun load(databaseId: Long?) {
        // Every new blocking lock surface owns a fresh auto-prompt budget.
        autoPromptGate.reset()
        if (_state.value.isUnlocking) return
        // Drop the previous session's data so the auto-prompt effect cannot fire
        // against a stale database before the fresh registration lookup lands.
        _state.value = GlobalVaultUnlockUiState()
        val generation = ++loadGeneration
        viewModelScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                val databases = ActiveVaultStartBridge.listRegisteredDatabases(app)
                val selected = databaseId
                    ?.let { id -> databases.firstOrNull { it.databaseId == id } }
                    ?: databases.firstOrNull()
                    ?: return@withContext null
                GlobalVaultUnlockUiState(
                    databaseId = selected.databaseId,
                    databaseName = selected.name,
                    requiresKeyFile = selected.requiresKeyFile,
                    biometricAvailable = isBiometricAvailable(selected.databaseId),
                )
            }
            if (generation != loadGeneration) return@launch
            _state.value = snapshot ?: _state.value.copy(databaseId = null)
        }
    }

    fun unlock(password: String, onUnlocked: () -> Unit) {
        if (_state.value.isUnlocking) return
        performUnlock(password = password, fromBiometric = false, onUnlocked = onUnlocked)
    }

    /**
     * True when the blocking surface should offer the platform prompt without a
     * user tap. A real error or a dismissed prompt keeps this lock session
     * consumed, so only the initial display and a platform-side transient
     * cancellation can re-arm it.
     */
    fun shouldAutoPromptBiometric(): Boolean {
        val current = _state.value
        val databaseId = current.databaseId ?: return false
        if (current.isUnlocking || current.errorMessage != null || !current.biometricAvailable) {
            return false
        }
        return autoPromptGate.shouldPrompt(databaseId)
    }

    fun unlockWithBiometric(
        activity: FragmentActivity,
        onUnlocked: () -> Unit,
        auto: Boolean = false,
    ) {
        val current = _state.value
        val databaseId = current.databaseId ?: return
        if (biometricInFlight || current.isUnlocking) return
        if (auto && !shouldAutoPromptBiometric()) return
        autoPromptGate.markPrompted(databaseId, auto)
        val targetEpoch = autoPromptGate.currentEpoch()
        biometricInFlight = true
        _state.value = current.copy(isUnlocking = true, errorMessage = null)
        VaultUnlockCoordinator.promptBiometricUnlock(
            activity = activity,
            databaseId = databaseId,
            databaseName = current.databaseName,
            onSuccess = { recoveredPassword ->
                biometricInFlight = false
                _state.value = _state.value.copy(isUnlocking = false)
                if (autoPromptGate.currentEpoch() == targetEpoch) {
                    performUnlock(
                        password = recoveredPassword,
                        fromBiometric = true,
                        onUnlocked = onUnlocked,
                    )
                }
            },
            onError = { errorMessage ->
                biometricInFlight = false
                _state.value = _state.value.copy(
                    isUnlocking = false,
                    errorMessage = errorMessage,
                )
            },
            onCancel = {
                biometricInFlight = false
                _state.value = _state.value.copy(isUnlocking = false)
            },
            onTransientError = {
                biometricInFlight = false
                _state.value = _state.value.copy(isUnlocking = false)
                if (autoPromptGate.currentEpoch() == targetEpoch) {
                    autoPromptGate.allowTransientRetry(databaseId, auto)
                }
            },
        )
    }

    private fun performUnlock(
        password: String,
        fromBiometric: Boolean,
        onUnlocked: () -> Unit,
    ) {
        val current = _state.value
        val databaseId = current.databaseId ?: return
        _state.value = current.copy(isUnlocking = true, errorMessage = null)
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                openWithPassword(databaseId = databaseId, password = password)
            }
            when (outcome) {
                OpenOutcome.Opened -> {
                    _state.value = _state.value.copy(isUnlocking = false)
                    onUnlocked()
                }
                is OpenOutcome.Failed -> {
                    val credentialRejected =
                        fromBiometric && outcome.failure == ActiveVaultFailure.InvalidCredential
                    if (credentialRejected) {
                        // The stored enrollment no longer decrypts a credential the
                        // KDBX accepts; push the user back to password entry.
                        VaultBiometricCredentialProvider.revokeEnrollment(app, databaseId)
                    }
                    _state.value = _state.value.copy(
                        isUnlocking = false,
                        errorMessage = unlockErrorMessage(outcome.failure),
                        biometricAvailable = if (credentialRejected) {
                            false
                        } else {
                            _state.value.biometricAvailable
                        },
                    )
                }
            }
        }
    }

    private fun openWithPassword(databaseId: Long, password: String): OpenOutcome {
        val credential = when (
            val result = ActiveVaultStartBridge.credentialFor(
                application = app,
                databaseId = databaseId,
                password = password,
                keyFile = null,
            )
        ) {
            is ActiveVaultCredentialResult.Ready -> result.credential
            is ActiveVaultCredentialResult.Unavailable -> return OpenOutcome.Failed(result.failure)
        }
        return when (val result = VaultContentReads.active.openForHome(databaseId, credential)) {
            is ActiveVaultOpenResult.Opened -> OpenOutcome.Opened
            is ActiveVaultOpenResult.Failed -> OpenOutcome.Failed(result.failure)
        }
    }

    private fun isBiometricAvailable(databaseId: Long): Boolean =
        VaultBiometricCredentialProvider.canAuthenticate(app) &&
            VaultBiometricCredentialProvider.isEnrolled(app, databaseId)

    private sealed interface OpenOutcome {
        data object Opened : OpenOutcome
        data class Failed(val failure: ActiveVaultFailure) : OpenOutcome
    }

    private fun unlockErrorMessage(failure: ActiveVaultFailure): String = app.getString(
        when (failure) {
            ActiveVaultFailure.InvalidCredential -> R.string.kdx07_error_invalid_credential
            ActiveVaultFailure.CorruptedSource -> R.string.kdx07_error_corrupted
            ActiveVaultFailure.SourceUnavailable -> R.string.kdx07_error_source_unavailable
            ActiveVaultFailure.CredentialSourceUnavailable ->
                R.string.kdx07_error_key_file_unavailable
            ActiveVaultFailure.LifecycleUnavailable -> R.string.kdx07_error_lifecycle
            ActiveVaultFailure.Locked,
            ActiveVaultFailure.Expired -> R.string.kdx07_error_locked
            else -> R.string.kdx07_error_generic
        },
        failure.name,
    )
}