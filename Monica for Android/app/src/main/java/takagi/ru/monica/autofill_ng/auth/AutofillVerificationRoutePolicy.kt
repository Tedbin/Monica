package takagi.ru.monica.autofill_ng.auth

/**
 * Chooses the user-presence proof for one autofill request.
 *
 * Configured strong biometrics and an existing Monica master password keep
 * their previous precedence. Only when neither is configured does an active
 * KDBX request fall back to re-proving its own database credential.
 */
internal enum class AutofillVerificationRoute {
    BIOMETRIC,
    MASTER_PASSWORD,
    ACTIVE_VAULT_CREDENTIAL,
    UNAVAILABLE,
}

internal object AutofillVerificationRoutePolicy {
    fun resolve(
        biometricEnabled: Boolean,
        strongBiometricAvailable: Boolean,
        masterPasswordSet: Boolean,
        activeVaultCredentialAvailable: Boolean,
    ): AutofillVerificationRoute = when {
        biometricEnabled && strongBiometricAvailable -> AutofillVerificationRoute.BIOMETRIC
        masterPasswordSet -> AutofillVerificationRoute.MASTER_PASSWORD
        activeVaultCredentialAvailable -> AutofillVerificationRoute.ACTIVE_VAULT_CREDENTIAL
        else -> AutofillVerificationRoute.UNAVAILABLE
    }
}
