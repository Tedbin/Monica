package takagi.ru.monica.ime

import takagi.ru.monica.bitwarden.displayLabel
import takagi.ru.monica.bitwarden.BitwardenVaultLabels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import takagi.ru.monica.utils.AppLocaleStringResolver
import takagi.ru.monica.utils.LocaleHelper
import takagi.ru.monica.utils.StartupLanguageCache
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.text.InputType
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import java.security.MessageDigest
import java.util.Locale
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.room.withTransaction
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import takagi.ru.monica.data.AppSettings
import takagi.ru.monica.data.FeatureFlags
import takagi.ru.monica.data.ImeAuthenticatorOwnerRow
import takagi.ru.monica.data.ItemType
import takagi.ru.monica.data.isLocalPasswordOwnership
import takagi.ru.monica.data.isRemoteSource
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.LocalMdbxDatabase
import takagi.ru.monica.data.PasswordDatabase
import takagi.ru.monica.data.ImePasswordRow
import takagi.ru.monica.data.ImeCustomFieldRow
import takagi.ru.monica.data.SecureItem
import takagi.ru.monica.data.model.CardWalletDataCodec
import takagi.ru.monica.data.model.DocumentData
import takagi.ru.monica.data.model.OtpType
import takagi.ru.monica.data.model.TotpData
import takagi.ru.monica.data.bitwarden.BitwardenVault
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultPanel
import takagi.ru.monica.keepass.ActiveVaultPanelEntry
import takagi.ru.monica.keepass.ActiveVaultPanelProjection
import takagi.ru.monica.authenticator.AuthenticatorInventory
import takagi.ru.monica.authenticator.AuthenticatorRecordKind
import takagi.ru.monica.authenticator.AuthenticatorScope
import takagi.ru.monica.authenticator.toAuthenticatorOwner
import takagi.ru.monica.authenticator.toAuthenticatorRecord
import takagi.ru.monica.authenticator.toVirtualAuthenticatorRecord
import takagi.ru.monica.autofill_ng.AutofillPreferences
import takagi.ru.monica.autofill_ng.AutofillSecretResolver
import takagi.ru.monica.autofill_ng.AutofillPickerActivityV2
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.util.TotpDataResolver
import takagi.ru.monica.util.TotpGenerator
import takagi.ru.monica.utils.SettingsManager

open class MonicaInputMethodService : InputMethodService() {

    companion object {
        const val ACTION_IME_BIOMETRIC_RESULT = "takagi.ru.monica.ime.action.BIOMETRIC_RESULT"
        const val EXTRA_IME_BIOMETRIC_SUCCESS = "extra_ime_biometric_success"
        const val EXTRA_IME_BIOMETRIC_ERROR = "extra_ime_biometric_error"

        /**
         * Upper bound for holding a lease while the main-process unlock Activity
         * still owns the editor. The Activity closes as soon as the lease is
         * minted; if the IME never returns to the originating app, the lease is
         * dropped instead of waiting for its own TTL.
         */
        private const val PASSWORD_PANEL_RESTORE_TIMEOUT_MILLIS = 10_000L

        /**
         * `InputMethodService` calls `onFinishInputView` while restarting the
         * same editor (`doStartInput` -> `finishViews`). Waiting for the next
         * start keeps that restart from revoking a freshly restored lease,
         * while a genuine hide still clears it shortly afterwards.
         */
        private const val PASSWORD_LEASE_RELEASE_GRACE_MILLIS = 500L
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lifecycleOwner = ServiceComposeViewLifecycleOwner()
    private val uiState = MutableStateFlow(MonicaImeUiState())
    private val recentClipboard by lazy {
        ImeRecentClipboard(this, serviceScope,
            canPaste = { inputViewVisible && currentInputConnection != null &&
                uiState.value.activePanel == MonicaImePanel.KEYBOARD && !uiState.value.isSearchEditing },
            onSuggestion = { suggestion -> uiState.update { it.copy(recentClipboard = suggestion) } })
    }

    private lateinit var securityManager: SecurityManager
    private lateinit var settingsManager: SettingsManager
    private lateinit var autofillPreferences: AutofillPreferences
    private lateinit var database: PasswordDatabase
    private var composeView: ComposeView? = null
    private var recomposer: Recomposer? = null
    private var refreshJob: Job? = null
    private var customFieldFillJob: Job? = null
    private var refreshRequest: ImeRefreshRequest? = null
    private var databaseObserverJob: Job? = null
    private var leaseStatusJob: Job? = null
    private var vaultSourceCache: ImeVaultSourceCache? = null
    private var vaultGeneration = 0L
    private var totpSourceCache: List<SecureItem>? = null
    private var cardWalletSourceCache: List<SecureItem>? = null
    private var walletFillRepositoryCache: takagi.ru.monica.autofill_ng.WalletAutofillRepository? = null
    private val walletFillRepository: takagi.ru.monica.autofill_ng.WalletAutofillRepository
        get() = walletFillRepositoryCache ?: takagi.ru.monica.autofill_ng.WalletAutofillRepository(
            database, securityManager::decryptDataIfMonicaCiphertext
        ).also { walletFillRepositoryCache = it }
    private val loadedVaultPanels = mutableMapOf<MonicaImePanel, ImeVaultPresentation>()
    private var pendingUnlockPanel: MonicaImePanel? = null
    private var pendingClearedInputText: String? = null
    private var suppressAutoUnlockUntilNextAttempt = false
    private var inputViewVisible = false
    private val pinRandom by lazy { java.security.SecureRandom() }
    private var editorIdentity: Pair<String, Int>? = null
    private var inputGeneration = 0L
    private lateinit var vaultLeaseClient: ImeVaultLeaseClient
    private var leasePanel: MonicaImePanel? = null
    private var leaseDatabaseId: Long? = null
    private var leaseDatabaseName: String = ""
    private var vaultUnlockInProgress = false
    // The unlock Activity is a Monica editor too; it must not look like a user
    // panel switch while the broker handshake is still pending.
    private var unlockSurfaceActive = false
    private var vaultPanelRestorePending = false
    private var vaultPanelRestoreTarget: MonicaImePanel? = null
    private var vaultUnlockOriginPackage: String? = null
    private var vaultPanelRestoreJob: Job? = null
    private var vaultLeaseReleaseJob: Job? = null
    private var serviceDestroyed = false
    private val imeUnlockResultReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_IME_BIOMETRIC_RESULT) {
                handleImeBiometricResult(intent)
            }
        }
    }
    private val imeScreenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                handleScreenOff()
            }
        }
    }

    private fun handleImeBiometricResult(intent: Intent) {
        // An in-process biometric result is not a main-process grant. It must
        // neither authorize a panel nor cancel a pending broker request.
    }

    private val strings by lazy { AppLocaleStringResolver(this) }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.setLocale(newBase, StartupLanguageCache.read(newBase)))
    }

    override fun onCreate() {
        super.onCreate()
        serviceScope.launch {
            uiState.map { it.activePanel to it.isSearchEditing }.distinctUntilChanged().collect {
                if (inputViewVisible) recentClipboard.refresh()
            }
        }
        lifecycleOwner.onCreate()
        settingsManager = SettingsManager(applicationContext)
        autofillPreferences = AutofillPreferences(applicationContext)
        database = PasswordDatabase.getDatabase(applicationContext)
        vaultLeaseClient = ImeVaultLeaseClient(
            applicationContext,
            object : ImeVaultLeaseClient.Listener {
                override fun onUnlocked(snapshot: ImeVaultLeaseSnapshot) =
                    handleLeaseUnlocked(snapshot)

                override fun onFailed(code: Int) = handleLeaseFailed(code)

                override fun onLeaseLost() = handleLeaseLost()
            },
        )
        val receiverFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Context.RECEIVER_NOT_EXPORTED
        } else {
            0
        }
        registerReceiver(
            imeUnlockResultReceiver,
            IntentFilter().apply {
                addAction(ACTION_IME_BIOMETRIC_RESULT)
            },
            receiverFlags
        )
        registerReceiver(
            imeScreenOffReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            receiverFlags
        )
        observeDatabaseSources()
        observeLeaseStatus()

        serviceScope.launch {
            autofillPreferences.imeKeyboardOptions.distinctUntilChanged().collect { options ->
                uiState.update { state -> state.copy(keyboardOptions = options,
                    pinDigits = if (state.keyboardOptions.scramblePin != options.scramblePin)
                        createImePinDigits(options.scramblePin, pinRandom) else state.pinDigits) }
            }
        }

        serviceScope.launch {
            val settings = settingsManager.settingsFlow.first()
            uiState.update { it.copy(autoLockMinutes = settings.autoLockMinutes) }
            refreshVaultEntries()
        }
    }

    override fun onCreateInputView(): View {
        if (composeView == null) {
            recomposer = Recomposer(AndroidUiDispatcher.Main).also { createdRecomposer ->
                serviceScope.launch(AndroidUiDispatcher.Main) {
                    createdRecomposer.runRecomposeAndApplyChanges()
                }
            }
            composeView = ComposeView(this).apply {
                setViewTreeLifecycleOwner(lifecycleOwner)
                setViewTreeViewModelStoreOwner(lifecycleOwner)
                setViewTreeSavedStateRegistryOwner(lifecycleOwner)
                setParentCompositionContext(recomposer)
                setContent {
                    val settings = settingsManager.settingsFlow.collectAsState(
                        initial = AppSettings(language = StartupLanguageCache.read(this@MonicaInputMethodService))
                    ).value
                    val state = uiState.collectAsState().value
                    val language = StartupLanguageCache.languageFlow(this@MonicaInputMethodService)
                        .collectAsState().value

                    val localizedContext = remember(language, LocalConfiguration.current) {
                        LocaleHelper.setLocale(this@MonicaInputMethodService, language)
                    }
                    CompositionLocalProvider(
                        LocalContext provides localizedContext,
                        LocalConfiguration provides localizedContext.resources.configuration,
                        androidx.compose.ui.platform.LocalLayoutDirection provides
                            if (localizedContext.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL)
                                androidx.compose.ui.unit.LayoutDirection.Rtl else androidx.compose.ui.unit.LayoutDirection.Ltr
                    ) {
                        MonicaImeContent(
                            settings = settings,
                            uiState = state,
                            onDatabaseScopeSelected = ::handleDatabaseScopeSelected,
                            onInsertPassword = { entry ->
                                insertCurrentCredential(entry, "password")
                            },
                            onInsertUsername = { entry ->
                                insertCurrentCredential(entry, "username")
                            },
                            onInsertWebsite = { entry ->
                                insertCurrentCredential(entry, "website")
                            },
                            onSmartFillPassword = ::handleSmartFillPassword,
                            onInsertPasswordTotp = ::insertCurrentPasswordTotp,
                            observeCustomFields = ::observeImeCustomFields,
                            onInsertCustomField = ::insertCurrentCustomField,
                            onInsertAuthenticatorCode = ::insertCurrentAuthenticatorCode,
                            onInsertCardWalletValue = { entry, field -> insertCurrentWalletField(entry, field.label) },
                            onSmartFillCardWallet = ::handleSmartFillCardWallet,
                            onPasteClipboard = { token ->
                                recentClipboard.paste(token) { text ->
                                    clearPendingDeleteUndo()
                                    currentInputConnection?.commitText(text, 1) == true
                                }
                            },
                            onDismissClipboard = recentClipboard::dismiss,
                            onKeyPressed = ::handleKeyPress,
                            onBackspace = ::handleBackspace,
                            onDeleteAll = ::handleDeleteAll,
                            onUndoDeleteAll = ::handleUndoDeleteAll,
                            onEnter = ::handleEnter,
                            onSpace = { handleKeyPress(" ") },
                            onShiftToggle = {
                                uiState.update { it.copy(isUppercase = !it.isUppercase) }
                            },
                            onKeyboardModeChange = { mode ->
                                uiState.update { state -> state.copy(keyboardMode = mode,
                                    pinDigits = if (mode == MonicaKeyboardMode.NUMBERS && state.keyboardMode != mode)
                                        createImePinDigits(state.keyboardOptions.scramblePin, pinRandom) else state.pinDigits) }
                            },
                            onOpenUnlockApp = ::openMonicaAppForUnlock,
                            onOpenAutofillSettings = ::openAutofillPickerPage,
                            onSearchEditRequested = ::startImeSearchEditing,
                            onSearchEditFinished = ::finishImeSearchEditing,
                            onSearchCleared = ::clearImeSearchQuery,
                            onSwitchInputMethod = ::switchToNextInputMethod,
                            onPanelSelected = ::handlePanelSelection,
                            onDismiss = { requestHideSelf(0) }
                        )
                    }
                }
            }
        }
        return composeView!!.also { view ->
            // InputMethodService replaces its input frame on configuration changes.
            // Release the cached view from the old frame before the system attaches it.
            (view.parent as? ViewGroup)?.removeView(view)
        }
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.repeatCount == 0) {
            val state = uiState.value
            if (state.canHandleBack()) {
                event.startTracking()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.isTracking && !event.isCanceled) {
            val currentState = uiState.value
            if (currentState.isSearchEditing) {
                finishImeSearchEditing()
                return true
            }
            if (currentState.activePanel != MonicaImePanel.KEYBOARD) {
                handlePanelSelection(MonicaImePanel.KEYBOARD)
                return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        vaultLeaseReleaseJob?.cancel()
        vaultLeaseReleaseJob = null
        inputGeneration++
        customFieldFillJob?.cancel()
        inputViewVisible = true
        window?.window?.let { imeWindow ->
            imeWindow.navigationBarColor = Color.BLACK
            imeWindow.decorView.setBackgroundColor(Color.BLACK)
        }
        val previousState = uiState.value
        val identity = (info?.packageName.orEmpty() to (info?.fieldId ?: 0))
        val newSession = !restarting || identity != editorIdentity
        editorIdentity = identity
        val incomingPackageName = info?.packageName?.takeIf { it.isNotBlank() }
        val effectivePackageName = incomingPackageName ?: previousState.activePackageName
        val packageUnchanged =
            incomingPackageName == null || previousState.activePackageName == incomingPackageName
        // The unlock Activity lives in this package and owns a password editor.
        // Showing the ordinary keyboard for it must not drop the vault request
        // that is waiting on the broker.
        val unlockingVaultPanel = vaultUnlockInProgress && pendingUnlockPanel != null
        val unlockSurface = unlockingVaultPanel && incomingPackageName == packageName
        val returnToOriginWhileUnlocking = !unlockSurface && unlockingVaultPanel &&
            vaultUnlockOriginPackage != null &&
            incomingPackageName == vaultUnlockOriginPackage
        val internalEditor = unlockSurface ||
            (vaultPanelRestorePending && incomingPackageName == packageName)
        val holdVaultPanel = internalEditor || returnToOriginWhileUnlocking
        val restoreVaultPanel = !holdVaultPanel && vaultPanelRestorePending
        val pendingVaultPanel = pendingUnlockPanel ?: vaultPanelRestoreTarget
            ?: MonicaImePanel.PASSWORDS
        val preserveAutofillPanel = !holdVaultPanel && !restoreVaultPanel &&
            previousState.activePanel != MonicaImePanel.KEYBOARD && packageUnchanged
        val shouldRefreshForCurrentView = previousState.isActivePanelAuthorized() ||
            !preserveAutofillPanel ||
            previousState.entries.isNotEmpty() ||
            previousState.authenticatorEntries.isNotEmpty() ||
            previousState.cardWalletEntries.isNotEmpty()
        uiState.update {
            it.copy(
                activePackageName = effectivePackageName,
                keyboardMode = if (newSession) imeModeForInputType(info?.inputType ?: 0) else it.keyboardMode,
                isSensitiveInput = imeInputIsSensitive(info?.inputType ?: 0),
                pinDigits = if (newSession) createImePinDigits(it.keyboardOptions.scramblePin, pinRandom) else it.pinDigits,
                activePanel = when {
                    internalEditor -> MonicaImePanel.KEYBOARD
                    holdVaultPanel || restoreVaultPanel -> pendingVaultPanel
                    preserveAutofillPanel -> previousState.activePanel
                    else -> MonicaImePanel.KEYBOARD
                },
                isAutofillPanelVisible = when {
                    internalEditor -> false
                    holdVaultPanel || restoreVaultPanel -> true
                    else -> preserveAutofillPanel
                },
                isAutofillLoading = when {
                    internalEditor -> false
                    returnToOriginWhileUnlocking -> true
                    restoreVaultPanel -> vaultLeaseClient.hasActiveLease()
                    else -> preserveAutofillPanel &&
                        previousState.activePanel.requiresInitialVaultLoading() &&
                        shouldRefreshForCurrentView
                },
                isSearchEditing = false,
                query = if (preserveAutofillPanel) previousState.query else "",
                passwordSortMode = if (preserveAutofillPanel) {
                    previousState.passwordSortMode
                } else {
                    MonicaImePasswordSortMode.ALPHABETICAL
                },
                selectedDatabaseScope = if (preserveAutofillPanel || holdVaultPanel ||
                    restoreVaultPanel) {
                    previousState.selectedDatabaseScope
                } else {
                    MonicaImeDatabaseScope.All
                },
                errorMessage = null
            )
        }
        recentClipboard.start()
        when {
            unlockSurface -> {
                if (!unlockSurfaceActive) {
                    unlockSurfaceActive = true
                    vaultUnlockOriginPackage = previousState.activePackageName
                        .takeIf { it.isNotBlank() && it != packageName }
                }
            }
            returnToOriginWhileUnlocking -> {
                // The request is still pending; keep its loading panel instead
                // of cancelling it just because the Activity's editor closed.
                unlockSurfaceActive = false
            }
            restoreVaultPanel -> restoreVaultPanelAfterUnlock(incomingPackageName)
            holdVaultPanel -> Unit
            else -> {
                if (!preserveAutofillPanel) releaseVaultLease()
                if (shouldRefreshForCurrentView) {
                    requestRefreshVaultEntries()
                }
            }
        }
    }

    /**
     * Re-enters the PASSWORDS panel once the IME returns to the app that asked
     * for the unlock. A lease that was minted while the unlock Activity held the
     * editor is published here; a failed or cancelled request returns to the
     * "needs unlock" state instead of any cached list.
     */
    private fun restoreVaultPanelAfterUnlock(incomingPackageName: String?) {
        if (!vaultPanelRestorePending) return
        vaultPanelRestorePending = false
        vaultPanelRestoreJob?.cancel()
        vaultPanelRestoreJob = null
        val targetPanel = vaultPanelRestoreTarget
            ?: pendingUnlockPanel
            ?: vaultLeaseClient.currentPanel()?.toImePanel()
            ?: MonicaImePanel.PASSWORDS
        val origin = vaultUnlockOriginPackage
        unlockSurfaceActive = false
        vaultUnlockOriginPackage = null
        vaultPanelRestoreTarget = null
        vaultUnlockInProgress = false
        if (origin == null || incomingPackageName != origin) {
            // Do not carry a lease into an unrelated app.
            releaseVaultLease()
            suppressAutoUnlockUntilNextAttempt = true
            uiState.update {
                it.copy(
                    activePanel = MonicaImePanel.KEYBOARD,
                    isAutofillPanelVisible = false,
                    passwordVaultUnlocked = false,
                    authenticatorVaultUnlocked = false,
                    documentsVaultUnlocked = false,
                    entries = emptyList(),
                    authenticatorEntries = emptyList(),
                    cardWalletEntries = emptyList(),
                    databaseOptions = emptyList(),
                    isAutofillLoading = false,
                    isSearchEditing = false,
                    query = "",
                    errorMessage = null
                )
            }
            return
        }
        pendingUnlockPanel = null
        val leasePanel = vaultLeaseClient.currentPanel()?.toImePanel()
        if (vaultLeaseClient.hasActiveLease() && leasePanel == targetPanel) {
            suppressAutoUnlockUntilNextAttempt = false
            uiState.update {
                it.copy(
                    activePanel = targetPanel,
                    isAutofillPanelVisible = true,
                    passwordVaultUnlocked = targetPanel == MonicaImePanel.PASSWORDS,
                    authenticatorVaultUnlocked = targetPanel == MonicaImePanel.AUTHENTICATORS,
                    documentsVaultUnlocked = targetPanel == MonicaImePanel.DOCUMENTS,
                    isAutofillLoading = true,
                    errorMessage = null
                )
            }
            requestRefreshVaultEntries(force = true)
        } else {
            suppressAutoUnlockUntilNextAttempt = true
            uiState.update {
                it.copy(
                    activePanel = targetPanel,
                    isAutofillPanelVisible = true,
                    passwordVaultUnlocked = false,
                    authenticatorVaultUnlocked = false,
                    documentsVaultUnlocked = false,
                    entries = emptyList(),
                    authenticatorEntries = emptyList(),
                    cardWalletEntries = emptyList(),
                    databaseOptions = emptyList(),
                    isAutofillLoading = false,
                    isSearchEditing = false,
                    query = "",
                    errorMessage = strings.get(takagi.ru.monica.R.string.ime_unlock_required)
                )
            }
        }
    }

    private fun scheduleVaultPanelRestoreTimeout() {
        vaultPanelRestoreJob?.cancel()
        vaultPanelRestoreJob = serviceScope.launch {
            delay(PASSWORD_PANEL_RESTORE_TIMEOUT_MILLIS)
            if (!vaultPanelRestorePending) return@launch
            releaseVaultLease()
            suppressAutoUnlockUntilNextAttempt = true
            uiState.update {
                it.copy(
                    activePanel = MonicaImePanel.KEYBOARD,
                    isAutofillPanelVisible = false,
                    passwordVaultUnlocked = false,
                    authenticatorVaultUnlocked = false,
                    documentsVaultUnlocked = false,
                    entries = emptyList(),
                    authenticatorEntries = emptyList(),
                    cardWalletEntries = emptyList(),
                    databaseOptions = emptyList(),
                    isAutofillLoading = false,
                    isSearchEditing = false,
                    query = "",
                    errorMessage = null
                )
            }
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        inputGeneration++
        customFieldFillJob?.cancel()
        inputViewVisible = false
        recentClipboard.stop()
        refreshJob?.cancel()
        if (!vaultUnlockInProgress && !unlockSurfaceActive &&
            !vaultPanelRestorePending) {
            scheduleVaultLeaseRelease()
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        vaultLeaseReleaseJob?.cancel()
        vaultLeaseReleaseJob = null
        inputViewVisible = true
        recentClipboard.start()
        requestRefreshVaultEntries()
    }

    override fun onWindowHidden() {
        customFieldFillJob?.cancel()
        inputViewVisible = false
        recentClipboard.stop()
        refreshJob?.cancel()
        if (!vaultUnlockInProgress && !unlockSurfaceActive &&
            !vaultPanelRestorePending) {
            scheduleVaultLeaseRelease()
        }
        super.onWindowHidden()
    }

    override fun onDestroy() {
        serviceDestroyed = true
        leaseStatusJob?.cancel()
        recentClipboard.stop()
        databaseObserverJob?.cancel()
        refreshJob?.cancel()
        vaultLeaseClient.release()
        pendingClearedInputText = null
        vaultUnlockInProgress = false
        leasePanel = null
        leaseDatabaseId = null
        leaseDatabaseName = ""
        pendingUnlockPanel = null
        vaultPanelRestoreTarget = null
        invalidateVaultSourceCache()
        unregisterReceiver(imeUnlockResultReceiver)
        unregisterReceiver(imeScreenOffReceiver)
        composeView?.disposeComposition()
        composeView = null
        recomposer?.cancel()
        recomposer = null
        serviceScope.cancel()
        lifecycleOwner.onDestroy()
        super.onDestroy()
    }

    private fun openMonicaAppForUnlock() {
        val targetPanel = pendingUnlockPanel
            ?: uiState.value.activePanel.takeIf { it.isVaultContentPanel() }
            ?: MonicaImePanel.PASSWORDS

        pendingUnlockPanel = targetPanel
        suppressAutoUnlockUntilNextAttempt = false
        // PASSWORDS, AUTHENTICATORS and DOCUMENTS are authorized only by the
        // main-process broker grant; no in-process unlock surface is involved.
        startVaultUnlock(targetPanel)
    }

    /**
     * Starts the formal main-process unlock handshake for one vault panel and
     * one registered KDBX. No Room row, legacy session or local biometric result
     * can authorize it, and a lease is bound to the panel it was issued for.
     */
    private fun startVaultUnlock(
        panel: MonicaImePanel,
        databaseIdOverride: Long? = null,
    ) {
        val activePanel = panel.toActiveVaultPanel() ?: return
        if (vaultUnlockInProgress) return
        // Reuse only the exact same panel lease. Any other panel needs its own
        // user-presence grant.
        if (databaseIdOverride == null &&
            vaultLeaseClient.hasActiveLease() &&
            leasePanel == panel &&
            vaultLeaseClient.currentPanel() == activePanel
        ) {
            requestRefreshVaultEntries()
            return
        }
        vaultLeaseClient.release()
        vaultUnlockInProgress = true
        pendingUnlockPanel = panel
        leasePanel = panel
        leaseDatabaseId = null
        leaseDatabaseName = ""
        uiState.update {
            it.copy(
                activePanel = panel,
                isAutofillPanelVisible = true,
                passwordVaultUnlocked = false,
                authenticatorVaultUnlocked = false,
                documentsVaultUnlocked = false,
                entries = emptyList(),
                authenticatorEntries = emptyList(),
                cardWalletEntries = emptyList(),
                databaseOptions = emptyList(),
                isAutofillLoading = true,
                isSearchEditing = false,
                errorMessage = null
            )
        }
        serviceScope.launch {
            val target = resolveVaultUnlockDatabase(databaseIdOverride)
            if (serviceDestroyed || !vaultUnlockInProgress) return@launch
            if (target == null) {
                vaultUnlockInProgress = false
                suppressAutoUnlockUntilNextAttempt = true
                uiState.update {
                    it.copy(
                        isAutofillLoading = false,
                        errorMessage = strings.get(takagi.ru.monica.R.string.ime_unlock_required)
                    )
                }
                return@launch
            }
            leaseDatabaseId = target.id
            leaseDatabaseName = target.name.ifBlank {
                target.filePath.substringAfterLast('/')
            }
            vaultLeaseClient.requestUnlock(target.id, leaseDatabaseName, activePanel)
        }
    }

    private suspend fun resolveVaultUnlockDatabase(
        databaseIdOverride: Long?,
    ): LocalKeePassDatabase? = withContext(Dispatchers.IO) {
        val databases = database.localKeePassDatabaseDao()
            .getAllDatabasesSync()
            .filterNot { it.isRemoteSource() }
        val requestedId = databaseIdOverride
            ?: (uiState.value.selectedDatabaseScope as? MonicaImeDatabaseScope.KeePass)?.databaseId
        requestedId?.let { id -> databases.firstOrNull { it.id == id } }
            ?: takagi.ru.monica.data.BusinessStorageTargetResolver
                .resolvePrimaryDatabase(databases)
            ?: databases.sortedWith(
                compareByDescending<LocalKeePassDatabase> { it.isDefault }
                    .thenBy { it.sortOrder }
                    .thenBy { it.name.lowercase() }
            ).firstOrNull()
    }

    private fun handleLeaseUnlocked(snapshot: ImeVaultLeaseSnapshot) {
        if (serviceDestroyed) {
            vaultLeaseClient.release()
            return
        }
        val targetPanel = snapshot.panel.toImePanel()
        vaultUnlockInProgress = false
        leasePanel = targetPanel
        leaseDatabaseId = snapshot.databaseId
        leaseDatabaseName = snapshot.databaseName
        val current = uiState.value
        val panelVisible = !unlockSurfaceActive &&
            current.activePanel == targetPanel &&
            current.isAutofillPanelVisible
        if (!panelVisible) {
            if (unlockSurfaceActive) {
                // The lease is valid; hand the panel back once the unlock
                // surface releases its editor. Keep the loading indicator
                // composed so the spinner behind the unlock card does not
                // stop and restart when the card is dismissed.
                vaultPanelRestorePending = true
                vaultPanelRestoreTarget = targetPanel
                scheduleVaultPanelRestoreTimeout()
                uiState.update {
                    it.copy(
                        passwordVaultUnlocked = targetPanel == MonicaImePanel.PASSWORDS,
                        authenticatorVaultUnlocked =
                            targetPanel == MonicaImePanel.AUTHENTICATORS,
                        documentsVaultUnlocked = targetPanel == MonicaImePanel.DOCUMENTS,
                        isAutofillLoading = true,
                        errorMessage = null
                    )
                }
                return
            }
            releaseVaultLease()
            return
        }
        pendingUnlockPanel = null
        suppressAutoUnlockUntilNextAttempt = false
        uiState.update {
            it.copy(
                activePanel = targetPanel,
                isAutofillPanelVisible = true,
                passwordVaultUnlocked = targetPanel == MonicaImePanel.PASSWORDS,
                authenticatorVaultUnlocked =
                    targetPanel == MonicaImePanel.AUTHENTICATORS,
                documentsVaultUnlocked = targetPanel == MonicaImePanel.DOCUMENTS,
                isAutofillLoading = true,
                errorMessage = null
            )
        }
        // Restart the list refresh even if an earlier request is still active;
        // that request started before the lease existed and would publish the
        // locked/empty state. The loading indicator stays up until this refresh
        // publishes the unlocked entries.
        refreshJob?.cancel()
        refreshRequest = null
        requestRefreshVaultEntries()
    }

    private fun handleLeaseFailed(code: Int) {
        if (serviceDestroyed) return
        val panel = leasePanel
        Log.d("MonicaIME", "Vault unlock failed: panel=$panel code=$code")
        vaultUnlockInProgress = false
        leasePanel = null
        leaseDatabaseId = null
        leaseDatabaseName = ""
        suppressAutoUnlockUntilNextAttempt = true
        val visible = uiState.value.activePanel.isVaultContentPanel() &&
            uiState.value.isAutofillPanelVisible
        uiState.update {
            it.copy(
                passwordVaultUnlocked = false,
                authenticatorVaultUnlocked = false,
                documentsVaultUnlocked = false,
                entries = emptyList(),
                authenticatorEntries = emptyList(),
                cardWalletEntries = emptyList(),
                databaseOptions = emptyList(),
                isAutofillLoading = false,
                errorMessage = if (visible) {
                    strings.get(takagi.ru.monica.R.string.ime_unlock_required)
                } else {
                    it.errorMessage
                }
            )
        }
        if (unlockSurfaceActive) {
            vaultPanelRestorePending = true
            vaultPanelRestoreTarget = panel
            scheduleVaultPanelRestoreTimeout()
        }
    }

    private fun handleLeaseLost() {
        if (serviceDestroyed) return
        val restoreTarget = leasePanel ?: pendingUnlockPanel
        vaultUnlockInProgress = false
        leasePanel = null
        leaseDatabaseId = null
        leaseDatabaseName = ""
        suppressAutoUnlockUntilNextAttempt = true
        refreshJob?.cancel()
        customFieldFillJob?.cancel()
        // The undo cache can hold text from the target field, including a
        // password. A lost lease must drop it together with the vault rows.
        clearPendingDeleteUndo()
        val visible = uiState.value.activePanel.isVaultContentPanel() &&
            uiState.value.isAutofillPanelVisible
        uiState.update {
            it.copy(
                passwordVaultUnlocked = false,
                authenticatorVaultUnlocked = false,
                documentsVaultUnlocked = false,
                entries = emptyList(),
                authenticatorEntries = emptyList(),
                cardWalletEntries = emptyList(),
                databaseOptions = emptyList(),
                isAutofillLoading = false,
                isSearchEditing = false,
                query = "",
                errorMessage = if (visible) {
                    strings.get(takagi.ru.monica.R.string.ime_unlock_required)
                } else {
                    null
                }
            )
        }
        if (unlockSurfaceActive || vaultPanelRestorePending) {
            vaultPanelRestorePending = true
            vaultPanelRestoreTarget = restoreTarget
            scheduleVaultPanelRestoreTimeout()
        }
    }

    private fun handleScreenOff() {
        suppressAutoUnlockUntilNextAttempt = true
        releaseVaultLease()
        clearPendingDeleteUndo()
        uiState.update {
            if (!it.activePanel.isVaultContentPanel()) {
                it
            } else {
                it.copy(
                    activePanel = MonicaImePanel.KEYBOARD,
                    isAutofillPanelVisible = false,
                    passwordVaultUnlocked = false,
                    authenticatorVaultUnlocked = false,
                    documentsVaultUnlocked = false,
                    entries = emptyList(),
                    authenticatorEntries = emptyList(),
                    cardWalletEntries = emptyList(),
                    databaseOptions = emptyList(),
                    isAutofillLoading = false,
                    isSearchEditing = false,
                    query = "",
                    errorMessage = null
                )
            }
        }
    }

    private fun scheduleVaultLeaseRelease() {
        vaultLeaseReleaseJob?.cancel()
        vaultLeaseReleaseJob = serviceScope.launch {
            delay(PASSWORD_LEASE_RELEASE_GRACE_MILLIS)
            if (inputViewVisible || vaultUnlockInProgress || unlockSurfaceActive ||
                vaultPanelRestorePending) {
                return@launch
            }
            releaseVaultLease(completed = true)
        }
    }

    private fun releaseVaultLease(completed: Boolean = false) {
        vaultLeaseReleaseJob?.cancel()
        vaultLeaseReleaseJob = null
        val current = uiState.value
        val hadAuthorization = vaultUnlockInProgress ||
            vaultLeaseClient.hasActiveLease() ||
            current.passwordVaultUnlocked ||
            current.authenticatorVaultUnlocked ||
            current.documentsVaultUnlocked
        vaultUnlockInProgress = false
        unlockSurfaceActive = false
        vaultPanelRestorePending = false
        vaultPanelRestoreJob?.cancel()
        vaultPanelRestoreJob = null
        vaultUnlockOriginPackage = null
        vaultPanelRestoreTarget = null
        if (pendingUnlockPanel?.isVaultContentPanel() == true) {
            pendingUnlockPanel = null
        }
        leasePanel = null
        leaseDatabaseId = null
        leaseDatabaseName = ""
        // A user-visible panel end is a normal request completion. Aborted
        // handshakes, target switches and panel switches use cancel.
        if (completed) vaultLeaseClient.complete() else vaultLeaseClient.release()
        if (!hadAuthorization) return
        uiState.update {
            val vaultPanel = it.activePanel.isVaultContentPanel()
            it.copy(
                passwordVaultUnlocked = false,
                authenticatorVaultUnlocked = false,
                documentsVaultUnlocked = false,
                entries = emptyList(),
                authenticatorEntries = emptyList(),
                cardWalletEntries = emptyList(),
                databaseOptions = if (vaultPanel) emptyList() else it.databaseOptions,
                isAutofillLoading = if (vaultPanel) false else it.isAutofillLoading,
                isSearchEditing = if (vaultPanel) false else it.isSearchEditing,
                query = if (vaultPanel) "" else it.query
            )
        }
    }

    private fun openAutofillPickerPage() {        clearPendingDeleteUndo()
        val activePackageName = uiState.value.activePackageName.takeIf { it.isNotBlank() }
        uiState.update { it.copy(isSearchEditing = false) }
        runCatching {
            val pickerArgs = AutofillPickerActivityV2.Args(
                applicationId = activePackageName,
                isSaveMode = false,
                rememberLastFilled = false
            )
            startActivity(
                AutofillPickerActivityV2.getIntent(this, pickerArgs).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    )
                    putExtra(AutofillPickerActivityV2.EXTRA_MANUAL_MODE, true)
                    putExtra(AutofillPickerActivityV2.EXTRA_IME_MODE, true)
                }
            )
        }.onSuccess {
            requestHideSelf(0)
        }.onFailure { error ->
            uiState.update {
                it.copy(
                    errorMessage = error.message
                        ?: strings.get(takagi.ru.monica.R.string.ime_unlock_open_app_error)
                )
            }
        }
    }

    private fun requestRefreshVaultEntries(
        force: Boolean = false,
        debounceMillis: Long = 0L
    ) {
        if (force) invalidateVaultSourceCache()
        val currentState = uiState.value
        val request = ImeRefreshRequest(currentState.activePanel, currentState.vaultPresentation(), vaultGeneration)
        if (!force && refreshJob?.isActive == true && refreshRequest == request) return
        refreshJob?.cancel()
        refreshRequest = request
        if (
            currentState.isActivePanelAuthorized() &&
            currentState.activePanel.requiresInitialVaultLoading() &&
            currentState.isAutofillPanelVisible
        ) {
            uiState.update { it.copy(isAutofillLoading = true) }
        }
        refreshJob = serviceScope.launch {
            try {
                if (debounceMillis > 0L) {
                    delay(debounceMillis)
                }
                refreshVaultEntries()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("MonicaIME", "Failed to refresh IME autofill entries", e)
                uiState.update {
                    it.copy(
                        isAutofillLoading = false,
                        errorMessage = e.message
                    )
                }
            }
        }
    }

    private fun observeDatabaseSources() {
        databaseObserverJob?.cancel()
        databaseObserverJob = serviceScope.launch {
            combine(
                combine(
                    database.localKeePassDatabaseDao().getAllDatabases()
                    .map { databases ->
                        databases.map { database ->
                            Triple(database.id, database.name, database.filePath)
                        }
                    }
                    .distinctUntilChanged(),
                    combine(database.bitwardenVaultDao().getAllVaultsFlow(),
                        BitwardenVaultLabels.observe(this@MonicaInputMethodService)) { vaults, remarks ->
                        vaults.map { vault ->
                            Triple(vault.id, vault.email, vault.displayLabel(remarks))
                        }
                    }
                    .distinctUntilChanged(),
                    database.localMdbxDatabaseDao().getAvailableDatabases()
                        .map { databases -> databases.map { Triple(it.id, it.name, it.engineType) } }
                        .distinctUntilChanged()
                ) { keepassSignatures, bitwardenSignatures, mdbxSignatures ->
                    Triple(keepassSignatures, bitwardenSignatures, mdbxSignatures)
                },
                database.passwordEntryDao().observeActivePasswordRevision(),
                database.secureItemDao().observeActiveItemRevision(),
                database.customFieldDao().observeImeFieldEntryIds()
            ) { sourceSignatures, passwordRevision, secureItemRevision, fieldEntryIds ->
                Triple(sourceSignatures, passwordRevision to fieldEntryIds, secureItemRevision)
            }.collect {
                val currentState = uiState.value
                if (currentState.activePanel != MonicaImePanel.PASSWORDS) {
                    invalidateVaultSourceCache()
                }
                if (
                    inputViewVisible &&
                    currentState.activePanel != MonicaImePanel.KEYBOARD &&
                    currentState.isAutofillPanelVisible
                ) {
                    requestRefreshVaultEntries()
                }
            }
        }
    }

    /**
     * The main process is the only authority. Polling its lease status notices
     * a task-removal lock, screen lock or process restart while the IME is idle;
     * list content itself is never re-read from Room.
     */
    private fun observeLeaseStatus() {
        leaseStatusJob?.cancel()
        leaseStatusJob = serviceScope.launch {
            while (true) {
                delay(1_000)
                if (!vaultLeaseClient.hasActiveLease()) {
                    // A locally expired lease must fail closed instead of
                    // leaving the last metadata snapshot on screen.
                    vaultLeaseClient.expireIfNeeded()
                    continue
                }
                vaultLeaseClient.remainingLeaseMillis()
            }
        }
    }

    private fun handleDatabaseScopeSelected(scope: MonicaImeDatabaseScope) {
        val state = uiState.value
        val panel = state.activePanel
        if (panel.isVaultContentPanel() && state.isActivePanelAuthorized()) {
            when (scope) {
                MonicaImeDatabaseScope.All -> {
                    uiState.update { it.copy(selectedDatabaseScope = scope) }
                    requestRefreshVaultEntries()
                }
                is MonicaImeDatabaseScope.KeePass -> {
                    val snapshot = vaultLeaseClient.currentSnapshot()
                    uiState.update { it.copy(selectedDatabaseScope = scope) }
                    if (snapshot != null &&
                        snapshot.databaseId == scope.databaseId &&
                        snapshot.panel.toImePanel() == panel
                    ) {
                        requestRefreshVaultEntries()
                    } else {
                        // A different KDBX needs its own user-presence grant.
                        startVaultUnlock(panel, scope.databaseId)
                    }
                }
                is MonicaImeDatabaseScope.Mdbx,
                is MonicaImeDatabaseScope.Bitwarden,
                MonicaImeDatabaseScope.Local -> Unit
            }
            return
        }
        uiState.update { it.copy(selectedDatabaseScope = scope) }
        requestRefreshVaultEntries()
    }

    /**
     * Every vault panel needs its own broker grant. Switching panels drops the
     * previous lease first, so PASSWORDS can never authorize AUTHENTICATORS or
     * DOCUMENTS (or the reverse).
     */
    private fun handleVaultPanelSelection(panel: MonicaImePanel) {
        customFieldFillJob?.cancel()
        clearPendingDeleteUndo()
        val activePanel = panel.toActiveVaultPanel() ?: return
        val state = uiState.value
        suppressAutoUnlockUntilNextAttempt = false
        if (state.activePanel == panel && state.isActivePanelAuthorized() &&
            leasePanel == panel &&
            vaultLeaseClient.hasActiveLease() &&
            vaultLeaseClient.currentPanel() == activePanel
        ) {
            uiState.update {
                it.copy(
                    activePanel = panel,
                    isAutofillPanelVisible = true,
                    isAutofillLoading = false,
                    errorMessage = null
                )
            }
            requestRefreshVaultEntries()
            return
        }
        // Drop any authorization from another panel or database before asking
        // for a fresh one.
        vaultLeaseClient.release()
        leasePanel = panel
        leaseDatabaseId = null
        leaseDatabaseName = ""
        pendingUnlockPanel = panel
        uiState.update {
            it.copy(
                activePanel = panel,
                isAutofillPanelVisible = true,
                passwordVaultUnlocked = false,
                authenticatorVaultUnlocked = false,
                documentsVaultUnlocked = false,
                entries = emptyList(),
                authenticatorEntries = emptyList(),
                cardWalletEntries = emptyList(),
                databaseOptions = emptyList(),
                isAutofillLoading = false,
                isSearchEditing = false,
                query = "",
                passwordSortMode = MonicaImePasswordSortMode.ALPHABETICAL,
                selectedDatabaseScope = MonicaImeDatabaseScope.All,
                errorMessage = null
            )
        }
        startVaultUnlock(panel)
    }

    private fun handlePanelSelection(panel: MonicaImePanel) {
        customFieldFillJob?.cancel()
        clearPendingDeleteUndo()
        when (panel) {
            MonicaImePanel.PASSWORDS,
            MonicaImePanel.AUTHENTICATORS,
            MonicaImePanel.DOCUMENTS -> handleVaultPanelSelection(panel)
            MonicaImePanel.KEYBOARD -> {
                releaseVaultLease(completed = true)
                suppressAutoUnlockUntilNextAttempt = false
                uiState.update {
                    it.copy(
                        activePanel = MonicaImePanel.KEYBOARD,
                        isAutofillPanelVisible = false,
                        isAutofillLoading = false,
                        isSearchEditing = false,
                        query = "",
                        passwordSortMode = MonicaImePasswordSortMode.ALPHABETICAL,
                        selectedDatabaseScope = MonicaImeDatabaseScope.All,
                        errorMessage = null
                    )
                }
            }
            MonicaImePanel.GENERATOR -> {
                releaseVaultLease(completed = true)
                suppressAutoUnlockUntilNextAttempt = false
                uiState.update {
                    it.copy(
                        activePanel = MonicaImePanel.GENERATOR,
                        isAutofillPanelVisible = true,
                        isAutofillLoading = false,
                        isSearchEditing = false,
                        query = "",
                        passwordSortMode = MonicaImePasswordSortMode.ALPHABETICAL,
                        selectedDatabaseScope = MonicaImeDatabaseScope.All,
                        errorMessage = null
                    )
                }
            }
        }
    }

    private suspend fun refreshVaultEntries(force: Boolean = false) {
        when (val startup = takagi.ru.monica.security.SecureStorageStartup.prepareForEntry(applicationContext)) {
            is takagi.ru.monica.security.SecureStartupResult.Ready -> securityManager = startup.manager
            is takagi.ru.monica.security.SecureStartupResult.Blocked -> {
                invalidateVaultSourceCache()
                uiState.update { it.copy(unlocked = false, entries = emptyList(),
                    authenticatorEntries = emptyList(), cardWalletEntries = emptyList(),
                    databaseOptions = emptyList(), isAutofillLoading = false,
                    errorMessage = strings.get(takagi.ru.monica.R.string.secure_startup_description)) }
                return
            }
        }
        val settings = settingsManager.settingsFlow.first()
        when (uiState.value.activePanel) {
            MonicaImePanel.PASSWORDS -> refreshPasswordVaultEntries(settings)
            MonicaImePanel.AUTHENTICATORS,
            MonicaImePanel.DOCUMENTS -> refreshLeasedVaultPanelEntries(settings)
            MonicaImePanel.KEYBOARD,
            MonicaImePanel.GENERATOR -> uiState.update {
                it.copy(
                    autoLockMinutes = settings.autoLockMinutes,
                    isAutofillLoading = false,
                    errorMessage = null
                )
            }
        }
    }

    /**
     * AUTHENTICATORS and DOCUMENTS are projected from the in-memory lease
     * snapshot only. Room rows, embedded Room wallet items and the legacy
     * session never contribute rows or values to this path.
     */
    private suspend fun refreshLeasedVaultPanelEntries(settings: AppSettings) {
        val currentState = uiState.value
        val panel = currentState.activePanel
        if (!panel.isVaultContentPanel() || panel == MonicaImePanel.PASSWORDS ||
            !currentState.isAutofillPanelVisible
        ) {
            uiState.update {
                it.copy(autoLockMinutes = settings.autoLockMinutes, isAutofillLoading = false)
            }
            return
        }
        val generation = vaultGeneration
        val databases = withContext(Dispatchers.IO) {
            database.localKeePassDatabaseDao()
                .getAllDatabasesSync()
                .filterNot { it.isRemoteSource() }
        }
        val snapshot = vaultLeaseClient.currentSnapshot()
        if (snapshot == null || snapshot.panel.toImePanel() != panel) {
            uiState.update {
                if (it.activePanel != panel) {
                    it
                } else {
                    it.copy(
                        passwordVaultUnlocked = false,
                        authenticatorVaultUnlocked = false,
                        documentsVaultUnlocked = false,
                        entries = emptyList(),
                        authenticatorEntries = emptyList(),
                        cardWalletEntries = emptyList(),
                        databaseOptions = emptyList(),
                        isAutofillLoading = false,
                        errorMessage = strings.get(takagi.ru.monica.R.string.ime_unlock_required)
                    )
                }
            }
            return
        }
        val options = buildLeaseDatabaseOptions(
            databases = databases,
            unlockedDatabaseId = snapshot.databaseId,
            unlockedDatabaseName = snapshot.databaseName,
        )
        val selectedScope = currentState.selectedDatabaseScope.takeIf { scope ->
            options.any { it.scope == scope }
        } ?: MonicaImeDatabaseScope.All
        val needle = currentState.query.trim()
        val rows = snapshot.panelEntries.asSequence()
            .filter { row ->
                selectedScope == MonicaImeDatabaseScope.All ||
                    (selectedScope is MonicaImeDatabaseScope.KeePass &&
                        selectedScope.databaseId == snapshot.databaseId) &&
                    row.isLeaseRow()
            }
            .filter { row -> needle.isEmpty() || row.matchesImeQuery(needle) }
            .toList()
        val latest = uiState.value
        if (generation != vaultGeneration ||
            latest.activePanel != panel ||
            !latest.isAutofillPanelVisible
        ) {
            return
        }
        val sourceLabel = "${strings.get(takagi.ru.monica.R.string.filter_keepass)} · " +
            snapshot.databaseName
        val authenticatorEntries = if (panel == MonicaImePanel.AUTHENTICATORS) {
            rows.map { it.toImeAuthenticatorEntry(snapshot.databaseId, sourceLabel) }
        } else {
            emptyList()
        }
        val cardWalletEntries = if (panel == MonicaImePanel.DOCUMENTS) {
            rows.map { it.toImeCardWalletEntry(snapshot.databaseId, sourceLabel) }
        } else {
            emptyList()
        }
        uiState.update {
            it.copy(
                activePanel = panel,
                passwordVaultUnlocked = false,
                authenticatorVaultUnlocked = panel == MonicaImePanel.AUTHENTICATORS,
                documentsVaultUnlocked = panel == MonicaImePanel.DOCUMENTS,
                authenticatorEntries = authenticatorEntries,
                cardWalletEntries = cardWalletEntries,
                databaseOptions = options,
                selectedDatabaseScope = selectedScope,
                autoLockMinutes = settings.autoLockMinutes,
                isAutofillLoading = false,
                errorMessage = null
            )
        }
    }

    private fun ActiveVaultPanelEntry.isLeaseRow(): Boolean = panelId.isNotBlank()

    private fun ActiveVaultPanelEntry.matchesImeQuery(needle: String): Boolean =
        buildString {
            append(title)
            append('\n')
            append(subtitle)
            append('\n')
            append(typeLabel)
            append('\n')
            append(groupPath)
            fieldLabels.forEach { label ->
                append('\n')
                append(label)
            }
        }.contains(needle, ignoreCase = true)

    private fun ActiveVaultPanelEntry.toImeAuthenticatorEntry(
        databaseId: Long,
        sourceLabel: String,
    ): MonicaImeAuthenticatorEntry = MonicaImeAuthenticatorEntry(
        id = imeLeaseEntryId(panelId),
        title = title,
        issuer = "",
        accountName = subtitle,
        code = "",
        remainingSeconds = 0,
        isFavorite = isFavorite,
        sourceLabel = sourceLabel,
        keepassDatabaseId = databaseId.takeIf { it > 0L },
        panelId = panelId,
        secretsOnDemand = true,
        otpAvailable = otpAvailable,
        otpPeriodSeconds = otpPeriodSeconds,
    )

    private fun ActiveVaultPanelEntry.toImeCardWalletEntry(
        databaseId: Long,
        sourceLabel: String,
    ): MonicaImeCardWalletEntry {
        val labels = fieldLabels.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        return MonicaImeCardWalletEntry(
            id = imeLeaseEntryId(panelId),
            title = title,
            subtitle = subtitle,
            typeLabel = typeLabel,
            isFavorite = isFavorite,
            sourceLabel = sourceLabel,
            fields = labels.map { label -> MonicaImeCardWalletField(label, "") },
            keepassDatabaseId = databaseId.takeIf { it > 0L },
            supportsQuickFill = labels.isNotEmpty(),
            panelId = panelId,
            secretsOnDemand = true,
        )
    }

    /**
     * PASSWORDS is projected from the in-memory lease snapshot only. No Room
     * password row, custom field or legacy session participates in this path.
     */
    private suspend fun refreshPasswordVaultEntries(settings: AppSettings) {
        val currentState = uiState.value
        if (currentState.activePanel != MonicaImePanel.PASSWORDS ||
            !currentState.isAutofillPanelVisible
        ) {
            uiState.update {
                it.copy(autoLockMinutes = settings.autoLockMinutes, isAutofillLoading = false)
            }
            return
        }
        val generation = vaultGeneration
        val databases = withContext(Dispatchers.IO) {
            database.localKeePassDatabaseDao()
                .getAllDatabasesSync()
                .filterNot { it.isRemoteSource() }
        }
        val snapshot = vaultLeaseClient.currentSnapshot()
        if (snapshot == null) {
            uiState.update {
                if (it.activePanel != MonicaImePanel.PASSWORDS) {
                    it
                } else {
                    it.copy(
                        passwordVaultUnlocked = false,
                        entries = emptyList(),
                        databaseOptions = emptyList(),
                        isAutofillLoading = false,
                        errorMessage = strings.get(takagi.ru.monica.R.string.ime_unlock_required)
                    )
                }
            }
            return
        }
        if (generation != vaultGeneration) return
        val options = buildLeaseDatabaseOptions(
            databases = databases,
            unlockedDatabaseId = snapshot.databaseId,
            unlockedDatabaseName = snapshot.databaseName,
        )
        val selectedScope = currentState.selectedDatabaseScope.takeIf { scope ->
            options.any { it.scope == scope }
        } ?: MonicaImeDatabaseScope.All
        val entries = ImePasswordIndex(
            snapshot.entries.map { entry ->
                entry.toImePasswordEntry(snapshot.databaseName)
            }
        ).query(
            rawQuery = currentState.query.trim(),
            scope = selectedScope,
            sortMode = currentState.passwordSortMode,
            activePackageName = currentState.activePackageName,
        )
        val latest = uiState.value
        if (generation != vaultGeneration ||
            latest.activePanel != MonicaImePanel.PASSWORDS ||
            !latest.isAutofillPanelVisible
        ) {
            return
        }
        uiState.update {
            it.copy(
                passwordVaultUnlocked = true,
                entries = entries,
                databaseOptions = options,
                selectedDatabaseScope = selectedScope,
                autoLockMinutes = settings.autoLockMinutes,
                isAutofillLoading = false,
                errorMessage = null
            )
        }
    }

    private fun buildLeaseDatabaseOptions(
        databases: List<LocalKeePassDatabase>,
        unlockedDatabaseId: Long,
        unlockedDatabaseName: String,
    ): List<MonicaImeDatabaseOption> = buildList {
        add(
            MonicaImeDatabaseOption(
                scope = MonicaImeDatabaseScope.All,
                label = strings.get(takagi.ru.monica.R.string.password_picker_all_databases)
            )
        )
        val name = databases.firstOrNull { it.id == unlockedDatabaseId }
            ?.name
            ?.takeIf { it.isNotBlank() }
            ?: unlockedDatabaseName
        add(
            MonicaImeDatabaseOption(
                scope = MonicaImeDatabaseScope.KeePass(unlockedDatabaseId),
                label = "${strings.get(takagi.ru.monica.R.string.filter_keepass)} · $name"
            )
        )
    }

    private fun ActiveVaultEntry.toImePasswordEntry(databaseName: String): MonicaImePasswordEntry =
        MonicaImePasswordEntry(
            id = imeLeaseEntryId(uuid),
            title = title,
            username = userName,
            website = url,
            packageName = "",
            password = "",
            isFavorite = false,
            sourceLabel = "${strings.get(takagi.ru.monica.R.string.filter_keepass)} · $databaseName",
            keepassDatabaseId = databaseId.takeIf { it > 0L },
            hasTotp = ActiveVaultPanelProjection.hasOtp(this),
            hasCustomFields = true,
            entryUuid = uuid,
            secretsOnDemand = true,
        )

    private suspend fun loadImeVaultSources(
        localLabel: String,
        keepassLabel: String,
        mdbxLabel: String,
        bitwardenLabel: String,
        allDatabasesLabel: String
    ): ImeVaultSourceCache {
            val keepassDatabases = database.localKeePassDatabaseDao().getAllDatabasesSync()
            val mdbxDatabases = database.localMdbxDatabaseDao().getAvailableDatabasesSnapshot()
            val bitwardenVaults = database.bitwardenVaultDao().getAllVaults()
            val vaultRemarks = BitwardenVaultLabels.observe(this).first()
            val keepassLookup = keepassDatabases.associateBy { it.id }
            val mdbxLookup = mdbxDatabases.associateBy { it.id }
            val bitwardenLookup = bitwardenVaults.associate { it.id to it.displayLabel(vaultRemarks) }
            val databaseOptions = buildDatabaseOptions(
                vaultRemarks = vaultRemarks,
                localLabel = localLabel,
                keepassLabel = keepassLabel,
                mdbxLabel = mdbxLabel,
                bitwardenLabel = bitwardenLabel,
                allDatabasesLabel = allDatabasesLabel,
                keepassDatabases = keepassDatabases,
                mdbxDatabases = mdbxDatabases,
                bitwardenVaults = bitwardenVaults
            )
            val passwordEntries = database.passwordEntryDao()
                .getImePasswordRows()
            val authenticatorOwners = database.passwordEntryDao()
                .getImeAuthenticatorOwnerRows()
            val loadContext = currentCoroutineContext()
            val passwordResults = passwordEntries
                .mapIndexedNotNull { index, entry ->
                    if (index % 64 == 0) loadContext.ensureActive()
                    entry.toImeEntryOrNull(
                        keepassLookup = keepassLookup,
                        mdbxLookup = mdbxLookup,
                        bitwardenLookup = bitwardenLookup,
                        localLabel = localLabel,
                        keepassLabel = keepassLabel,
                        mdbxLabel = mdbxLabel,
                        bitwardenLabel = bitwardenLabel
                    )
                }
        return ImeVaultSourceCache(
            passwordEntries = passwordEntries,
            authenticatorOwners = authenticatorOwners,
            passwordResults = passwordResults,
            passwordIndex = ImePasswordIndex(passwordResults.map(ImeRefreshResult::value)),
            keepassLookup = keepassLookup,
            mdbxLookup = mdbxLookup,
            bitwardenLookup = bitwardenLookup,
            databaseOptions = databaseOptions,
        )
    }


    private fun matchesScope(
        keepassDatabaseId: Long?,
        bitwardenVaultId: Long?,
        mdbxDatabaseId: Long?,
        scope: MonicaImeDatabaseScope
    ): Boolean = when (scope) {
        MonicaImeDatabaseScope.All -> true
        MonicaImeDatabaseScope.Local -> FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE && isLocalPasswordOwnership(
            keepassDatabaseId, bitwardenVaultId, mdbxDatabaseId
        )
        is MonicaImeDatabaseScope.KeePass -> keepassDatabaseId == scope.databaseId
        is MonicaImeDatabaseScope.Mdbx -> FeatureFlags.ENABLE_MDBX && mdbxDatabaseId == scope.databaseId
        is MonicaImeDatabaseScope.Bitwarden -> FeatureFlags.ENABLE_BITWARDEN && bitwardenVaultId == scope.vaultId
    }

    private fun updateUnlockState(settings: AppSettings): Boolean {
        if (!::securityManager.isInitialized) return false
        // IME panels are authorized only by the active main-process lease.
        val unlocked = try {
            securityManager.canAccessVaultNowStrict(this, settings.autoLockMinutes)
        } catch (_: takagi.ru.monica.security.SecureStorageUnavailableException) {
            // Another process changed the credential store. Existing callers follow the
            // locked UI/reauthentication path; a failed read never means an unconfigured vault.
            false
        }
        if (unlocked) {
            uiState.update { it.copy(unlocked = true, errorMessage = null) }
        } else {
            invalidateVaultSourceCache()
            uiState.update {
                val panelStillVisible = it.activePanel != MonicaImePanel.KEYBOARD && it.isAutofillPanelVisible
                it.copy(
                    unlocked = false,
                    entries = emptyList(),
                    authenticatorEntries = emptyList(),
                    cardWalletEntries = emptyList(),
                    databaseOptions = emptyList(),
                    isAutofillLoading = false,
                    isSearchEditing = false,
                    passwordSortMode = MonicaImePasswordSortMode.ALPHABETICAL,
                    selectedDatabaseScope = MonicaImeDatabaseScope.All,
                    errorMessage = if (panelStillVisible) {
                        strings.get(takagi.ru.monica.R.string.ime_unlock_required)
                    } else {
                        null
                    }
                )
            }
        }
        return unlocked
    }

    private fun entryMatchesScope(entry: MonicaImePasswordEntry, scope: MonicaImeDatabaseScope): Boolean =
        matchesScope(entry.keepassDatabaseId, entry.bitwardenVaultId, entry.mdbxDatabaseId, scope)

    private fun entryMatchesScope(entry: MonicaImeAuthenticatorEntry, scope: MonicaImeDatabaseScope): Boolean =
        matchesScope(entry.keepassDatabaseId, entry.bitwardenVaultId, entry.mdbxDatabaseId, scope)

    private fun entryMatchesScope(entry: MonicaImeCardWalletEntry, scope: MonicaImeDatabaseScope): Boolean =
        matchesScope(entry.keepassDatabaseId, entry.bitwardenVaultId, entry.mdbxDatabaseId, scope)

    private fun queryMatches(entry: MonicaImeAuthenticatorEntry, query: ImeSearchQuery): Boolean =
        query.matches(entry.title, entry.issuer, entry.accountName)

    private fun queryMatches(entry: MonicaImeCardWalletEntry, query: ImeSearchQuery): Boolean =
        query.matches(entry.title, entry.subtitle, entry.typeLabel,
            *entry.fields.flatMap { listOf(it.label, it.value) }.toTypedArray())

    private fun buildAuthenticatorEntries(
        secureItems: List<SecureItem>,
        passwordEntries: List<ImePasswordRow>,
        authenticatorOwners: List<ImeAuthenticatorOwnerRow>,
        keepassLookup: Map<Long, LocalKeePassDatabase>,
        mdbxLookup: Map<Long, LocalMdbxDatabase>,
        bitwardenLookup: Map<Long, String>,
        localLabel: String,
        keepassLabel: String,
        mdbxLabel: String,
        bitwardenLabel: String,
        query: String,
        selectedScope: MonicaImeDatabaseScope
    ): List<MonicaImeAuthenticatorEntry> {
        val search = ImeSearchQuery(query)
        val passwordById = passwordEntries.associateBy { it.id }
        val secureItemById = secureItems.associateBy { it.id }
        val visible = AuthenticatorInventory.build(
            records = buildList {
                secureItems.forEach { item ->
                    val hasNativeIdentity =
                        item.keepassDatabaseId != null && !item.keepassEntryUuid.isNullOrBlank()
                    val data = if (hasNativeIdentity) {
                        null
                    } else {
                        TotpDataResolver.parseStoredItemData(
                            itemData = item.itemData,
                            fallbackIssuer = item.title,
                            fallbackAccountName = "",
                            decryptIfNeeded = securityManager::decryptDataIfMonicaCiphertext
                        )
                    }
                    add(item.toAuthenticatorRecord(data))
                }
                passwordEntries.forEach { add(it.toVirtualAuthenticatorRecord()) }
            },
            owners = authenticatorOwners.map(ImeAuthenticatorOwnerRow::toAuthenticatorOwner),
        ).visible(AuthenticatorScope.All)

        val storedEntries = visible.asSequence()
            .filter { it.record.kind != AuthenticatorRecordKind.VIRTUAL_LOGIN }
            .mapNotNull { secureItemById[it.record.id] }
            .mapNotNull { item ->
                item.toImeAuthenticatorEntryOrNull(
                    keepassLookup = keepassLookup,
                    mdbxLookup = mdbxLookup,
                    bitwardenLookup = bitwardenLookup,
                    localLabel = localLabel,
                    keepassLabel = keepassLabel,
                    mdbxLabel = mdbxLabel,
                    bitwardenLabel = bitwardenLabel
                )
            }
            .toList()

        val virtualEntries = visible.asSequence()
            .filter { it.record.kind == AuthenticatorRecordKind.VIRTUAL_LOGIN }
            .mapNotNull { authenticator ->
                val passwordId = authenticator.record.boundPasswordId ?: -authenticator.record.id
                passwordById[passwordId]
            }
            .mapNotNull { password ->
                password.toVirtualImeAuthenticatorEntryOrNull(
                    keepassLookup = keepassLookup,
                    mdbxLookup = mdbxLookup,
                    bitwardenLookup = bitwardenLookup,
                    localLabel = localLabel,
                    keepassLabel = keepassLabel,
                    mdbxLabel = mdbxLabel,
                    bitwardenLabel = bitwardenLabel
                )
            }
            .toList()

        val candidateEntries = MonicaImeAuthenticatorMerger.mergeCandidateEntries(
            virtualEntries = virtualEntries,
            storedEntries = storedEntries,
            passwordById = passwordById
        )

        val entries = candidateEntries
            .filter { entryMatchesScope(it, selectedScope) }
            .filter { queryMatches(it, search) }
        val sortKeys = entries.map { it.id }.zip(normalizedImeSortKeys(entries.map(::imeAuthenticatorAlphabeticalLabel))
            .map { it.lowercase(Locale.ROOT) }).toMap()
        return entries.map { it.copy(alphabeticalLetter = imeIndexLetter(sortKeys.getValue(it.id))) }.sortedWith(
                compareByDescending<MonicaImeAuthenticatorEntry> { it.isFavorite }
                    .thenBy {
                        sortKeys[it.id]
                    }
            )
    }

    private fun buildCardWalletEntries(
        secureItems: List<SecureItem>,
        keepassLookup: Map<Long, LocalKeePassDatabase>,
        mdbxLookup: Map<Long, LocalMdbxDatabase>,
        bitwardenLookup: Map<Long, String>,
        localLabel: String,
        keepassLabel: String,
        mdbxLabel: String,
        bitwardenLabel: String,
        query: String,
        selectedScope: MonicaImeDatabaseScope
    ): List<MonicaImeCardWalletEntry> {
        val search = ImeSearchQuery(query)
        val entries = secureItems
            .mapNotNull { item ->
                item.toImeCardWalletEntryOrNull(
                    keepassLookup = keepassLookup,
                    mdbxLookup = mdbxLookup,
                    bitwardenLookup = bitwardenLookup,
                    localLabel = localLabel,
                    keepassLabel = keepassLabel,
                    mdbxLabel = mdbxLabel,
                    bitwardenLabel = bitwardenLabel
                )
            }
            .filter { entryMatchesScope(it, selectedScope) }
            .filter { queryMatches(it, search) }
            .map { it.copy(fields = it.fields.map { field -> field.copy(value = "") },
                supportsQuickFill = it.supportsQuickFill && it.id > 0) }
        val sortKeys = entries.map { it.id }.zip(normalizedImeSortKeys(entries.map(::imeCardWalletAlphabeticalLabel))
            .map { it.lowercase(Locale.ROOT) }).toMap()
        return entries.map { it.copy(alphabeticalLetter = imeIndexLetter(sortKeys.getValue(it.id))) }.sortedWith(
                compareByDescending<MonicaImeCardWalletEntry> { it.isFavorite }
                    .thenBy { it.typeLabel }
                    .thenBy {
                        sortKeys[it.id]
                    }
            )
    }

    private fun SecureItem.toImeAuthenticatorEntryOrNull(
        keepassLookup: Map<Long, LocalKeePassDatabase>,
        mdbxLookup: Map<Long, LocalMdbxDatabase>,
        bitwardenLookup: Map<Long, String>,
        localLabel: String,
        keepassLabel: String,
        mdbxLabel: String,
        bitwardenLabel: String
    ): MonicaImeAuthenticatorEntry? {
        if (itemType != ItemType.TOTP) return null
        val parsed = TotpDataResolver.parseStoredItemData(
            itemData = itemData,
            fallbackIssuer = title,
            fallbackAccountName = "",
            decryptIfNeeded = securityManager::decryptDataIfMonicaCiphertext
        ) ?: return null
        val resolved = parsed.resolveReadableTotpData() ?: return null
        val code = TotpGenerator.generateOtp(resolved)
        if (code.isBlank()) return null
        val secretFingerprint = runCatching {
            MessageDigest.getInstance("SHA-256")
                .digest(resolved.secret.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }.getOrNull()
        return MonicaImeAuthenticatorEntry(
            id = id,
            title = title.ifBlank {
                resolved.issuer.ifBlank {
                    resolved.accountName.ifBlank { strings.get(takagi.ru.monica.R.string.authenticator) }
                }
            },
            issuer = resolved.issuer,
            accountName = resolved.accountName,
            code = code,
            remainingSeconds = if (resolved.otpType == OtpType.HOTP) {
                0
            } else {
                TotpGenerator.getRemainingSeconds(resolved.period)
            },
            isFavorite = isFavorite,
            sourceLabel = resolveSourceLabel(
                item = this,
                keepassLookup = keepassLookup,
                mdbxLookup = mdbxLookup,
                bitwardenLookup = bitwardenLookup,
                localLabel = localLabel,
                keepassLabel = keepassLabel,
                mdbxLabel = mdbxLabel,
                bitwardenLabel = bitwardenLabel
            ),
            keepassDatabaseId = keepassDatabaseId,
            mdbxDatabaseId = mdbxDatabaseId,
            bitwardenVaultId = bitwardenVaultId,
            boundPasswordId = parsed.boundPasswordId,
            secretFingerprint = secretFingerprint,
            keepassEntryUuid = keepassEntryUuid
        )
    }

    private fun decryptStoredSensitiveValue(value: String): String {
        return runCatching {
            securityManager.decryptDataIfMonicaCiphertext(value)
        }.getOrDefault(value)
    }

    private fun observeImeCustomFields(
        entry: MonicaImePasswordEntry,
    ): Flow<List<ImeCustomFieldRow>> {
        if (entry.entryUuid.isBlank()) {
            // Rows without a lease identity are not part of the active vault.
            return flow { emit(emptyList()) }
        }
        return flow {
            emit(vaultLeaseClient.customFieldRows(entry.entryUuid))
        }.flowOn(Dispatchers.IO)
    }

    private fun insertCurrentCustomField(entry: MonicaImePasswordEntry, fieldId: Long) {
        if (entry.entryUuid.isBlank()) {
            // No Room fallback: an unleased row is not authorized content.
            uiState.update {
                it.copy(errorMessage = strings.get(takagi.ru.monica.R.string.ime_unlock_required))
            }
            return
        }
        insertLeaseCustomField(entry, fieldId)
    }

    private fun insertLeaseCustomField(entry: MonicaImePasswordEntry, fieldId: Long) {
        val target = inputGeneration
        val connection = currentInputConnection ?: return
        if (!uiState.value.passwordVaultUnlocked || !vaultLeaseClient.isCurrentEntry(entry.entryUuid)) {
            uiState.update {
                it.copy(errorMessage = strings.get(takagi.ru.monica.R.string.ime_unlock_required))
            }
            return
        }
        customFieldFillJob?.cancel()
        customFieldFillJob = serviceScope.launch {
            val value = runCatching {
                vaultLeaseClient.customFieldValue(entry.entryUuid, fieldId)
            }.getOrNull()
            currentCoroutineContext().ensureActive()
            if (!ImeVaultFillPolicy.allowsCommit(
                    ImeFillAttempt(
                        expectedPanel = MonicaImePanel.PASSWORDS,
                        activePanel = uiState.value.activePanel,
                        panelAuthorized = uiState.value.passwordVaultUnlocked,
                        inputViewVisible = inputViewVisible,
                        targetUnchanged = target == inputGeneration,
                        connectionUnchanged = currentInputConnection === connection,
                        requestStillCurrent = vaultLeaseClient.isCurrentEntry(entry.entryUuid),
                        searchEditing = uiState.value.isSearchEditing,
                    )
                )
            ) {
                return@launch
            }
            if (!value.isNullOrEmpty()) {
                clearPendingDeleteUndo()
                if (connection.commitText(value, 1)) return@launch
            }
            uiState.update {
                it.copy(
                    errorMessage = strings.get(
                        takagi.ru.monica.R.string.ime_custom_field_unavailable
                    )
                )
            }
        }
    }

    /**
     * Explicit fill only: the current OTP is generated in the main process,
     * returned once and never cached by the IME.
     */
    private fun insertCurrentAuthenticatorCode(entry: MonicaImeAuthenticatorEntry) {
        val target = inputGeneration
        val connection = currentInputConnection ?: return
        if (entry.panelId.isBlank()) {
            // Legacy in-process OTP rows are not lease-authorized.
            uiState.update {
                it.copy(errorMessage = strings.get(takagi.ru.monica.R.string.ime_otp_unavailable))
            }
            return
        }
        customFieldFillJob?.cancel()
        customFieldFillJob = serviceScope.launch {
            val otp = runCatching { vaultLeaseClient.fetchOtp(entry.panelId) }.getOrNull()
            currentCoroutineContext().ensureActive()
            if (!ImeVaultFillPolicy.allowsCommit(
                    ImeFillAttempt(
                        expectedPanel = MonicaImePanel.AUTHENTICATORS,
                        activePanel = uiState.value.activePanel,
                        panelAuthorized = uiState.value.authenticatorVaultUnlocked,
                        inputViewVisible = inputViewVisible,
                        targetUnchanged = target == inputGeneration,
                        connectionUnchanged = currentInputConnection === connection,
                        requestStillCurrent = vaultLeaseClient.isCurrentPanelEntry(entry.panelId),
                        searchEditing = uiState.value.isSearchEditing,
                    )
                )
            ) {
                return@launch
            }
            if (otp != null && otp.code.isNotBlank()) {
                clearPendingDeleteUndo()
                connection.commitText(otp.code, 1)
            } else {
                uiState.update {
                    it.copy(errorMessage = strings.get(takagi.ru.monica.R.string.ime_otp_unavailable))
                }
            }
        }
    }

    private fun insertCurrentPasswordTotp(entry: MonicaImePasswordEntry) {
        val target = inputGeneration
        val connection = currentInputConnection ?: return
        if (entry.entryUuid.isBlank()) {
            uiState.update {
                it.copy(errorMessage = strings.get(takagi.ru.monica.R.string.ime_unlock_required))
            }
            return
        }
        if (!uiState.value.passwordVaultUnlocked || !vaultLeaseClient.isCurrentEntry(entry.entryUuid)) {
            uiState.update {
                it.copy(errorMessage = strings.get(takagi.ru.monica.R.string.ime_unlock_required))
            }
            return
        }
        customFieldFillJob?.cancel()
        customFieldFillJob = serviceScope.launch {
            val detail = runCatching { vaultLeaseClient.detail(entry.entryUuid) }.getOrNull()
            val otp = detail?.let { ActiveVaultPanelProjection.otpForEntry(it) }
            currentCoroutineContext().ensureActive()
            if (!ImeVaultFillPolicy.allowsCommit(
                    ImeFillAttempt(
                        expectedPanel = MonicaImePanel.PASSWORDS,
                        activePanel = uiState.value.activePanel,
                        panelAuthorized = uiState.value.passwordVaultUnlocked,
                        inputViewVisible = inputViewVisible,
                        targetUnchanged = target == inputGeneration,
                        connectionUnchanged = currentInputConnection === connection,
                        requestStillCurrent = vaultLeaseClient.isCurrentEntry(entry.entryUuid),
                        searchEditing = uiState.value.isSearchEditing,
                    )
                )
            ) {
                return@launch
            }
            if (otp != null && otp.code.isNotBlank()) {
                clearPendingDeleteUndo()
                connection.commitText(otp.code, 1)
            } else {
                uiState.update {
                    it.copy(errorMessage = strings.get(takagi.ru.monica.R.string.ime_otp_unavailable))
                }
            }
        }
    }

    private fun ImePasswordRow.toVirtualImeAuthenticatorEntryOrNull(
        keepassLookup: Map<Long, LocalKeePassDatabase>,
        mdbxLookup: Map<Long, LocalMdbxDatabase>,
        bitwardenLookup: Map<Long, String>,
        localLabel: String,
        keepassLabel: String,
        mdbxLabel: String,
        bitwardenLabel: String
    ): MonicaImeAuthenticatorEntry? {
        if (authenticatorKey.isBlank()) return null
        val resolvedUsername = resolveFillableField(username).orEmpty()
        val parsed = TotpDataResolver.fromAuthenticatorKey(
            rawKey = decryptStoredSensitiveValue(authenticatorKey),
            fallbackIssuer = title,
            fallbackAccountName = resolvedUsername
        ) ?: return null
        val resolved = parsed.resolveReadableTotpData() ?: return null
        val code = TotpGenerator.generateOtp(resolved)
        if (code.isBlank()) return null
        val secretFingerprint = runCatching {
            MessageDigest.getInstance("SHA-256")
                .digest(resolved.secret.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }.getOrNull()
        return MonicaImeAuthenticatorEntry(
            id = -id,
            title = title.ifBlank {
                resolved.issuer.ifBlank {
                    resolved.accountName.ifBlank { strings.get(takagi.ru.monica.R.string.authenticator) }
                }
            },
            issuer = resolved.issuer,
            accountName = resolved.accountName,
            code = code,
            remainingSeconds = if (resolved.otpType == OtpType.HOTP) {
                0
            } else {
                TotpGenerator.getRemainingSeconds(resolved.period)
            },
            isFavorite = isFavorite,
            sourceLabel = resolveSourceLabel(
                entry = this,
                keepassLookup = keepassLookup,
                mdbxLookup = mdbxLookup,
                bitwardenLookup = bitwardenLookup,
                localLabel = localLabel,
                keepassLabel = keepassLabel,
                mdbxLabel = mdbxLabel,
                bitwardenLabel = bitwardenLabel
            ),
            keepassDatabaseId = keepassDatabaseId,
            mdbxDatabaseId = mdbxDatabaseId,
            bitwardenVaultId = bitwardenVaultId,
            boundPasswordId = id,
            secretFingerprint = secretFingerprint,
            keepassEntryUuid = keepassEntryUuid
        )
    }

    private fun TotpData.resolveReadableTotpData(): TotpData? {
        val normalized = TotpDataResolver.normalizeTotpData(this)
        val readableSecret = resolveSecretValue(normalized.secret) ?: return null
        val readablePin = resolveSecretValue(normalized.pin) ?: normalized.pin
        return normalized.copy(secret = readableSecret, pin = readablePin)
    }

    private fun SecureItem.toImeCardWalletEntryOrNull(
        keepassLookup: Map<Long, LocalKeePassDatabase>,
        mdbxLookup: Map<Long, LocalMdbxDatabase>,
        bitwardenLookup: Map<Long, String>,
        localLabel: String,
        keepassLabel: String,
        mdbxLabel: String,
        bitwardenLabel: String
    ): MonicaImeCardWalletEntry? {
        return when (itemType) {
            ItemType.BANK_CARD -> toImeBankCardEntryOrNull(
                keepassLookup = keepassLookup,
                mdbxLookup = mdbxLookup,
                bitwardenLookup = bitwardenLookup,
                localLabel = localLabel,
                keepassLabel = keepassLabel,
                mdbxLabel = mdbxLabel,
                bitwardenLabel = bitwardenLabel
            )
            ItemType.DOCUMENT -> toImeDocumentEntryOrNull(
                keepassLookup = keepassLookup,
                mdbxLookup = mdbxLookup,
                bitwardenLookup = bitwardenLookup,
                localLabel = localLabel,
                keepassLabel = keepassLabel,
                mdbxLabel = mdbxLabel,
                bitwardenLabel = bitwardenLabel
            )
            ItemType.BILLING_ADDRESS -> toImeBillingAddressEntryOrNull(
                keepassLookup, mdbxLookup, bitwardenLookup, localLabel, keepassLabel, mdbxLabel, bitwardenLabel
            )
            else -> null
        }
    }

    private fun SecureItem.toImeBillingAddressEntryOrNull(
        keepassLookup: Map<Long, LocalKeePassDatabase>, mdbxLookup: Map<Long, LocalMdbxDatabase>,
        bitwardenLookup: Map<Long, String>, localLabel: String, keepassLabel: String,
        mdbxLabel: String, bitwardenLabel: String
    ): MonicaImeCardWalletEntry? {
        val data = takagi.ru.monica.autofill_ng.parseBillingAddressCandidate(
            this, securityManager::decryptDataIfMonicaCiphertext)?.second ?: return null
        val fields = listOfNotNull(
            fieldOrNull(strings.get(takagi.ru.monica.R.string.full_name), data.fullName),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.street_address), data.streetAddress),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.apartment), data.apartment),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.city), data.city),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.state_province), data.stateProvince),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.postal_code), data.postalCode),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.country), data.country),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.document_company_label), data.company),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.phone), data.phone),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.email), data.email)
        )
        if (fields.isEmpty()) return null
        return MonicaImeCardWalletEntry(id, title.ifBlank { data.fullName }, data.city,
            strings.get(takagi.ru.monica.R.string.billing_address), isFavorite,
            resolveSourceLabel(this, keepassLookup, mdbxLookup, bitwardenLookup,
                localLabel, keepassLabel, mdbxLabel, bitwardenLabel), fields,
            keepassDatabaseId, mdbxDatabaseId, bitwardenVaultId, supportsQuickFill = false)
    }

    private fun SecureItem.toImeBankCardEntryOrNull(
        keepassLookup: Map<Long, LocalKeePassDatabase>,
        mdbxLookup: Map<Long, LocalMdbxDatabase>,
        bitwardenLookup: Map<Long, String>,
        localLabel: String,
        keepassLabel: String,
        mdbxLabel: String,
        bitwardenLabel: String
    ): MonicaImeCardWalletEntry? {
        val data = takagi.ru.monica.autofill_ng.parseBankCardCandidate(
            this, securityManager::decryptDataIfMonicaCiphertext
        )?.second ?: return null
        val fields = listOfNotNull(
            fieldOrNull(strings.get(takagi.ru.monica.R.string.card_number), data.cardNumber),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.cardholder_name), data.cardholderName),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.expiry_date), formatExpiry(data.expiryMonth, data.expiryYear)),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.cvv), data.cvv),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.bank_card_pin_label), data.pin),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.bank_card_account_number_label), data.accountNumber),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.bank_card_routing_number_label), data.routingNumber),
            fieldOrNull("IBAN", data.iban),
            fieldOrNull("SWIFT/BIC", data.swiftBic)
        )
        if (fields.isEmpty()) return null
        val title = title.ifBlank {
            data.nickname.ifBlank {
                data.bankName.ifBlank { strings.get(takagi.ru.monica.R.string.bank_card_default_title) }
            }
        }
        val subtitle = listOf(data.bankName, maskCardNumber(data.cardNumber.orEmpty()))
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        return MonicaImeCardWalletEntry(
            id = id,
            title = title,
            subtitle = subtitle,
            typeLabel = strings.get(takagi.ru.monica.R.string.item_type_bank_card),
            isFavorite = isFavorite,
            sourceLabel = resolveSourceLabel(
                item = this,
                keepassLookup = keepassLookup,
                mdbxLookup = mdbxLookup,
                bitwardenLookup = bitwardenLookup,
                localLabel = localLabel,
                keepassLabel = keepassLabel,
                mdbxLabel = mdbxLabel,
                bitwardenLabel = bitwardenLabel
            ),
            fields = fields,
            keepassDatabaseId = keepassDatabaseId,
            mdbxDatabaseId = mdbxDatabaseId,
            bitwardenVaultId = bitwardenVaultId
        )
    }

    private fun SecureItem.toImeDocumentEntryOrNull(
        keepassLookup: Map<Long, LocalKeePassDatabase>,
        mdbxLookup: Map<Long, LocalMdbxDatabase>,
        bitwardenLookup: Map<Long, String>,
        localLabel: String,
        keepassLabel: String,
        mdbxLabel: String,
        bitwardenLabel: String
    ): MonicaImeCardWalletEntry? {
        val data = takagi.ru.monica.autofill_ng.parseDocumentCandidate(
            this, securityManager::decryptDataIfMonicaCiphertext
        )?.second ?: return null
        val fullName = data.displayName()
        val fields = listOfNotNull(
            fieldOrNull(strings.get(takagi.ru.monica.R.string.document_number), data.documentNumber),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.full_name), fullName),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.expiry_date_label), data.expiryDate),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.cardholder_label), data.username),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.email), data.email),
            fieldOrNull(strings.get(takagi.ru.monica.R.string.phone), data.phone),
            fieldOrNull("SSN", data.ssn)
        )
        if (fields.isEmpty()) return null
        return MonicaImeCardWalletEntry(
            id = id,
            title = title.ifBlank { fullName.ifBlank { strings.get(takagi.ru.monica.R.string.documents) } },
            subtitle = fullName,
            typeLabel = strings.get(takagi.ru.monica.R.string.documents),
            isFavorite = isFavorite,
            sourceLabel = resolveSourceLabel(
                item = this,
                keepassLookup = keepassLookup,
                mdbxLookup = mdbxLookup,
                bitwardenLookup = bitwardenLookup,
                localLabel = localLabel,
                keepassLabel = keepassLabel,
                mdbxLabel = mdbxLabel,
                bitwardenLabel = bitwardenLabel
            ),
            fields = fields,
            keepassDatabaseId = keepassDatabaseId,
            mdbxDatabaseId = mdbxDatabaseId,
            bitwardenVaultId = bitwardenVaultId
        )
    }

    private fun ImePasswordRow.toImeEntryOrNull(
        keepassLookup: Map<Long, LocalKeePassDatabase>,
        mdbxLookup: Map<Long, LocalMdbxDatabase>,
        bitwardenLookup: Map<Long, String>,
        localLabel: String,
        keepassLabel: String,
        mdbxLabel: String,
        bitwardenLabel: String
    ): ImeRefreshResult? {
        val decryptedUsername = resolveFillableField(username)
        if (decryptedUsername.isNullOrBlank() && password.isBlank() && !hasCustomFields) {
            return null
        }

        // OTP is resolved from the latest record when filled, not generated for every cached row.
        return ImeRefreshResult(
            value = MonicaImePasswordEntry(
                id = id,
                title = title,
                username = decryptedUsername.orEmpty(),
                website = website,
                packageName = appPackageName,
                appName = appName,
                password = password,
                isFavorite = isFavorite,
                hasTotp = authenticatorKey.isNotBlank(),
                hasCustomFields = hasCustomFields,
                sourceLabel = resolveSourceLabel(
                    entry = this,
                    keepassLookup = keepassLookup,
                    mdbxLookup = mdbxLookup,
                    bitwardenLookup = bitwardenLookup,
                    localLabel = localLabel,
                    keepassLabel = keepassLabel,
                    mdbxLabel = mdbxLabel,
                    bitwardenLabel = bitwardenLabel
                ),
                keepassDatabaseId = keepassDatabaseId,
                mdbxDatabaseId = mdbxDatabaseId,
                bitwardenVaultId = bitwardenVaultId
            )
        )
    }

    private fun resolveSourceLabel(
        entry: ImePasswordRow,
        keepassLookup: Map<Long, LocalKeePassDatabase>,
        mdbxLookup: Map<Long, LocalMdbxDatabase>,
        bitwardenLookup: Map<Long, String>,
        localLabel: String,
        keepassLabel: String,
        mdbxLabel: String,
        bitwardenLabel: String
    ): String {
        return when {
            entry.bitwardenVaultId != null -> {
                val vaultName = bitwardenLookup[entry.bitwardenVaultId]
                listOf(bitwardenLabel, vaultName).filterNotNull().joinToString(" · ")
            }
            entry.keepassDatabaseId != null -> {
                val databaseName = keepassLookup[entry.keepassDatabaseId]?.name
                listOf(keepassLabel, databaseName).filterNotNull().joinToString(" · ")
            }
            entry.mdbxDatabaseId != null -> {
                val databaseName = mdbxLookup[entry.mdbxDatabaseId]?.name
                listOf(mdbxLabel, databaseName).filterNotNull().joinToString(" · ")
            }
            else -> localLabel
        }
    }

    private fun resolveSourceLabel(
        item: SecureItem,
        keepassLookup: Map<Long, LocalKeePassDatabase>,
        mdbxLookup: Map<Long, LocalMdbxDatabase>,
        bitwardenLookup: Map<Long, String>,
        localLabel: String,
        keepassLabel: String,
        mdbxLabel: String,
        bitwardenLabel: String
    ): String {
        return when {
            item.bitwardenVaultId != null -> {
                val vaultName = bitwardenLookup[item.bitwardenVaultId]
                listOf(bitwardenLabel, vaultName).filterNotNull().joinToString(" · ")
            }
            item.keepassDatabaseId != null -> {
                val databaseName = keepassLookup[item.keepassDatabaseId]?.name
                listOf(keepassLabel, databaseName).filterNotNull().joinToString(" · ")
            }
            item.mdbxDatabaseId != null -> {
                val databaseName = mdbxLookup[item.mdbxDatabaseId]?.name
                listOf(mdbxLabel, databaseName).filterNotNull().joinToString(" · ")
            }
            else -> localLabel
        }
    }

    private fun resolveSecretValue(value: String): String? {
        return AutofillSecretResolver.decryptPasswordOrNull(
            securityManager = securityManager,
            encryptedOrPlain = value,
            logTag = "MonicaIme"
        )
    }

    private fun invalidateVaultSourceCache() {
        customFieldFillJob?.cancel()
        vaultGeneration++
        vaultSourceCache = null
        totpSourceCache = null
        cardWalletSourceCache = null
        walletFillRepositoryCache?.clear()
        walletFillRepositoryCache = null
        loadedVaultPanels.clear()
    }

    private fun MonicaImePanel.requiresInitialVaultLoading(): Boolean = isVaultContentPanel()

    private fun resolveFillableField(value: String): String? {
        return AutofillSecretResolver.decryptPasswordOrNull(
            securityManager = securityManager,
            encryptedOrPlain = value,
            logTag = "MonicaIme"
        )
    }

    private fun fieldOrNull(label: String, value: String?): MonicaImeCardWalletField? {
        val resolved = value?.trim().orEmpty()
        if (resolved.isBlank()) return null
        return MonicaImeCardWalletField(label = label, value = resolved)
    }

    private fun formatExpiry(month: String, year: String): String {
        val normalizedMonth = month.trim()
        val normalizedYear = year.trim()
        return when {
            normalizedMonth.isNotBlank() && normalizedYear.isNotBlank() -> "$normalizedMonth/$normalizedYear"
            normalizedMonth.isNotBlank() -> normalizedMonth
            else -> normalizedYear
        }
    }

    private fun maskCardNumber(cardNumber: String): String {
        val digits = cardNumber.filter { it.isDigit() }
        if (digits.length < 4) return ""
        return "•••• ${digits.takeLast(4)}"
    }

    private fun DocumentData.displayName(): String {
        val parts = listOf(firstName, middleName, lastName).filter { it.isNotBlank() }
        return when {
            parts.isNotEmpty() -> parts.joinToString(" ")
            fullName.isNotBlank() -> fullName
            else -> ""
        }
    }

    private fun buildDatabaseOptions(
        localLabel: String,
        keepassLabel: String,
        mdbxLabel: String,
        bitwardenLabel: String,
        allDatabasesLabel: String,
        keepassDatabases: List<LocalKeePassDatabase>,
        mdbxDatabases: List<LocalMdbxDatabase>,
        bitwardenVaults: List<BitwardenVault>,
        vaultRemarks: Map<String, String> = emptyMap(),
    ): List<MonicaImeDatabaseOption> {
        return buildList {
            add(MonicaImeDatabaseOption(MonicaImeDatabaseScope.All, allDatabasesLabel))
            if (FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE) {
                add(MonicaImeDatabaseOption(MonicaImeDatabaseScope.Local, localLabel))
                keepassDatabases
                    .sortedWith(
                        compareByDescending<LocalKeePassDatabase> { it.isDefault }
                            .thenBy { it.sortOrder }
                            .thenBy { it.name.lowercase() }
                    )
                    .forEach { database ->
                        add(
                            MonicaImeDatabaseOption(
                                scope = MonicaImeDatabaseScope.KeePass(database.id),
                                label = "$keepassLabel · ${database.name}"
                            )
                        )
                    }
            } else {
                val primaryDb = takagi.ru.monica.data.BusinessStorageTargetResolver.resolvePrimaryDatabase(
                    keepassDatabases
                )
                if (primaryDb != null) {
                    add(
                        MonicaImeDatabaseOption(
                            scope = MonicaImeDatabaseScope.KeePass(primaryDb.id),
                            label = "$keepassLabel · ${primaryDb.name}"
                        )
                    )
                }
            }
            if (FeatureFlags.ENABLE_MDBX) {
                mdbxDatabases
                    .sortedWith(
                        compareByDescending<LocalMdbxDatabase> { it.isDefault }
                            .thenBy { it.sortOrder }
                            .thenBy { it.name.lowercase() }
                    )
                    .forEach { database ->
                        add(
                            MonicaImeDatabaseOption(
                                scope = MonicaImeDatabaseScope.Mdbx(database.id),
                                label = "$mdbxLabel · ${database.name}"
                            )
                        )
                    }
            }
            if (FeatureFlags.ENABLE_BITWARDEN) {
                bitwardenVaults
                    .sortedWith(
                        compareByDescending<BitwardenVault> { it.isDefault }
                            .thenBy { it.displayLabel(vaultRemarks).lowercase() }
                    )
                    .forEach { vault ->
                        val vaultName = vault.displayLabel(vaultRemarks)
                        add(
                            MonicaImeDatabaseOption(
                                scope = MonicaImeDatabaseScope.Bitwarden(vault.id),
                                label = "$bitwardenLabel · $vaultName"
                            )
                        )
                    }
            }
        }
    }

    private fun switchToNextInputMethod() {
        clearPendingDeleteUndo()
        val switched = trySwitchToPreviousInputMethod()
        if (!switched) {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showInputMethodPicker()
        }
    }

    @Suppress("DEPRECATION")
    private fun trySwitchToPreviousInputMethod(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { switchToPreviousInputMethod() }.getOrDefault(false)
        } else {
            val token = window?.window?.attributes?.token ?: return false
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            runCatching { imm.switchToLastInputMethod(token) }.getOrDefault(false)
        }
    }

    private fun startImeSearchEditing() {
        clearPendingDeleteUndo()
        uiState.update { it.startVaultSearch() }
    }

    private fun finishImeSearchEditing() {
        if (!uiState.value.isSearchEditing) return
        uiState.update { it.copy(isSearchEditing = false) }
        requestRefreshVaultEntries()
    }

    private fun clearImeSearchQuery() {
        val currentState = uiState.value
        if (currentState.query.isEmpty()) return
        uiState.update { it.copy(query = "") }
        requestRefreshVaultEntries()
    }

    private fun updateImeSearchQuery(nextQuery: String) {
        val currentState = uiState.value
        if (!currentState.isSearchEditing || nextQuery == currentState.query) return
        uiState.update { it.copy(query = nextQuery) }
        requestRefreshVaultEntries(debounceMillis = ImeSearchRefreshDebounceMs)
    }

    private fun handleKeyPress(text: String) {
        val currentState = uiState.value
        if (currentState.isSearchEditing) {
            updateImeSearchQuery(appendImeSearchQuery(currentState.query, text))
            return
        }
        clearPendingDeleteUndo()
        commitExternalText(text)
    }

    private fun commitExternalText(text: String) {
        if (text.isEmpty()) return
        currentInputConnection?.commitText(text, 1)
    }

    private fun handleSmartFillPassword(entry: MonicaImePasswordEntry) = insertCurrentCredential(entry, null)

    /** Resolve only the selected row; edits/deletes must not fill stale cached credentials. */
    private fun insertCurrentCredential(entry: MonicaImePasswordEntry, field: String?) {
        if (entry.entryUuid.isBlank()) {
            // No Room fallback: an unleased row is not authorized content.
            uiState.update {
                it.copy(errorMessage = strings.get(takagi.ru.monica.R.string.ime_unlock_required))
            }
            return
        }
        insertLeaseCredential(entry, field)
    }

    /**
     * Explicit fill for a leased row. The list never carries secrets, so this
     * is the only point where a password is requested from the main process.
     */
    private fun insertLeaseCredential(entry: MonicaImePasswordEntry, field: String?) {
        val target = inputGeneration
        val connection = currentInputConnection ?: return
        val passwordField = isCurrentFieldLikelyPassword()
        if (!uiState.value.passwordVaultUnlocked || !vaultLeaseClient.isCurrentEntry(entry.entryUuid)) {
            uiState.update {
                it.copy(errorMessage = strings.get(takagi.ru.monica.R.string.ime_unlock_required))
            }
            return
        }
        customFieldFillJob?.cancel()
        customFieldFillJob = serviceScope.launch {
            val detail = runCatching { vaultLeaseClient.detail(entry.entryUuid) }.getOrNull()
            currentCoroutineContext().ensureActive()
            if (!ImeVaultFillPolicy.allowsCommit(
                    ImeFillAttempt(
                        expectedPanel = MonicaImePanel.PASSWORDS,
                        activePanel = uiState.value.activePanel,
                        panelAuthorized = uiState.value.passwordVaultUnlocked,
                        inputViewVisible = inputViewVisible,
                        targetUnchanged = target == inputGeneration,
                        connectionUnchanged = currentInputConnection === connection,
                        requestStillCurrent = vaultLeaseClient.isCurrentEntry(entry.entryUuid),
                        searchEditing = uiState.value.isSearchEditing,
                    )
                )
            ) {
                return@launch
            }
            if (detail == null) {
                uiState.update {
                    it.copy(
                        errorMessage = if (it.passwordVaultUnlocked) {
                            strings.get(takagi.ru.monica.R.string.ime_custom_field_unavailable)
                        } else {
                            strings.get(takagi.ru.monica.R.string.ime_unlock_required)
                        }
                    )
                }
                return@launch
            }
            val values = when (field) {
                "username" -> listOf(detail.userName)
                "password" -> listOf(detail.password)
                "website" -> listOf(detail.url)
                else -> if (passwordField) {
                    listOf(detail.password)
                } else {
                    listOf(detail.userName, detail.password)
                }
            }.filter { it.isNotBlank() }
            if (values.isEmpty()) {
                uiState.update {
                    it.copy(
                        errorMessage = strings.get(
                            takagi.ru.monica.R.string.ime_custom_field_unavailable
                        )
                    )
                }
                return@launch
            }
            clearPendingDeleteUndo()
            if (field != null) {
                connection.commitText(values.first(), 1)
            } else {
                performSequentialImeFill(values, MonicaImePanel.PASSWORDS)
            }
        }
    }

    private fun handleSmartFillCardWallet(entry: MonicaImeCardWalletEntry) {
        if (entry.supportsQuickFill) insertCurrentWalletField(entry, null)
    }

    private fun insertCurrentWalletField(entry: MonicaImeCardWalletEntry, label: String?) {
        val target = inputGeneration
        val selectedScope = uiState.value.selectedDatabaseScope
        val connection = currentInputConnection ?: return
        if (entry.panelId.isBlank()) {
            // Legacy Room-only wallet rows are hidden and never fill.
            uiState.update {
                it.copy(
                    errorMessage = strings.get(
                        takagi.ru.monica.R.string.ime_custom_field_unavailable
                    )
                )
            }
            return
        }
        customFieldFillJob?.cancel()
        customFieldFillJob = serviceScope.launch {
            val values = runCatching {
                vaultLeaseClient.fetchFields(entry.panelId, listOfNotNull(label))
            }.getOrNull().orEmpty().map { it.value }
            currentCoroutineContext().ensureActive()
            if (!ImeVaultFillPolicy.allowsCommit(
                    ImeFillAttempt(
                        expectedPanel = MonicaImePanel.DOCUMENTS,
                        activePanel = uiState.value.activePanel,
                        panelAuthorized = uiState.value.documentsVaultUnlocked,
                        inputViewVisible = inputViewVisible,
                        targetUnchanged = target == inputGeneration,
                        connectionUnchanged = currentInputConnection === connection,
                        requestStillCurrent = vaultLeaseClient.isCurrentPanelEntry(entry.panelId),
                        searchEditing = uiState.value.isSearchEditing,
                    )
                ) ||
                uiState.value.selectedDatabaseScope != selectedScope
            ) {
                return@launch
            }
            if (values.isEmpty()) {
                uiState.update {
                    it.copy(
                        errorMessage = strings.get(
                            takagi.ru.monica.R.string.ime_custom_field_unavailable
                        )
                    )
                }
            } else if (label != null) {
                clearPendingDeleteUndo()
                connection.commitText(values.first(), 1)
            } else {
                clearPendingDeleteUndo()
                performSequentialImeFill(values, MonicaImePanel.DOCUMENTS)
            }
        }
    }

    private fun performSequentialImeFill(values: List<String>) {
        performSequentialImeFill(values, leasePanel = null)
    }

    private fun performSequentialImeFill(
        values: List<String>,
        leasePanel: MonicaImePanel?,
    ) {
        if (values.isEmpty()) return
        val target = inputGeneration
        serviceScope.launch {
            values.forEachIndexed { index, value ->
                if (leasePanel != null && !ImeVaultFillPolicy.allowsNextStep(
                        ImeFillAttempt(
                            expectedPanel = leasePanel,
                            activePanel = uiState.value.activePanel,
                            panelAuthorized = uiState.value.isActivePanelAuthorized(),
                            inputViewVisible = inputViewVisible,
                            targetUnchanged = target == inputGeneration,
                            connectionUnchanged = true,
                            requestStillCurrent = vaultLeaseClient.hasActiveLease() &&
                                vaultLeaseClient.currentPanel()?.toImePanel() == leasePanel,
                            searchEditing = uiState.value.isSearchEditing,
                        )
                    )
                ) {
                    return@launch
                }
                val connection = currentInputConnection ?: return@launch
                val editor = currentInputEditorInfo ?: return@launch
                val packageName = editor.packageName
                val fieldId = editor.fieldId
                val fieldName = editor.fieldName
                val inputType = editor.inputType
                val hint = editor.hintText?.toString()
                if (!connection.commitText(value, 1)) return@launch
                if (index < values.lastIndex) {
                    delay(ImeSequentialFillStepDelayMs)
                    if (!moveToNextInputField(connection)) {
                        return@launch
                    }
                    delay(ImeSequentialFillFocusDelayMs)
                    val nextEditor = currentInputEditorInfo ?: return@launch
                    if (nextEditor.packageName != packageName) return@launch
                    // IME_ACTION_NEXT=true only means the event was consumed.
                    // Enterprise forms sometimes consume it without moving focus.
                    val moved = if (fieldId > 0 && nextEditor.fieldId > 0) {
                        nextEditor.fieldId != fieldId
                    } else {
                        // restartInput can replace the connection for the same
                        // editor. Require evidence that the target changed.
                        nextEditor.fieldName != fieldName ||
                            nextEditor.inputType != inputType || nextEditor.hintText?.toString() != hint
                    }
                    if (!moved) return@launch
                }
            }
        }
    }

    private fun moveToNextInputField(connection: android.view.inputmethod.InputConnection): Boolean {
        if (connection.performEditorAction(EditorInfo.IME_ACTION_NEXT)) {
            return true
        }
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB)
        val up = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TAB)
        return connection.sendKeyEvent(down) && connection.sendKeyEvent(up)
    }

    private fun isCurrentFieldLikelyPassword(): Boolean {
        val inputType = currentInputEditorInfo?.inputType ?: return false
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (inputClass) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    private fun handleBackspace() {
        val currentState = uiState.value
        if (currentState.isSearchEditing) {
            updateImeSearchQuery(removeLastImeSearchCharacter(currentState.query))
            return
        }
        clearPendingDeleteUndo()
        currentInputConnection?.deleteSurroundingText(1, 0)
    }

    private fun handleDeleteAll() {
        if (uiState.value.isSearchEditing) {
            clearImeSearchQuery()
            return
        }
        val connection = currentInputConnection ?: return
        val beforeCursor = connection.getTextBeforeCursor(MaxImeClearChars, 0)?.toString().orEmpty()
        val selectedText = connection.getSelectedText(0)?.toString().orEmpty()
        val afterCursor = connection.getTextAfterCursor(MaxImeClearChars, 0)?.toString().orEmpty()
        val fullText = beforeCursor + selectedText + afterCursor
        if (fullText.isEmpty()) return

        connection.beginBatchEdit()
        if (selectedText.isNotEmpty()) {
            connection.commitText("", 1)
        }
        connection.deleteSurroundingText(beforeCursor.length, afterCursor.length)
        connection.endBatchEdit()

        pendingClearedInputText = fullText
        uiState.update { it.copy(pendingClearedInput = fullText) }
    }

    private fun handleUndoDeleteAll() {
        val textToRestore = pendingClearedInputText ?: return
        pendingClearedInputText = null
        uiState.update { it.copy(pendingClearedInput = null) }
        currentInputConnection?.commitText(textToRestore, 1)
    }

    private fun handleEnter() {
        if (uiState.value.isSearchEditing) {
            finishImeSearchEditing()
            return
        }
        clearPendingDeleteUndo()
        val connection = currentInputConnection ?: return
        if (!connection.performEditorAction(EditorInfo.IME_ACTION_DONE)) {
            connection.commitText("\n", 1)
        }
    }

    private fun clearPendingDeleteUndo() {
        if (pendingClearedInputText == null && uiState.value.pendingClearedInput == null) return
        pendingClearedInputText = null
        uiState.update { it.copy(pendingClearedInput = null) }
    }
}

private const val MaxImeClearChars = 10_000
private const val ImeSequentialFillStepDelayMs = 90L
private const val ImeSequentialFillFocusDelayMs = 140L
private const val ImeSearchRefreshDebounceMs = 90L
private const val MaxImeSearchCodePoints = 80
internal fun imePasswordEntryMatchesQuery(
    entry: MonicaImePasswordEntry,
    rawQuery: String
): Boolean = ImeSearchQuery(rawQuery).matchesPassword(entry)

internal fun sortImePasswordEntries(
    entries: List<MonicaImePasswordEntry>,
    sortMode: MonicaImePasswordSortMode,
    activePackageName: String
): List<MonicaImePasswordEntry> = ImePasswordIndex(entries).query(
    rawQuery = "", sortMode = sortMode, activePackageName = activePackageName)

internal fun imePasswordAlphabeticalLabel(entry: MonicaImePasswordEntry): String {
    return entry.title.ifBlank {
        entry.website.ifBlank { entry.username }
    }
}

internal fun imeAuthenticatorAlphabeticalLabel(entry: MonicaImeAuthenticatorEntry): String {
    return entry.title.ifBlank {
        entry.issuer.ifBlank {
            entry.accountName.ifBlank { entry.sourceLabel }
        }
    }
}

internal fun imeCardWalletAlphabeticalLabel(entry: MonicaImeCardWalletEntry): String {
    return entry.title.ifBlank {
        entry.subtitle.ifBlank { entry.typeLabel }
    }
}

internal fun appendImeSearchQuery(currentQuery: String, text: String): String {
    if (text.isEmpty()) return currentQuery
    val combined = currentQuery + text
    val codePointCount = combined.codePointCount(0, combined.length)
    if (codePointCount <= MaxImeSearchCodePoints) return combined
    val endIndex = combined.offsetByCodePoints(0, MaxImeSearchCodePoints)
    return combined.substring(0, endIndex)
}

internal fun removeLastImeSearchCharacter(currentQuery: String): String {
    if (currentQuery.isEmpty()) return currentQuery
    val endIndex = currentQuery.offsetByCodePoints(currentQuery.length, -1)
    return currentQuery.substring(0, endIndex)
}

private data class ImeRefreshResult(
    val value: MonicaImePasswordEntry
)

private data class ImeRefreshRequest(
    val panel: MonicaImePanel,
    val presentation: ImeVaultPresentation,
    val generation: Long,
)

private data class ImeRefreshSnapshot(
    val sources: ImeVaultSourceCache,
    val totpSources: List<SecureItem>?,
    val cardSources: List<SecureItem>?,
    val results: List<ImeRefreshResult>,
    val authenticatorResults: List<MonicaImeAuthenticatorEntry>,
    val cardWalletResults: List<MonicaImeCardWalletEntry>,
    val databaseOptions: List<MonicaImeDatabaseOption>,
    val selectedScope: MonicaImeDatabaseScope
)

private data class ImeVaultSourceCache(
    val passwordEntries: List<ImePasswordRow>,
    val authenticatorOwners: List<ImeAuthenticatorOwnerRow>,
    val passwordResults: List<ImeRefreshResult>,
    val passwordIndex: ImePasswordIndex,
    val keepassLookup: Map<Long, LocalKeePassDatabase>,
    val mdbxLookup: Map<Long, LocalMdbxDatabase>,
    val bitwardenLookup: Map<Long, String>,
    val databaseOptions: List<MonicaImeDatabaseOption>,
)
