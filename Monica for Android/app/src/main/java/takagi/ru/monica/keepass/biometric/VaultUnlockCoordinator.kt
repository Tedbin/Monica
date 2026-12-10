package takagi.ru.monica.keepass.biometric

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.util.concurrent.Executors
import takagi.ru.monica.R
import takagi.ru.monica.keepass.ActiveVaultRegisteredDatabases
import takagi.ru.monica.rustcore.RustKeePassArgon2Core

/**
 * Orchestrates biometric unlock UI and credential recovery for KDBX vaults.
 *
 * Keystore work and the hardware-backed credential decryption run on a worker
 * thread; the prompt, and every caller callback, stay on the main thread. This
 * keeps the system prompt/fingerprint animation and the follow-up "unlocking"
 * indicator from stuttering while the TEE performs its round trips.
 */
internal object VaultUnlockCoordinator {

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "monica-vault-biometric").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    fun promptBiometricUnlock(
        activity: FragmentActivity,
        databaseId: Long,
        databaseName: String,
        onSuccess: (recoveredPassword: String) -> Unit,
        onError: (errorMessage: String) -> Unit,
        onCancel: () -> Unit,
        onTransientError: (() -> Unit)? = null,
    ) {
        worker.execute {
            if (activity.isFinishing || activity.isDestroyed) {
                mainHandler.post { onCancel() }
                return@execute
            }
            // Overlap the native KDF library load with the biometric prompt so
            // the post-authentication decode starts with a warm provider.
            RustKeePassArgon2Core.warmUp()
            val cryptoResult = VaultBiometricCredentialProvider.prepareUnlockCryptoObject(
                context = activity,
                databaseId = databaseId,
            )
            val expectedSourceId = runCatching {
                (activity.applicationContext as? Application)?.let { app ->
                    ActiveVaultRegisteredDatabases.resolve(app, databaseId)?.source?.sourceId
                }
            }.getOrNull()
            mainHandler.post {
                if (activity.isFinishing || activity.isDestroyed) {
                    onCancel()
                    return@post
                }
                showPrompt(
                    activity = activity,
                    databaseId = databaseId,
                    databaseName = databaseName,
                    cryptoResult = cryptoResult,
                    expectedSourceId = expectedSourceId,
                    onSuccess = onSuccess,
                    onError = onError,
                    onCancel = onCancel,
                    onTransientError = onTransientError,
                )
            }
        }
    }

    private fun showPrompt(
        activity: FragmentActivity,
        databaseId: Long,
        databaseName: String,
        cryptoResult: Result<BiometricPrompt.CryptoObject>,
        expectedSourceId: String?,
        onSuccess: (recoveredPassword: String) -> Unit,
        onError: (errorMessage: String) -> Unit,
        onCancel: () -> Unit,
        onTransientError: (() -> Unit)?,
    ) {
        val cryptoObject = cryptoResult.getOrElse { exception ->
            if (exception is KeyPermanentlyInvalidatedException) {
                onError(activity.getString(R.string.biometric_invalidated_re_enroll))
            } else {
                onError(exception.message ?: activity.getString(R.string.biometric_not_available))
            }
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(activity.getString(R.string.kdx07_biometric_unlock_title))
            .setSubtitle(databaseName.ifBlank { activity.getString(R.string.kdx06b_active_vault) })
            .setNegativeButtonText(activity.getString(R.string.kdx07_use_database_password))
            .setConfirmationRequired(false)
            .build()

        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val authCrypto = result.cryptoObject
                    if (authCrypto == null) {
                        onError(activity.getString(R.string.biometric_not_available))
                        return
                    }
                    worker.execute {
                        val unlockResult = VaultBiometricCredentialProvider.completeUnlock(
                            context = activity,
                            databaseId = databaseId,
                            cryptoObject = authCrypto,
                            expectedSourceId = expectedSourceId,
                        )
                        mainHandler.post {
                            unlockResult.fold(
                                onSuccess = onSuccess,
                                onFailure = { error ->
                                    if (error is VaultBiometricSourceMismatchException) {
                                        onError(activity.getString(R.string.biometric_invalidated_re_enroll))
                                    } else {
                                        onError(
                                            error.message
                                                ?: activity.getString(R.string.biometric_not_available)
                                        )
                                    }
                                },
                            )
                        }
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    val transient = errorCode == BiometricPrompt.ERROR_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_TIMEOUT ||
                        errorCode == BiometricPrompt.ERROR_UNABLE_TO_PROCESS
                    if (transient && onTransientError != null) {
                        // The platform canceled or could not start the prompt
                        // (for example while a warm launch is still settling).
                        // Let the caller re-arm instead of consuming the
                        // one-shot automatic attempt as a user cancellation.
                        onTransientError()
                        return
                    }
                    when (errorCode) {
                        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                        BiometricPrompt.ERROR_USER_CANCELED,
                        BiometricPrompt.ERROR_CANCELED -> onCancel()
                        else -> onError(errString.toString())
                    }
                }
            },
        )

        prompt.authenticate(promptInfo, cryptoObject)
    }
}
