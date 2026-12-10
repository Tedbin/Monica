package takagi.ru.monica.ui.password

import takagi.ru.monica.data.PasswordEntry

/**
 * Verification entry point selected before the detail page submits a deletion request.
 *
 * The module deliberately does not own an Android Activity or a biometric callback. Those are
 * adapters at the UI seam; once an adapter reports success, the module owns the delete decision.
 */
enum class PasswordDetailDeleteVerificationMethod {
    BYPASS,
    BIOMETRIC,
    MASTER_PASSWORD
}

data class PasswordDetailDeletePolicy(
    val skipIdentityVerification: Boolean,
    val biometricEnabled: Boolean,
    val biometricAvailable: Boolean,
    val activityAvailable: Boolean
) {
    fun initialMethod(): PasswordDetailDeleteVerificationMethod = when {
        skipIdentityVerification -> PasswordDetailDeleteVerificationMethod.BYPASS
        biometricEnabled && biometricAvailable && activityAvailable ->
            PasswordDetailDeleteVerificationMethod.BIOMETRIC
        else -> PasswordDetailDeleteVerificationMethod.MASTER_PASSWORD
    }
}

enum class PasswordDetailDeleteFailure {
    INVALID_MASTER_PASSWORD,
    IDENTITY_VERIFICATION_REQUIRED,
    KEEPASS_WRITE_FAILED,
    DELETE_REJECTED
}

sealed interface PasswordDetailDeleteOutcome {
    data object Deleted : PasswordDetailDeleteOutcome

    data class Rejected(
        val reason: PasswordDetailDeleteFailure
    ) : PasswordDetailDeleteOutcome
}

/**
 * Deep orchestration module for the detail page's password deletion action.
 *
 * The interface is intentionally small: callers choose a verification result and receive a
 * [PasswordDetailDeleteOutcome]. The production adapter supplies the existing ViewModel delete
 * implementation; JVM tests can replace both collaborators without Compose or Android classes.
 */
class PasswordDetailDeleteModule(
    private val verifyMasterPassword: (String) -> Boolean,
    private val executeDelete: suspend (PasswordEntry) -> PasswordDetailDeleteOutcome
) {
    fun verificationMethod(policy: PasswordDetailDeletePolicy): PasswordDetailDeleteVerificationMethod =
        policy.initialMethod()

    suspend fun confirmWithoutVerification(
        policy: PasswordDetailDeletePolicy,
        entry: PasswordEntry
    ): PasswordDetailDeleteOutcome = if (policy.skipIdentityVerification) {
        executeDelete(entry)
    } else {
        PasswordDetailDeleteOutcome.Rejected(PasswordDetailDeleteFailure.IDENTITY_VERIFICATION_REQUIRED)
    }

    suspend fun confirmAfterBiometric(
        policy: PasswordDetailDeletePolicy,
        entry: PasswordEntry
    ): PasswordDetailDeleteOutcome = if (
        !policy.skipIdentityVerification &&
        policy.biometricEnabled &&
        policy.biometricAvailable &&
        policy.activityAvailable
    ) {
        executeDelete(entry)
    } else {
        PasswordDetailDeleteOutcome.Rejected(PasswordDetailDeleteFailure.IDENTITY_VERIFICATION_REQUIRED)
    }

    suspend fun confirmWithMasterPassword(
        policy: PasswordDetailDeletePolicy,
        entry: PasswordEntry,
        password: String
    ): PasswordDetailDeleteOutcome {
        if (policy.skipIdentityVerification) return executeDelete(entry)
        if (password.isBlank() || !verifyMasterPassword(password)) {
            return PasswordDetailDeleteOutcome.Rejected(
                PasswordDetailDeleteFailure.INVALID_MASTER_PASSWORD
            )
        }
        return executeDelete(entry)
    }
}
