package takagi.ru.monica.ui.password

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch
import takagi.ru.monica.R
import takagi.ru.monica.data.PasswordEntry
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import takagi.ru.monica.ui.components.M3IdentityVerifyDialog

/** Compose adapter for the detail delete module; it owns transient confirmation state only. */
@Composable
fun PasswordDetailDeleteFlow(
    target: PasswordEntry?,
    policy: PasswordDetailDeletePolicy,
    module: PasswordDetailDeleteModule,
    onCancel: () -> Unit,
    onDeleted: (PasswordEntry) -> Unit,
    onDeleteRejected: (PasswordEntry, PasswordDetailDeleteFailure) -> Unit,
    authenticateBiometric: (onSuccess: () -> Unit, onFailure: () -> Unit) -> Unit
) {
    if (target == null) return

    val scope = rememberCoroutineScope()
    var showDeleteConfirmation by remember(target.id) { mutableStateOf(true) }
    var showIdentityDialog by remember(target.id) { mutableStateOf(false) }
    var passwordInput by remember(target.id) { mutableStateOf("") }
    var passwordError by remember(target.id) { mutableStateOf(false) }
    var isDeleting by remember(target.id) { mutableStateOf(false) }

    fun submit(method: PasswordDetailDeleteVerificationMethod) {
        if (isDeleting) return
        scope.launch {
            isDeleting = true
            val outcome = try {
                when (method) {
                    PasswordDetailDeleteVerificationMethod.BYPASS ->
                        module.confirmWithoutVerification(policy, target)
                    PasswordDetailDeleteVerificationMethod.BIOMETRIC ->
                        module.confirmAfterBiometric(policy, target)
                    PasswordDetailDeleteVerificationMethod.MASTER_PASSWORD ->
                        module.confirmWithMasterPassword(policy, target, passwordInput)
                }
            } finally {
                isDeleting = false
            }

            when (outcome) {
                PasswordDetailDeleteOutcome.Deleted -> onDeleted(target)
                is PasswordDetailDeleteOutcome.Rejected -> when (outcome.reason) {
                    PasswordDetailDeleteFailure.INVALID_MASTER_PASSWORD -> passwordError = true
                    PasswordDetailDeleteFailure.IDENTITY_VERIFICATION_REQUIRED -> {
                        passwordInput = ""
                        passwordError = false
                        showIdentityDialog = true
                    }
                    PasswordDetailDeleteFailure.KEEPASS_WRITE_FAILED,
                    PasswordDetailDeleteFailure.DELETE_REJECTED -> {
                        showIdentityDialog = false
                        onDeleteRejected(target, outcome.reason)
                    }
                }
            }
        }
    }

    fun requestBiometric(showPasswordFallbackOnFailure: Boolean) {
        authenticateBiometric(
            { submit(PasswordDetailDeleteVerificationMethod.BIOMETRIC) },
            {
                if (showPasswordFallbackOnFailure) {
                    passwordInput = ""
                    passwordError = false
                    showIdentityDialog = true
                }
            }
        )
    }

    fun beginVerification() {
        showDeleteConfirmation = false
        when (module.verificationMethod(policy)) {
            PasswordDetailDeleteVerificationMethod.BYPASS ->
                submit(PasswordDetailDeleteVerificationMethod.BYPASS)
            PasswordDetailDeleteVerificationMethod.BIOMETRIC -> requestBiometric(
                showPasswordFallbackOnFailure = true
            )
            PasswordDetailDeleteVerificationMethod.MASTER_PASSWORD -> {
                passwordInput = ""
                passwordError = false
                showIdentityDialog = true
            }
        }
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { if (!isDeleting) onCancel() },
            confirmButton = {
                TextButton(onClick = ::beginVerification, enabled = !isDeleting) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = onCancel, enabled = !isDeleting) {
                    Text(stringResource(R.string.cancel))
                }
            },
            title = { Text(stringResource(R.string.delete_password)) },
            text = {
                if (target.authenticatorKey.isNotBlank()) {
                    Column {
                        Text(stringResource(R.string.delete_password_confirmation))
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.delete_password_with_bound_otp_notice),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                } else {
                    Text(stringResource(R.string.delete_password_confirmation))
                }
            },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
        )
    }

    if (showIdentityDialog) {
        M3IdentityVerifyDialog(
            title = stringResource(R.string.verify_identity),
            message = stringResource(R.string.verify_identity_to_delete),
            passwordValue = passwordInput,
            onPasswordChange = {
                passwordInput = it
                passwordError = false
            },
            onDismiss = { if (!isDeleting) onCancel() },
            onConfirm = { submit(PasswordDetailDeleteVerificationMethod.MASTER_PASSWORD) },
            confirmText = stringResource(R.string.delete),
            destructiveConfirm = true,
            requireIdentityVerification = !policy.skipIdentityVerification,
            confirmEnabled = !isDeleting && (policy.skipIdentityVerification || passwordInput.isNotBlank()),
            isPasswordError = passwordError,
            passwordErrorText = stringResource(R.string.current_password_incorrect),
            onBiometricClick = if (
                !policy.skipIdentityVerification &&
                    policy.biometricEnabled && policy.biometricAvailable && policy.activityAvailable
            ) {
                { requestBiometric(showPasswordFallbackOnFailure = false) }
            } else null,
            biometricHintText = if (
                !policy.skipIdentityVerification &&
                    (!policy.biometricEnabled || !policy.biometricAvailable || !policy.activityAvailable)
            ) {
                stringResource(R.string.biometric_not_available)
            } else {
                null
            }
        )
    }
}
