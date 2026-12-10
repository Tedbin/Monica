package takagi.ru.monica.keepass

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import takagi.ru.monica.R
import takagi.ru.monica.data.AppSettings
import takagi.ru.monica.data.ThemeMode
import takagi.ru.monica.security.MasterPasswordPolicy
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.ui.components.MasterPasswordTextField
import takagi.ru.monica.ui.theme.MonicaTheme
import takagi.ru.monica.utils.BiometricAuthHelper
import takagi.ru.monica.utils.LocaleHelper
import takagi.ru.monica.utils.SettingsManager
import takagi.ru.monica.utils.StartupLanguageCache
import takagi.ru.monica.keepass.biometric.VaultBiometricCredentialProvider
import takagi.ru.monica.keepass.biometric.VaultUnlockCoordinator

/**
 * Main-process user-presence surface for an IME unlock request.
 *
 * It can only act on a request registered by [ActiveVaultUnlockBrokerService]
 * for the real `:ime` process. Credentials never cross the process boundary:
 * the password or keystore-backed secret stays in the main process and only a
 * one-time grant is delivered over the broker callback.
 */
class ActiveVaultUnlockActivity : FragmentActivity() {

    private var requestId: String = ""
    private var completed: Boolean = false
    private var biometricRecovery: Boolean = false
    private var busy by mutableStateOf(false)
    private var errorMessage by mutableStateOf<String?>(null)

    private lateinit var settingsManager: SettingsManager
    private lateinit var securityManager: SecurityManager
    private lateinit var biometricAuthHelper: BiometricAuthHelper
    private val leaseFallback = Handler(Looper.getMainLooper())

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.setLocale(newBase, StartupLanguageCache.read(newBase)))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        settingsManager = SettingsManager(applicationContext)
        securityManager = SecurityManager(applicationContext)
        biometricAuthHelper = BiometricAuthHelper(this)

        requestId = intent?.getStringExtra(EXTRA_REQUEST_ID).orEmpty()
        val request = ActiveVaultUnlockBroker.peek(requestId)
        if (request == null) {
            completed = true
            finish()
            return
        }

        window?.setBackgroundDrawableResource(android.R.color.transparent)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                cancelAndFinish()
            }
        })

        val databaseName = request.databaseName
        val databaseId = request.databaseId

        setContent {
            val settings by settingsManager.settingsFlow.collectAsState(
                initial = AppSettings(themeMode = ThemeMode.DARK, biometricEnabled = false)
            )
            val systemDarkTheme = isSystemInDarkTheme()
            val darkTheme = when (settings.themeMode) {
                ThemeMode.SYSTEM -> systemDarkTheme
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            var biometricPossible by remember(databaseId) { mutableStateOf(false) }
            LaunchedEffect(databaseId) {
                biometricPossible = withContext(Dispatchers.IO) {
                    databaseId > 0 &&
                        VaultBiometricCredentialProvider.canAuthenticate(this@ActiveVaultUnlockActivity) &&
                        VaultBiometricCredentialProvider.isEnrolled(
                            this@ActiveVaultUnlockActivity,
                            databaseId,
                        )
                }
            }

            MonicaTheme(
                darkTheme = darkTheme,
                colorScheme = settings.colorScheme,
                customPrimaryColor = settings.customPrimaryColor,
                customSecondaryColor = settings.customSecondaryColor,
                customTertiaryColor = settings.customTertiaryColor,
                customNeutralColor = settings.customNeutralColor,
                customNeutralVariantColor = settings.customNeutralVariantColor
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center
                ) {
                    UnlockCard(
                        databaseName = databaseName,
                        busy = busy,
                        errorMessage = errorMessage,
                        showBiometric = biometricPossible,
                        onSubmitPassword = ::submitPassword,
                        onUseBiometric = ::startBiometric,
                        onCancel = ::cancelAndFinish
                    )
                }
            }
        }
    }

    override fun onStop() {
        if (!completed && !isChangingConfigurations) {
            completed = true
            ActiveVaultUnlockBroker.completeDenied(
                requestId,
                ActiveVaultFailure.UnlockCancelled,
            )
            finish()
        }
        super.onStop()
    }

    override fun onDestroy() {
        if (!completed && !isChangingConfigurations) {
            completed = true
            ActiveVaultUnlockBroker.completeDenied(
                requestId,
                ActiveVaultFailure.UnlockCancelled,
            )
        }
        biometricAuthHelper.cancelAuthentication()
        leaseFallback.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun submitPassword(password: String) {
        if (completed || busy) return
        if (MasterPasswordPolicy.isEmpty(password)) {
            errorMessage = getString(R.string.current_password_required)
            return
        }
        openWithCredential { database ->
            ActiveVaultRegisteredCredentials.forPassword(application, database, password)
        }
    }

    private fun startBiometric() {
        if (completed || busy) return
        val request = ActiveVaultUnlockBroker.peek(requestId) ?: return
        val databaseId = request.databaseId
        val databaseName = request.databaseName
        busy = true
        errorMessage = null
        VaultUnlockCoordinator.promptBiometricUnlock(
            activity = this,
            databaseId = databaseId,
            databaseName = databaseName,
            onSuccess = { recoveredPassword ->
                // Keep the same busy surface from the prompt through the open,
                // grant and lease handshake; re-enabling the form between those
                // steps is what made the progress animation stop and restart.
                biometricRecovery = true
                openWithCredential(allowWhileBusy = true) { database ->
                    ActiveVaultRegisteredCredentials.forPassword(application, database, recoveredPassword)
                }
            },
            onError = { error ->
                busy = false
                errorMessage = error
            },
            onCancel = { busy = false },
        )
    }

    private fun openWithCredential(
        allowWhileBusy: Boolean = false,
        credentialProvider: (ActiveVaultRegisteredDatabase) -> ActiveVaultCredentialResult,
    ) {
        if (completed) return
        if (busy && !allowWhileBusy) return
        val request = ActiveVaultUnlockBroker.peek(requestId)
        if (request == null) {
            completed = true
            busy = false
            errorMessage = getString(R.string.ime_unlock_open_app_error)
            finish()
            return
        }
        busy = true
        errorMessage = null
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val database = ActiveVaultRuntime.registeredDatabase(request.databaseId)
                    ?: return@withContext OpenOutcome.Failed(ActiveVaultFailure.SourceUnavailable)
                val credential = when (val result = credentialProvider(database)) {
                    is ActiveVaultCredentialResult.Ready -> result.credential
                    is ActiveVaultCredentialResult.Unavailable ->
                        return@withContext OpenOutcome.Failed(result.failure)
                }
                when (val opened = ActiveVaultRuntime.openRegisteredDatabase(
                    databaseId = database.id,
                    credential = credential,
                )) {
                    is ActiveVaultOpenResult.Opened -> OpenOutcome.Opened
                    is ActiveVaultOpenResult.Failed -> OpenOutcome.Failed(opened.failure)
                }
            }
            when (outcome) {
                OpenOutcome.Opened -> onVaultOpened()
                is OpenOutcome.Failed -> {
                    busy = false
                    if (biometricRecovery && outcome.failure == ActiveVaultFailure.InvalidCredential) {
                        // The enrollment wraps a credential this KDBX rejects;
                        // keep it around only invites repeated failures.
                        VaultBiometricCredentialProvider.revokeEnrollment(application, request.databaseId)
                        biometricRecovery = false
                    }
                    errorMessage = messageFor(outcome.failure)
                }
            }
        }
    }

    private fun onVaultOpened() {
        if (completed) return
        completed = true
        if (!ActiveVaultUnlockBroker.completeGranted(requestId)) {
            busy = false
            errorMessage = getString(R.string.ime_unlock_open_app_error)
            finish()
            return
        }
        // Hand control back to the IME only after it has redeemed the grant for
        // a lease; otherwise backgrounding the last Activity would revoke it.
        ActiveVaultUnlockBroker.awaitLease(requestId) { finishAfterLease() }
        leaseFallback.postDelayed({ finishAfterLease() }, LEASE_WAIT_MILLIS)
    }

    private fun finishAfterLease() {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                finish()
            }
        }
    }

    private fun cancelAndFinish() {
        if (!completed) {
            completed = true
            ActiveVaultUnlockBroker.completeDenied(
                requestId,
                ActiveVaultFailure.UnlockCancelled,
            )
        }
        finish()
    }

    private fun messageFor(failure: ActiveVaultFailure): String = when (failure) {
        ActiveVaultFailure.InvalidCredential -> getString(R.string.ime_unlock_error)
        ActiveVaultFailure.CredentialSourceUnavailable ->
            getString(R.string.biometric_requires_password_reentry)
        else -> getString(R.string.ime_unlock_open_app_error)
    }

    private sealed interface OpenOutcome {
        data object Opened : OpenOutcome
        data class Failed(val failure: ActiveVaultFailure) : OpenOutcome
    }

    companion object {
        const val EXTRA_REQUEST_ID = "takagi.ru.monica.extra.ACTIVE_VAULT_UNLOCK_REQUEST_ID"
        private const val LEASE_WAIT_MILLIS = 3_000L
    }
}

@Composable
internal fun UnlockCard(
    databaseName: String,
    busy: Boolean,
    errorMessage: String?,
    showBiometric: Boolean,
    onSubmitPassword: (String) -> Unit,
    onUseBiometric: () -> Unit,
    onCancel: () -> Unit,
) {
    // Never persist the typed KDBX password into the Activity saved state.
    var password by remember { mutableStateOf("") }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth(0.9f)
            .wrapContentHeight(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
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
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.ime_unlock_title),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.ime_unlock_in_app_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = databaseName,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(TAG_DATABASE),
            )
            Spacer(Modifier.height(20.dp))
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(40.dp)
                        .testTag(TAG_PROGRESS),
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.kdx07_unlocking),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            } else {
                MasterPasswordTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.ime_unlock_password_label)) },
                    placeholder = { Text(stringResource(R.string.enter_master_password)) },
                    visible = passwordVisible,
                    onVisibilityChange = { passwordVisible = it },
                    enabled = true,
                    imeAction = ImeAction.Done,
                    isError = errorMessage != null,
                    supportingText = errorMessage?.let { message ->
                        {
                            Text(
                                text = message,
                                modifier = Modifier.testTag(TAG_ERROR),
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(TAG_PASSWORD),
                )
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = { onSubmitPassword(password) },
                    enabled = password.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(TAG_SUBMIT),
                    shape = RoundedCornerShape(28.dp),
                ) {
                    Text(
                        text = stringResource(R.string.unlock),
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                if (showBiometric) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onUseBiometric,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(TAG_BIOMETRIC),
                        shape = RoundedCornerShape(28.dp),
                    ) {
                        Text(stringResource(R.string.biometric_unlock))
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(TAG_CANCEL),
                    shape = RoundedCornerShape(28.dp),
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        }
    }
}

private const val TAG_PASSWORD = "active_vault_unlock_password"
private const val TAG_SUBMIT = "active_vault_unlock_submit"
private const val TAG_CANCEL = "active_vault_unlock_cancel"
private const val TAG_BIOMETRIC = "active_vault_unlock_biometric"
private const val TAG_DATABASE = "active_vault_unlock_database"
private const val TAG_ERROR = "active_vault_unlock_error"
private const val TAG_PROGRESS = "active_vault_unlock_progress"
