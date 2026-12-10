package takagi.ru.monica.keepass

import android.app.Application
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.fragment.app.FragmentActivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.DashboardCustomize
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Favorite
import takagi.ru.monica.data.PasswordListQuickFilterItem
import takagi.ru.monica.data.PasswordListTopModule
import takagi.ru.monica.ui.password.PasswordListCardBadge
import takagi.ru.monica.ui.password.StackedPasswordGroup
import takagi.ru.monica.ui.password.getPasswordInfoKey
import takagi.ru.monica.ui.password.getGroupKeyForMode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import takagi.ru.monica.R
import takagi.ru.monica.data.AppSettings
import takagi.ru.monica.data.PasswordCardDisplayMode
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.PasswordPageContentType
import takagi.ru.monica.ui.PasswordListEmptyState
import takagi.ru.monica.ui.PasswordListEmptyStateMessage
import takagi.ru.monica.ui.PasswordQuickFilterChipItem
import takagi.ru.monica.ui.common.pull.PullSearchDefaults
import takagi.ru.monica.ui.common.pull.PullSearchHint
import takagi.ru.monica.ui.common.pull.rememberPullToSearchState
import takagi.ru.monica.ui.common.selection.SelectionActionBar
import takagi.ru.monica.ui.components.DetailCardSurface
import takagi.ru.monica.ui.components.DetailSectionLayout
import takagi.ru.monica.ui.components.ExpressiveTopBar
import takagi.ru.monica.ui.components.InfoField
import takagi.ru.monica.ui.components.MonicaExpressiveFilterChip
import takagi.ru.monica.ui.components.UnifiedCategoryFilterChipMenuDropdown
import takagi.ru.monica.ui.haptic.rememberHapticFeedback
import takagi.ru.monica.ui.icons.MonicaIcons
import takagi.ru.monica.keepass.biometric.VaultBiometricCredentialProvider
import takagi.ru.monica.keepass.biometric.VaultUnlockCoordinator
import takagi.ru.monica.ui.PasswordDisplayOptionsSheet
import takagi.ru.monica.ui.ManualStackDialogMode
import takagi.ru.monica.ui.PasswordStackModeDialog
import takagi.ru.monica.ui.PasswordFilterPanel
import takagi.ru.monica.ui.password.PasswordAuthenticatorDisplayState
import takagi.ru.monica.ui.PasswordListCategoryChipMenu
import takagi.ru.monica.ui.password.PasswordListSingleCardItem
import takagi.ru.monica.ui.PasswordQuickFolderShortcut
import takagi.ru.monica.ui.buildKeePassDatabaseQuickFolderShortcuts
import takagi.ru.monica.ui.buildKeePassGroupQuickFolderShortcuts
import takagi.ru.monica.ui.password.PasswordEntryCard
import takagi.ru.monica.ui.password.PasswordListToolbarSurface
import androidx.compose.material.icons.filled.Settings
import takagi.ru.monica.ui.password.PasswordTopActionsDropdownMenu
import takagi.ru.monica.ui.password.PasskeyScanTopActionsMenuItem
import takagi.ru.monica.ui.password.TopActionsMenuItem
import takagi.ru.monica.ui.password.KeepassRefreshTopActionsMenuItem
import takagi.ru.monica.ui.password.KeepassNativeManagerTopActionsMenuItem
import takagi.ru.monica.ui.password.StackCardMode
import takagi.ru.monica.viewmodel.CategoryFilter
import takagi.ru.monica.ui.screens.AddEditPasswordScreen
import takagi.ru.monica.ui.screens.KeePassNativeDatabaseSettingsScreen
import takagi.ru.monica.ui.screens.KeePassNativeDatabaseToolsScreen
import takagi.ru.monica.ui.screens.PasswordDetailContentSurface
import takagi.ru.monica.ui.screens.PasswordEditorSurface
import takagi.ru.monica.ui.shouldShowQuickFilterItem
import takagi.ru.monica.utils.PasswordWebsiteCodec
import takagi.ru.monica.viewmodel.LocalKeePassViewModel
import takagi.ru.monica.viewmodel.PasswordViewModel
import takagi.ru.monica.viewmodel.TotpViewModel

/**
 * KDX-06-A read-only password list/detail surface.
 *
 * It renders only [ActiveVaultHomeReadState.Active] metadata rows and, on
 * explicit selection, one detail entry obtained with a live lease. There is no
 * create/edit/delete/save action. When the state becomes
 * [ActiveVaultHomeReadState.Locked] the list and detail are replaced by a
 * locked screen; no old content or Room projection is shown.
 */
/**
 * One rendering state for the active-vault password surface. It holds only the
 * data the pane draws; user intents live in [ActiveVaultPasswordPaneActions].
 */
internal class ActiveVaultPasswordPaneState(
    val readState: ActiveVaultHomeReadState,
    val rows: List<ActiveVaultContentIndexRow>,
    val notePreviews: Map<Long, String> = emptyMap(),
    val query: String,
    val detail: ActiveVaultPasswordDetailState,
    val writeState: ActiveVaultPasswordWriteUiState,
    val settings: AppSettings = AppSettings(),
    val showStandaloneSettingsEntry: Boolean = false,
    val pendingOtpQrResult: String? = null,
    val showCreateFab: Boolean = false,
    val scrollToTopRequestKey: Int = 0,
    /** Original editor dependencies; create renders the legacy create page. */
    val passwordViewModel: PasswordViewModel? = null,
    val totpViewModel: TotpViewModel? = null,
    val localKeePassViewModel: LocalKeePassViewModel? = null,
)

/** User intents accepted by the active-vault password surface. */
internal class ActiveVaultPasswordPaneActions(
    val onQueryChange: (String) -> Unit,
    val onOpenDetail: (String) -> Unit,
    val onCloseDetail: () -> Unit,
    val onLock: () -> Unit,
    val onExit: () -> Unit,
    val onSwitchVault: () -> Unit = {},
    val onStartCreate: () -> Unit,
    val onStartCreateInGroup: ((String?) -> Unit)? = null,
    val onGroupSelectedForCreate: (String?) -> Unit = {},
    val onStartEdit: () -> Unit,
    val onDraftChange: (ActiveVaultPasswordEditorDraft) -> Unit,
    val onSave: () -> Unit,
    val onCancelEditor: () -> Unit,
    val onRequestDelete: () -> Unit,
    val onConfirmDelete: () -> Unit,
    val onCancelDelete: () -> Unit,
    val onRetry: () -> Unit,
    val onDismissFeedback: () -> Unit,
    val onStackCardModeSelected: (StackCardMode) -> Unit = {},
    val onGroupModeSelected: (String) -> Unit = {},
    val onPasswordCardDisplayModeSelected: (PasswordCardDisplayMode) -> Unit = {},
    val onOpenCommonAccountTemplates: (() -> Unit)? = null,
    val onOpenStandaloneSettings: (() -> Unit)? = null,
    val onScanOtpQr: (() -> Unit)? = null,
    val onConsumePendingOtpQrResult: () -> Unit = {},
    val onToggleFavorite: () -> Unit = {},
    val onToggleFavoriteRow: (String) -> Unit = {},
    val onRequestDeleteRow: (String, String) -> Unit = { _, _ -> },
    val onFavoriteRows: (Collection<String>, Boolean) -> Unit = { _, _ -> },
    val onDeleteRows: (Collection<String>) -> Unit = {},
    val onApplyStackMode: (Collection<String>, ManualStackDialogMode) -> Unit = { _, _ -> },
    val onOpenHistory: () -> Unit = {},
    val onOpenTrash: () -> Unit = {},
    val onScanFidoQr: (() -> Unit)? = null,
    val onRefreshKeePass: (() -> Unit)? = null,
    val onOpenKeePassNativeManager: (() -> Unit)? = null,
    val onOpenArchive: (() -> Unit)? = null,
    val onTopModulesOrderChange: ((List<takagi.ru.monica.data.PasswordListTopModule>) -> Unit)? = null,
    val onQuickFilterItemsOrderChange: ((List<takagi.ru.monica.data.PasswordListQuickFilterItem>) -> Unit)? = null,
    val onCreateFromOriginalEditor: ((
        ActiveVaultPasswordDraft,
        (VaultWriteOutcome) -> Unit,
    ) -> Unit)? = null,
    val onUpdateFromOriginalEditor: ((
        String,
        ActiveVaultPasswordDraft,
        (VaultWriteOutcome) -> Unit,
    ) -> Unit)? = null,
    val onBackToTopVisibilityChange: (Boolean) -> Unit = {},
    val onAttachmentsChanged: () -> Unit = {},
    val onOpenPasskeyRow: ((ActiveVaultContentIndexRow) -> Unit)? = null,
)

@Composable
internal fun ActiveVaultPasswordPane(
    paneState: ActiveVaultPasswordPaneState,
    actions: ActiveVaultPasswordPaneActions,
    read: ActiveVaultHomeReadCoordinator = VaultContentReads.active,
    modifier: Modifier = Modifier,
) {
    val state = paneState.readState
    val rows = paneState.rows
    val notePreviews = paneState.notePreviews
    val query = paneState.query
    val detail = paneState.detail
    val writeState = paneState.writeState
    val settings = paneState.settings
    val showStandaloneSettingsEntry = paneState.showStandaloneSettingsEntry
    val pendingOtpQrResult = paneState.pendingOtpQrResult
    val showCreateFab = paneState.showCreateFab
    val scrollToTopRequestKey = paneState.scrollToTopRequestKey
    val passwordViewModel = paneState.passwordViewModel
    val totpViewModel = paneState.totpViewModel
    val localKeePassViewModel = paneState.localKeePassViewModel

    val onQueryChange = actions.onQueryChange
    val onOpenDetail = actions.onOpenDetail
    val onCloseDetail = actions.onCloseDetail
    val onLock = actions.onLock
    val onExit = actions.onExit
    val onSwitchVault = actions.onSwitchVault
    val onStartCreate = actions.onStartCreate
    val onStartCreateInGroup = actions.onStartCreateInGroup
    val onGroupSelectedForCreate = actions.onGroupSelectedForCreate
    val onStartEdit = actions.onStartEdit
    val onDraftChange = actions.onDraftChange
    val onSave = actions.onSave
    val onCancelEditor = actions.onCancelEditor
    val onRequestDelete = actions.onRequestDelete
    val onConfirmDelete = actions.onConfirmDelete
    val onCancelDelete = actions.onCancelDelete
    val onRetry = actions.onRetry
    val onDismissFeedback = actions.onDismissFeedback
    val onStackCardModeSelected = actions.onStackCardModeSelected
    val onGroupModeSelected = actions.onGroupModeSelected
    val onPasswordCardDisplayModeSelected = actions.onPasswordCardDisplayModeSelected
    val onOpenCommonAccountTemplates = actions.onOpenCommonAccountTemplates
    val onOpenStandaloneSettings = actions.onOpenStandaloneSettings
    val onScanOtpQr = actions.onScanOtpQr
    val onConsumePendingOtpQrResult = actions.onConsumePendingOtpQrResult
    val onToggleFavorite = actions.onToggleFavorite
    val onToggleFavoriteRow = actions.onToggleFavoriteRow
    val onRequestDeleteRow = actions.onRequestDeleteRow
    val onFavoriteRows = actions.onFavoriteRows
    val onDeleteRows = actions.onDeleteRows
    val onApplyStackMode = actions.onApplyStackMode
    val onOpenHistory = actions.onOpenHistory
    val onOpenTrash = actions.onOpenTrash
    val onScanFidoQr = actions.onScanFidoQr
    val onRefreshKeePass = actions.onRefreshKeePass
    val onOpenKeePassNativeManager = actions.onOpenKeePassNativeManager
    val onOpenArchive = actions.onOpenArchive
    val onTopModulesOrderChange = actions.onTopModulesOrderChange
    val onQuickFilterItemsOrderChange = actions.onQuickFilterItemsOrderChange
    val onCreateFromOriginalEditor = actions.onCreateFromOriginalEditor
    val onUpdateFromOriginalEditor = actions.onUpdateFromOriginalEditor
    val onBackToTopVisibilityChange = actions.onBackToTopVisibilityChange
    val onAttachmentsChanged = actions.onAttachmentsChanged
    val onOpenPasskeyRow = actions.onOpenPasskeyRow

    // Hoisted so expanding a stack survives opening its detail page.
    var expandedStackKeys by remember { mutableStateOf(emptyList<String>()) }
    var showDatabaseSettings by remember { mutableStateOf(false) }
    var showDatabaseTools by remember { mutableStateOf(false) }
    Box(modifier = modifier.fillMaxSize().testTag(TAG_ROOT)) {
        when (state) {
            ActiveVaultHomeReadState.Inactive -> Unit
            is ActiveVaultHomeReadState.Locked -> ActiveVaultLocked(
                read = read,
                state = state,
                onExit = onExit,
                onSwitch = onSwitchVault,
            )
            is ActiveVaultHomeReadState.Active -> {
                val allDatabases by (localKeePassViewModel?.allDatabases ?: remember { kotlinx.coroutines.flow.MutableStateFlow<List<takagi.ru.monica.data.LocalKeePassDatabase>>(emptyList()) }).collectAsState()
                val currentDatabase = remember(allDatabases, state.databaseId) {
                    allDatabases.find { it.id == state.databaseId }
                }
                val editing = writeState as? ActiveVaultPasswordWriteUiState.Editing
                // Inline detail/editor/settings replace the list in-place. Without a
                // handler here the app-level "press back again to exit" swallows the
                // back key, while the same pages reached through navigation pop normally.
                BackHandler(
                    enabled = showDatabaseTools || showDatabaseSettings ||
                        editing != null || detail != ActiveVaultPasswordDetailState.None,
                ) {
                    when {
                        showDatabaseTools -> showDatabaseTools = false
                        showDatabaseSettings -> showDatabaseSettings = false
                        editing != null -> if (!editing.saving) onCancelEditor()
                        else -> onCloseDetail()
                    }
                }
                if (showDatabaseSettings && currentDatabase != null && localKeePassViewModel != null) {
                    KeePassNativeDatabaseSettingsScreen(
                        database = currentDatabase,
                        viewModel = localKeePassViewModel,
                        onBack = { showDatabaseSettings = false },
                        onOpenDatabaseTools = {
                            showDatabaseSettings = false
                            showDatabaseTools = true
                        },
                        onDatabaseChanged = {
                            onRefreshKeePass?.invoke()
                        },
                        onLocked = {
                            showDatabaseSettings = false
                            onLock()
                        }
                    )
                    return
                }
                if (showDatabaseTools && currentDatabase != null && localKeePassViewModel != null) {
                    KeePassNativeDatabaseToolsScreen(
                        database = currentDatabase,
                        viewModel = localKeePassViewModel,
                        onBack = { showDatabaseTools = false },
                        onDatabaseChanged = {
                            onRefreshKeePass?.invoke()
                        }
                    )
                    return
                }
                if (editing != null) {
                    if (editing.draft.kind == ActiveVaultPasswordEditorKind.CREATE &&
                        passwordViewModel != null && onCreateFromOriginalEditor != null
                    ) {
                        ActiveVaultOriginalCreateEditor(
                            databaseId = state.databaseId,
                            groupPath = editing.draft.groupPath,
                            passwordViewModel = passwordViewModel,
                            totpViewModel = totpViewModel,
                            localKeePassViewModel = localKeePassViewModel,
                            onCancel = onCancelEditor,
                            onCreate = onCreateFromOriginalEditor,
                        )
                    } else if (editing.draft.kind == ActiveVaultPasswordEditorKind.EDIT &&
                        state.databaseId > 0L &&
                        passwordViewModel != null &&
                        onUpdateFromOriginalEditor != null
                    ) {
                        ActiveVaultOriginalEditEditor(
                            databaseId = state.databaseId,
                            databaseName = state.databaseName,
                            draft = editing.draft,
                            passwordViewModel = passwordViewModel,
                            totpViewModel = totpViewModel,
                            localKeePassViewModel = localKeePassViewModel,
                            onCancel = onCancelEditor,
                            onUpdate = onUpdateFromOriginalEditor,
                        )
                    } else {
                        PasswordEditorSurface(
                            isEditing = editing.draft.kind == ActiveVaultPasswordEditorKind.EDIT,
                            databaseName = state.databaseName,
                            draft = editing.draft,
                            saving = editing.saving,
                            onDraftChange = onDraftChange,
                            onSave = onSave,
                            onCancel = onCancelEditor,
                            onScanOtpQr = onScanOtpQr,
                            pendingQrResult = pendingOtpQrResult,
                            onConsumePendingQrResult = onConsumePendingOtpQrResult,
                            groupPaths = state.rows.map { it.groupPath }
                                .filter { it.isNotBlank() && it != "/" }
                                .distinct()
                                .sorted(),
                        )
                    }
                } else {
                    when (detail) {
                        ActiveVaultPasswordDetailState.None -> {
                            val readOnly = state.readOnly
                            val onAdd = onStartCreate
                            ActiveVaultList(
                                databaseName = state.databaseName,
                                read = read,
                                rows = rows,
                                notePreviews = notePreviews,
                                expandedStackKeys = expandedStackKeys,
                                onExpandedStackKeysChange = { expandedStackKeys = it },
                                query = query,
                                readOnly = readOnly,
                                settings = settings,
                                onQueryChange = onQueryChange,
                                onOpenDetail = onOpenDetail,
                                onLock = onLock,
                                onAdd = if (readOnly) null else onAdd,
                                onAddInGroup = onStartCreateInGroup,
                                onGroupSelectedForCreate = onGroupSelectedForCreate,
                                onStackCardModeSelected = onStackCardModeSelected,
                                onGroupModeSelected = onGroupModeSelected,
                                onPasswordCardDisplayModeSelected = onPasswordCardDisplayModeSelected,
                                onOpenCommonAccountTemplates = onOpenCommonAccountTemplates,
                                showStandaloneSettingsEntry = showStandaloneSettingsEntry,
                                onOpenStandaloneSettings = onOpenStandaloneSettings,
                                onToggleFavoriteRow = onToggleFavoriteRow,
                                onRequestDeleteRow = onRequestDeleteRow,
                                onFavoriteRows = onFavoriteRows,
                                onDeleteRows = onDeleteRows,
                                onApplyStackMode = onApplyStackMode,
                                onOpenHistory = onOpenHistory,
                                onOpenTrash = onOpenTrash,
                                onScanFidoQr = onScanFidoQr,
                                showCreateFab = showCreateFab,
                                databaseId = state.databaseId,
                                onRefreshKeePass = onRefreshKeePass,
                                onOpenKeePassNativeManager = onOpenKeePassNativeManager,
                                onOpenArchive = onOpenArchive,
                                onTopModulesOrderChange = onTopModulesOrderChange,
                                onQuickFilterItemsOrderChange = onQuickFilterItemsOrderChange,
                                onBackToTopVisibilityChange = onBackToTopVisibilityChange,
                                scrollToTopRequestKey = scrollToTopRequestKey,
                                onOpenPasskeyRow = onOpenPasskeyRow,
                                onOpenDatabaseSettings = { showDatabaseSettings = true },
                            )
                        }
                        is ActiveVaultPasswordDetailState.Loading -> ActiveVaultDetailFrame(
                            title = state.databaseName,
                            onBack = onCloseDetail,
                        ) {
                            Box(
                                Modifier.weight(1f).fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                        is ActiveVaultPasswordDetailState.Failed -> ActiveVaultDetailFailure(
                            failure = detail.failure,
                            onBack = onCloseDetail,
                        )
                        is ActiveVaultPasswordDetailState.Ready -> PasswordDetailContentSurface(
                            entry = detail.entry,
                            embeddedNotes = detail.embeddedNotes,
                            embeddedWallet = detail.embeddedWallet,
                            readOnly = state.readOnly,
                            settings = settings,
                            databaseName = state.databaseName,
                            onBack = onCloseDetail,
                            onEdit = onStartEdit,
                            onDelete = onRequestDelete,
                            onToggleFavorite = onToggleFavorite,
                            isFavorite = ActiveVaultContentFields.isFavorite(detail.entry),
                            onAttachmentsChanged = onAttachmentsChanged,
                        )
                    }
                }

                when (writeState) {
                    is ActiveVaultPasswordWriteUiState.DeleteConfirm -> DeleteConfirmDialog(
                        state = writeState,
                        onConfirm = onConfirmDelete,
                        onDismiss = onCancelDelete,
                    )
                    is ActiveVaultPasswordWriteUiState.Feedback -> WriteFeedbackDialog(
                        state = writeState,
                        onRetry = onRetry,
                        onDismiss = onDismissFeedback,
                    )
                    else -> Unit
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
/**
 * Write surfaces shared by the dedicated password pane and the VaultV2 tab.
 *
 * Rendering the editor/dialogs from the same state keeps both entry points in
 * sync instead of letting overview-driven add/edit/delete become no-ops.
 */
/**
 * Original password create page over the active-vault writer.
 *
 * The legacy editor owns layout, validation, app binding, OTP and custom
 * fields; only the commit target is the active KDBX instead of Room.
 */
@Composable
private fun ActiveVaultOriginalCreateEditor(
    databaseId: Long,
    groupPath: String,
    passwordViewModel: PasswordViewModel,
    totpViewModel: TotpViewModel?,
    localKeePassViewModel: LocalKeePassViewModel?,
    onCancel: () -> Unit,
    onCreate: (ActiveVaultPasswordDraft, (VaultWriteOutcome) -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    AddEditPasswordScreen(
        viewModel = passwordViewModel,
        totpViewModel = totpViewModel,
        localKeePassViewModel = localKeePassViewModel,
        passwordId = null,
        initialStorageExplicit = true,
        initialKeePassDatabaseId = databaseId,
        initialKeePassGroupPath = groupPath.takeIf { it.isNotBlank() },
        onNavigateBack = onCancel,
        activeVaultCreate = { request, complete ->
            onCreate(request.toActiveVaultDraft(groupPath)) { result ->
                val saved = result is VaultWriteOutcome.Committed
                val entryUuid = (result as? VaultWriteOutcome.Committed)
                    ?.contentId?.nativeUuid
                if (saved && entryUuid != null && request.attachments.isNotEmpty()) {
                    scope.launch {
                        val uploaded = uploadActiveVaultAttachments(
                            context = context,
                            entryUuid = entryUuid,
                            attachments = request.attachments,
                            walletAssets = request.walletAssets,
                        )
                        complete(uploaded)
                    }
                } else {
                    complete(saved)
                }
            }
        },
        activeVaultGroupPath = groupPath,
        activeVaultDatabaseId = databaseId,
    )
}

/**
 * Original password editor over the active-vault update writer.
 *
 * The same page used for creation is reused for editing so attachment drafts,
 * templates, custom icons, embedded content and security analysis do not
 * disappear when an existing entry is opened.
 */
@Composable
private fun ActiveVaultOriginalEditEditor(
    databaseId: Long,
    databaseName: String,
    draft: ActiveVaultPasswordEditorDraft,
    passwordViewModel: PasswordViewModel,
    totpViewModel: TotpViewModel?,
    localKeePassViewModel: LocalKeePassViewModel?,
    onCancel: () -> Unit,
    onUpdate: (String, ActiveVaultPasswordDraft, (VaultWriteOutcome) -> Unit) -> Unit,
) {
    val uiKey = draft.uiKey ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val initialDraft = takagi.ru.monica.ui.screens.AddEditPasswordInitialDraft(
        title = draft.title,
        website = PasswordWebsiteCodec.encode(listOf(draft.url) + draft.additionalUrls),
        username = draft.userName,
        password = draft.password,
        appPackageName = draft.appPackageName,
        appName = draft.appName,
        notes = draft.notes,
        favorite = draft.favorite,
        customFields = draft.customFields.map { field ->
            takagi.ru.monica.data.CustomFieldDraft(
                title = field.title,
                value = field.value,
                isProtected = field.isProtected,
            )
        },
        otp = draft.otp?.let { otp ->
            takagi.ru.monica.ui.screens.PasswordEditorOtpConfig(
                secret = otp.secret,
                issuer = otp.issuer,
                accountName = otp.accountName,
                period = otp.period,
                digits = otp.digits,
                algorithm = otp.algorithm,
                otpType = otp.otpType,
                counter = otp.counter,
                pin = otp.pin,
            )
        },
    )
    AddEditPasswordScreen(
        viewModel = passwordViewModel,
        totpViewModel = totpViewModel,
        localKeePassViewModel = localKeePassViewModel,
        passwordId = null,
        initialDraft = initialDraft,
        initialStorageExplicit = true,
        initialKeePassDatabaseId = databaseId,
        initialKeePassGroupPath = draft.groupPath.takeIf { it.isNotBlank() },
        onNavigateBack = onCancel,
        activeVaultUpdate = { request, complete ->
            onUpdate(
                uiKey,
                request.toActiveVaultDraft(draft.groupPath, draft),
            ) { result ->
                val saved = result is VaultWriteOutcome.Committed
                val entryUuid = (result as? VaultWriteOutcome.Committed)
                    ?.contentId?.nativeUuid
                if (saved && entryUuid != null && request.attachments.isNotEmpty()) {
                    scope.launch {
                        val uploaded = uploadActiveVaultAttachments(
                            context = context,
                            entryUuid = entryUuid,
                            attachments = request.attachments,
                            walletAssets = request.walletAssets,
                        )
                        complete(uploaded)
                    }
                } else {
                    complete(saved)
                }
            }
        },
        activeVaultOriginalCustomFieldTitles = draft.customFields.map { it.title }.toSet(),
        activeVaultOriginalOtpPresent = draft.otp != null,
        activeVaultGroupPath = draft.groupPath,
        activeVaultDatabaseId = databaseId,
    )
}

private fun takagi.ru.monica.ui.screens.PasswordEditorCreateRequest.toActiveVaultDraft(
    groupPath: String,
    base: ActiveVaultPasswordEditorDraft? = null,
): ActiveVaultPasswordDraft = ActiveVaultPasswordDraft(
    kind = ActiveVaultWritableKind.PASSWORD,
    title = title,
    userName = userName,
    password = password,
    url = urls.firstOrNull().orEmpty(),
    additionalUrls = urls.drop(1),
    notes = notes,
    groupPath = groupPath.takeIf { it.isNotBlank() },
    appName = appName,
    appPackageName = appPackageName,
    customIconUuid = base?.customIconUuid,
    customFields = customFields,
    removedCustomFields = removedCustomFields,
    otp = otp?.let {
        ActiveVaultOtpDraft(
            secret = it.secret,
            issuer = it.issuer,
            accountName = it.accountName,
            period = it.period,
            digits = it.digits,
            algorithm = it.algorithm,
            otpType = it.otpType,
            counter = it.counter,
            pin = it.pin,
        )
    },
    clearOtp = clearOtp,
    favorite = favorite,
)

private suspend fun uploadActiveVaultAttachments(
    context: android.content.Context,
    entryUuid: String,
    attachments: List<takagi.ru.monica.attachments.ui.AttachmentPendingDraft>,
    walletAssets: List<takagi.ru.monica.ui.screens.PasswordEditorAsset>,
): Boolean = withContext(Dispatchers.IO) {
    var allSaved = true
    for (attachment in attachments) {
        val bytes = runCatching {
            context.contentResolver.openInputStream(attachment.uri)?.use { it.readBytes() }
        }.getOrNull()
        if (bytes == null) {
            allSaved = false
            continue
        }
        allSaved = uploadActiveVaultAttachment(
            entryUuid = entryUuid,
            fileName = attachment.fileName,
            bytes = bytes,
        ) && allSaved
        bytes.fill(0)
    }
    for (asset in walletAssets) {
        val bytes = runCatching {
            asset.openStream().use { it.readBytes() }
        }.getOrNull()
        if (bytes == null) {
            allSaved = false
            continue
        }
        allSaved = uploadActiveVaultAttachment(
            entryUuid = entryUuid,
            fileName = asset.fileName,
            bytes = bytes,
        ) && allSaved
        bytes.fill(0)
    }
    allSaved
}

private suspend fun uploadActiveVaultAttachment(
    entryUuid: String,
    fileName: String,
    bytes: ByteArray,
): Boolean {
    val result = runCatching {
        ActiveVaultAttachmentBridge.upload(
            entryUuid = entryUuid,
            fileName = fileName,
            bytes = bytes,
            memoryProtection = true,
        )
    }.getOrNull()
    return result is VaultWriteOutcome.Committed
}

@Composable
internal fun ActiveVaultPasswordWriteOverlay(
    writeState: ActiveVaultPasswordWriteUiState,
    databaseName: String,
    onDraftChange: (ActiveVaultPasswordEditorDraft) -> Unit,
    onSave: () -> Unit,
    onCancelEditor: () -> Unit,
    onConfirmDelete: () -> Unit,
    onCancelDelete: () -> Unit,
    onRetry: () -> Unit,
    onDismissFeedback: () -> Unit,
    onScanOtpQr: (() -> Unit)? = null,
    pendingOtpQrResult: String? = null,
    onConsumePendingOtpQrResult: () -> Unit = {},
    groupPaths: List<String> = emptyList(),
    databaseId: Long? = null,
    passwordViewModel: PasswordViewModel? = null,
    totpViewModel: TotpViewModel? = null,
    localKeePassViewModel: LocalKeePassViewModel? = null,
    onCreateFromOriginalEditor: ((
        ActiveVaultPasswordDraft,
        (VaultWriteOutcome) -> Unit,
    ) -> Unit)? = null,
    onUpdateFromOriginalEditor: ((
        String,
        ActiveVaultPasswordDraft,
        (VaultWriteOutcome) -> Unit,
    ) -> Unit)? = null,
) {
    when (writeState) {
        ActiveVaultPasswordWriteUiState.Idle -> Unit
        is ActiveVaultPasswordWriteUiState.Editing ->
            if (writeState.draft.kind == ActiveVaultPasswordEditorKind.CREATE &&
                databaseId != null &&
                passwordViewModel != null &&
                onCreateFromOriginalEditor != null
            ) {
                ActiveVaultOriginalCreateEditor(
                    databaseId = databaseId,
                    groupPath = writeState.draft.groupPath,
                    passwordViewModel = passwordViewModel,
                    totpViewModel = totpViewModel,
                    localKeePassViewModel = localKeePassViewModel,
                    onCancel = onCancelEditor,
                    onCreate = onCreateFromOriginalEditor,
                )
            } else if (writeState.draft.kind == ActiveVaultPasswordEditorKind.EDIT &&
                databaseId != null &&
                passwordViewModel != null &&
                onUpdateFromOriginalEditor != null
            ) {
                ActiveVaultOriginalEditEditor(
                    databaseId = databaseId,
                    databaseName = databaseName,
                    draft = writeState.draft,
                    passwordViewModel = passwordViewModel,
                    totpViewModel = totpViewModel,
                    localKeePassViewModel = localKeePassViewModel,
                    onCancel = onCancelEditor,
                    onUpdate = onUpdateFromOriginalEditor,
                )
            } else {
                PasswordEditorSurface(
                    isEditing = writeState.draft.kind == ActiveVaultPasswordEditorKind.EDIT,
                    databaseName = databaseName,
                    draft = writeState.draft,
                    saving = writeState.saving,
                    onDraftChange = onDraftChange,
                    onSave = onSave,
                    onCancel = onCancelEditor,
                    onScanOtpQr = onScanOtpQr,
                    pendingQrResult = pendingOtpQrResult,
                    onConsumePendingQrResult = onConsumePendingOtpQrResult,
                    groupPaths = groupPaths,
                )
            }
        is ActiveVaultPasswordWriteUiState.DeleteConfirm -> DeleteConfirmDialog(
            state = writeState,
            onConfirm = onConfirmDelete,
            onDismiss = onCancelDelete,
        )
        is ActiveVaultPasswordWriteUiState.Feedback -> WriteFeedbackDialog(
            state = writeState,
            onRetry = onRetry,
            onDismiss = onDismissFeedback,
        )
    }
}

@Composable
private fun ActiveVaultList(
    databaseName: String,
    rows: List<ActiveVaultContentIndexRow>,
    notePreviews: Map<Long, String>,
    expandedStackKeys: List<String>,
    onExpandedStackKeysChange: (List<String>) -> Unit,
    query: String,
    readOnly: Boolean,
    settings: AppSettings,
    onQueryChange: (String) -> Unit,
    onOpenDetail: (String) -> Unit,
    onLock: () -> Unit,
    onAdd: (() -> Unit)?,
    onAddInGroup: ((String?) -> Unit)? = null,
    onGroupSelectedForCreate: (String?) -> Unit = {},
    onStackCardModeSelected: (StackCardMode) -> Unit,
    onGroupModeSelected: (String) -> Unit,
    onPasswordCardDisplayModeSelected: (PasswordCardDisplayMode) -> Unit,
    onOpenCommonAccountTemplates: (() -> Unit)?,
    showStandaloneSettingsEntry: Boolean,
    onOpenStandaloneSettings: (() -> Unit)?,
    onToggleFavoriteRow: (String) -> Unit,
    onRequestDeleteRow: (String, String) -> Unit,
    onFavoriteRows: (Collection<String>, Boolean) -> Unit,
    onDeleteRows: (Collection<String>) -> Unit,
    onApplyStackMode: (Collection<String>, ManualStackDialogMode) -> Unit,
    onOpenHistory: () -> Unit,
    onOpenTrash: () -> Unit,
    onScanFidoQr: (() -> Unit)?,
    showCreateFab: Boolean = false,
    databaseId: Long? = null,
    onRefreshKeePass: (() -> Unit)? = null,
    onOpenKeePassNativeManager: (() -> Unit)? = null,
    onOpenArchive: (() -> Unit)? = null,
    onTopModulesOrderChange: ((List<takagi.ru.monica.data.PasswordListTopModule>) -> Unit)? = null,
    onQuickFilterItemsOrderChange: ((List<takagi.ru.monica.data.PasswordListQuickFilterItem>) -> Unit)? = null,
    onBackToTopVisibilityChange: (Boolean) -> Unit = {},
    scrollToTopRequestKey: Int = 0,
    onOpenPasskeyRow: ((ActiveVaultContentIndexRow) -> Unit)? = null,
    onOpenDatabaseSettings: (() -> Unit)? = null,
    read: ActiveVaultHomeReadCoordinator,
) {
    var selectedGroup by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(selectedGroup) {
        onGroupSelectedForCreate(selectedGroup)
    }
    var selectedQuickFilterNames by remember { mutableStateOf(emptyList<String>()) }
    var selectedHandles by remember { mutableStateOf(emptyList<String>()) }
    var recentHandles by remember { mutableStateOf(emptyList<String>()) }
    var groupCoverByKey by remember { mutableStateOf(emptyMap<String, String>()) }
    var isSearchExpanded by remember { mutableStateOf(query.isNotBlank()) }
    var showCategoryMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showDisplayOptionsSheet by remember { mutableStateOf(false) }
    var showBulkDeleteConfirm by remember { mutableStateOf(false) }
    var showStackModeDialog by remember { mutableStateOf(false) }
    var selectedStackMode by remember { mutableStateOf(ManualStackDialogMode.STACK) }
    val haptic = rememberHapticFeedback()
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val stackCardModeEnum = remember(settings.stackCardMode) {
        StackCardMode.fromStorageValue(settings.stackCardMode)
    }
    val effectiveGroupMode = settings.passwordGroupMode
    val matchMode = settings.passwordWebsiteStackMatchMode

    var shouldShowBackToTop by remember { mutableStateOf(false) }
    var lastHandledScrollToTopRequestKey by remember { mutableIntStateOf(scrollToTopRequestKey) }
    var previousStackCardMode by remember { mutableStateOf<StackCardMode?>(null) }
    var previousGroupMode by remember { mutableStateOf<String?>(null) }

    // A stack-mode switch changes the row model; reset the old scroll position so
    // the list starts from its first entry in the newly selected mode.
    LaunchedEffect(stackCardModeEnum) {
        val previous = previousStackCardMode
        previousStackCardMode = stackCardModeEnum
        if (previous != null && previous != stackCardModeEnum) {
            onExpandedStackKeysChange(emptyList())
            listState.scrollToItem(0)
        }
    }

    // A grouping-mode switch rebuilds every stack key. Keeping the previous row
    // index would land on an unrelated group, so show the first group instead.
    LaunchedEffect(effectiveGroupMode) {
        val previous = previousGroupMode
        previousGroupMode = effectiveGroupMode
        if (previous != null && previous != effectiveGroupMode) {
            onExpandedStackKeysChange(emptyList())
            listState.scrollToItem(0)
        }
    }

    val backToTopEstimatedScrollPx by remember(listState) {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val viewportHeight = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset)
                .coerceAtLeast(1)
            val firstVisibleItemSize =
                layoutInfo.visibleItemsInfo.firstOrNull()?.size?.coerceAtLeast(1)
                    ?: viewportHeight
            (listState.firstVisibleItemIndex * firstVisibleItemSize) +
                listState.firstVisibleItemScrollOffset
        }
    }
    val backToTopViewportHeight by remember(listState) {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).coerceAtLeast(1)
        }
    }

    LaunchedEffect(backToTopEstimatedScrollPx, backToTopViewportHeight) {
        val viewportHeight = backToTopViewportHeight
        val showThreshold = viewportHeight * 2
        val hideThreshold = (viewportHeight * 1.6f).toInt()
        shouldShowBackToTop = if (shouldShowBackToTop) {
            listState.firstVisibleItemIndex > 0 || backToTopEstimatedScrollPx >= hideThreshold
        } else {
            backToTopEstimatedScrollPx >= showThreshold
        }
    }

    LaunchedEffect(shouldShowBackToTop) {
        onBackToTopVisibilityChange(shouldShowBackToTop)
    }

    DisposableEffect(listState) {
        onDispose {
            onBackToTopVisibilityChange(false)
        }
    }

    LaunchedEffect(scrollToTopRequestKey) {
        if (scrollToTopRequestKey > lastHandledScrollToTopRequestKey) {
            try {
                listState.animateScrollToItem(index = 0)
            } finally {
                lastHandledScrollToTopRequestKey = scrollToTopRequestKey
            }
        }
    }

    val distinctGroups = remember(rows) {
        rows.map { it.groupPath }.filter { it.isNotBlank() && it != "/" }.distinct().sorted()
    }
    val keepassGroupInfos = remember(distinctGroups) {
        distinctGroups.map { path ->
            takagi.ru.monica.utils.KeePassGroupInfo(
                name = path.substringAfterLast('/').ifBlank { path },
                path = path,
                uuid = null,
            )
        }
    }
    val quickFolderSourceEntries = remember(rows) {
        rows.map { row ->
            PasswordEntry(
                id = ActiveVaultPresentationIdentity.handleFor(row.uiKey),
                title = row.title,
                website = "",
                username = "",
                password = "",
                keepassDatabaseId = row.id.databaseId,
                keepassGroupPath = row.groupPath,
            )
        }
    }
    val activeCategoryFilter: CategoryFilter = if (selectedGroup != null) {
        CategoryFilter.KeePassGroupFilter(databaseId = databaseId ?: 0L, groupPath = selectedGroup!!)
    } else {
        CategoryFilter.KeePassDatabase(databaseId = databaseId ?: 0L)
    }
    val quickFolderShortcuts = remember(
        context,
        databaseId,
        selectedGroup,
        keepassGroupInfos,
        quickFolderSourceEntries,
        query,
    ) {
        if (databaseId == null) {
            emptyList()
        } else if (selectedGroup == null) {
            buildKeePassDatabaseQuickFolderShortcuts(
                context = context,
                databaseId = databaseId,
                keepassGroups = keepassGroupInfos,
                allPasswords = quickFolderSourceEntries,
                isSearchActive = query.isNotBlank(),
            )
        } else {
            val currentPath = selectedGroup!!.trim('/').trim()
            val parentPath = currentPath.substringBeforeLast('/', missingDelimiterValue = "")
            val backTarget = if (parentPath.isBlank()) {
                CategoryFilter.KeePassDatabase(databaseId)
            } else {
                CategoryFilter.KeePassGroupFilter(databaseId, parentPath)
            }
            listOf(
                PasswordQuickFolderShortcut(
                    key = "back_keepass_${databaseId}_$currentPath",
                    title = context.getString(R.string.password_list_quick_folder_back),
                    subtitle = context.getString(R.string.password_list_quick_folder_back_subtitle),
                    isBack = true,
                    targetFilter = backTarget,
                    passwordCount = null,
                )
            ) + buildKeePassGroupQuickFolderShortcuts(
                context = context,
                databaseId = databaseId,
                currentPath = currentPath,
                keepassGroups = keepassGroupInfos,
                allPasswords = quickFolderSourceEntries,
                isSearchActive = query.isNotBlank(),
            )
        }
    }
    fun projectedRow(row: ActiveVaultContentIndexRow): PasswordEntry =
        ActiveVaultPasswordProjection.toListEntry(
            row,
            notePreviews[ActiveVaultPresentationIdentity.handleFor(row.uiKey)].orEmpty(),
        )

    fun rowGroupKey(row: ActiveVaultContentIndexRow): String =
        row.forcedStackGroupKey() ?: if (effectiveGroupMode == "none") {
            row.uiKey
        } else {
            getGroupKeyForMode(projectedRow(row), effectiveGroupMode, matchMode)
        }
    val selectedQuickFilters = remember(selectedQuickFilterNames) {
        selectedQuickFilterNames.mapNotNullTo(linkedSetOf()) { name ->
            PasswordListQuickFilterItem.entries.firstOrNull { it.name == name }
        }
    }
    val configuredQuickFilters = remember(
        settings.passwordListQuickFilterItems,
        settings.passwordPageVisibleContentTypes,
    ) {
        settings.passwordListQuickFilterItems
            .filter { item -> shouldShowQuickFilterItem(item, settings.passwordPageVisibleContentTypes) }
            .filter { item -> item.isSupportedByActiveList() }
    }
    val aggregateVisibleTypes = remember(rows) {
        rows.mapNotNull { row -> row.toPasswordPageContentType() }.distinct()
    }
    var aggregateSelectedTypes by remember(aggregateVisibleTypes) {
        mutableStateOf(aggregateVisibleTypes.toSet())
    }
    val filteredRows = remember(
        rows,
        selectedGroup,
        selectedQuickFilters,
        notePreviews,
        effectiveGroupMode,
        matchMode,
        stackCardModeEnum,
        aggregateSelectedTypes,
    ) {
        var result = if (selectedGroup == null) {
            rows
        } else {
            rows.filter { it.groupPath == selectedGroup }
        }
        if (aggregateSelectedTypes.isNotEmpty()) {
            result = result.filter { row ->
                row.toPasswordPageContentType()?.let { it in aggregateSelectedTypes } ?: true
            }
        }
        selectedQuickFilters.forEach { filter ->
            result = when (filter) {
                PasswordListQuickFilterItem.FAVORITE -> result.filter { it.isFavorite }
                PasswordListQuickFilterItem.TWO_FA -> result.filter { it.otpAvailable }
                PasswordListQuickFilterItem.NOTES -> result.filter {
                    notePreviews[ActiveVaultPresentationIdentity.handleFor(it.uiKey)]
                        ?.isNotBlank() == true
                }
                PasswordListQuickFilterItem.UNCATEGORIZED -> result.filter {
                    it.groupPath.isBlank() || it.groupPath == "/"
                }
                PasswordListQuickFilterItem.PASSKEY ->
                    result.filter { it.kind == ActiveVaultContentKind.PASSKEY }
                PasswordListQuickFilterItem.ATTACHMENTS -> result.filter { it.hasAttachments }
                PasswordListQuickFilterItem.CARD_WALLET -> result.filter {
                    it.kind in ACTIVE_WALLET_KINDS
                }
                PasswordListQuickFilterItem.NOTE ->
                    result.filter { it.kind == ActiveVaultContentKind.NOTE }
                PasswordListQuickFilterItem.MANUAL_STACK_ONLY ->
                    result.filter { !it.manualStackGroupId.isNullOrBlank() }
                PasswordListQuickFilterItem.NEVER_STACK ->
                    result.filter { it.neverStack }
                PasswordListQuickFilterItem.UNSTACKED -> {
                    if (stackCardModeEnum == StackCardMode.AUTO) {
                        val autoCandidates = result.filter { it.manualStackGroupId.isNullOrBlank() }
                        val counts = autoCandidates.groupingBy(::rowGroupKey).eachCount()
                        autoCandidates.filter { counts[rowGroupKey(it)] == 1 }
                    } else {
                        result
                    }
                }
                else -> result
            }
        }
        result
    }
    val recentRows = remember(recentHandles, rows) {
        recentHandles.mapNotNull { handle -> rows.firstOrNull { it.uiKey == handle } }
    }
    val selectedHandleSet = remember(selectedHandles) { selectedHandles.toSet() }
    val isSelectionMode = selectedHandleSet.isNotEmpty()
    LaunchedEffect(filteredRows) {
        if (selectedHandles.isNotEmpty()) {
            val visibleKeys = filteredRows.mapTo(hashSetOf()) { it.uiKey }
            val retained = selectedHandles.filter { it in visibleKeys }
            if (retained.size != selectedHandles.size) {
                selectedHandles = retained
            }
        }
    }
    val tickerMillis = takagi.ru.monica.ui.rememberTotpTickerMillis(true)
    val nowSeconds = tickerMillis / 1000L
    val otpOverrides = remember(
        filteredRows,
        nowSeconds,
        settings.totpTimeOffset,
        settings.passwordCardShowAuthenticator,
    ) {
        if (!settings.passwordCardShowAuthenticator) {
            emptyMap()
        } else {
            buildMap {
                filteredRows.forEach { row ->
                    if (!row.otpAvailable) return@forEach
                    val code = read.otpCode(
                        row.uiKey,
                        nowSeconds,
                        settings.totpTimeOffset,
                    )
                    if (code is ActiveVaultOtpCode.Available) {
                        val period = code.periodSeconds.coerceAtLeast(1)
                        val progress = ((period - code.remainingSeconds).toFloat() / period)
                            .coerceIn(0f, 1f)
                        put(
                            ActiveVaultPresentationIdentity.handleFor(row.uiKey),
                            PasswordAuthenticatorDisplayState(
                                code = code.code,
                                remainingSeconds = code.remainingSeconds,
                                progress = progress,
                                periodSeconds = period,
                            ),
                        )
                    }
                }
            }
        }
    }
    val density = LocalDensity.current
    val searchTriggerDistance = with(density) { PullSearchDefaults.TriggerDistance.toPx() }
    val pullSearch = rememberPullToSearchState(
        isSearchExpanded = isSearchExpanded,
        searchTriggerDistance = searchTriggerDistance,
        maxDragDistance = with(density) { 100.dp.toPx() },
        onSearchTriggered = { isSearchExpanded = true },
    )

    BackHandler(enabled = isSearchExpanded) {
        isSearchExpanded = false
        onQueryChange("")
    }

    if (showDisplayOptionsSheet) {
        PasswordDisplayOptionsSheet(
            stackCardMode = stackCardModeEnum,
            groupMode = settings.passwordGroupMode,
            passwordCardDisplayMode = settings.passwordCardDisplayMode,
            onDismiss = { showDisplayOptionsSheet = false },
            onStackCardModeSelected = onStackCardModeSelected,
            onGroupModeSelected = onGroupModeSelected,
            onPasswordCardDisplayModeSelected = onPasswordCardDisplayModeSelected,
        )
    }

    fun isQuickFilterSelected(item: takagi.ru.monica.data.PasswordListQuickFilterItem): Boolean =
        item in selectedQuickFilters

    fun setQuickFilterSelected(item: takagi.ru.monica.data.PasswordListQuickFilterItem, selected: Boolean) {
        selectedQuickFilterNames = if (selected) {
            (selectedQuickFilterNames + item.name).distinct()
        } else {
            selectedQuickFilterNames - item.name
        }
    }

    fun applyCategoryFilter(filter: CategoryFilter) {
        when (filter) {
            is CategoryFilter.All, is CategoryFilter.KeePassDatabase -> {
                selectedGroup = null
            }
            is CategoryFilter.KeePassGroupFilter -> {
                selectedGroup = filter.groupPath
            }
            is CategoryFilter.KeePassDatabaseStarred -> {
                setQuickFilterSelected(PasswordListQuickFilterItem.FAVORITE, true)
            }
            is CategoryFilter.KeePassDatabaseUncategorized -> {
                setQuickFilterSelected(PasswordListQuickFilterItem.UNCATEGORIZED, true)
            }
            else -> Unit
        }
    }

    var passwordHeaderHeightPx by remember { mutableIntStateOf(0) }
    val passwordHeaderHeight = with(density) { passwordHeaderHeightPx.toDp() }

    fun openRow(row: ActiveVaultContentIndexRow) {
        recentHandles = (listOf(row.uiKey) + recentHandles.filterNot { it == row.uiKey })
            .take(8)
        if (row.kind == ActiveVaultContentKind.PASSKEY && onOpenPasskeyRow != null) {
            onOpenPasskeyRow(row)
        } else {
            onOpenDetail(row.uiKey)
        }
    }

    val passwordQuickAccessFooter: (@Composable () -> Unit)? = if (
        settings.passwordListQuickAccessEnabled && recentRows.isNotEmpty()
    ) {
        {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.password_quick_access_recent),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                recentRows.forEach { row ->
                    FilterChip(
                        selected = false,
                        onClick = { openRow(row) },
                        label = {
                            Text(
                                PasswordWebsiteCodec.formatDisplayTitle(row.title, row.url)
                                    .ifBlank { stringResource(R.string.untitled) },
                                maxLines = 1,
                            )
                        },
                    )
                }
            }
        }
    } else {
        null
    }

    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            fun toggleSelection(uiKey: String) {
                haptic.performSuccess()
                selectedHandles = if (uiKey in selectedHandleSet) {
                    selectedHandles - uiKey
                } else {
                    selectedHandles + uiKey
                }
            }

            fun selectAllVisible() {
                haptic.performSuccess()
                selectedHandles = filteredRows.map { it.uiKey }
            }

            val topModules = settings.passwordListTopModulesOrder
            topModules.forEach { module ->
                when (module) {
                    PasswordListTopModule.QUICK_FOLDERS -> {
                        if (settings.passwordListCategoryQuickFiltersEnabled && quickFolderShortcuts.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                quickFolderShortcuts.forEach { shortcut ->
                                    MonicaExpressiveFilterChip(
                                        selected = shortcut.targetFilter == activeCategoryFilter,
                                        onClick = { applyCategoryFilter(shortcut.targetFilter) },
                                        label = shortcut.title,
                                        leadingIcon = if (shortcut.isBack) {
                                            Icons.AutoMirrored.Filled.KeyboardArrowLeft
                                        } else {
                                            Icons.Default.Folder
                                        },
                                    )
                                }
                            }
                        }
                    }
                    PasswordListTopModule.QUICK_FILTERS -> {
                        if (settings.passwordListQuickFiltersEnabled && configuredQuickFilters.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                configuredQuickFilters.forEach { item ->
                                    PasswordQuickFilterChipItem(
                                        item = item,
                                        categoryEditMode = false,
                                        quickFilterFavorite = isQuickFilterSelected(PasswordListQuickFilterItem.FAVORITE),
                                        onQuickFilterFavoriteChange = {
                                            setQuickFilterSelected(PasswordListQuickFilterItem.FAVORITE, it)
                                        },
                                        quickFilter2fa = isQuickFilterSelected(PasswordListQuickFilterItem.TWO_FA),
                                        onQuickFilter2faChange = {
                                            setQuickFilterSelected(PasswordListQuickFilterItem.TWO_FA, it)
                                        },
                                        quickFilterNotes = isQuickFilterSelected(PasswordListQuickFilterItem.NOTES),
                                        onQuickFilterNotesChange = {
                                            setQuickFilterSelected(PasswordListQuickFilterItem.NOTES, it)
                                        },
                                        quickFilterPasskey = isQuickFilterSelected(PasswordListQuickFilterItem.PASSKEY),
                                        onQuickFilterPasskeyChange = {
                                            setQuickFilterSelected(PasswordListQuickFilterItem.PASSKEY, it)
                                        },
                                        quickFilterBoundNote = isQuickFilterSelected(PasswordListQuickFilterItem.NOTE),
                                        onQuickFilterBoundNoteChange = {
                                            setQuickFilterSelected(PasswordListQuickFilterItem.NOTE, it)
                                        },
                                        quickFilterAttachments = isQuickFilterSelected(PasswordListQuickFilterItem.ATTACHMENTS),
                                        onQuickFilterAttachmentsChange = {
                                            setQuickFilterSelected(PasswordListQuickFilterItem.ATTACHMENTS, it)
                                        },
                                        quickFilterUncategorized = isQuickFilterSelected(PasswordListQuickFilterItem.UNCATEGORIZED),
                                        onQuickFilterUncategorizedChange = {
                                            setQuickFilterSelected(PasswordListQuickFilterItem.UNCATEGORIZED, it)
                                        },
                                        quickFilterLocalOnly = isQuickFilterSelected(PasswordListQuickFilterItem.LOCAL_ONLY),
                                        onQuickFilterLocalOnlyChange = {
                                            setQuickFilterSelected(PasswordListQuickFilterItem.LOCAL_ONLY, it)
                                        },
                                        quickFilterManualStackOnly = isQuickFilterSelected(PasswordListQuickFilterItem.MANUAL_STACK_ONLY),
                                        onQuickFilterManualStackOnlyChange = {
                                            setQuickFilterSelected(PasswordListQuickFilterItem.MANUAL_STACK_ONLY, it)
                                        },
                                        quickFilterNeverStack = isQuickFilterSelected(PasswordListQuickFilterItem.NEVER_STACK),
                                        onQuickFilterNeverStackChange = {
                                            setQuickFilterSelected(PasswordListQuickFilterItem.NEVER_STACK, it)
                                        },
                                        quickFilterUnstacked = isQuickFilterSelected(PasswordListQuickFilterItem.UNSTACKED),
                                        onQuickFilterUnstackedChange = {
                                            setQuickFilterSelected(PasswordListQuickFilterItem.UNSTACKED, it)
                                        },
                                        aggregateSelectedTypes = aggregateSelectedTypes,
                                        aggregateVisibleTypes = aggregateVisibleTypes,
                                        onToggleAggregateType = { type ->
                                            aggregateSelectedTypes = if (type in aggregateSelectedTypes) {
                                                aggregateSelectedTypes - type
                                            } else {
                                                aggregateSelectedTypes + type
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }


            Box(Modifier.fillMaxSize()) {
                PullSearchHint(
                    currentOffset = pullSearch.currentOffset,
                    triggerDistance = searchTriggerDistance,
                    modifier = Modifier.padding(top = passwordHeaderHeight),
                )
                if (filteredRows.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .offset { IntOffset(0, pullSearch.currentOffset.toInt()) }
                            .then(pullSearch.gestureModifier)
                            .testTag(TAG_PASSWORD_EMPTY),
                        contentAlignment = Alignment.Center,
                    ) {
                        PasswordListEmptyState(
                            message = PasswordListEmptyStateMessage(
                                titleRes = if (rows.isEmpty()) {
                                    R.string.no_passwords_saved
                                } else {
                                    R.string.no_results
                                },
                            )
                        )
                    }
                } else {
                    val entryByRow = remember(filteredRows, groupCoverByKey, notePreviews) {
                        filteredRows.associateWith {
                            ActiveVaultPasswordProjection.toListEntry(
                                it,
                                notePreviews[
                                    ActiveVaultPresentationIdentity.handleFor(it.uiKey)
                                ].orEmpty(),
                            )
                        }
                    }
                    val rowByHandle = remember(entryByRow) {
                        entryByRow.entries.associate { (row, entry) -> entry.id to row }
                    }
                    val projectEntry = { row: ActiveVaultContentIndexRow ->
                        entryByRow[row] ?: ActiveVaultPasswordProjection.toListEntry(
                            row,
                            notePreviews[
                                ActiveVaultPresentationIdentity.handleFor(row.uiKey)
                            ].orEmpty(),
                        )
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .offset { IntOffset(0, pullSearch.currentOffset.toInt()) }
                            .then(pullSearch.gestureModifier)
                            .pointerInput(expandedStackKeys) {
                                detectTapGestures(
                                    onTap = {
                                        if (expandedStackKeys.isNotEmpty()) {
                                            onExpandedStackKeysChange(emptyList())
                                        }
                                    },
                                )
                            }
                            .testTag(TAG_PASSWORD_LIST),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = passwordHeaderHeight + 8.dp, bottom = 112.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        val rowOrder = filteredRows.withIndex()
                            .associate { (index, row) -> row.uiKey to index }
                        val groupedRows = filteredRows.groupBy { row ->
                            row.forcedStackGroupKey() ?: if (effectiveGroupMode == "none") {
                                row.uiKey
                            } else {
                                val entry = projectEntry(row)
                                getGroupKeyForMode(entry, effectiveGroupMode, matchMode)
                            }
                        }
                        val orderedGroups = groupedRows.entries
                            .map { (groupKey, groupRows) ->
                                val coverKey = groupCoverByKey[groupKey]
                                    ?: groupRows.firstOrNull { it.isGroupCover }?.uiKey
                                // Keep the list's own order; only an explicit cover moves
                                // to the front so the collapsed stack leads with the first entry.
                                val orderedRows = if (coverKey == null) {
                                    groupRows
                                } else {
                                    val coverIndex = groupRows.indexOfFirst { it.uiKey == coverKey }
                                    if (coverIndex <= 0) {
                                        groupRows
                                    } else {
                                        listOf(groupRows[coverIndex]) +
                                            groupRows.filterIndexed { index, _ -> index != coverIndex }
                                    }
                                }
                                groupKey to orderedRows
                            }
                            .sortedWith(
                                compareByDescending<Pair<String, List<ActiveVaultContentIndexRow>>> {
                                    (_, groupRows) ->
                                    val favoriteBonus = if (groupRows.any { it.isFavorite }) 10 else 0
                                    favoriteBonus + if (groupRows.size > 1) 3 else 1
                                }.thenBy { (_, groupRows) ->
                                    groupRows.minOfOrNull {
                                        rowOrder[it.uiKey] ?: Int.MAX_VALUE
                                    } ?: Int.MAX_VALUE
                                }
                            )

                        val finalGroups = if (stackCardModeEnum == StackCardMode.ALWAYS_EXPANDED) {
                            // Expanded mode must read like the ungrouped list, so the
                            // first entry stays first instead of following group order.
                            filteredRows.map { row -> row.uiKey to listOf(row) }
                        } else {
                            orderedGroups
                        }

                        finalGroups.forEach { (groupKey, groupRows) ->
                                val coverKey = groupCoverByKey[groupKey]
                                    ?: groupRows.firstOrNull { it.isGroupCover }?.uiKey
                                if (groupRows.size <= 1) {
                                    val row = groupRows.first()
                                    val handle = ActiveVaultPresentationIdentity.handleFor(row.uiKey)
                                    item(key = row.uiKey) {
                                        ActiveVaultSingleRow(
                                            uiKey = row.uiKey,
                                            entry = projectEntry(row).copy(
                                                isFavorite = row.isFavorite,
                                                isGroupCover = coverKey == row.uiKey,
                                            ),
                                            settings = settings,
                                            isSelectionMode = isSelectionMode,
                                            isSelected = row.uiKey in selectedHandleSet,
                                            authenticatorOverride = otpOverrides[handle],
                                            onOpen = { openRow(row) },
                                            onToggleSelection = { toggleSelection(row.uiKey) },
                                            onRequestDelete = {
                                                onRequestDeleteRow(row.uiKey, row.title)
                                            },
                                            onToggleFavorite = {
                                                onToggleFavoriteRow(row.uiKey)
                                            },
                                            badge = row.passkeyBadge(),
                                        )
                                    }
                                    item(key = "spacer_${row.uiKey}") {
                                        Spacer(Modifier.height(12.dp))
                                    }
                                } else {
                                    item(key = "stack_$groupKey") {
                                        val entries = groupRows.map { row ->
                                            projectEntry(row).copy(
                                                isFavorite = row.isFavorite,
                                                isGroupCover = coverKey == row.uiKey,
                                            )
                                        }
                                        val displayTitle = when (effectiveGroupMode) {
                                            "folder" -> groupRows.first().groupPath
                                                .substringAfterLast('/')
                                                .substringAfterLast('\\')
                                                .ifBlank { "Root" }
                                            "note", "smart" -> notePreviews[
                                                ActiveVaultPresentationIdentity.handleFor(
                                                    groupRows.first().uiKey,
                                                )
                                            ].orEmpty().takeIf { it.isNotBlank() }
                                            else -> null
                                        }
                                        StackedPasswordGroup(
                                            passwords = entries,
                                            isExpanded = groupKey in expandedStackKeys,
                                            stackCardMode = stackCardModeEnum,
                                            displayTitle = displayTitle,
                                            onToggleExpand = {
                                                onExpandedStackKeysChange(
                                                    if (groupKey in expandedStackKeys) {
                                                        expandedStackKeys - groupKey
                                                    } else {
                                                        expandedStackKeys + groupKey
                                                    },
                                                )
                                            },
                                            onPasswordClick = { password ->
                                                val row = rowByHandle[password.id]
                                                if (row != null) {
                                                    if (isSelectionMode) {
                                                        toggleSelection(row.uiKey)
                                                    } else {
                                                        openRow(row)
                                                    }
                                                }
                                            },
                                            onSwipeLeft = { password ->
                                                rowByHandle[password.id]?.let { row ->
                                                    onRequestDeleteRow(row.uiKey, row.title)
                                                }
                                            },
                                            onSwipeRight = { password ->
                                                rowByHandle[password.id]?.let { row ->
                                                    toggleSelection(row.uiKey)
                                                }
                                            },
                                            onGroupSwipeRight = { passwords ->
                                                haptic.performSuccess()
                                                selectedHandles = (
                                                    selectedHandles + passwords.mapNotNull { password ->
                                                        rowByHandle[password.id]?.uiKey
                                                    }
                                                    ).distinct()
                                            },
                                            onToggleFavorite = { password ->
                                                rowByHandle[password.id]?.let { row ->
                                                    onToggleFavoriteRow(row.uiKey)
                                                }
                                            },
                                            onToggleGroupCover = { password ->
                                                rowByHandle[password.id]?.let { row ->
                                                    groupCoverByKey =
                                                        groupCoverByKey + (groupKey to row.uiKey)
                                                }
                                            },
                                            isSelectionMode = isSelectionMode,
                                            selectedPasswords = entries
                                                .filter { entry -> entry.id in rowByHandle }
                                                .filter { entry ->
                                                    rowByHandle[entry.id]?.uiKey in selectedHandleSet
                                                }
                                                .mapTo(linkedSetOf()) { it.id },
                                            onToggleSelection = { passwordId ->
                                                rowByHandle[passwordId]?.let { row ->
                                                    toggleSelection(row.uiKey)
                                                }
                                            },
                                            onOpenMultiPasswordDialog = { passwords ->
                                                passwords.firstOrNull()?.let { password ->
                                                    rowByHandle[password.id]?.let(::openRow)
                                                }
                                            },
                                            onLongClick = { password ->
                                                rowByHandle[password.id]?.let { row ->
                                                    toggleSelection(row.uiKey)
                                                }
                                            },
                                            iconCardsEnabled = settings.iconCardsEnabled &&
                                                settings.passwordPageIconEnabled,
                                            unmatchedIconHandlingStrategy =
                                                settings.unmatchedIconHandlingStrategy,
                                            passwordCardDisplayMode =
                                                settings.passwordCardDisplayMode,
                                            passwordCardDisplayFields =
                                                settings.passwordCardDisplayFields,
                                            showAuthenticator =
                                                settings.passwordCardShowAuthenticator,
                                            authenticatorOverrides = otpOverrides,
                                            badgeForPassword = { password ->
                                                rowByHandle[password.id]?.passkeyBadge()
                                            },
                                            hideOtherContentWhenAuthenticator =
                                                settings.passwordCardHideOtherContentWhenAuthenticator,
                                            totpTimeOffsetSeconds = settings.totpTimeOffset,
                                            smoothAuthenticatorProgress =
                                                settings.validatorSmoothProgress,
                                            enableSharedBounds = true,
                                        )
                                    }
                                    item(key = "spacer_$groupKey") {
                                        Spacer(Modifier.height(12.dp))
                                    }
                                }
                            }
                        item(key = PASSWORD_LIST_BOTTOM_SPACER_KEY) {
                            Spacer(Modifier.height(80.dp))
                        }
                    }
                }
            }
        }
        if (showStackModeDialog) {
            PasswordStackModeDialog(
                count = selectedHandles.size,
                mode = selectedStackMode,
                onModeChange = { selectedStackMode = it },
                onDismiss = { showStackModeDialog = false },
                onConfirm = {
                    val targets = selectedHandles
                    showStackModeDialog = false
                    selectedHandles = emptyList()
                    onApplyStackMode(targets, selectedStackMode)
                },
            )
        }
        if (showBulkDeleteConfirm) {
            AlertDialog(
                onDismissRequest = { showBulkDeleteConfirm = false },
                title = { Text(stringResource(R.string.delete)) },
                text = { Text(stringResource(R.string.vault_batch_delete_message)) },
                confirmButton = {
                    Button(
                        onClick = {
                            val targets = selectedHandles
                            showBulkDeleteConfirm = false
                            selectedHandles = emptyList()
                            onDeleteRows(targets)
                        },
                    ) {
                        Text(stringResource(R.string.delete))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showBulkDeleteConfirm = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                },
            )
        }
        if (!readOnly) {
            if (showCreateFab && onAdd != null) {
                FloatingActionButton(
                    onClick = {
                        onAddInGroup?.invoke(selectedGroup) ?: onAdd()
                    },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp)
                        .testTag(TAG_PASSWORD_ADD),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Icon(
                        imageVector = MonicaIcons.Action.add,
                        contentDescription = stringResource(R.string.kdx06b_add_password),
                    )
                }
            }
        }
        if (isSelectionMode) {
            SelectionActionBar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 12.dp, vertical = 16.dp),
                selectedCount = selectedHandles.size,
                onExit = { selectedHandles = emptyList() },
                onSelectAll = { selectedHandles = filteredRows.map { it.uiKey } },
                onFavorite = if (!readOnly) {{
                    onFavoriteRows(selectedHandles, true)
                    selectedHandles = emptyList()
                }} else null,
                onStack = if (!readOnly) {{
                    selectedStackMode = ManualStackDialogMode.STACK
                    showStackModeDialog = true
                }} else null,
                onDelete = if (!readOnly) {{ showBulkDeleteConfirm = true }} else null,
            )
        }

            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .onSizeChanged { passwordHeaderHeightPx = it.height }
            ) {
            PasswordListToolbarSurface(
                title = databaseName.ifBlank { "KeePass" },
                searchQuery = query,
                onSearchQueryChange = onQueryChange,
                isSearchExpanded = isSearchExpanded,
                onSearchExpandedChange = { isSearchExpanded = it },
                searchHint = stringResource(R.string.kdx06a_search_hint),
                readOnly = readOnly,
                onCategoryClick = { showCategoryMenu = true },
                onMoreClick = { showMoreMenu = true },
                modifier = Modifier.testTag(TAG_SEARCH),
                footer = passwordQuickAccessFooter,
                categoryMenuContent = {
                    PasswordFilterPanel(
                        expanded = showCategoryMenu,
                        onDismissRequest = { showCategoryMenu = false },
                    ) {
                        PasswordListCategoryChipMenu(
                            currentFilter = activeCategoryFilter,
                            keepassDatabases = listOf(
                                takagi.ru.monica.data.LocalKeePassDatabase(
                                    id = databaseId ?: 0L,
                                    name = databaseName.ifBlank { "mine" },
                                    filePath = "",
                                )
                            ),
                            mdbxDatabases = emptyList(),
                            bitwardenVaults = emptyList(),
                            configuredQuickFilterItems = configuredQuickFilters,
                            quickFilterFavorite = isQuickFilterSelected(takagi.ru.monica.data.PasswordListQuickFilterItem.FAVORITE),
                            onQuickFilterFavoriteChange = { setQuickFilterSelected(takagi.ru.monica.data.PasswordListQuickFilterItem.FAVORITE, it) },
                            quickFilter2fa = isQuickFilterSelected(takagi.ru.monica.data.PasswordListQuickFilterItem.TWO_FA),
                            onQuickFilter2faChange = { setQuickFilterSelected(takagi.ru.monica.data.PasswordListQuickFilterItem.TWO_FA, it) },
                            quickFilterNotes = isQuickFilterSelected(takagi.ru.monica.data.PasswordListQuickFilterItem.NOTES),
                            onQuickFilterNotesChange = { setQuickFilterSelected(takagi.ru.monica.data.PasswordListQuickFilterItem.NOTES, it) },
                            quickFilterPasskey = isQuickFilterSelected(takagi.ru.monica.data.PasswordListQuickFilterItem.PASSKEY),
                            onQuickFilterPasskeyChange = { setQuickFilterSelected(takagi.ru.monica.data.PasswordListQuickFilterItem.PASSKEY, it) },
                            quickFilterBoundNote = isQuickFilterSelected(takagi.ru.monica.data.PasswordListQuickFilterItem.NOTE),
                            onQuickFilterBoundNoteChange = { setQuickFilterSelected(takagi.ru.monica.data.PasswordListQuickFilterItem.NOTE, it) },
                            quickFilterAttachments = isQuickFilterSelected(takagi.ru.monica.data.PasswordListQuickFilterItem.ATTACHMENTS),
                            onQuickFilterAttachmentsChange = { setQuickFilterSelected(takagi.ru.monica.data.PasswordListQuickFilterItem.ATTACHMENTS, it) },
                            quickFilterUncategorized = isQuickFilterSelected(takagi.ru.monica.data.PasswordListQuickFilterItem.UNCATEGORIZED),
                            onQuickFilterUncategorizedChange = { setQuickFilterSelected(takagi.ru.monica.data.PasswordListQuickFilterItem.UNCATEGORIZED, it) },
                            quickFilterLocalOnly = false,
                            onQuickFilterLocalOnlyChange = {},
                            quickFilterManualStackOnly = isQuickFilterSelected(PasswordListQuickFilterItem.MANUAL_STACK_ONLY),
                            onQuickFilterManualStackOnlyChange = {
                                setQuickFilterSelected(PasswordListQuickFilterItem.MANUAL_STACK_ONLY, it)
                            },
                            quickFilterNeverStack = isQuickFilterSelected(PasswordListQuickFilterItem.NEVER_STACK),
                            onQuickFilterNeverStackChange = {
                                setQuickFilterSelected(PasswordListQuickFilterItem.NEVER_STACK, it)
                            },
                            quickFilterUnstacked = isQuickFilterSelected(PasswordListQuickFilterItem.UNSTACKED),
                            onQuickFilterUnstackedChange = {
                                setQuickFilterSelected(PasswordListQuickFilterItem.UNSTACKED, it)
                            },
                            aggregateSelectedTypes = aggregateSelectedTypes,
                            aggregateVisibleTypes = aggregateVisibleTypes,
                            onToggleAggregateType = { type ->
                                aggregateSelectedTypes = if (type in aggregateSelectedTypes) {
                                    aggregateSelectedTypes - type
                                } else {
                                    aggregateSelectedTypes + type
                                }
                            },
                            quickFolderShortcuts = quickFolderShortcuts,
                            topModulesOrder = settings.passwordListTopModulesOrder,
                            onTopModulesOrderChange = { onTopModulesOrderChange?.invoke(it) },
                            onQuickFilterItemsOrderChange = { onQuickFilterItemsOrderChange?.invoke(it) },
                            launchAnchorBounds = null,
                            onDismiss = { showCategoryMenu = false },
                            onSelectFilter = { filter ->
                                showCategoryMenu = false
                                applyCategoryFilter(filter)
                            },
                            getKeePassGroups = { _ ->
                                kotlinx.coroutines.flow.flowOf(keepassGroupInfos)
                            },
                        )
                    }
                },
                moreMenuContent = {
                    PasswordTopActionsDropdownMenu(
                        expanded = showMoreMenu,
                        onDismissRequest = { showMoreMenu = false },
                    ) {
                        if (onRefreshKeePass != null) {
                            KeepassRefreshTopActionsMenuItem(
                                onClick = {
                                    showMoreMenu = false
                                    onRefreshKeePass()
                                }
                            )
                        }
                        if (onOpenDatabaseSettings != null) {
                            TopActionsMenuItem(
                                text = { Text(stringResource(R.string.keepass_database_settings_title)) },
                                onClick = {
                                    showMoreMenu = false
                                    onOpenDatabaseSettings()
                                },
                                leadingIcon = {
                                    Icon(Icons.Default.Settings, contentDescription = null)
                                }
                            )
                        }
                        TopActionsMenuItem(
                            text = { Text(stringResource(R.string.display_options_menu_title)) },
                            onClick = {
                                showMoreMenu = false
                                showDisplayOptionsSheet = true
                            },
                            leadingIcon = {
                                Icon(Icons.Default.DashboardCustomize, contentDescription = null)
                            }
                        )
                        if (onScanFidoQr != null) {
                            PasskeyScanTopActionsMenuItem(
                                onDismissMenu = { showMoreMenu = false },
                                onScanFidoQr = onScanFidoQr,
                            )
                        }
                        if (onOpenCommonAccountTemplates != null) {
                            TopActionsMenuItem(
                                text = { Text(stringResource(R.string.common_account_title)) },
                                onClick = {
                                    showMoreMenu = false
                                    onOpenCommonAccountTemplates()
                                },
                                leadingIcon = {
                                    Icon(Icons.Default.Person, contentDescription = null)
                                }
                            )
                        }
                        TopActionsMenuItem(
                            text = { Text(stringResource(R.string.timeline_trash_title)) },
                            onClick = {
                                showMoreMenu = false
                                onOpenTrash()
                            },
                            leadingIcon = {
                                Icon(Icons.Default.Delete, contentDescription = null)
                            }
                        )
                        if (onOpenArchive != null) {
                            TopActionsMenuItem(
                                text = { Text(stringResource(R.string.archive_page_title)) },
                                onClick = {
                                    showMoreMenu = false
                                    onOpenArchive()
                                },
                                leadingIcon = {
                                    Icon(Icons.Default.Archive, contentDescription = null)
                                }
                            )
                        }
                        if (showStandaloneSettingsEntry && onOpenStandaloneSettings != null) {
                            TopActionsMenuItem(
                                text = { Text(stringResource(R.string.nav_settings)) },
                                onClick = {
                                    showMoreMenu = false
                                    onOpenStandaloneSettings()
                                },
                                leadingIcon = {
                                    Icon(Icons.Default.Settings, contentDescription = null)
                                }
                            )
                        }
                        TopActionsMenuItem(
                            text = { Text(stringResource(R.string.kdx06a_lock_vault)) },
                            onClick = {
                                showMoreMenu = false
                                onLock()
                            },
                            leadingIcon = {
                                Icon(Icons.Default.Lock, contentDescription = null)
                            },
                            modifier = Modifier.testTag(TAG_LOCK),
                        )
                    }
                }
            )
            }
    }
}

@Composable
private fun ActiveVaultSingleRow(
    uiKey: String,
    entry: takagi.ru.monica.data.PasswordEntry,
    settings: AppSettings,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    authenticatorOverride: PasswordAuthenticatorDisplayState?,
    onOpen: () -> Unit,
    onToggleSelection: () -> Unit,
    onRequestDelete: () -> Unit,
    onToggleFavorite: () -> Unit,
    badge: PasswordListCardBadge? = null,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("$TAG_PASSWORD_ROW_PREFIX$uiKey"),
    ) {
        PasswordListSingleCardItem(
            entry = entry,
            onClick = { if (isSelectionMode) onToggleSelection() else onOpen() },
            onLongClick = onToggleSelection,
            onSwipeLeft = onRequestDelete,
            onSwipeRight = onToggleSelection,
            isSwiped = false,
            isSelectionMode = isSelectionMode,
            isSelected = isSelected,
            onToggleFavorite = onToggleFavorite,
            unmatchedIconHandlingStrategy = settings.unmatchedIconHandlingStrategy,
            passwordCardDisplayMode = settings.passwordCardDisplayMode,
            passwordCardDisplayFields = settings.passwordCardDisplayFields,
            showAuthenticator = settings.passwordCardShowAuthenticator,
            authenticatorOverride = authenticatorOverride,
            hideOtherContentWhenAuthenticator = settings.passwordCardHideOtherContentWhenAuthenticator,
            totpTimeOffsetSeconds = settings.totpTimeOffset,
            smoothAuthenticatorProgress = settings.validatorSmoothProgress,
            iconCardsEnabled = settings.iconCardsEnabled && settings.passwordPageIconEnabled,
            enableSharedBounds = true,
            badge = badge,
        )
    }
}

private fun ActiveVaultContentIndexRow.passkeyBadge(): PasswordListCardBadge? =
    if (kind == ActiveVaultContentKind.PASSKEY) {
        PasswordListCardBadge(text = "passkey", color = Color(0xFF8E24AA))
    } else {
        null
    }

private const val MANUAL_STACK_KEY_PREFIX = "manual_stack:"
private const val NO_STACK_KEY_PREFIX = "no_stack:"

/**
 * Manual-stack membership and the "never stack" opt-out are persisted as KDBX
 * custom-field markers. They override the automatic group key so the list
 * reflects the user's explicit choice after leaving the legacy page.
 */
private fun ActiveVaultContentIndexRow.forcedStackGroupKey(): String? = when {
    neverStack -> "$NO_STACK_KEY_PREFIX$uiKey"
    !manualStackGroupId.isNullOrBlank() -> "$MANUAL_STACK_KEY_PREFIX${manualStackGroupId.trim()}"
    else -> null
}

private fun PasswordListQuickFilterItem.isSupportedByActiveList(): Boolean = when (this) {
    PasswordListQuickFilterItem.FAVORITE,
    PasswordListQuickFilterItem.TWO_FA,
    PasswordListQuickFilterItem.NOTES,
    PasswordListQuickFilterItem.UNCATEGORIZED,
    PasswordListQuickFilterItem.PASSKEY,
    PasswordListQuickFilterItem.ATTACHMENTS,
    PasswordListQuickFilterItem.CARD_WALLET,
    PasswordListQuickFilterItem.NOTE,
    PasswordListQuickFilterItem.MANUAL_STACK_ONLY,
    PasswordListQuickFilterItem.NEVER_STACK,
    PasswordListQuickFilterItem.UNSTACKED,
    -> true

    else -> false
}

private val ACTIVE_WALLET_KINDS = setOf(
    ActiveVaultContentKind.BANK_CARD,
    ActiveVaultContentKind.DOCUMENT,
    ActiveVaultContentKind.BILLING_ADDRESS,
    ActiveVaultContentKind.PAYMENT_ACCOUNT,
)

@Composable
private fun ActiveVaultDetailFrame(
    title: String,
    onBack: () -> Unit,
    actions: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag(TAG_BACK)) {
                Icon(
                    imageVector = MonicaIcons.Navigation.back,
                    contentDescription = stringResource(R.string.kdx06a_back),
                )
            }
            Text(
                text = title.ifBlank { stringResource(R.string.password_details) },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            actions()
        }
        content()
    }
}

@Composable
internal fun ActiveVaultDetailFailure(
    failure: ActiveVaultFailure,
    onBack: () -> Unit,
) {
    ActiveVaultDetailFrame(
        title = stringResource(R.string.kdx06a_detail_unavailable),
        onBack = onBack,
    ) {
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().testTag(TAG_DETAIL_FAILED),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(R.string.kdx06a_detail_unavailable),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = failure.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DeleteConfirmDialog(
    state: ActiveVaultPasswordWriteUiState.DeleteConfirm,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!state.saving) onDismiss() },
        title = { Text(stringResource(R.string.delete)) },
        text = {
            Text(
                stringResource(R.string.kdx06b_delete_confirm_body, state.title)
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !state.saving,
                modifier = Modifier.testTag(TAG_CONFIRM_DELETE),
            ) {
                if (state.saving) {
                    ActiveVaultButtonProgress(stringResource(R.string.delete))
                } else {
                    Text(stringResource(R.string.delete))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.saving) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun WriteFeedbackDialog(
    state: ActiveVaultPasswordWriteUiState.Feedback,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val message = stringResource(writeFailureMessageRes(state.failure))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.kdx06b_save_failed)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = message,
                    modifier = Modifier.testTag(TAG_FEEDBACK),
                )
                Text(
                    text = state.failure.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.retryable) {
                    Text(
                        text = stringResource(R.string.kdx06b_retry_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            if (state.retryable) {
                Button(
                    onClick = onRetry,
                    modifier = Modifier.testTag(TAG_RETRY),
                ) {
                    Text(stringResource(R.string.retry))
                }
            } else {
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.testTag(TAG_DISMISS),
                ) {
                    Text(stringResource(R.string.kdx06b_close))
                }
            }
        },
        dismissButton = if (state.retryable) {
            {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.cancel))
                }
            }
        } else {
            null
        },
    )
}

internal fun writeFailureMessageRes(failure: ActiveVaultWriteIdentityFailure): Int = when (failure) {
    ActiveVaultWriteIdentityFailure.ReadOnly -> R.string.kdx06b_read_only
    ActiveVaultWriteIdentityFailure.Locked -> R.string.kdx06b_locked
    ActiveVaultWriteIdentityFailure.SourceChanged -> R.string.kdx06b_source_changed
    ActiveVaultWriteIdentityFailure.LegacyStateBlocked -> R.string.kdx06b_legacy_blocked
    ActiveVaultWriteIdentityFailure.EntryNotFound,
    ActiveVaultWriteIdentityFailure.AttachmentNotFound -> R.string.kdx06b_entry_missing
    ActiveVaultWriteIdentityFailure.InvalidRequest -> R.string.kdx06b_invalid_request
    ActiveVaultWriteIdentityFailure.AmbiguousIdentity,
    ActiveVaultWriteIdentityFailure.DuplicateIdentity,
    ActiveVaultWriteIdentityFailure.CrossVaultRejected,
    ActiveVaultWriteIdentityFailure.Denied -> R.string.kdx06b_identity_rejected
    ActiveVaultWriteIdentityFailure.WriteFailed -> R.string.kdx06b_write_failed
    ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
    ActiveVaultWriteIdentityFailure.VerificationFailed -> R.string.kdx06b_recovery_required
}

@Composable
internal fun ActiveVaultLocked(
    state: ActiveVaultHomeReadState.Locked,
    onExit: () -> Unit,
    onSwitch: () -> Unit,
    read: ActiveVaultHomeReadCoordinator = VaultContentReads.active,
) {
    val context = LocalContext.current
    val application = context.applicationContext as? Application
    val activity = context as? FragmentActivity
    val scope = rememberCoroutineScope()
    val databaseId = state.databaseId
    val biometricAvailable = remember(databaseId, application, activity) {
        databaseId != null && application != null && activity != null &&
            VaultBiometricCredentialProvider.canAuthenticate(application) &&
            VaultBiometricCredentialProvider.isEnrolled(application, databaseId)
    }

    Column(
        modifier = Modifier.fillMaxSize().testTag(TAG_LOCKED),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = MonicaIcons.Security.lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.kdx06a_locked_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.kdx06a_locked_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = state.failure.name,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (biometricAvailable) {
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    val app = application ?: return@Button
                    val act = activity ?: return@Button
                    val dbId = databaseId ?: return@Button
                    VaultUnlockCoordinator.promptBiometricUnlock(
                        activity = act,
                        databaseId = dbId,
                        databaseName = state.databaseName,
                        onSuccess = { recoveredPassword ->
                            scope.launch(Dispatchers.IO) {
                                val credential = when (
                                    val result = ActiveVaultStartBridge.credentialFor(
                                        application = app,
                                        databaseId = dbId,
                                        password = recoveredPassword,
                                        keyFile = null,
                                    )
                                ) {
                                    is ActiveVaultCredentialResult.Ready -> result.credential
                                    is ActiveVaultCredentialResult.Unavailable -> null
                                }
                                if (credential == null) {
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.biometric_not_available),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                } else {
                                    read.openForHome(dbId, credential)
                                }
                            }
                        },
                        onError = { message ->
                            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                        },
                        onCancel = {},
                    )
                },
                modifier = Modifier.testTag(TAG_BIOMETRIC_UNLOCK),
            ) {
                Text(stringResource(R.string.kdx07_biometric_unlock_title))
            }
        }
        Spacer(Modifier.height(if (biometricAvailable) 8.dp else 16.dp))
        Button(onClick = onExit, modifier = Modifier.testTag(TAG_EXIT)) {
            Text(stringResource(R.string.kdx06a_back))
        }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onSwitch, modifier = Modifier.testTag(TAG_SWITCH)) {
            Text(stringResource(R.string.kdx07_switch_vault))
        }
    }
}

private const val TAG_ROOT = "kdx06a_active_root"
private const val TAG_READ_ONLY = "kdx06a_read_only"
private const val TAG_LOCK = "kdx06a_active_lock"
private const val TAG_SEARCH = "kdx06a_active_search"
private const val TAG_PASSWORD_LIST = "kdx06a_active_list"
private const val TAG_PASSWORD_EMPTY = "kdx06a_active_empty"
private const val TAG_PASSWORD_ROW_PREFIX = "kdx06a_active_row_"
private const val TAG_DETAIL = "kdx06a_active_detail"
private const val TAG_DETAIL_FAILED = "kdx06a_active_detail_failed"
private const val TAG_PASSWORD_VALUE = "kdx06a_active_password_value"
private const val TAG_LOCKED = "kdx06a_active_locked"
private const val TAG_BACK = "kdx06a_active_back"
private const val TAG_EXIT = "kdx06a_active_exit"
private const val TAG_BIOMETRIC_UNLOCK = "kdx06a_active_biometric_unlock"
private const val TAG_SWITCH = "kdx07_active_switch"
private const val TAG_PASSWORD_ADD = "kdx06b_add"
private const val TAG_EDIT = "kdx06b_edit"
private const val TAG_DELETE = "kdx06b_delete"
private const val TAG_EDITOR = "kdx06b_editor"
private const val TAG_EDITOR_TITLE = "kdx06b_editor_title"
private const val TAG_EDITOR_USERNAME = "kdx06b_editor_username"
private const val TAG_EDITOR_PASSWORD = "kdx06b_editor_password"
private const val TAG_EDITOR_URL = "kdx06b_editor_url"
private const val TAG_EDITOR_NOTES = "kdx06b_editor_notes"
private const val TAG_SAVE = "kdx06b_save"
private const val TAG_CANCEL = "kdx06b_cancel"
private const val TAG_CONFIRM_DELETE = "kdx06b_confirm_delete"
private const val TAG_FEEDBACK = "kdx06b_feedback"
private const val TAG_RETRY = "kdx06b_retry"
private const val TAG_DISMISS = "kdx06b_dismiss"
private const val PASSWORD_LIST_BOTTOM_SPACER_KEY = "active_password_list_bottom_spacer"
private const val MASK = "••••••••"

private fun ActiveVaultContentIndexRow.toPasswordPageContentType(): PasswordPageContentType? = when (kind) {
    ActiveVaultContentKind.PASSWORD -> PasswordPageContentType.PASSWORD
    ActiveVaultContentKind.TOTP -> PasswordPageContentType.AUTHENTICATOR
    ActiveVaultContentKind.NOTE -> PasswordPageContentType.NOTE
    ActiveVaultContentKind.BANK_CARD,
    ActiveVaultContentKind.DOCUMENT,
    ActiveVaultContentKind.BILLING_ADDRESS,
    ActiveVaultContentKind.PAYMENT_ACCOUNT -> PasswordPageContentType.CARD_WALLET
    ActiveVaultContentKind.PASSKEY -> PasswordPageContentType.PASSKEY
    ActiveVaultContentKind.UNKNOWN -> null
}
