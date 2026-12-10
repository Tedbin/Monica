package takagi.ru.monica.ui.screens

import androidx.compose.material.icons.automirrored.filled.ArrowBack
import android.widget.Toast
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.launch
import takagi.ru.monica.R
import takagi.ru.monica.keepass.ActiveVaultIdentityVerifier
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.biometric.EnrollmentContext
import takagi.ru.monica.keepass.biometric.EnrollmentVerificationResult
import takagi.ru.monica.keepass.biometric.VaultBiometricCredentialProvider
import takagi.ru.monica.keepass.biometric.VaultBiometricEnrollmentCoordinator
import takagi.ru.monica.ui.components.CredentialPasswordTextField
import takagi.ru.monica.utils.BiometricAuthHelper
import takagi.ru.monica.viewmodel.SettingsViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
fun MasterPasswordLockingSettingsScreen(
    viewModel: SettingsViewModel,
    onNavigateBack: () -> Unit,
    onResetPassword: () -> Unit = {},
    onSecurityQuestions: () -> Unit = {},
    onBackup: () -> Unit = {},
) {
    val context = LocalContext.current
    val screenStrings = rememberScreenStrings()
    val activity = context as? FragmentActivity
    val settings by viewModel.settings.collectAsState()
    val biometricHelper = remember(context) { BiometricAuthHelper(context) }
    val isBiometricAvailable = remember(biometricHelper) { biometricHelper.isBiometricAvailable() }

    val activeSession = ActiveVaultRuntime.currentSessionSnapshot()
    val activeDatabaseId = activeSession?.databaseId

    var isVaultBiometricEnrolled by remember(activeDatabaseId) {
        mutableStateOf(activeDatabaseId != null && VaultBiometricCredentialProvider.isEnrolled(context, activeDatabaseId))
    }

    val biometricSubtitle = when {
        activeDatabaseId == null -> stringResource(R.string.kdx07_biometric_no_active_vault)
        !isBiometricAvailable -> biometricHelper.getBiometricStatusMessage()
        isVaultBiometricEnrolled -> stringResource(R.string.biometric_unlock_enabled)
        else -> stringResource(R.string.kdx07_biometric_vault_subtitle)
    }

    val coroutineScope = rememberCoroutineScope()
    var showWeakBiometricWarning by remember { mutableStateOf(false) }
    var showAutoLockDialog by remember { mutableStateOf(false) }
    var showPasswordEnrollDialog by remember { mutableStateOf(false) }
    var passwordForEnroll by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var isVerifying by remember { mutableStateOf(false) }
    var capturedContext by remember { mutableStateOf<EnrollmentContext?>(null) }
    var enrollPasswordError by remember { mutableStateOf<String?>(null) }

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.kdx07_unlock_and_security)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    scrolledContainerColor = androidx.compose.ui.graphics.Color.Transparent
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
        ) {
            Surface(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
            ) {
                Text(
                    text = stringResource(R.string.kdx07_unlock_and_security_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)
                )
            }

            SettingsSection(title = "") {
                SettingsItemWithSwitch(
                    icon = Icons.Default.Fingerprint,
                    setting = Setting.BIOMETRIC_UNLOCK,
                    subtitle = biometricSubtitle,
                    checked = isVaultBiometricEnrolled,
                    enabled = isBiometricAvailable && activeDatabaseId != null,
                    sectionShape = settingsSectionItemShape(0, 2),
                    onCheckedChange = { newState ->
                        if (newState) {
                            if (activeDatabaseId == null) {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.kdx07_biometric_no_active_vault),
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else if (biometricHelper.isWeakBiometricOnly()) {
                                showWeakBiometricWarning = true
                            } else {
                                passwordForEnroll = ""
                                passwordVisible = false
                                enrollPasswordError = null
                                isVerifying = false
                                coroutineScope.launch {
                                    val capResult = VaultBiometricEnrollmentCoordinator.captureContext(context)
                                    capResult.fold(
                                        onSuccess = { ctx ->
                                            capturedContext = ctx
                                            showPasswordEnrollDialog = true
                                        },
                                        onFailure = {
                                            Toast.makeText(
                                                context,
                                                context.getString(R.string.kdx07_biometric_source_inaccessible),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    )
                                }
                            }
                        } else {
                            if (activeDatabaseId != null) {
                                VaultBiometricCredentialProvider.revokeEnrollment(context, activeDatabaseId)
                            }
                            isVaultBiometricEnrolled = false
                            viewModel.updateBiometricEnabled(false)
                            Toast.makeText(
                                context,
                                screenStrings.get(R.string.biometric_unlock_disabled),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                )

                SettingsItem(
                    icon = Icons.Default.Timer,
                    setting = Setting.AUTO_LOCK,
                    sectionShape = settingsSectionItemShape(1, 2),
                    subtitle = getAutoLockDisplayName(settings.autoLockMinutes, context),
                    onClick = { showAutoLockDialog = true }
                )
            }
            Spacer(modifier = Modifier.height(20.dp))
        }
    }

    if (showPasswordEnrollDialog) {
        val expected = capturedContext
        val onConfirmAttempt = {
            if (!isVerifying && passwordForEnroll.isNotEmpty() && expected != null && activity != null) {
                isVerifying = true
                enrollPasswordError = null
                coroutineScope.launch {
                    val result = VaultBiometricEnrollmentCoordinator.verifyCredential(
                        context = context,
                        expected = expected,
                        password = passwordForEnroll,
                    )
                    isVerifying = false
                    when (result) {
                        is EnrollmentVerificationResult.Verified -> {
                            showPasswordEnrollDialog = false
                            VaultBiometricEnrollmentCoordinator.promptBiometricEnrollment(
                                activity = activity,
                                expected = expected,
                                proof = result.proof,
                                passwordToEnroll = passwordForEnroll,
                                onSuccess = {
                                    isVaultBiometricEnrolled = true
                                    viewModel.updateBiometricEnabled(true)
                                    passwordForEnroll = ""
                                    passwordVisible = false
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.biometric_unlock_enabled),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                onError = { failure ->
                                    passwordForEnroll = ""
                                    passwordVisible = false
                                    Toast.makeText(
                                        context,
                                        VaultBiometricEnrollmentCoordinator.getErrorMessage(context, failure),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                onCancel = {
                                    passwordForEnroll = ""
                                    passwordVisible = false
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.cancel),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            )
                        }
                        is EnrollmentVerificationResult.Failed -> {
                            enrollPasswordError = VaultBiometricEnrollmentCoordinator.getErrorMessage(context, result.failure)
                        }
                    }
                }
            }
        }

        AlertDialog(
            onDismissRequest = {
                if (!isVerifying) {
                    showPasswordEnrollDialog = false
                    passwordForEnroll = ""
                    passwordVisible = false
                    enrollPasswordError = null
                }
            },
            title = { Text(stringResource(R.string.kdx07_biometric_enroll_title)) },
            text = {
                Column {
                    Text(
                        text = stringResource(R.string.kdx07_biometric_enter_password_to_enable),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    CredentialPasswordTextField(
                        value = passwordForEnroll,
                        onValueChange = {
                            passwordForEnroll = it
                            enrollPasswordError = null
                        },
                        label = { Text(stringResource(R.string.kdx07_database_password_label)) },
                        visible = passwordVisible,
                        onVisibilityChange = { passwordVisible = it },
                        enabled = !isVerifying,
                        isError = enrollPasswordError != null,
                        supportingText = enrollPasswordError?.let { { Text(it) } },
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onDone = { onConfirmAttempt() }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (isVerifying) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.kdx07_biometric_verifying),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmAttempt,
                    enabled = !isVerifying && passwordForEnroll.isNotEmpty()
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        if (!isVerifying) {
                            showPasswordEnrollDialog = false
                            passwordForEnroll = ""
                            passwordVisible = false
                            enrollPasswordError = null
                        }
                    },
                    enabled = !isVerifying
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (showAutoLockDialog) {
        AutoLockSelectionSheet(
            currentMinutes = settings.autoLockMinutes,
            onMinutesSelected = { minutes ->
                viewModel.updateAutoLockMinutes(minutes)
                showAutoLockDialog = false
            },
            onDismiss = { showAutoLockDialog = false }
        )
    }

    if (showWeakBiometricWarning) {
        // The Keystore enrollment requires Class 3 biometrics, so offering the
        // password dialog here would only dead-end (no captured context).
        AlertDialog(
            onDismissRequest = {
                showWeakBiometricWarning = false
            },
            title = { Text(stringResource(R.string.biometric_weak_warning_title)) },
            text = { Text(stringResource(R.string.kdx06b_strong_biometric_required)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showWeakBiometricWarning = false
                    }
                ) {
                    Text(stringResource(R.string.confirm))
                }
            }
        )
    }
}
