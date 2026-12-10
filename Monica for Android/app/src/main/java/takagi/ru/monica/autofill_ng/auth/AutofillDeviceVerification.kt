package takagi.ru.monica.autofill_ng.auth

import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.PowerManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import takagi.ru.monica.R
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.ui.components.MasterPasswordTextField
import takagi.ru.monica.ui.components.MonicaPasswordDialogAuthScreen
import takagi.ru.monica.ui.screens.rememberScreenStrings
import takagi.ru.monica.ui.theme.MonicaTheme
import takagi.ru.monica.utils.BiometricAuthHelper
import takagi.ru.monica.utils.SettingsManager

/**
 * Verification bound to the live active-vault session of one autofill request.
 *
 * [verify] re-proves the KDBX composite credential for that exact session and
 * returns null on success. It never opens, replaces or publishes a session.
 */
internal class ActiveVaultRequestVerification(
    val databaseName: String,
    val requiresKeyFile: Boolean,
    val verify: suspend (password: String) -> ActiveVaultFailure?,
)

/** Fresh strong biometric, Monica master-password or active-vault credential verification. */
@Composable
internal fun AutofillDeviceVerification(
    onSuccess: (Long) -> Unit,
    onCancel: () -> Unit,
    activeVaultVerification: ActiveVaultRequestVerification? = null,
) {
    val context = LocalContext.current
    val screenStrings = rememberScreenStrings()
    val activity = remember(context) { context.fragmentActivity() }
    val success = rememberUpdatedState(onSuccess)
    val cancel = rememberUpdatedState(onCancel)
    val finished = remember { AtomicBoolean(false) }
    val keyguard = remember { context.getSystemService(KeyguardManager::class.java) }
    val security = remember { lazy { SecurityManager(context.applicationContext) } }
    val settingsManager = remember { SettingsManager(context.applicationContext) }
    val helper = remember(context) { BiometricAuthHelper(context) }
    val verificationScope = rememberCoroutineScope()
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var showVaultCredential by rememberSaveable { mutableStateOf(false) }

    fun cancelOnce(message: CharSequence? = null) {
        if (!finished.compareAndSet(false, true)) return
        message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
        cancel.value()
    }

    fun canComplete(): Boolean = !finished.get() && activity != null &&
        !activity.isFinishing && !activity.isDestroyed &&
        context.getSystemService(PowerManager::class.java)?.isInteractive == true &&
        keyguard?.isKeyguardLocked == false

    fun verified(generation: Long = takagi.ru.monica.security.SecurityManager.dataReadGeneration.value) {
        if (!canComplete()) {
            cancelOnce()
            return
        }
        if (finished.compareAndSet(false, true)) success.value(generation)
    }

    fun useFallback() {
        if (finished.get()) return
        helper.cancelAuthentication()
        val masterPasswordSet = runCatching { security.value.isMasterPasswordSet() }
            .getOrDefault(false)
        // The biometric route was already declined, so only the password or
        // active-vault credential routes remain.
        when (
            AutofillVerificationRoutePolicy.resolve(
                biometricEnabled = false,
                strongBiometricAvailable = false,
                masterPasswordSet = masterPasswordSet,
                activeVaultCredentialAvailable = activeVaultVerification != null,
            )
        ) {
            AutofillVerificationRoute.MASTER_PASSWORD -> showPassword = true
            AutofillVerificationRoute.ACTIVE_VAULT_CREDENTIAL -> showVaultCredential = true
            else -> {
                // An unconfigured vault must not become a successful password check.
                showVaultCredential = false
                cancelOnce(screenStrings.get(R.string.autofill_device_auth_unavailable))
            }
        }
    }

    BackHandler { cancelOnce() }
    DisposableEffect(helper) {
        onDispose { finished.set(true); helper.cancelAuthentication() }
    }
    LaunchedEffect(helper, activity) {
        if (activity == null) {
            cancelOnce()
            return@LaunchedEffect
        }
        if (showPassword || showVaultCredential) return@LaunchedEffect
        val settings = settingsManager.settingsFlow.first()
        val masterPasswordSet = runCatching { security.value.isMasterPasswordSet() }
            .getOrDefault(false)
        when (
            AutofillVerificationRoutePolicy.resolve(
                biometricEnabled = settings.biometricEnabled,
                strongBiometricAvailable = helper.isStrongBiometricAvailable(),
                masterPasswordSet = masterPasswordSet,
                activeVaultCredentialAvailable = activeVaultVerification != null,
            )
        ) {
            AutofillVerificationRoute.BIOMETRIC -> runCatching {
                helper.authenticate(
                    activity = activity,
                    title = screenStrings.get(R.string.autofill_auth_title),
                    subtitle = null,
                    description = screenStrings.get(R.string.autofill_device_auth_description),
                    negativeButtonText = screenStrings.get(R.string.use_password),
                    onSuccess = {
                        verificationScope.launch {
                            if (!canComplete()) {
                                cancelOnce()
                                return@launch
                            }
                            val manager = runCatching { security.value }.getOrNull()
                            if (manager == null) {
                                cancelOnce()
                                return@launch
                            }
                            val generation =
                                takagi.ru.monica.security.SecurityManager.dataReadGeneration.value
                            val unlocked =
                                takagi.ru.monica.security.BoundedSecureDataRead.read(manager, generation) {
                                    manager.isVaultRuntimeUnlocked() || manager.unlockVaultWithBiometric()
                                } == true
                            if (unlocked) verified()
                            // Preserve the existing password recovery path for older key wrappers.
                            else useFallback()
                        }
                    },
                    onError = { code, _ ->
                        if (code == BiometricPrompt.ERROR_CANCELED) cancelOnce()
                        else useFallback()
                    },
                    onCancel = { cancelOnce() },
                    onNegativeButton = { useFallback() },
                )
            }.onFailure { useFallback() }
            AutofillVerificationRoute.MASTER_PASSWORD -> showPassword = true
            AutofillVerificationRoute.ACTIVE_VAULT_CREDENTIAL -> showVaultCredential = true
            AutofillVerificationRoute.UNAVAILABLE ->
                cancelOnce(context.getString(R.string.autofill_device_auth_unavailable))
        }
    }

    val vaultVerification = activeVaultVerification
    if (showPassword) {
        MonicaPasswordDialogAuthScreen(
            settingsFlow = settingsManager.settingsFlow,
            appName = stringResource(R.string.app_name),
            title = stringResource(R.string.verify_identity),
            subtitle = stringResource(R.string.autofill_auth_subtitle),
            passwordLabel = stringResource(R.string.master_password),
            description = stringResource(R.string.enter_master_password),
            confirmText = stringResource(R.string.confirm),
            cancelText = stringResource(R.string.cancel),
            emptyError = stringResource(R.string.current_password_required),
            unsupportedCharacterError = stringResource(R.string.error_password_contains_unsupported_characters),
            minLengthError = stringResource(R.string.error_password_too_short),
            incorrectError = stringResource(R.string.password_incorrect),
            verifyPassword = { input, _ ->
                canComplete() && runCatching {
                    security.value.isMasterPasswordSet() && security.value.unlockVaultWithPassword(input)
                }.getOrDefault(false)
            },
            onSuccess = { generation -> verified(generation) },
            onCancel = { cancelOnce() },
        )
    } else if (showVaultCredential && vaultVerification != null) {
        ActiveVaultCredentialPrompt(
            verification = vaultVerification,
            onVerified = { verified() },
            onCancel = { cancelOnce() },
        )
    }
}

@Composable
private fun ActiveVaultCredentialPrompt(
    verification: ActiveVaultRequestVerification,
    onVerified: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The KDBX password is never persisted into the Activity saved state.
    var password by remember { mutableStateOf("") }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<ActiveVaultFailure?>(null) }

    BackHandler(enabled = !busy) { onCancel() }

    fun submit() {
        if (busy) return
        busy = true
        failure = null
        val attempt = password
        scope.launch {
            val result = runCatching { verification.verify(attempt) }
                .getOrElse { ActiveVaultFailure.LifecycleUnavailable }
            busy = false
            password = ""
            if (result == null) {
                onVerified()
            } else {
                failure = result
            }
        }
    }

    MonicaTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f)),
            contentAlignment = Alignment.Center,
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .wrapContentHeight()
                    .testTag(TAG_VAULT_ROOT),
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = stringResource(R.string.autofill_vault_verify_title),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = context.getString(
                            R.string.autofill_vault_verify_description,
                            verification.databaseName,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = verification.databaseName,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(TAG_VAULT_DATABASE),
                    )
                    Spacer(Modifier.height(16.dp))
                    MasterPasswordTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(context.getString(R.string.autofill_vault_password_label)) },
                        placeholder = { Text(context.getString(R.string.enter_master_password)) },
                        visible = passwordVisible,
                        onVisibilityChange = { passwordVisible = it },
                        enabled = !busy,
                        isError = failure != null,
                        supportingText = failure?.let { current ->
                            {
                                Text(
                                    text = messageFor(context, current),
                                    modifier = Modifier.testTag(TAG_VAULT_ERROR),
                                )
                            }
                        },
                        imeAction = ImeAction.Done,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(TAG_VAULT_PASSWORD),
                    )
                    if (verification.requiresKeyFile) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = context.getString(R.string.autofill_vault_remembered_key_file),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(TAG_VAULT_KEY_FILE),
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    Button(
                        onClick = { submit() },
                        enabled = !busy && (password.isNotEmpty() || verification.requiresKeyFile),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(TAG_VAULT_SUBMIT),
                        shape = RoundedCornerShape(28.dp),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = LocalContentColor.current,
                            )
                        } else {
                            Text(
                                text = context.getString(R.string.kdx07_unlock),
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = onCancel,
                        enabled = !busy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(TAG_VAULT_CANCEL),
                        shape = RoundedCornerShape(28.dp),
                    ) {
                        Text(context.getString(R.string.cancel))
                    }
                }
            }
        }
    }
}

private fun messageFor(context: Context, failure: ActiveVaultFailure): String = when (failure) {
    ActiveVaultFailure.InvalidCredential ->
        context.getString(R.string.kdx07_error_invalid_credential)
    ActiveVaultFailure.CredentialSourceUnavailable ->
        context.getString(R.string.kdx07_error_key_file_unavailable)
    ActiveVaultFailure.SourceUnavailable ->
        context.getString(R.string.kdx07_error_source_unavailable)
    ActiveVaultFailure.CorruptedSource ->
        context.getString(R.string.kdx07_error_corrupted)
    ActiveVaultFailure.Locked,
    ActiveVaultFailure.Expired ->
        context.getString(R.string.kdx07_error_locked)
    ActiveVaultFailure.LifecycleUnavailable ->
        context.getString(R.string.kdx07_error_lifecycle)
    ActiveVaultFailure.SourceChanged ->
        context.getString(R.string.autofill_vault_error_source_changed)
    ActiveVaultFailure.CrossVaultRejected ->
        context.getString(R.string.autofill_vault_error_cross_vault)
    else -> context.getString(R.string.kdx07_error_generic, failure.name)
}

private const val TAG_VAULT_ROOT = "autofill_vault_verification"
private const val TAG_VAULT_DATABASE = "autofill_vault_database"
private const val TAG_VAULT_PASSWORD = "autofill_vault_password"
private const val TAG_VAULT_KEY_FILE = "autofill_vault_key_file"
private const val TAG_VAULT_SUBMIT = "autofill_vault_submit"
private const val TAG_VAULT_CANCEL = "autofill_vault_cancel"
private const val TAG_VAULT_ERROR = "autofill_vault_error"

private tailrec fun Context.fragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.fragmentActivity()
    else -> null
}
