package takagi.ru.monica.autofill_ng

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.autofill.AutofillManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import takagi.ru.monica.R
import takagi.ru.monica.autofill_ng.auth.AutofillDeviceVerification
import takagi.ru.monica.autofill_ng.auth.AutofillGrantContext
import takagi.ru.monica.autofill_ng.auth.AutofillSessionGrants
import takagi.ru.monica.autofill_ng.auth.ActiveVaultRequestVerification
import takagi.ru.monica.autofill_ng.core.AutofillLogger
import takagi.ru.monica.autofill_ng.ui.toSafeComposeText
import takagi.ru.monica.autofill_ng.utils.SmartCopyNotificationHelper
import takagi.ru.monica.data.AppSettings
import takagi.ru.monica.data.ThemeMode
import takagi.ru.monica.keepass.ActiveVaultCredentialResult
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultRegisteredCredentials
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.ActiveVaultStartBridge
import takagi.ru.monica.keepass.ActiveVaultStartDatabase
import takagi.ru.monica.keepass.ActiveVaultVerificationResult
import takagi.ru.monica.keepass.UnlockCard
import takagi.ru.monica.keepass.biometric.VaultBiometricCredentialProvider
import takagi.ru.monica.keepass.biometric.VaultUnlockCoordinator
import takagi.ru.monica.security.DeveloperVerificationPolicy
import takagi.ru.monica.security.MasterPasswordPolicy
import takagi.ru.monica.ui.theme.MonicaTheme
import takagi.ru.monica.utils.ClipboardUtils
import takagi.ru.monica.utils.LocaleHelper
import takagi.ru.monica.utils.SettingsManager
import takagi.ru.monica.utils.StartupLanguageCache
import takagi.ru.monica.security.launchWithSecureStorage

/**
 * Authentication and fill for one selected active-vault candidate.
 *
 * Only a request token and a native identity arrive through the Intent. The
 * credential is read from the live KDBX by the main-process request manager,
 * and only after fresh user presence (or an unexpired keep-unlocked grant).
 */
class AutofillUnlockActivity : AppCompatActivity() {
    private lateinit var settingsManager: SettingsManager
    private var requestToken: String? = null
    private var identity: String? = null
    private var resultPublished = false
    private var action = ActiveVaultPickerAction.Fill
    private var actionAuthenticationVerified = false

    private var busy by mutableStateOf(false)
    private var errorMessage by mutableStateOf<String?>(null)
    private var biometricRecovery by mutableStateOf(false)
    private var showCandidatePicker by mutableStateOf(false)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.setLocale(newBase, StartupLanguageCache.read(newBase)))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        launchWithSecureStorage { onSecureCreate(savedInstanceState) }
    }

    private fun onSecureCreate(savedInstanceState: Bundle?) {
        overridePendingTransition(0, 0)
        window?.setBackgroundDrawableResource(android.R.color.transparent)
        setContentView(R.layout.activity_transparent)

        requestToken = intent.getStringExtra(ActiveVaultAutofillExtras.EXTRA_REQUEST_TOKEN)
        identity = intent.getStringExtra(ActiveVaultAutofillExtras.EXTRA_IDENTITY)
        action = intent.getStringExtra(ActiveVaultAutofillExtras.EXTRA_ACTION)
            ?.let { raw -> runCatching { ActiveVaultPickerAction.valueOf(raw) }.getOrNull() }
            ?: ActiveVaultPickerAction.Fill
        settingsManager = SettingsManager(applicationContext)

        val token = requestToken
        val selected = identity
        if (token.isNullOrBlank()) {
            cancelAndFinish("missing_request")
            return
        }
        if (selected.isNullOrBlank()) {
            if (!ActiveVaultAutofillRequests.manager.isRequestValid(token)) {
                cancelAndFinish("request_invalid")
                return
            }
            startUnlockFlow(token)
            return
        }
        if (!ActiveVaultAutofillRequests.manager.isCandidate(token, selected)) {
            cancelAndFinish("identity_not_in_request")
            return
        }
        lifecycleScope.launch {
            val settings = settingsManager.settingsFlow.first()
            val authenticationRequired = settings.autofillAuthRequired &&
                DeveloperVerificationPolicy.requiresIdentityVerification(settings)
            if (!authenticationRequired) {
                completeAuthentication(authenticationVerified = false)
                return@launch
            }
            if (settings.autofillKeepUnlocked &&
                AutofillSessionGrants.isGranted(grantContext(token))
            ) {
                completeAuthentication(authenticationVerified = false)
                return@launch
            }
            val verification = withContext(Dispatchers.IO) {
                activeVaultVerification(token, selected)
            }
            setContent {
                AutofillDeviceVerification(
                    onSuccess = { _ ->
                        lifecycleScope.launch {
                            completeAuthentication(authenticationVerified = true)
                        }
                    },
                    onCancel = { cancelAuthenticationAndReturn() },
                    activeVaultVerification = verification,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        cancelAndFinish("request_replaced")
    }

    /**
     * Re-proves the live active-vault credential for this exact request.
     *
     * The request already holds a scoped lease on the current session; this
     * check only establishes user presence for that session and never opens or
     * publishes the vault into the main app.
     */
    private fun activeVaultVerification(
        token: String,
        identity: String,
    ): ActiveVaultRequestVerification? {
        val databaseId = ActiveVaultAutofillRequests.manager.candidates(token)
            .firstOrNull { it.identity == identity }
            ?.databaseId
            ?: return null
        val database = ActiveVaultRuntime.registeredDatabase(databaseId) ?: return null
        return ActiveVaultRequestVerification(
            databaseName = database.name,
            requiresKeyFile = database.usesKeyFile,
        ) { password ->
            withContext(Dispatchers.IO) {
                when (
                    val built = ActiveVaultRegisteredCredentials.forRequestVerification(
                        application = application,
                        database = database,
                        password = password,
                    )
                ) {
                    is ActiveVaultCredentialResult.Ready -> when (
                        val verified = ActiveVaultRuntime.verifyRegisteredCredential(
                            databaseId = database.id,
                            credential = built.credential,
                        )
                    ) {
                        is ActiveVaultVerificationResult.Verified -> null
                        is ActiveVaultVerificationResult.Failed -> verified.failure
                    }
                    is ActiveVaultCredentialResult.Unavailable -> built.failure
                }
            }
        }
    }

    private suspend fun completeAuthentication(authenticationVerified: Boolean) {
        val token = requestToken ?: return cancelAndFinish("missing_request")
        val selected = identity ?: return cancelAndFinish("missing_request")
        if (resultPublished || isFinishing || isDestroyed) return

        ActiveVaultAutofillRequests.manager.markAuthenticated(token)?.let { failure ->
            AutofillLogger.w("AUTH", "Active-vault request is no longer valid: ${failure.name}")
            return cancelAndFinish("request_invalid")
        }
        val credential = AutofillSecretResolver.resolveForActiveVault(
            requestToken = token,
            identity = selected,
            logTag = "AUTH",
        ) ?: return cancelAndFinish("credential_unavailable")
        actionAuthenticationVerified = authenticationVerified

        when (action) {
            ActiveVaultPickerAction.ViewDetails -> showCredentialDetail(credential)
            ActiveVaultPickerAction.CopyUsername,
            ActiveVaultPickerAction.CopyPassword,
            ActiveVaultPickerAction.SmartCopyUsernameFirst,
            ActiveVaultPickerAction.SmartCopyPasswordFirst -> {
                performCopyAction(token, selected, credential, authenticationVerified)
            }
            ActiveVaultPickerAction.Fill,
            ActiveVaultPickerAction.FillAndSaveUri -> {
                publishFilledCredential(
                    token = token,
                    selected = selected,
                    credential = credential,
                    authenticationVerified = authenticationVerified,
                    saveBinding = action == ActiveVaultPickerAction.FillAndSaveUri,
                )
            }
        }
    }

    private suspend fun publishFilledCredential(
        token: String,
        selected: String,
        credential: ActiveVaultAutofillCredential,
        authenticationVerified: Boolean,
        saveBinding: Boolean,
    ) {
        if (resultPublished || isFinishing || isDestroyed) return
        val databaseId = ActiveVaultAutofillRequests.manager.candidates(token)
            .firstOrNull { it.identity == selected }
            ?.databaseId
            ?: -1L
        val targets = ActiveVaultAutofillTargets.get(token)
        val dataset = withContext(Dispatchers.Default) {
            ActiveVaultAutofillResultBuilder.buildDataset(
                context = applicationContext,
                credential = credential,
                targets = targets,
                fillEmailWithAccount = AccountFillPolicy.shouldFillEmailWithAccount(applicationContext),
            )
        } ?: return cancelAndFinish("no_resolved_values")

        val scope = ActiveVaultAutofillRequests.manager.requestScope(token)
        // Capture the grant scope before the request (and its origin) is retired.
        val grant = grantContext(token)
        // The lease is still live here: a lock, switch, timeout or source
        // revision change during the read invalidates the late result.
        ActiveVaultAutofillRequests.manager.finishCredentialPublication(token)?.let { failure ->
            AutofillLogger.w("AUTH", "Discarding late active-vault result: ${failure.name}")
            return cancelAndFinish("request_expired")
        }
        if (resultPublished) return
        if (!canPublishResponse()) return cancelAndFinish("authentication_revoked")

        if (authenticationVerified) {
            val settings = settingsManager.settingsFlow.first()
            AutofillSessionGrants.grant(
                grant,
                enabled = settings.autofillKeepUnlocked && settings.autofillAuthRequired,
            )
        }
        resultPublished = true
        setResult(
            Activity.RESULT_OK,
            Intent().apply {
                putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset)
            },
        )
        if (targets.none { target ->
                target.hintName.equals("OTP_CODE", ignoreCase = true) ||
                    target.semanticHint.equals("OTP_CODE", ignoreCase = true)
            }
        ) {
            AutofillOtpActions.launchAfterFill(applicationContext, credential.totpData, credential.title)
        }
        ActiveVaultAutofillTargets.remove(token)
        AutofillLogger.i(
            "AUTH",
            "Returning authenticated active-vault dataset",
            metadata = mapOf(
                "filledTargets" to targets.size,
                "databaseId" to databaseId,
            ),
        )
        if (saveBinding) {
            scheduleBindingWrite(selected, credential, scope)
        }
        finishWithoutAnimation()
    }

    /**
     * The binding write must run after publication: a committed KDBX write
     * rebases the source revision and would invalidate this request's lease.
     */
    private fun scheduleBindingWrite(
        selected: String,
        credential: ActiveVaultAutofillCredential,
        scope: Pair<String, String?>?,
    ) {
        val packageName = scope?.first
        val webDomain = scope?.second
        val appLabel = packageName?.takeIf(String::isNotBlank)?.let { pkg ->
            runCatching {
                val info = packageManager.getApplicationInfo(pkg, 0)
                packageManager.getApplicationLabel(info).toString()
            }.getOrDefault(pkg)
        }
        val context = applicationContext
        ActiveVaultAutofillBindingWriter.launchBindingWrite {
            val result = runCatching {
                ActiveVaultAutofillBindingWriter.saveBinding(
                    identity = selected,
                    credential = credential,
                    webDomain = webDomain,
                    appPackageName = packageName,
                    appDisplayName = appLabel,
                )
            }
            val outcome = result.getOrNull()
            result.exceptionOrNull()?.let { error ->
                AutofillLogger.w(
                    "BIND",
                    "Active-vault binding write failed",
                    metadata = mapOf(
                        "error" to error.javaClass.simpleName,
                        "message" to error.message.orEmpty().take(160),
                    ),
                )
            }
            AutofillLogger.i(
                "BIND",
                "Active-vault binding write finished",
                metadata = mapOf("outcome" to (outcome?.javaClass?.simpleName ?: "none")),
            )
            if (outcome is takagi.ru.monica.keepass.VaultWriteOutcome.Committed) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        R.string.autofill_uri_saved,
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    private suspend fun performCopyAction(
        token: String,
        selected: String,
        credential: ActiveVaultAutofillCredential,
        authenticationVerified: Boolean,
    ) {
        val username = credential.userName
        val password = credential.password
        val usernameLabel = getString(R.string.autofill_username)
        val passwordLabel = getString(R.string.autofill_password)
        val accountUnavailable = getString(R.string.autofill_copy_account_unavailable)
        val passwordUnavailable = getString(R.string.autofill_copy_password_unavailable)

        when (action) {
            ActiveVaultPickerAction.CopyUsername -> {
                if (username.isBlank()) {
                    toast(accountUnavailable)
                } else {
                    ClipboardUtils.copyToClipboard(applicationContext, username, usernameLabel, sensitive = false)
                    toast(getString(R.string.username_copied))
                }
            }
            ActiveVaultPickerAction.CopyPassword -> {
                if (password.isBlank()) {
                    toast(passwordUnavailable)
                } else {
                    ClipboardUtils.copyToClipboard(applicationContext, password, passwordLabel, sensitive = true)
                    toast(getString(R.string.password_copied))
                }
            }
            ActiveVaultPickerAction.SmartCopyUsernameFirst -> {
                if (password.isBlank()) {
                    toast(passwordUnavailable)
                } else if (username.isBlank()) {
                    ClipboardUtils.copyToClipboard(applicationContext, password, passwordLabel, sensitive = true)
                    toast(getString(R.string.password_copied))
                    toast(accountUnavailable)
                } else {
                    SmartCopyNotificationHelper.copyAndQueueNext(
                        context = applicationContext,
                        firstValue = username,
                        firstLabel = usernameLabel,
                        secondValue = password,
                        secondLabel = passwordLabel,
                    )
                    toast(getString(R.string.username_copied))
                }
            }
            ActiveVaultPickerAction.SmartCopyPasswordFirst -> {
                if (username.isBlank()) {
                    ClipboardUtils.copyToClipboard(applicationContext, password, passwordLabel, sensitive = true)
                    toast(getString(R.string.password_copied))
                    toast(accountUnavailable)
                } else if (password.isBlank()) {
                    toast(passwordUnavailable)
                } else {
                    SmartCopyNotificationHelper.copyAndQueueNext(
                        context = applicationContext,
                        firstValue = password,
                        firstLabel = passwordLabel,
                        secondValue = username,
                        secondLabel = usernameLabel,
                    )
                    toast(getString(R.string.password_copied))
                }
            }
            else -> Unit
        }

        if (authenticationVerified) {
            val settings = settingsManager.settingsFlow.first()
            AutofillSessionGrants.grant(
                grantContext(token),
                enabled = settings.autofillKeepUnlocked && settings.autofillAuthRequired,
            )
        }
        resultPublished = true
        ActiveVaultAutofillRequests.manager.discard(token)
        ActiveVaultAutofillTargets.remove(token)
        AutofillLogger.i(
            "AUTH",
            "Active-vault picker action completed without filling",
            metadata = mapOf("action" to action.name, "identity" to selected),
        )
        setResult(Activity.RESULT_CANCELED)
        finishWithoutAnimation()
    }

    private fun toast(message: String) {
        android.widget.Toast.makeText(applicationContext, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun grantContext(token: String): AutofillGrantContext {
        val scope = ActiveVaultAutofillRequests.manager.requestScope(token)
        return AutofillGrantContext(
            packageName = scope?.first.orEmpty(),
            webDomain = scope?.second,
            interactionIdentifier = null,
            fieldSignatureKey = null,
        )
    }

    /**
     * Cancelling user-presence verification keeps the request token alive so the
     * picker can return to its candidate list and let the user choose again.
     * Request-invalidating paths still go through [cancelAndFinish].
     */
    private fun cancelAuthenticationAndReturn() {
        if (resultPublished) return
        resultPublished = true
        AutofillLogger.i("AUTH", "Authentication cancelled; returning to candidate list")
        setResult(Activity.RESULT_CANCELED)
        finishWithoutAnimation()
    }

    private fun canPublishResponse(): Boolean =
        !resultPublished && !isFinishing && !isDestroyed &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
            getSystemService(android.os.PowerManager::class.java)?.isInteractive == true &&
            getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == false

    private fun cancelAndFinish(reason: String) {
        if (resultPublished) return
        resultPublished = true
        AutofillLogger.w("AUTH", "Cancel active-vault autofill: $reason")
        requestToken?.let {
            ActiveVaultAutofillTargets.remove(it)
            ActiveVaultAutofillRequests.manager.discard(it)
        }
        setResult(Activity.RESULT_CANCELED)
        finishWithoutAnimation()
    }

    private fun showCredentialDetail(credential: ActiveVaultAutofillCredential) {
        val token = requestToken ?: return cancelAndFinish("missing_request")
        val selected = identity ?: return cancelAndFinish("missing_request")
        val candidate = ActiveVaultAutofillRequests.manager.candidates(token)
            .firstOrNull { it.identity == selected }
        val scope = ActiveVaultAutofillRequests.manager.requestScope(token)
        val canSaveBinding = scope?.let { (packageName, webDomain) ->
            !webDomain.isNullOrBlank() ||
                (packageName.isNotBlank() &&
                    !AutofillRequestContextPolicy.isKnownBrowserPackage(packageName))
        } ?: false
        setContent {
            val settings by settingsManager.settingsFlow.collectAsState(initial = AppSettings())
            val systemDarkTheme = isSystemInDarkTheme()
            val darkTheme = when (settings.themeMode) {
                ThemeMode.SYSTEM -> systemDarkTheme
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            MonicaTheme(
                darkTheme = darkTheme,
                colorScheme = settings.colorScheme,
                customPrimaryColor = settings.customPrimaryColor,
                customSecondaryColor = settings.customSecondaryColor,
                customTertiaryColor = settings.customTertiaryColor,
                customNeutralColor = settings.customNeutralColor,
                customNeutralVariantColor = settings.customNeutralVariantColor,
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    ActiveVaultCredentialDetail(
                        credential = credential,
                        groupPath = candidate?.groupPath.orEmpty(),
                        onFill = {
                            lifecycleScope.launch {
                                publishFilledCredential(
                                    token = token,
                                    selected = selected,
                                    credential = credential,
                                    authenticationVerified = actionAuthenticationVerified,
                                    saveBinding = false,
                                )
                            }
                        },
                        onFillAndSave = {
                            lifecycleScope.launch {
                                publishFilledCredential(
                                    token = token,
                                    selected = selected,
                                    credential = credential,
                                    authenticationVerified = actionAuthenticationVerified,
                                    saveBinding = true,
                                )
                            }
                        },
                        onCopyUsername = {
                            if (credential.userName.isBlank()) {
                                toast(getString(R.string.autofill_copy_account_unavailable))
                            } else {
                                ClipboardUtils.copyToClipboard(
                                    context = applicationContext,
                                    text = credential.userName,
                                    label = getString(R.string.autofill_username),
                                    sensitive = false,
                                )
                                toast(getString(R.string.username_copied))
                            }
                        },
                        onCopyPassword = {
                            if (credential.password.isBlank()) {
                                toast(getString(R.string.autofill_copy_password_unavailable))
                            } else {
                                ClipboardUtils.copyToClipboard(
                                    context = applicationContext,
                                    text = credential.password,
                                    label = getString(R.string.autofill_password),
                                    sensitive = true,
                                )
                                toast(getString(R.string.password_copied))
                            }
                        },
                        showFillAndSave = canSaveBinding,
                        onClose = { cancelAndFinish("detail_closed") },
                    )
                }
            }
        }
    }

    private fun startUnlockFlow(token: String) {
        lifecycleScope.launch {
            val databases = withContext(Dispatchers.IO) {
                ActiveVaultStartBridge.listRegisteredDatabases(application)
            }
            if (databases.isEmpty()) {
                cancelAndFinish("no_registered_vault")
                return@launch
            }
            val targetDatabase = databases.first()
            val biometricPossible = targetDatabase.databaseId > 0 &&
                VaultBiometricCredentialProvider.canAuthenticate(this@AutofillUnlockActivity) &&
                VaultBiometricCredentialProvider.isEnrolled(this@AutofillUnlockActivity, targetDatabase.databaseId)

            onBackPressedDispatcher.addCallback(this@AutofillUnlockActivity, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (showCandidatePicker) {
                        showCandidatePicker = false
                    } else {
                        cancelAndFinish("unlock_cancelled")
                    }
                }
            })

            setContent {
                val settings by settingsManager.settingsFlow.collectAsState(initial = AppSettings())
                val systemDarkTheme = isSystemInDarkTheme()
                val darkTheme = when (settings.themeMode) {
                    ThemeMode.SYSTEM -> systemDarkTheme
                    ThemeMode.LIGHT -> false
                    ThemeMode.DARK -> true
                }

                LaunchedEffect(biometricPossible) {
                    if (biometricPossible) {
                        startBiometricUnlock(token, targetDatabase)
                    }
                }

                MonicaTheme(
                    darkTheme = darkTheme,
                    colorScheme = settings.colorScheme,
                    customPrimaryColor = settings.customPrimaryColor,
                    customSecondaryColor = settings.customSecondaryColor,
                    customTertiaryColor = settings.customTertiaryColor,
                    customNeutralColor = settings.customNeutralColor,
                    customNeutralVariantColor = settings.customNeutralVariantColor,
                ) {
                    if (showCandidatePicker) {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            ActiveVaultV2Picker(
                                requestToken = token,
                                isAuthenticating = false,
                                onAction = { candidate, selectedAction ->
                                    this@AutofillUnlockActivity.identity = candidate.identity
                                    this@AutofillUnlockActivity.action = selectedAction
                                    lifecycleScope.launch {
                                        completeAuthentication(authenticationVerified = true)
                                    }
                                },
                                onDismiss = { cancelAndFinish("candidate_picker_cancelled") },
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            UnlockCard(
                                databaseName = targetDatabase.name,
                                busy = busy,
                                errorMessage = errorMessage,
                                showBiometric = biometricPossible,
                                onSubmitPassword = { password ->
                                    attemptUnlock(token, targetDatabase, password)
                                },
                                onUseBiometric = {
                                    startBiometricUnlock(token, targetDatabase)
                                },
                                onCancel = { cancelAndFinish("unlock_cancelled") },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun startBiometricUnlock(token: String, database: ActiveVaultStartDatabase) {
        if (resultPublished || busy) return
        busy = true
        errorMessage = null
        VaultUnlockCoordinator.promptBiometricUnlock(
            activity = this,
            databaseId = database.databaseId,
            databaseName = database.name,
            onSuccess = { recoveredPassword ->
                biometricRecovery = true
                attemptUnlock(token, database, recoveredPassword, allowWhileBusy = true)
            },
            onError = { error ->
                busy = false
                errorMessage = error
            },
            onCancel = { busy = false },
        )
    }

    private fun attemptUnlock(
        token: String,
        database: ActiveVaultStartDatabase,
        password: String,
        allowWhileBusy: Boolean = false,
    ) {
        if (resultPublished) return
        if (busy && !allowWhileBusy) return
        if (MasterPasswordPolicy.isEmpty(password)) {
            errorMessage = getString(R.string.current_password_required)
            return
        }
        busy = true
        errorMessage = null
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val credentialResult = ActiveVaultStartBridge.credentialFor(
                    application = application,
                    databaseId = database.databaseId,
                    password = password,
                    keyFile = null,
                )
                val credential = when (credentialResult) {
                    is ActiveVaultCredentialResult.Ready -> credentialResult.credential
                    is ActiveVaultCredentialResult.Unavailable ->
                        return@withContext OpenOutcome.Failed(credentialResult.failure)
                }
                when (val opened = ActiveVaultRuntime.openRegisteredDatabase(
                    databaseId = database.databaseId,
                    credential = credential,
                )) {
                    is ActiveVaultOpenResult.Opened -> OpenOutcome.Opened
                    is ActiveVaultOpenResult.Failed -> OpenOutcome.Failed(opened.failure)
                }
            }
            if (outcome is OpenOutcome.Failed) {
                busy = false
                if (biometricRecovery && outcome.failure == ActiveVaultFailure.InvalidCredential) {
                    VaultBiometricCredentialProvider.revokeEnrollment(application, database.databaseId)
                    biometricRecovery = false
                }
                errorMessage = when (outcome.failure) {
                    ActiveVaultFailure.InvalidCredential -> getString(R.string.ime_unlock_error)
                    ActiveVaultFailure.CredentialSourceUnavailable ->
                        getString(R.string.biometric_requires_password_reentry)
                    else -> getString(R.string.ime_unlock_open_app_error)
                }
                return@launch
            }

            val matchResult = withContext(Dispatchers.IO) {
                ActiveVaultAutofillRequests.manager.matchAfterUnlock(token)
            }
            busy = false
            when (matchResult) {
                is ActiveVaultAutofillStartResult.Started -> {
                    val matched = matchResult.matched
                    val candidates = matchResult.candidates
                    if (matched.size == 1) {
                        this@AutofillUnlockActivity.identity = matched.first().identity
                        completeAuthentication(authenticationVerified = true)
                    } else if (candidates.isNotEmpty()) {
                        showCandidatePicker = true
                    } else {
                        cancelAndFinish("no_candidates_after_unlock")
                    }
                }
                else -> {
                    cancelAndFinish("match_failed_after_unlock")
                }
            }
        }
    }

    private sealed interface OpenOutcome {
        data object Opened : OpenOutcome
        data class Failed(val failure: ActiveVaultFailure) : OpenOutcome
    }

    private fun finishWithoutAnimation() {
        finish()
        overridePendingTransition(0, 0)
    }
}

/**
 * Read-only detail for the selected active-vault entry.
 *
 * The credential was already read from the live KDBX after authentication; it
 * stays in this activity's memory and is never written to SavedState.
 */
@Composable
private fun ActiveVaultCredentialDetail(
    credential: ActiveVaultAutofillCredential,
    groupPath: String,
    onFill: () -> Unit,
    onFillAndSave: () -> Unit,
    onCopyUsername: () -> Unit,
    onCopyPassword: () -> Unit,
    showFillAndSave: Boolean,
    onClose: () -> Unit,
) {
    var revealPassword by remember { mutableStateOf(false) }
    BackHandler(onBack = onClose)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = credential.title.ifBlank { credential.userName }.toSafeComposeText(),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = listOfNotNull(
                    credential.userName.takeIf { it.isNotBlank() },
                    groupPath.takeIf { it.isNotBlank() },
                ).joinToString(" · ").toSafeComposeText()
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.close))
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                DetailField(
                    label = stringResource(R.string.username),
                    value = credential.userName,
                    trailing = {
                        IconButton(onClick = onCopyUsername) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = stringResource(R.string.copy_username))
                        }
                    },
                )
                DetailField(
                    label = stringResource(R.string.password),
                    value = if (revealPassword) credential.password else "•".repeat(
                        credential.password.length.coerceIn(6, 16)
                    ),
                    trailing = {
                        Row {
                            IconButton(onClick = { revealPassword = !revealPassword }) {
                                Icon(
                                    imageVector = if (revealPassword) Icons.Outlined.VisibilityOff
                                    else Icons.Outlined.Visibility,
                                    contentDescription = null,
                                )
                            }
                            IconButton(onClick = onCopyPassword) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = stringResource(R.string.copy_password))
                            }
                        }
                    },
                )
                if (credential.website.isNotBlank()) {
                    DetailField(
                        label = stringResource(R.string.website),
                        value = credential.website,
                    )
                }
            }
        }

        OutlinedButton(
            onClick = onFill,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.size(8.dp))
            Text(stringResource(R.string.autofill))
        }
        if (showFillAndSave) {
            TextButton(
                onClick = onFillAndSave,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Outlined.Link, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.size(8.dp))
                Text(stringResource(R.string.autofill_and_save_uri))
            }
        }
    }
}

@Composable
private fun DetailField(
    label: String,
    value: String,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value.toSafeComposeText(),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing?.invoke()
    }
}
