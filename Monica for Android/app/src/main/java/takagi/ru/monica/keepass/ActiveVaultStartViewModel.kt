package takagi.ru.monica.keepass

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
import takagi.ru.monica.keepass.biometric.VaultBiometricCredentialProvider
import takagi.ru.monica.keepass.biometric.VaultUnlockCoordinator

/**
 * ViewModel for the KDX-07 startup surface.
 *
 * It owns only the start state machine. Registration, creation and permission
 * repair stay in [takagi.ru.monica.viewmodel.LocalKeePassViewModel] so the
 * existing SAF and remember-URI behaviour is reused unchanged.
 */
internal class ActiveVaultStartViewModel(
    application: Application,
) : AndroidViewModel(application) {

    private val app = application
    private val coordinator = ActiveVaultStartBridge.coordinator(application)

    private var lockEpoch: Long = 0L
    private var autoPromptConsumedKey: String? = null
    private var autoPromptAttempts: Int = 0

    val state: StateFlow<ActiveVaultStartState> = coordinator.state

    /**
     * True from the moment a biometric prompt is requested until the attempt
     * settles. The start surface shows its unlocking state for this whole
     * window, so the indicator is already moving when the system prompt fades
     * out instead of appearing after a visible pause.
     */
    private val _biometricUnlockInProgress = MutableStateFlow(false)
    val biometricUnlockInProgress: StateFlow<Boolean> = _biometricUnlockInProgress.asStateFlow()

    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) { coordinator.refresh() }
    }

    fun resetAutoPrompt(databaseId: Long) {
        lockEpoch++
        autoPromptConsumedKey = null
        autoPromptAttempts = 0
    }

    fun shouldAutoPromptBiometric(databaseId: Long): Boolean {
        if (autoPromptAttempts >= MAX_AUTO_PROMPT_ATTEMPTS) return false
        val key = "${databaseId}_$lockEpoch"
        if (autoPromptConsumedKey == key) return false
        val current = coordinator.state.value
        if (current !is ActiveVaultStartState.Ready) return false
        if (current.database.databaseId != databaseId) return false
        if (current.database.sourceAccess != ActiveVaultStartSourceAccess.AVAILABLE) return false
        return isBiometricAvailable(databaseId)
    }

    fun unlock(
        password: String,
        keyFile: ActiveVaultKeyFile? = null,
        expectedDatabaseId: Long? = null,
        fromBiometric: Boolean = false,
    ) {
        val database = coordinator.selectedDatabase()
        if (database == null) {
            _biometricUnlockInProgress.value = false
            return
        }
        if (expectedDatabaseId != null && database.databaseId != expectedDatabaseId) {
            _biometricUnlockInProgress.value = false
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            var openedSuccessfully = false
            try {
                val credential = when (
                    val result = ActiveVaultStartBridge.credentialFor(
                        application = app,
                        databaseId = database.databaseId,
                        password = password,
                        keyFile = keyFile,
                    )
                ) {
                    is ActiveVaultCredentialResult.Ready -> result.credential
                    is ActiveVaultCredentialResult.Unavailable -> {
                        coordinator.failCredential(result.failure)
                        return@launch
                    }
                }
                val opened = openAndPublish(credential)
                openedSuccessfully = opened is ActiveVaultStartState.Opened
                if (fromBiometric && opened is ActiveVaultStartState.OpenFailed &&
                    opened.failure == ActiveVaultFailure.InvalidCredential
                ) {
                    // The stored enrollment no longer decrypts a credential the KDBX
                    // accepts (credential changed underneath it); drop it so the user
                    // is pushed back to password entry and explicit re-enrollment.
                    VaultBiometricCredentialProvider.revokeEnrollment(app, database.databaseId)
                }
            } finally {
                // A successful open keeps the unlocking surface (and its running
                // indicator) in place until navigation removes this screen, so
                // the start form never flashes back for a frame.
                if (!openedSuccessfully) {
                    _biometricUnlockInProgress.value = false
                }
            }
        }
    }

    /**
     * Selects a just registered or created database and opens it with the
     * credential the user entered for that explicit attempt.
     */
    fun openRegistered(
        databaseId: Long,
        password: String,
        keyFile: ActiveVaultKeyFile? = null,
    ) {
        resetAutoPrompt(databaseId)
        viewModelScope.launch(Dispatchers.IO) {
            val selected = coordinator.switchTo(databaseId)
            if (selected !is ActiveVaultStartState.Ready) return@launch
            val credential = when (
                val result = ActiveVaultStartBridge.credentialFor(
                    application = app,
                    databaseId = databaseId,
                    password = password,
                    keyFile = keyFile,
                )
            ) {
                is ActiveVaultCredentialResult.Ready -> result.credential
                is ActiveVaultCredentialResult.Unavailable -> {
                    coordinator.failCredential(result.failure)
                    return@launch
                }
            }
            openAndPublish(credential)
        }
    }

    /** Explicit switch: locks the current vault before selecting the new one. */
    fun switchTo(databaseId: Long) {
        resetAutoPrompt(databaseId)
        viewModelScope.launch(Dispatchers.IO) { coordinator.switchTo(databaseId) }
    }

    fun lockForSwitch() {
        lockEpoch++
        autoPromptConsumedKey = null
        autoPromptAttempts = 0
        ActiveVaultStartBridge.lockForSwitch()
    }

    fun cancelOpen() {
        coordinator.cancelOpen()
    }

    fun dismissFailure() {
        coordinator.dismissFailure()
    }

    fun consumeOpened() {
        coordinator.consumeOpened()
    }

    fun isBiometricAvailable(databaseId: Long): Boolean =
        VaultBiometricCredentialProvider.canAuthenticate(app) &&
            VaultBiometricCredentialProvider.isEnrolled(app, databaseId)

    fun unlockWithBiometric(
        activity: FragmentActivity,
        onCancel: () -> Unit = {},
        auto: Boolean = false,
    ) {
        if (_biometricUnlockInProgress.value) return
        val database = coordinator.selectedDatabase() ?: return
        val databaseId = database.databaseId
        if (auto) {
            if (autoPromptAttempts >= MAX_AUTO_PROMPT_ATTEMPTS) return
            autoPromptAttempts++
        }
        // Any prompt start owns this lock epoch, including a manual tap. This
        // keeps a later focus/resume pass from stacking an automatic prompt on
        // top of the user's explicit cancellation.
        autoPromptConsumedKey = "${databaseId}_$lockEpoch"
        val targetEpoch = lockEpoch
        _biometricUnlockInProgress.value = true
        VaultUnlockCoordinator.promptBiometricUnlock(
            activity = activity,
            databaseId = databaseId,
            databaseName = database.name,
            onSuccess = { recoveredPassword ->
                if (lockEpoch == targetEpoch) {
                    unlock(
                        password = recoveredPassword,
                        keyFile = null,
                        expectedDatabaseId = databaseId,
                        fromBiometric = true,
                    )
                } else {
                    _biometricUnlockInProgress.value = false
                }
            },
            onError = { _ ->
                // A real prompt/credential failure keeps the one-shot auto
                // attempt consumed; the user falls back to explicit retry.
                _biometricUnlockInProgress.value = false
            },
            onCancel = {
                _biometricUnlockInProgress.value = false
                onCancel()
            },
            onTransientError = {
                _biometricUnlockInProgress.value = false
                if (auto &&
                    lockEpoch == targetEpoch &&
                    autoPromptAttempts < MAX_AUTO_PROMPT_ATTEMPTS
                ) {
                    // The platform canceled the prompt before the user could
                    // act (typically while a warm relaunch is still settling).
                    // Release the auto-prompt key so the focused start surface
                    // can retry once instead of requiring a manual second tap.
                    autoPromptConsumedKey = null
                }
            },
        )
    }

    private suspend fun openAndPublish(credential: ActiveVaultCredential): ActiveVaultStartState =
        withContext(Dispatchers.IO) {
            coordinator.open(
                credential = credential,
                postSync = {
                    val published = VaultContentReads.active.sync()
                    published is ActiveVaultHomeReadState.Active
                }
            )
        }

    private companion object {
        // One automatic attempt plus one retry after a platform-side cancel.
        const val MAX_AUTO_PROMPT_ATTEMPTS = 2
    }
}
