package takagi.ru.monica.ui

import takagi.ru.monica.ui.common.layout.AdaptiveListDetailLayout
import androidx.compose.foundation.layout.Column
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.unit.dp
import takagi.ru.monica.R
import takagi.ru.monica.data.PasswordPageContentType
import takagi.ru.monica.data.UnmatchedIconHandlingStrategy
import takagi.ru.monica.data.bitwarden.BitwardenVault
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.LocalMdbxDatabase
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.ui.password.PasswordListAggregateConfig
import takagi.ru.monica.ui.password.StackCardMode
import takagi.ru.monica.ui.screens.AddEditPasswordScreen
import takagi.ru.monica.ui.screens.PasswordDetailScreen
import takagi.ru.monica.ui.screens.TrashScreen
import takagi.ru.monica.viewmodel.BankCardViewModel
import takagi.ru.monica.viewmodel.BillingAddressViewModel
import takagi.ru.monica.viewmodel.CategoryFilter
import takagi.ru.monica.viewmodel.DocumentViewModel
import takagi.ru.monica.viewmodel.NoteViewModel
import takagi.ru.monica.viewmodel.PasskeyViewModel
import takagi.ru.monica.viewmodel.PasswordViewModel
import takagi.ru.monica.viewmodel.SettingsViewModel
import takagi.ru.monica.viewmodel.MdbxViewModel

@OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
@Composable
internal fun PasswordTabPane(
    isCompactWidth: Boolean,
    wideListPaneWidth: Dp,
    passwordViewModel: PasswordViewModel,
    settingsViewModel: SettingsViewModel,
    securityManager: SecurityManager,
    keepassDatabases: List<LocalKeePassDatabase>,
    mdbxDatabases: List<LocalMdbxDatabase> = emptyList(),
    bitwardenVaults: List<BitwardenVault>,
    localKeePassViewModel: takagi.ru.monica.viewmodel.LocalKeePassViewModel,
    mdbxViewModel: MdbxViewModel? = null,
    groupMode: String,
    stackCardMode: StackCardMode,
    visibleContentTypes: List<PasswordPageContentType>,
    selectedContentTypes: Set<PasswordPageContentType>,
    onToggleContentType: (PasswordPageContentType) -> Unit,
    onCreateApiToken: (takagi.ru.monica.data.model.StorageTarget.Mdbx?) -> Unit = {},
    onOpenApiTokens: (Long?, String?) -> Unit = { _, _ -> },
    onPasswordOpen: (Long) -> Unit,
    onNavigateToAddTotp: (Long?) -> Unit,
    onNavigateToBankCardDetail: (Long) -> Unit,
    onNavigateToDocumentDetail: (Long) -> Unit,
    onNavigateToBillingAddressDetail: (Long) -> Unit,
    onNavigateToAddNote: (Long?) -> Unit,
    onNavigateToNoteDetail: (Long) -> Unit,
    onNavigateToPasskeyDetail: (Long) -> Unit,
    onOpenMdbxCommitHistory: (Long) -> Unit,
    onOpenTrashPage: () -> Unit,
    onOpenCommonAccountTemplatesPage: () -> Unit,
    onScanFidoQr: () -> Unit,
    onCloseHistoryPage: () -> Unit,
    passwordHistoryPageMode: PasswordHistoryPageMode,
    passwordHistoryInitialTrashScopeKey: String?,
    onSelectionModeChange: (
        Boolean,
        Int,
        () -> Unit,
        () -> Unit,
        (() -> Unit)?,
        (() -> Unit)?,
        (() -> Unit)?,
        () -> Unit
    ) -> Unit,
    onBackToTopVisibilityChange: (Boolean) -> Unit,
    scrollToTopRequestKey: Int,
    isAddingPasswordInline: Boolean,
    inlinePasswordEditorId: Long?,
    selectedPasswordId: Long?,
    passwordNewItemDefaults: NewItemStorageDefaults,
    onInlinePasswordEditorBack: () -> Unit,
    onNavigateToAddWifi: (Long?) -> Unit = {},
    onNavigateToAddSshKey: (Long?) -> Unit = {},
    pendingPasswordAuthenticatorQrResult: String? = null,
    onConsumePendingPasswordAuthenticatorQrResult: () -> Unit = {},
    onScanPasswordAuthenticatorQrCode: () -> Unit = {},
    totpViewModel: takagi.ru.monica.viewmodel.TotpViewModel,
    bankCardViewModel: BankCardViewModel,
    noteViewModel: NoteViewModel,
    documentViewModel: DocumentViewModel,
    billingAddressViewModel: BillingAddressViewModel,
    passkeyViewModel: PasskeyViewModel,
    biometricEnabled: Boolean,
    iconCardsEnabled: Boolean,
    unmatchedIconHandlingStrategy: UnmatchedIconHandlingStrategy,
    onClearSelectedPassword: () -> Unit,
    onEditPassword: (Long) -> Unit,
    showStandaloneSettingsEntry: Boolean,
    onOpenStandaloneSettings: () -> Unit,
    onSwitchVault: () -> Unit = {},
    onTrashSelectionModeChange: (Boolean) -> Unit = {},
    activeVaultPasswordReadViewModel: takagi.ru.monica.keepass.ActiveVaultPasswordReadViewModel? = null,
) {
    val activeVaultReadViewModel: takagi.ru.monica.keepass.ActiveVaultPasswordReadViewModel =
        activeVaultPasswordReadViewModel ?: viewModel {
            takagi.ru.monica.keepass.ActiveVaultPasswordReadViewModel(
                onCommittedPasswordMutation = passwordViewModel::syncKeePassProjectionAfterActiveVaultWrite,
            )
        }
    val appSettings by settingsViewModel.settings.collectAsState()
    LaunchedEffect(appSettings.passwordPageVisibleContentTypes) {
        activeVaultReadViewModel.setAggregationConfig(
            aggregateEnabled = true,
            visibleTypes = appSettings.passwordPageVisibleContentTypes,
        )
    }
    val activeVaultReadState by activeVaultReadViewModel.state.collectAsState()
    val currentCategoryFilter by passwordViewModel.categoryFilter.collectAsState()
    val isArchiveView = currentCategoryFilter is CategoryFilter.Archived


    if (passwordHistoryPageMode.isVisible) {
        TrashScreen(
            initialTrashScopeKey = passwordHistoryInitialTrashScopeKey,
            showBackButton = true,
            onNavigateBack = onCloseHistoryPage,
            showReturnFab = false,
            onTrashSelectionModeChange = onTrashSelectionModeChange
        )
        return
    }

    if (!isArchiveView && activeVaultReadState !is takagi.ru.monica.keepass.ActiveVaultHomeReadState.Inactive) {
        val rows by activeVaultReadViewModel.rows.collectAsState()
        val notePreviews by activeVaultReadViewModel.notePreviews.collectAsState()
        val query by activeVaultReadViewModel.query.collectAsState()
        val detail by activeVaultReadViewModel.detail.collectAsState()
        val writeState by activeVaultReadViewModel.writeState.collectAsState()
        takagi.ru.monica.keepass.ActiveVaultPasswordPane(
            paneState = takagi.ru.monica.keepass.ActiveVaultPasswordPaneState(
                readState = activeVaultReadState,
                rows = rows,
                notePreviews = notePreviews,
                query = query,
                detail = detail,
                writeState = writeState,
                settings = appSettings,
                showStandaloneSettingsEntry = showStandaloneSettingsEntry,
                pendingOtpQrResult = pendingPasswordAuthenticatorQrResult,
                scrollToTopRequestKey = scrollToTopRequestKey,
                passwordViewModel = passwordViewModel,
                totpViewModel = totpViewModel,
                localKeePassViewModel = localKeePassViewModel,
            ),
            actions = takagi.ru.monica.keepass.ActiveVaultPasswordPaneActions(
            onQueryChange = activeVaultReadViewModel::setQuery,
            onOpenDetail = activeVaultReadViewModel::openDetail,
            onCloseDetail = activeVaultReadViewModel::closeDetail,
            onLock = activeVaultReadViewModel::lock,
            onExit = {
                // Single-vault mode: keep the surface locked and return to the
                // vault start instead of falling back to the local list.
                activeVaultReadViewModel.lock()
                onSwitchVault()
            },
            onSwitchVault = onSwitchVault,
            onStartCreate = activeVaultReadViewModel::startCreate,
            onStartCreateInGroup = activeVaultReadViewModel::startCreateInGroup,
            onGroupSelectedForCreate = activeVaultReadViewModel::setCreateGroupPath,
            onStartEdit = activeVaultReadViewModel::startEdit,
            onDraftChange = activeVaultReadViewModel::updateDraft,
            onSave = activeVaultReadViewModel::save,
            onCancelEditor = activeVaultReadViewModel::cancelEditor,
            onRequestDelete = activeVaultReadViewModel::requestDelete,
            onConfirmDelete = activeVaultReadViewModel::confirmDelete,
            onCancelDelete = activeVaultReadViewModel::cancelDelete,
            onRetry = activeVaultReadViewModel::retry,
            onDismissFeedback = activeVaultReadViewModel::dismissFeedback,
            onCreateFromOriginalEditor = { draft, complete ->
                activeVaultReadViewModel.createFromOriginalEditor(draft, complete)
            },
            onUpdateFromOriginalEditor = { uiKey, draft, complete ->
                activeVaultReadViewModel.updateFromOriginalEditor(uiKey, draft, complete)
            },
            onStackCardModeSelected = { settingsViewModel.updateStackCardMode(it.name) },
            onGroupModeSelected = settingsViewModel::updatePasswordGroupMode,
            onPasswordCardDisplayModeSelected = settingsViewModel::updatePasswordCardDisplayMode,
            onOpenCommonAccountTemplates = onOpenCommonAccountTemplatesPage,
            onOpenStandaloneSettings = onOpenStandaloneSettings,
            onScanOtpQr = onScanPasswordAuthenticatorQrCode,
            onConsumePendingOtpQrResult = onConsumePendingPasswordAuthenticatorQrResult,
            onToggleFavorite = activeVaultReadViewModel::toggleFavorite,
            onToggleFavoriteRow = activeVaultReadViewModel::toggleFavorite,
            onRequestDeleteRow = activeVaultReadViewModel::requestDelete,
            onFavoriteRows = activeVaultReadViewModel::favoriteEntries,
            onDeleteRows = activeVaultReadViewModel::deleteEntries,
            onApplyStackMode = activeVaultReadViewModel::applyStackMode,
            onOpenTrash = onOpenTrashPage,
            onScanFidoQr = onScanFidoQr,
            onRefreshKeePass = {
                activeVaultReadViewModel.refresh()
                (activeVaultReadState as? takagi.ru.monica.keepass.ActiveVaultHomeReadState.Active)?.databaseId?.let { dbId ->
                    localKeePassViewModel.syncRemoteDatabase(dbId)
                }
            },
            onOpenKeePassNativeManager = {
                (activeVaultReadState as? takagi.ru.monica.keepass.ActiveVaultHomeReadState.Active)?.databaseId?.let { dbId ->
                    takagi.ru.monica.ui.screens.DatabaseManagerNavigation.open(
                        takagi.ru.monica.credentialexchange.ImportDestination(
                            takagi.ru.monica.credentialexchange.ImportDestinationKind.KEEPASS,
                            dbId
                        )
                    )
                }
            },
            onOpenArchive = passwordViewModel::openArchiveView,
            onTopModulesOrderChange = settingsViewModel::updatePasswordListTopModulesOrder,
            onQuickFilterItemsOrderChange = settingsViewModel::updatePasswordListQuickFilterItems,
            onAttachmentsChanged = activeVaultReadViewModel::refreshDetail,
            onBackToTopVisibilityChange = onBackToTopVisibilityChange,
            onOpenPasskeyRow = { row ->
                val activeDbId = (activeVaultReadState as? takagi.ru.monica.keepass.ActiveVaultHomeReadState.Active)?.databaseId
                val target = passkeyViewModel.allPasskeys.value.firstOrNull { passkey ->
                    (activeDbId == null || passkey.keepassDatabaseId == activeDbId) &&
                        (passkey.rpId.equals(row.title, ignoreCase = true) ||
                            passkey.rpName.equals(row.title, ignoreCase = true) ||
                            passkey.userName.equals(row.subtitle, ignoreCase = true))
                } ?: passkeyViewModel.allPasskeys.value.firstOrNull { passkey ->
                    activeDbId != null && passkey.keepassDatabaseId == activeDbId
                } ?: passkeyViewModel.allPasskeys.value.firstOrNull { passkey ->
                    passkey.rpId.equals(row.title, ignoreCase = true)
                }
                target?.let { onNavigateToPasskeyDetail(it.id) }
            },
            ),
        )
        return
    }

    val listPaneContent: @Composable ColumnScope.() -> Unit = {
        PasswordListContent(
            onOpenApiTokens = onOpenApiTokens,
            viewModel = passwordViewModel,
            settingsViewModel = settingsViewModel,
            securityManager = securityManager,
            keepassDatabases = keepassDatabases,
            mdbxDatabases = mdbxDatabases,
            bitwardenVaults = bitwardenVaults,
            localKeePassViewModel = localKeePassViewModel,
            mdbxViewModel = mdbxViewModel,
            groupMode = groupMode,
            stackCardMode = stackCardMode,
            onRenameCategory = { category ->
                passwordViewModel.updateCategory(category)
            },
            onDeleteCategory = { category ->
                passwordViewModel.deleteCategory(category)
            },
            onPasswordClick = { password ->
                onPasswordOpen(password.id)
            },
            onSelectionModeChange = onSelectionModeChange,
            onBackToTopVisibilityChange = onBackToTopVisibilityChange,
            scrollToTopRequestKey = scrollToTopRequestKey,
            onOpenMdbxCommitHistory = onOpenMdbxCommitHistory,
            onOpenTrash = onOpenTrashPage,
            onOpenCommonAccountTemplates = onOpenCommonAccountTemplatesPage,
            onScanFidoQr = onScanFidoQr,
            showStandaloneSettingsEntry = showStandaloneSettingsEntry,
            onOpenStandaloneSettings = onOpenStandaloneSettings,
            aggregateConfig = PasswordListAggregateConfig(
                visibleContentTypes = visibleContentTypes,
                selectedContentTypes = selectedContentTypes,
                onToggleContentType = onToggleContentType,
                totpViewModel = totpViewModel,
                bankCardViewModel = bankCardViewModel,
                documentViewModel = documentViewModel,
                billingAddressViewModel = billingAddressViewModel,
                noteViewModel = noteViewModel,
                passkeyViewModel = passkeyViewModel,
                onOpenTotp = { onNavigateToAddTotp(it) },
                onOpenBankCard = onNavigateToBankCardDetail,
                onOpenDocument = onNavigateToDocumentDetail,
                onOpenBillingAddress = onNavigateToBillingAddressDetail,
                onOpenNote = onNavigateToAddNote,
                onOpenPasskey = onNavigateToPasskeyDetail
            )
        )
    }

    val hasAdaptiveDetail = isAddingPasswordInline || inlinePasswordEditorId != null || selectedPasswordId != null
    BackHandler(enabled = isCompactWidth && hasAdaptiveDetail) { if (isAddingPasswordInline || inlinePasswordEditorId != null) onInlinePasswordEditorBack() else onClearSelectedPassword() }
    AdaptiveListDetailLayout(
        compact = isCompactWidth,
        listWidth = wideListPaneWidth,
        hasDetail = hasAdaptiveDetail,
        list = { Column { listPaneContent() } },
        detail = { PasswordDetailPaneContent(
                    onCreateApiToken = onCreateApiToken,
                    isAddingPasswordInline = isAddingPasswordInline,
                    inlinePasswordEditorId = inlinePasswordEditorId,
                    selectedPasswordId = selectedPasswordId,
                    passwordViewModel = passwordViewModel,
                    totpViewModel = totpViewModel,
                    bankCardViewModel = bankCardViewModel,
                    noteViewModel = noteViewModel,
                    localKeePassViewModel = localKeePassViewModel,
                    mdbxViewModel = mdbxViewModel,
                    passwordNewItemDefaults = passwordNewItemDefaults,
                    mdbxDatabases = mdbxDatabases,
                    pendingPasswordAuthenticatorQrResult = pendingPasswordAuthenticatorQrResult,
                    onConsumePendingPasswordAuthenticatorQrResult = onConsumePendingPasswordAuthenticatorQrResult,
                    onScanPasswordAuthenticatorQrCode = onScanPasswordAuthenticatorQrCode,
                    onInlinePasswordEditorBack = onInlinePasswordEditorBack,
                    onNavigateToAddWifi = onNavigateToAddWifi,
                    onNavigateToAddSshKey = onNavigateToAddSshKey,
                    passkeyViewModel = passkeyViewModel,
                    biometricEnabled = biometricEnabled,
                    iconCardsEnabled = iconCardsEnabled,
                    unmatchedIconHandlingStrategy = unmatchedIconHandlingStrategy,
                    onClearSelectedPassword = onClearSelectedPassword,
                    onNavigateToNoteDetail = onNavigateToNoteDetail,
                    onEditPassword = onEditPassword
                ) }
    )
}

@Composable
internal fun PasswordDetailPaneContent(
    onCreateApiToken: (takagi.ru.monica.data.model.StorageTarget.Mdbx?) -> Unit = {},
    isAddingPasswordInline: Boolean,
    inlinePasswordEditorId: Long?,
    selectedPasswordId: Long?,
    passwordViewModel: PasswordViewModel,
    totpViewModel: takagi.ru.monica.viewmodel.TotpViewModel,
    bankCardViewModel: BankCardViewModel,
    noteViewModel: NoteViewModel,
    localKeePassViewModel: takagi.ru.monica.viewmodel.LocalKeePassViewModel,
    mdbxViewModel: MdbxViewModel? = null,
    passwordNewItemDefaults: NewItemStorageDefaults,
    mdbxDatabases: List<LocalMdbxDatabase>,
    pendingPasswordAuthenticatorQrResult: String?,
    onConsumePendingPasswordAuthenticatorQrResult: () -> Unit,
    onScanPasswordAuthenticatorQrCode: () -> Unit,
    onInlinePasswordEditorBack: () -> Unit,
    onNavigateToAddWifi: (Long?) -> Unit,
    onNavigateToAddSshKey: (Long?) -> Unit,
    passkeyViewModel: PasskeyViewModel,
    biometricEnabled: Boolean,
    iconCardsEnabled: Boolean,
    unmatchedIconHandlingStrategy: UnmatchedIconHandlingStrategy,
    onClearSelectedPassword: () -> Unit,
    onNavigateToNoteDetail: (Long) -> Unit,
    onEditPassword: (Long) -> Unit
) {
    val detailContent = remember(
        isAddingPasswordInline,
        inlinePasswordEditorId,
        selectedPasswordId
    ) {
        when {
            isAddingPasswordInline -> PasswordDetailContent.Add
            inlinePasswordEditorId != null -> PasswordDetailContent.Edit(inlinePasswordEditorId)
            selectedPasswordId != null -> PasswordDetailContent.Detail(selectedPasswordId)
            else -> PasswordDetailContent.Empty
        }
    }
    when (val content = detailContent) {
        PasswordDetailContent.Empty -> {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.select_password_hint),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        PasswordDetailContent.Add,
        is PasswordDetailContent.Edit -> {
            val editorId = (content as? PasswordDetailContent.Edit)?.passwordId
            val templateNavigation = takagi.ru.monica.ui.components.LocalTemplateNavigation.current
            key(content) {
                CompositionLocalProvider(takagi.ru.monica.ui.components.LocalTemplateNavigation provides
                    templateNavigation?.let { navigate -> { type, targets ->
                        onInlinePasswordEditorBack()
                        navigate(type, targets)
                    } }) {
                AddEditPasswordScreen(
                    onSwitchToApiToken = { target -> onInlinePasswordEditorBack(); onCreateApiToken(target) },
                    viewModel = passwordViewModel,
                    totpViewModel = totpViewModel,
                    bankCardViewModel = bankCardViewModel,
                    noteViewModel = noteViewModel,
                    localKeePassViewModel = localKeePassViewModel,
                    localMdbxViewModel = mdbxViewModel,
                    passwordId = editorId,
                    initialCategoryId = passwordNewItemDefaults.categoryId,
                    initialStorageExplicit = passwordNewItemDefaults.explicit,
                    initialKeePassDatabaseId = passwordNewItemDefaults.keepassDatabaseId,
                    initialKeePassGroupPath = passwordNewItemDefaults.keepassGroupPath,
                    initialBitwardenVaultId = passwordNewItemDefaults.bitwardenVaultId,
                    initialBitwardenFolderId = passwordNewItemDefaults.bitwardenFolderId,
                    initialMdbxDatabaseId = passwordNewItemDefaults.mdbxDatabaseId,
                    initialMdbxFolderId = passwordNewItemDefaults.mdbxFolderId,
                    mdbxDatabasesFallback = mdbxDatabases,
                    pendingQrResult = pendingPasswordAuthenticatorQrResult,
                    onConsumePendingQrResult = onConsumePendingPasswordAuthenticatorQrResult,
                    onScanAuthenticatorQrCode = onScanPasswordAuthenticatorQrCode,
                    onSwitchToWifi = { targetId ->
                        onInlinePasswordEditorBack()
                        onNavigateToAddWifi(targetId)
                    },
                    onSwitchToSshKey = { targetId ->
                        onInlinePasswordEditorBack()
                        onNavigateToAddSshKey(targetId)
                    },
                    onNavigateBack = onInlinePasswordEditorBack
                )
                }
            }
        }
        is PasswordDetailContent.Detail -> {
            CompositionLocalProvider(
                LocalSharedTransitionScope provides null,
                LocalAnimatedVisibilityScope provides null
            ) {
                PasswordDetailScreen(
                    viewModel = passwordViewModel,
                    passkeyViewModel = passkeyViewModel,
                    noteViewModel = noteViewModel,
                    passwordId = content.passwordId,
                    biometricEnabled = biometricEnabled,
                    iconCardsEnabled = iconCardsEnabled,
                    unmatchedIconHandlingStrategy = unmatchedIconHandlingStrategy,
                    enableSharedBounds = false,
                    onNavigateBack = onClearSelectedPassword,
                    onOpenBoundNote = onNavigateToNoteDetail,
                    onEditPassword = onEditPassword,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

private sealed interface PasswordDetailContent {
    val isEmpty: Boolean
        get() = this == Empty
    val isEditor: Boolean
        get() = this == Add || this is Edit

    data object Empty : PasswordDetailContent
    data object Add : PasswordDetailContent
    data class Edit(val passwordId: Long) : PasswordDetailContent
    data class Detail(val passwordId: Long) : PasswordDetailContent
}
