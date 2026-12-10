package takagi.ru.monica.keepass.biometric

import android.app.Application
import android.content.Context
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import takagi.ru.monica.R
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultCredentialResult
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultRegisteredCredentials
import takagi.ru.monica.keepass.ActiveVaultRegisteredDatabases
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.ActiveVaultVerificationResult
import takagi.ru.monica.keepass.VaultSessionCore
import java.util.UUID

sealed interface EnrollmentFailure {
    data object InvalidCredential : EnrollmentFailure
    data object SourceInaccessible : EnrollmentFailure
    data object KeyFileMissing : EnrollmentFailure
    data object SessionLocked : EnrollmentFailure
    data object SourceChanged : EnrollmentFailure
    data class ResourceOrIoError(val message: String) : EnrollmentFailure
    data class KeystoreOrPersistenceError(val message: String) : EnrollmentFailure
    data object KeyFileOnlyNotSupported : EnrollmentFailure
    data object BiometricCancelled : EnrollmentFailure
    data class BiometricError(val message: String) : EnrollmentFailure
}

sealed interface EnrollmentUiState {
    data object Idle : EnrollmentUiState
    data object EnteringCredential : EnrollmentUiState
    data object VerifyingCredential : EnrollmentUiState
    data class AwaitingBiometric(val requestId: String) : EnrollmentUiState
    data object SavingEnrollment : EnrollmentUiState
    data object Enrolled : EnrollmentUiState
    data class Failed(val reason: EnrollmentFailure) : EnrollmentUiState
}

data class EnrollmentContext(
    val requestId: String,
    val databaseId: Long,
    val sessionId: String,
    val sourceId: String,
    val sourceRevision: String,
    val lockGeneration: Long,
    val databaseName: String,
    val usesKeyFile: Boolean,
)

data class EnrollmentProof internal constructor(
    val requestId: String,
    val databaseId: Long,
    val sessionId: String,
    val sourceId: String,
    val sourceRevision: String,
    val lockGeneration: Long,
)

sealed interface EnrollmentVerificationResult {
    data class Verified(val proof: EnrollmentProof) : EnrollmentVerificationResult
    data class Failed(val failure: EnrollmentFailure) : EnrollmentVerificationResult
}

internal object VaultBiometricEnrollmentCoordinator {

    suspend fun captureContext(
        context: Context,
        vault: VaultSessionCore = ActiveVaultRuntime,
    ): Result<EnrollmentContext> = withContext(Dispatchers.IO) {
        val session = vault.currentSessionSnapshot()
            ?: return@withContext Result.failure(IllegalStateException("No active vault session"))
        val app = context.applicationContext as? Application
            ?: return@withContext Result.failure(IllegalStateException("Application context unavailable"))
        val registered = ActiveVaultRegisteredDatabases.resolve(app, session.databaseId)
            ?: return@withContext Result.failure(IllegalStateException("Database source inaccessible"))

        Result.success(
            EnrollmentContext(
                requestId = UUID.randomUUID().toString(),
                databaseId = session.databaseId,
                sessionId = session.sessionId,
                sourceId = session.sourceId,
                sourceRevision = session.sourceRevision,
                lockGeneration = session.lockGeneration,
                databaseName = registered.row.name,
                usesKeyFile = registered.usesKeyFile,
            )
        )
    }

    suspend fun verifyCredential(
        context: Context,
        expected: EnrollmentContext,
        password: String,
        vault: VaultSessionCore = ActiveVaultRuntime,
    ): EnrollmentVerificationResult = withContext(Dispatchers.IO) {
        val currentSession = vault.currentSessionSnapshot()
        if (currentSession == null ||
            currentSession.databaseId != expected.databaseId ||
            currentSession.sessionId != expected.sessionId ||
            currentSession.lockGeneration != expected.lockGeneration ||
            currentSession.sourceRevision != expected.sourceRevision
        ) {
            return@withContext EnrollmentVerificationResult.Failed(EnrollmentFailure.SessionLocked)
        }

        val app = context.applicationContext as? Application
            ?: return@withContext EnrollmentVerificationResult.Failed(
                EnrollmentFailure.ResourceOrIoError("Application context unavailable")
            )

        val registered = ActiveVaultRegisteredDatabases.resolve(app, expected.databaseId)
            ?: return@withContext EnrollmentVerificationResult.Failed(EnrollmentFailure.SourceInaccessible)

        if (registered.source.sourceId != expected.sourceId) {
            return@withContext EnrollmentVerificationResult.Failed(EnrollmentFailure.SourceChanged)
        }

        if (password.isEmpty() && !registered.usesKeyFile) {
            return@withContext EnrollmentVerificationResult.Failed(EnrollmentFailure.InvalidCredential)
        }

        val credential = when (
            val built = ActiveVaultRegisteredCredentials.forPassword(
                application = app,
                database = registered,
                password = password,
            )
        ) {
            is ActiveVaultCredentialResult.Ready -> built.credential
            is ActiveVaultCredentialResult.Unavailable -> {
                return@withContext if (built.failure == ActiveVaultFailure.CredentialSourceUnavailable) {
                    EnrollmentVerificationResult.Failed(EnrollmentFailure.KeyFileMissing)
                } else {
                    EnrollmentVerificationResult.Failed(EnrollmentFailure.InvalidCredential)
                }
            }
        }

        when (val verification = vault.verifyRegisteredCredential(expected.databaseId, credential)) {
            is ActiveVaultVerificationResult.Verified -> {
                val postSession = vault.currentSessionSnapshot()
                if (postSession == null ||
                    postSession.databaseId != expected.databaseId ||
                    postSession.sessionId != expected.sessionId ||
                    postSession.lockGeneration != expected.lockGeneration ||
                    postSession.sourceRevision != expected.sourceRevision
                ) {
                    EnrollmentVerificationResult.Failed(EnrollmentFailure.SessionLocked)
                } else {
                    EnrollmentVerificationResult.Verified(
                        EnrollmentProof(
                            requestId = expected.requestId,
                            databaseId = expected.databaseId,
                            sessionId = expected.sessionId,
                            sourceId = expected.sourceId,
                            sourceRevision = expected.sourceRevision,
                            lockGeneration = expected.lockGeneration,
                        )
                    )
                }
            }
            is ActiveVaultVerificationResult.Failed -> {
                val failure = when (verification.failure) {
                    ActiveVaultFailure.InvalidCredential -> EnrollmentFailure.InvalidCredential
                    ActiveVaultFailure.Locked, ActiveVaultFailure.Expired -> EnrollmentFailure.SessionLocked
                    ActiveVaultFailure.SourceChanged -> EnrollmentFailure.SourceChanged
                    ActiveVaultFailure.SourceUnavailable -> EnrollmentFailure.SourceInaccessible
                    ActiveVaultFailure.CredentialSourceUnavailable -> EnrollmentFailure.KeyFileMissing
                    else -> EnrollmentFailure.ResourceOrIoError(verification.failure.toString())
                }
                EnrollmentVerificationResult.Failed(failure)
            }
        }
    }

    fun promptBiometricEnrollment(
        activity: FragmentActivity,
        expected: EnrollmentContext,
        proof: EnrollmentProof,
        passwordToEnroll: String,
        onSuccess: () -> Unit,
        onError: (EnrollmentFailure) -> Unit,
        onCancel: () -> Unit,
        vault: VaultSessionCore = ActiveVaultRuntime,
    ) {
        val currentSession = vault.currentSessionSnapshot()
        if (currentSession == null ||
            currentSession.databaseId != proof.databaseId ||
            currentSession.sessionId != proof.sessionId ||
            currentSession.lockGeneration != proof.lockGeneration ||
            currentSession.sourceRevision != proof.sourceRevision
        ) {
            onError(EnrollmentFailure.SessionLocked)
            return
        }

        val pendingAlias = VaultBiometricEnrollmentStore.pendingAlias(expected.databaseId, expected.requestId)
        VaultBiometricEnrollmentStore(activity).cleanupPendingAliases(expected.databaseId, pendingAlias)
        val cryptoResult = VaultBiometricCredentialProvider.prepareEnrollmentCryptoObject(
            context = activity,
            databaseId = expected.databaseId,
            alias = pendingAlias,
        )

        val cryptoObject = cryptoResult.getOrElse { exception ->
            onError(EnrollmentFailure.KeystoreOrPersistenceError(exception.message ?: "Keystore init failed"))
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(activity.getString(R.string.kdx07_biometric_enroll_title))
            .setSubtitle(expected.databaseName.ifBlank { activity.getString(R.string.kdx06b_active_vault) })
            .setNegativeButtonText(activity.getString(R.string.cancel))
            .setConfirmationRequired(false)
            .build()

        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val authCrypto = result.cryptoObject
                    if (authCrypto == null) {
                        VaultBiometricCredentialProvider.cleanupPendingKey(pendingAlias)
                        onError(EnrollmentFailure.KeystoreOrPersistenceError("Biometric result missing CryptoObject"))
                        return
                    }

                    // Check live session context right at commit boundary
                    val liveSession = vault.currentSessionSnapshot()
                    if (liveSession == null ||
                        liveSession.databaseId != proof.databaseId ||
                        liveSession.sessionId != proof.sessionId ||
                        liveSession.lockGeneration != proof.lockGeneration ||
                        liveSession.sourceRevision != proof.sourceRevision
                    ) {
                        VaultBiometricCredentialProvider.cleanupPendingKey(pendingAlias)
                        onError(EnrollmentFailure.SessionLocked)
                        return
                    }

                    val enrollResult = VaultBiometricCredentialProvider.completeEnrollment(
                        context = activity,
                        databaseId = expected.databaseId,
                        cryptoObject = authCrypto,
                        password = passwordToEnroll,
                        sourceId = expected.sourceId,
                        keyAlias = pendingAlias,
                    )

                    enrollResult.fold(
                        onSuccess = { onSuccess() },
                        onFailure = { error ->
                            VaultBiometricCredentialProvider.cleanupPendingKey(pendingAlias)
                            onError(EnrollmentFailure.KeystoreOrPersistenceError(error.message ?: "Enrollment persistence failed"))
                        },
                    )
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    VaultBiometricCredentialProvider.cleanupPendingKey(pendingAlias)
                    when (errorCode) {
                        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                        BiometricPrompt.ERROR_USER_CANCELED,
                        BiometricPrompt.ERROR_CANCELED -> onCancel()
                        else -> onError(EnrollmentFailure.BiometricError(errString.toString()))
                    }
                }
            },
        )

        prompt.authenticate(promptInfo, cryptoObject)
    }

    fun getErrorMessage(context: Context, failure: EnrollmentFailure): String = when (failure) {
        EnrollmentFailure.InvalidCredential -> context.getString(R.string.kdx07_biometric_credential_mismatch)
        EnrollmentFailure.SourceInaccessible -> context.getString(R.string.kdx07_biometric_source_inaccessible)
        EnrollmentFailure.KeyFileMissing -> context.getString(R.string.kdx07_biometric_key_file_missing)
        EnrollmentFailure.SessionLocked -> context.getString(R.string.kdx07_biometric_session_locked)
        EnrollmentFailure.SourceChanged -> context.getString(R.string.kdx07_biometric_source_changed)
        is EnrollmentFailure.ResourceOrIoError -> context.getString(R.string.kdx07_biometric_resource_error)
        is EnrollmentFailure.KeystoreOrPersistenceError -> context.getString(R.string.kdx07_biometric_keystore_error)
        EnrollmentFailure.KeyFileOnlyNotSupported -> context.getString(R.string.kdx07_biometric_key_file_only_note)
        EnrollmentFailure.BiometricCancelled -> context.getString(R.string.cancel)
        is EnrollmentFailure.BiometricError -> context.getString(R.string.biometric_auth_error, failure.message)
    }
}
