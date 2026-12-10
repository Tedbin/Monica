package takagi.ru.monica.keepass

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalContext
import takagi.ru.monica.data.AppSettings
import takagi.ru.monica.ui.components.TotpCodeCard
import takagi.ru.monica.ui.components.TotpCodeDisplayState
import takagi.ru.monica.ui.rememberTotpTickerMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import takagi.ru.monica.R
import takagi.ru.monica.data.model.OtpType
import takagi.ru.monica.data.model.TotpData
import takagi.ru.monica.ui.components.DetailCardSurface
import takagi.ru.monica.ui.components.DetailSectionLayout
import takagi.ru.monica.ui.components.InfoField
import takagi.ru.monica.ui.components.OtpParameterFields
import takagi.ru.monica.ui.components.OtpTypeSelector
import takagi.ru.monica.ui.components.TotpQrCodeDialog
import takagi.ru.monica.ui.icons.MonicaIcons
import takagi.ru.monica.ui.screens.AddEditTotpScreen
import takagi.ru.monica.util.OtpParametersDraft
import takagi.ru.monica.util.TotpGenerator
import takagi.ru.monica.util.TotpParseResult
import takagi.ru.monica.util.TotpScanParseResult
import takagi.ru.monica.util.TotpUriParser
import takagi.ru.monica.viewmodel.LocalKeePassViewModel
import takagi.ru.monica.viewmodel.PasswordViewModel
import takagi.ru.monica.viewmodel.TotpMigrationSaveResult
import takagi.ru.monica.viewmodel.TotpViewModel

/**
 * KDX-08-A active-vault OTP and note surface.
 *
 * It reuses the existing theme and detail components. The list shows metadata
 * only; OTP codes are generated on demand in memory; note bodies are read only
 * in detail. A read-only source has no create/edit/delete entry point, and the
 * authorization layer rejects writes independently of this composable.
 */
/** One rendering state for the active-vault content surface. */
internal class ActiveVaultContentPaneState(
    val surface: ActiveVaultContentSurface,
    val readState: ActiveVaultHomeReadState,
    val rows: List<ActiveVaultContentIndexRow>,
    val query: String,
    val detail: ActiveVaultContentDetailState,
    val otpCode: ActiveVaultOtpCode?,
    val writeState: ActiveVaultContentWriteUiState,
    val appSettings: AppSettings = AppSettings(),
    val pendingOtpQrResult: String? = null,
    val activeDatabaseId: Long? = null,
    val passwordViewModel: PasswordViewModel? = null,
    val totpViewModel: TotpViewModel? = null,
    val localKeePassViewModel: LocalKeePassViewModel? = null,
    val activeVaultPasswords: List<takagi.ru.monica.data.PasswordEntry> = emptyList(),
)

/** User intents accepted by the active-vault content surface. */
internal class ActiveVaultContentPaneActions(
    val onQueryChange: (String) -> Unit,
    val onOpenDetail: (String) -> Unit,
    val onCloseDetail: () -> Unit,
    val onLock: () -> Unit,
    val onExit: () -> Unit,
    val onSwitchVault: () -> Unit,
    val onStartCreate: () -> Unit,
    val onStartEdit: () -> Unit,
    val onDraftChange: (ActiveVaultContentEditorDraft) -> Unit,
    val onSave: () -> Unit,
    val onCancelEditor: () -> Unit,
    val onRequestDelete: () -> Unit,
    val onConfirmDelete: () -> Unit,
    val onCancelDelete: () -> Unit,
    val onRetry: () -> Unit,
    val onDismissFeedback: () -> Unit,
    val onScanOtpQr: (() -> Unit)? = null,
    val onConsumePendingOtpQrResult: () -> Unit = {},
    val onSaveFromOriginalEditor: ((
        ActiveVaultPasswordDraft,
        String?,
        Long?,
        (VaultWriteOutcome) -> Unit,
    ) -> Unit)? = null,
    val onImportFromOriginalEditor: ((
        List<TotpParseResult>,
        String,
        (TotpMigrationSaveResult) -> Unit,
    ) -> Unit)? = null,
)

@Composable
internal fun ActiveVaultContentPane(
    paneState: ActiveVaultContentPaneState,
    actions: ActiveVaultContentPaneActions,
    read: ActiveVaultHomeReadCoordinator = VaultContentReads.active,
    modifier: Modifier = Modifier,
    listContent: (@Composable () -> Unit)? = null,
) {
    val surface = paneState.surface
    val state = paneState.readState
    val rows = paneState.rows
    val query = paneState.query
    val detail = paneState.detail
    val otpCode = paneState.otpCode
    val writeState = paneState.writeState
    val appSettings = paneState.appSettings
    val pendingOtpQrResult = paneState.pendingOtpQrResult
    val activeDatabaseId = paneState.activeDatabaseId
    val passwordViewModel = paneState.passwordViewModel
    val totpViewModel = paneState.totpViewModel
    val localKeePassViewModel = paneState.localKeePassViewModel
    val activeVaultPasswords = paneState.activeVaultPasswords

    val onQueryChange = actions.onQueryChange
    val onOpenDetail = actions.onOpenDetail
    val onCloseDetail = actions.onCloseDetail
    val onLock = actions.onLock
    val onExit = actions.onExit
    val onSwitchVault = actions.onSwitchVault
    val onStartCreate = actions.onStartCreate
    val onStartEdit = actions.onStartEdit
    val onDraftChange = actions.onDraftChange
    val onSave = actions.onSave
    val onCancelEditor = actions.onCancelEditor
    val onRequestDelete = actions.onRequestDelete
    val onConfirmDelete = actions.onConfirmDelete
    val onCancelDelete = actions.onCancelDelete
    val onRetry = actions.onRetry
    val onDismissFeedback = actions.onDismissFeedback
    val onScanOtpQr = actions.onScanOtpQr
    val onConsumePendingOtpQrResult = actions.onConsumePendingOtpQrResult
    val onSaveFromOriginalEditor = actions.onSaveFromOriginalEditor
    val onImportFromOriginalEditor = actions.onImportFromOriginalEditor

    val groupPaths = remember(rows) {
        rows.map { it.groupPath }
            .filter { it.isNotBlank() && it != "/" }
            .distinct()
            .sorted()
    }
    Box(modifier = modifier.fillMaxSize().testTag(TAG_ROOT)) {
        when (state) {
            ActiveVaultHomeReadState.Inactive -> Unit
            is ActiveVaultHomeReadState.Locked -> ActiveVaultLocked(
                state = state,
                onExit = onExit,
                onSwitch = onSwitchVault,
            )
            is ActiveVaultHomeReadState.Active -> {
                val editing = writeState as? ActiveVaultContentWriteUiState.Editing
                // Detail and editor replace the list in-place. The app-level
                // "press back again to exit" handler would otherwise swallow the
                // back key, unlike the same pages opened through navigation.
                BackHandler(
                    enabled = editing != null || detail != ActiveVaultContentDetailState.None,
                ) {
                    if (editing != null) {
                        if (!editing.saving) onCancelEditor()
                    } else {
                        onCloseDetail()
                    }
                }
                if (editing != null) {
                    if (surface == ActiveVaultContentSurface.OTP &&
                        activeDatabaseId != null &&
                        onSaveFromOriginalEditor != null
                    ) {
                        ActiveVaultOriginalTotpEditor(
                            databaseId = activeDatabaseId,
                            draft = editing.draft,
                            passwordViewModel = passwordViewModel,
                            totpViewModel = totpViewModel,
                            localKeePassViewModel = localKeePassViewModel,
                            boundPasswordCandidates = activeVaultPasswords,
                            onScanOtpQr = onScanOtpQr,
                            pendingOtpQrResult = pendingOtpQrResult,
                            onConsumePendingOtpQrResult = onConsumePendingOtpQrResult,
                            onCancel = onCancelEditor,
                            onSave = onSaveFromOriginalEditor,
                            onImport = onImportFromOriginalEditor,
                        )
                    } else {
                        ActiveVaultContentEditor(
                            draft = editing.draft,
                            saving = editing.saving,
                            groupPaths = groupPaths,
                            onDraftChange = onDraftChange,
                            onSave = onSave,
                            onCancel = onCancelEditor,
                            onScanOtpQr = onScanOtpQr,
                            pendingQrResult = pendingOtpQrResult,
                            onConsumePendingQrResult = onConsumePendingOtpQrResult,
                        )
                    }
                } else {
                    when (detail) {
                        ActiveVaultContentDetailState.None -> {
                            if (listContent != null) {
                                listContent()
                            } else {
                                ActiveVaultContentList(
                                    surface = surface,
                                    databaseName = state.databaseName,
                                    rows = rows,
                                    query = query,
                                    readOnly = state.readOnly,
                                    onQueryChange = onQueryChange,
                                    onOpenDetail = onOpenDetail,
                                    onLock = onLock,
                                    onSwitch = onSwitchVault,
                                    onAdd = onStartCreate,
                                    settings = appSettings,
                                    read = read,
                                )
                            }
                        }
                        is ActiveVaultContentDetailState.Loading -> ActiveVaultDetailFrame(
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
                        is ActiveVaultContentDetailState.Failed -> ActiveVaultDetailFailure(
                            failure = detail.failure,
                            onBack = onCloseDetail,
                        )
                        is ActiveVaultContentDetailState.Ready -> ActiveVaultContentDetail(
                            surface = surface,
                            entry = detail.entry,
                            boundPassword = detail.boundPassword,
                            otpCode = otpCode,
                            readOnly = state.readOnly,
                            onBack = onCloseDetail,
                            onEdit = onStartEdit,
                            onDelete = onRequestDelete,
                        )
                    }
                }

                when (writeState) {
                    is ActiveVaultContentWriteUiState.DeleteConfirm -> ContentDeleteConfirmDialog(
                        state = writeState,
                        onConfirm = onConfirmDelete,
                        onDismiss = onCancelDelete,
                    )
                    is ActiveVaultContentWriteUiState.Feedback -> ContentWriteFeedbackDialog(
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

/**
 * Original authenticator create/edit page over the active-vault writer.
 *
 * The legacy screen owns layout, OTP validation, app association and batch
 * import; only the commit target is the active KDBX.
 */
@Composable
private fun ActiveVaultOriginalTotpEditor(
    databaseId: Long,
    draft: ActiveVaultContentEditorDraft,
    passwordViewModel: PasswordViewModel?,
    totpViewModel: TotpViewModel?,
    localKeePassViewModel: LocalKeePassViewModel?,
    boundPasswordCandidates: List<takagi.ru.monica.data.PasswordEntry> = emptyList(),
    onCancel: () -> Unit,
    onSave: (ActiveVaultPasswordDraft, String?, Long?, (VaultWriteOutcome) -> Unit) -> Unit,
    onImport: ((List<TotpParseResult>, String, (TotpMigrationSaveResult) -> Unit) -> Unit)? = null,
    onScanOtpQr: (() -> Unit)? = null,
    pendingOtpQrResult: String? = null,
    onConsumePendingOtpQrResult: () -> Unit = {},
) {
    val isEditing = draft.editorKind == ActiveVaultContentEditorKind.EDIT
    val groupPath = draft.groupPath
    val initialData = remember(
        draft.uiKey,
        draft.title,
        draft.userName,
        draft.issuer,
        draft.secret,
        draft.period,
        draft.digits,
        draft.algorithm,
        draft.otpType,
        draft.counter,
        draft.pin,
        draft.associatedApp,
        draft.boundPasswordId,
        draft.boundPasswordTitle,
    ) {
        ActiveVaultOtpDraft(
            secret = draft.secret,
            issuer = draft.issuer,
            accountName = draft.userName,
            period = draft.period.toIntOrNull() ?: 30,
            digits = draft.digits.toIntOrNull() ?: 6,
            algorithm = draft.algorithm,
            otpType = draft.otpType,
            counter = draft.counter.toLongOrNull() ?: 0L,
            pin = draft.pin,
            associatedApp = draft.associatedApp,
        ).toTotpData(draft.title)?.copy(boundPasswordId = draft.boundPasswordId)
    }
    AddEditTotpScreen(
        totpId = if (isEditing) -1L else null,
        initialData = initialData,
        initialTitle = draft.title,
        initialNotes = draft.notes,
        initialBoundPasswordTitle = draft.boundPasswordTitle,
        boundPasswordCandidates = boundPasswordCandidates,
        initialStorageExplicit = true,
        initialKeePassDatabaseId = databaseId,
        initialKeePassGroupPath = groupPath.takeIf { it.isNotBlank() },
        initialIsFavorite = draft.favorite,
        passwordViewModel = passwordViewModel,
        totpViewModel = totpViewModel,
        localKeePassViewModel = localKeePassViewModel,
        activeVaultDatabaseId = databaseId,
        activeVaultGroupPath = groupPath,
        activeVaultSave = { title, notes, totpData, isFavorite, complete ->
            onSave(
                ActiveVaultPasswordDraft(
                    kind = ActiveVaultWritableKind.TOTP,
                    title = title,
                    userName = totpData.accountName,
                    notes = notes,
                    groupPath = groupPath.ifBlank { null },
                    favorite = isFavorite,
                    otp = ActiveVaultOtpDraft.from(totpData),
                ),
                if (isEditing) draft.uiKey else null,
                totpData.boundPasswordId,
            ) { result ->
                complete(result is VaultWriteOutcome.Committed)
            }
        },
        onBatchImport = { items, _, complete ->
            val import = onImport
            if (import != null) {
                import(items, groupPath) { result -> complete(result) }
            } else {
                complete(
                    TotpMigrationSaveResult(
                        importedCount = 0,
                        duplicateCount = 0,
                        failedCount = items.size,
                        validationRejected = true,
                    )
                )
            }
        },
        onSave = { _, _, _, _, _, complete -> complete(false) },
        onNavigateBack = onCancel,
        onScanQrCode = { onScanOtpQr?.invoke() },
        pendingQrResult = pendingOtpQrResult,
        onConsumePendingQrResult = onConsumePendingOtpQrResult,
        modifier = Modifier.fillMaxSize(),
    )
}

/** Content editor and delete/feedback dialogs shared with the VaultV2 tab. */
@Composable
internal fun ActiveVaultContentWriteOverlay(
    writeState: ActiveVaultContentWriteUiState,
    onDraftChange: (ActiveVaultContentEditorDraft) -> Unit,
    onSave: () -> Unit,
    onCancelEditor: () -> Unit,
    onConfirmDelete: () -> Unit,
    onCancelDelete: () -> Unit,
    onRetry: () -> Unit,
    onDismissFeedback: () -> Unit,
    groupPaths: List<String> = emptyList(),
    activeDatabaseId: Long? = null,
    passwordViewModel: PasswordViewModel? = null,
    totpViewModel: TotpViewModel? = null,
    localKeePassViewModel: LocalKeePassViewModel? = null,
    activeVaultPasswords: List<takagi.ru.monica.data.PasswordEntry> = emptyList(),
    onSaveFromOriginalEditor: ((
        ActiveVaultPasswordDraft,
        String?,
        Long?,
        (VaultWriteOutcome) -> Unit,
    ) -> Unit)? = null,
    onImportFromOriginalEditor: ((
        List<TotpParseResult>,
        String,
        (TotpMigrationSaveResult) -> Unit,
    ) -> Unit)? = null,
) {
    when (writeState) {
        ActiveVaultContentWriteUiState.Idle -> Unit
        is ActiveVaultContentWriteUiState.Editing ->
            if (writeState.draft.kind == ActiveVaultWritableKind.TOTP &&
                activeDatabaseId != null &&
                onSaveFromOriginalEditor != null
            ) {
                ActiveVaultOriginalTotpEditor(
                    databaseId = activeDatabaseId,
                    draft = writeState.draft,
                    passwordViewModel = passwordViewModel,
                    totpViewModel = totpViewModel,
                    localKeePassViewModel = localKeePassViewModel,
                    boundPasswordCandidates = activeVaultPasswords,
                    onCancel = onCancelEditor,
                    onSave = onSaveFromOriginalEditor,
                    onImport = onImportFromOriginalEditor,
                )
            } else {
                ActiveVaultContentEditor(
                    draft = writeState.draft,
                    saving = writeState.saving,
                    groupPaths = groupPaths,
                    onDraftChange = onDraftChange,
                    onSave = onSave,
                    onCancel = onCancelEditor,
                )
            }
        is ActiveVaultContentWriteUiState.DeleteConfirm -> ContentDeleteConfirmDialog(
            state = writeState,
            onConfirm = onConfirmDelete,
            onDismiss = onCancelDelete,
        )
        is ActiveVaultContentWriteUiState.Feedback -> ContentWriteFeedbackDialog(
            state = writeState,
            onRetry = onRetry,
            onDismiss = onDismissFeedback,
        )
    }
}

/** One rendering state for the wallet shell over the content pane. */
internal class ActiveVaultWalletPaneState(
    val surface: ActiveVaultContentSurface,
    val readState: ActiveVaultHomeReadState,
    val rows: List<ActiveVaultContentIndexRow>,
    val query: String,
    val detail: ActiveVaultContentDetailState,
    val otpCode: ActiveVaultOtpCode?,
    val writeState: ActiveVaultContentWriteUiState,
)

/** User intents accepted by the wallet shell. */
internal class ActiveVaultWalletPaneActions(
    val onSurfaceSelected: (ActiveVaultContentSurface) -> Unit,
    val onQueryChange: (String) -> Unit,
    val onOpenDetail: (String) -> Unit,
    val onCloseDetail: () -> Unit,
    val onLock: () -> Unit,
    val onExit: () -> Unit,
    val onSwitchVault: () -> Unit,
    val onStartCreate: () -> Unit,
    val onStartEdit: () -> Unit,
    val onDraftChange: (ActiveVaultContentEditorDraft) -> Unit,
    val onSave: () -> Unit,
    val onCancelEditor: () -> Unit,
    val onRequestDelete: () -> Unit,
    val onConfirmDelete: () -> Unit,
    val onCancelDelete: () -> Unit,
    val onRetry: () -> Unit,
    val onDismissFeedback: () -> Unit,
)

/**
 * KDX-08-B wallet shell: one tab per wallet kind over the shared content pane.
 *
 * Tabs are shown only while the active session is live; a locked state renders
 * the pane's own locked screen. Switching a tab clears detail/editor state in
 * the ViewModel before the next kind is queried.
 */
@Composable
internal fun ActiveVaultWalletPane(
    paneState: ActiveVaultWalletPaneState,
    actions: ActiveVaultWalletPaneActions,
    read: ActiveVaultHomeReadCoordinator = VaultContentReads.active,
    modifier: Modifier = Modifier,
    listContent: (@Composable () -> Unit)? = null,
) {
    val surface = paneState.surface
    val state = paneState.readState
    val rows = paneState.rows
    val query = paneState.query
    val detail = paneState.detail
    val otpCode = paneState.otpCode
    val writeState = paneState.writeState

    val onSurfaceSelected = actions.onSurfaceSelected
    val onQueryChange = actions.onQueryChange
    val onOpenDetail = actions.onOpenDetail
    val onCloseDetail = actions.onCloseDetail
    val onLock = actions.onLock
    val onExit = actions.onExit
    val onSwitchVault = actions.onSwitchVault
    val onStartCreate = actions.onStartCreate
    val onStartEdit = actions.onStartEdit
    val onDraftChange = actions.onDraftChange
    val onSave = actions.onSave
    val onCancelEditor = actions.onCancelEditor
    val onRequestDelete = actions.onRequestDelete
    val onConfirmDelete = actions.onConfirmDelete
    val onCancelDelete = actions.onCancelDelete
    val onRetry = actions.onRetry
    val onDismissFeedback = actions.onDismissFeedback

    Column(modifier.fillMaxSize()) {
        if (state is ActiveVaultHomeReadState.Active) {
            ScrollableTabRow(
                selectedTabIndex = WALLET_SURFACES.indexOf(surface).coerceAtLeast(0),
                modifier = Modifier.testTag(TAG_WALLET_TABS),
                edgePadding = 8.dp,
            ) {
                WALLET_SURFACES.forEach { item ->
                    Tab(
                        selected = item == surface,
                        onClick = { onSurfaceSelected(item) },
                        modifier = Modifier.testTag("$TAG_WALLET_TAB_PREFIX${item.name}"),
                        text = { Text(stringResource(walletTabLabelRes(item))) },
                    )
                }
            }
        }
        ActiveVaultContentPane(
            paneState = ActiveVaultContentPaneState(
                surface = surface,
                readState = state,
                rows = rows,
                query = query,
                detail = detail,
                otpCode = otpCode,
                writeState = writeState,
            ),
            actions = ActiveVaultContentPaneActions(
                onQueryChange = onQueryChange,
                onOpenDetail = onOpenDetail,
                onCloseDetail = onCloseDetail,
                onLock = onLock,
                onExit = onExit,
                onSwitchVault = onSwitchVault,
                onStartCreate = onStartCreate,
                onStartEdit = onStartEdit,
                onDraftChange = onDraftChange,
                onSave = onSave,
                onCancelEditor = onCancelEditor,
                onRequestDelete = onRequestDelete,
                onConfirmDelete = onConfirmDelete,
                onCancelDelete = onCancelDelete,
                onRetry = onRetry,
                onDismissFeedback = onDismissFeedback,
            ),
            read = read,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun walletTabLabelRes(surface: ActiveVaultContentSurface): Int = when (surface) {
    ActiveVaultContentSurface.BANK_CARD -> R.string.bank_cards
    ActiveVaultContentSurface.DOCUMENT -> R.string.documents
    ActiveVaultContentSurface.BILLING_ADDRESS -> R.string.billing_address
    ActiveVaultContentSurface.PAYMENT_ACCOUNT -> R.string.payment_account
    else -> R.string.bank_cards
}

private val WALLET_SURFACES = listOf(
    ActiveVaultContentSurface.BANK_CARD,
    ActiveVaultContentSurface.DOCUMENT,
    ActiveVaultContentSurface.BILLING_ADDRESS,
    ActiveVaultContentSurface.PAYMENT_ACCOUNT,
)

@Composable
private fun ActiveVaultContentList(    surface: ActiveVaultContentSurface,
    databaseName: String,
    rows: List<ActiveVaultContentIndexRow>,
    query: String,
    readOnly: Boolean,
    onQueryChange: (String) -> Unit,
    onOpenDetail: (String) -> Unit,
    onLock: () -> Unit,
    onSwitch: () -> Unit,
    onAdd: () -> Unit,
    settings: AppSettings = AppSettings(),
    read: ActiveVaultHomeReadCoordinator,
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = databaseName.ifBlank { "KeePass" },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (readOnly) {
                        stringResource(R.string.kdx06a_read_only)
                    } else {
                        stringResource(R.string.kdx06b_active_vault)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag(TAG_READ_ONLY),
                )
            }
            if (!readOnly) {
                IconButton(onClick = onAdd, modifier = Modifier.testTag(TAG_ADD)) {
                    Icon(
                        imageVector = MonicaIcons.Action.add,
                        contentDescription = stringResource(addActionLabelRes(surface)),
                    )
                }
            }
            IconButton(onClick = onLock, modifier = Modifier.testTag(TAG_LOCK)) {
                Icon(
                    imageVector = MonicaIcons.Security.lock,
                    contentDescription = stringResource(R.string.kdx06a_lock_vault),
                )
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .testTag(TAG_SEARCH),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.kdx06a_search_hint)) },
        )
        Spacer(Modifier.height(8.dp))
        if (rows.isEmpty()) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().testTag(TAG_EMPTY),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(emptyLabelRes(surface)),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            val context = LocalContext.current
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val tickerMillis = rememberTotpTickerMillis(true)
            val nowSeconds = tickerMillis / 1000L

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().testTag(TAG_LIST),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(items = rows, key = { _, row -> row.uiKey }) { index, row ->
                    if (surface == ActiveVaultContentSurface.OTP) {
                        val otpCode = remember(row.uiKey, nowSeconds, settings.totpTimeOffset) {
                            read.otpCode(
                                row.uiKey,
                                nowSeconds,
                                settings.totpTimeOffset,
                            )
                        }
                        val nextCode = remember(row.uiKey, nowSeconds, settings.totpTimeOffset, otpCode) {
                            if (otpCode is ActiveVaultOtpCode.Available && otpCode.periodSeconds > 0) {
                                (read.otpCode(
                                    row.uiKey,
                                    nowSeconds,
                                    settings.totpTimeOffset + otpCode.periodSeconds,
                                ) as? ActiveVaultOtpCode.Available)?.code
                            } else null
                        }
                        val codeString = when (otpCode) {
                            is ActiveVaultOtpCode.Available -> otpCode.code
                            ActiveVaultOtpCode.Hotp -> "HOTP"
                            ActiveVaultOtpCode.Unavailable -> "------"
                        }
                        val remaining = (otpCode as? ActiveVaultOtpCode.Available)?.remainingSeconds ?: 0
                        val period = (otpCode as? ActiveVaultOtpCode.Available)?.periodSeconds ?: 30
                        val progress = if (period > 0) {
                            ((period - remaining).toFloat() / period.toFloat()).coerceIn(0f, 1f)
                        } else 0f
                        val isSteam = (otpCode as? ActiveVaultOtpCode.Available)?.code?.length == 5
                        val otpType = when {
                            otpCode is ActiveVaultOtpCode.Hotp -> OtpType.HOTP
                            isSteam -> OtpType.STEAM
                            else -> OtpType.TOTP
                        }
                        val boundSummary = if (row.kind == ActiveVaultContentKind.PASSWORD) {
                            row.title
                        } else null

                        val displayState = TotpCodeDisplayState(
                            uiKey = row.uiKey,
                            title = row.title,
                            subtitle = row.subtitle,
                            boundPasswordTitle = boundSummary,
                            currentCode = codeString,
                            remainingSeconds = remaining,
                            periodSeconds = period,
                            progress = progress,
                            otpType = otpType,
                            isFavorite = row.isFavorite,
                            website = row.url,
                            nextCode = nextCode,
                        )

                        TotpCodeCard(
                            displayState = displayState,
                            appSettings = settings,
                            onCopyCode = { code ->
                                if (code.isNotBlank() && code != "------") {
                                    val clip = ClipData.newPlainText("TOTP Code", code)
                                    clipboard.setPrimaryClip(clip)
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.verification_code_copied),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            onCardClick = { onOpenDetail(row.uiKey) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("$TAG_ROW_PREFIX$index"),
                        )
                    } else {
                        DetailCardSurface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("$TAG_ROW_PREFIX$index")
                                .clickable { onOpenDetail(row.uiKey) },
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = row.title.ifBlank { "-" },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val subtitle = row.subtitle.ifBlank { row.groupPath }
                                if (subtitle.isNotBlank()) {
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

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
internal fun ActiveVaultContentDetail(
    surface: ActiveVaultContentSurface,
    entry: ActiveVaultEntry,
    boundPassword: ActiveVaultContentIndexRow? = null,
    otpCode: ActiveVaultOtpCode?,
    readOnly: Boolean,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val editable = !readOnly
    ActiveVaultDetailFrame(
        title = entry.title.ifBlank { "-" },
        onBack = onBack,
        actions = {
            if (!readOnly) {
                if (editable) {
                    IconButton(onClick = onEdit, modifier = Modifier.testTag(TAG_EDIT)) {
                        Icon(
                            imageVector = MonicaIcons.Action.edit,
                            contentDescription = stringResource(editActionLabelRes(surface)),
                        )
                    }
                }
                IconButton(onClick = onDelete, modifier = Modifier.testTag(TAG_DELETE)) {
                    Icon(
                        imageVector = MonicaIcons.Action.delete,
                        contentDescription = stringResource(deleteActionLabelRes(surface)),
                    )
                }
            }
        },
    ) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .testTag(TAG_DETAIL),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (surface == ActiveVaultContentSurface.OTP) {
                item("otp") {
                    ActiveVaultOtpDetail(
                        entry = entry,
                        code = otpCode,
                        boundPassword = boundPassword,
                    )
                }
            } else if (surface.wallet) {
                item("wallet") {
                    ActiveVaultWalletDetail(entry = entry)
                }
            } else {
                item("note") {
                    val context = LocalContext.current
                    val noteBody = ActiveVaultContentFields.noteBody(entry)
                    val dateFormatter = remember {
                        java.text.DateFormat.getDateTimeInstance(
                            java.text.DateFormat.MEDIUM,
                            java.text.DateFormat.SHORT,
                        )
                    }
                    DetailCardSurface {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            InfoField(
                                label = stringResource(R.string.kdx08a_group),
                                value = entry.groupPath.ifBlank { "-" },
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                            as ClipboardManager
                                        clipboard.setPrimaryClip(
                                            ClipData.newPlainText("Note", noteBody)
                                        )
                                    },
                                ) {
                                    Text(stringResource(R.string.copy))
                                }
                                TextButton(
                                    onClick = {
                                        val intent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, noteBody)
                                        }
                                        context.startActivity(
                                            Intent.createChooser(intent, null)
                                        )
                                    },
                                ) {
                                    Text(stringResource(R.string.share))
                                }
                            }
                            SelectionContainer {
                                Text(
                                    text = noteBody,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.testTag(TAG_NOTE_BODY),
                                )
                            }
                            if (entry.creationTimeMillis > 0L) {
                                InfoField(
                                    label = stringResource(R.string.created_at),
                                    value = dateFormatter.format(java.util.Date(entry.creationTimeMillis)),
                                )
                            }
                            if (entry.lastModificationTimeMillis > 0L) {
                                InfoField(
                                    label = stringResource(R.string.note_detail_updated_at, "").trim(),
                                    value = dateFormatter.format(
                                        java.util.Date(entry.lastModificationTimeMillis)
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveVaultWalletDetail(entry: ActiveVaultEntry) {
    val view = ActiveVaultWalletProjection.view(entry)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DetailCardSurface {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (view?.kind == ActiveVaultContentKind.BANK_CARD) {
                    Text(
                        text = stringResource(R.string.card_details),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    val fields = view.fields.associate { it.label to it.value }
                    takagi.ru.monica.ui.components.EntryPaymentDetails(
                        number = fields["Card Number"].orEmpty(),
                        holder = fields["Card Holder"].orEmpty(),
                        expiry = listOf(fields["Expiry Month"], fields["Expiry Year"])
                            .filterNotNull().filter { it.isNotBlank() }.joinToString("/"),
                        cvv = fields["Card CVV"].orEmpty(),
                    )
                }
                InfoField(
                    label = stringResource(R.string.kdx08a_group),
                    value = entry.groupPath.ifBlank { "-" },
                )
                view?.fields
                    ?.filter { it.value.isNotBlank() }
                    ?.filterNot { view.kind == ActiveVaultContentKind.BANK_CARD && it.label in setOf(
                        "Card Number", "Card Holder", "Expiry Month", "Expiry Year", "Card CVV",
                    ) }
                    ?.forEach { field ->
                        val label = walletFieldLabel(field.label)
                        if (field.secret) {
                            ActiveVaultWalletSecretField(label = label, value = field.value)
                        } else {
                            InfoField(label = label, value = field.value)
                        }
                    }
                if (view == null || view.fields.none { it.value.isNotBlank() }) {
                    Text(
                        text = stringResource(R.string.kdx08b_detail_unavailable),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (entry.notes.isNotBlank()) {
            DetailCardSurface {
                SelectionContainer {
                    Text(
                        text = entry.notes,
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveVaultWalletSecretField(
    label: String,
    value: String,
) {
    var visible by remember(value) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (visible) value else MASK,
                modifier = Modifier.weight(1f).testTag(TAG_WALLET_SECRET),
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = if (visible) FontFamily.Monospace else null,
                fontWeight = FontWeight.Medium,
            )
            IconButton(
                onClick = { visible = !visible },
                modifier = Modifier.testTag(TAG_WALLET_SECRET_TOGGLE),
            ) {
                Icon(
                    imageVector = if (visible) {
                        MonicaIcons.Security.visibilityOff
                    } else {
                        MonicaIcons.Security.visibility
                    },
                    contentDescription = stringResource(
                        if (visible) R.string.hide else R.string.show
                    ),
                )
            }
        }
    }
}

@Composable
private fun ActiveVaultOtpDetail(
    entry: ActiveVaultEntry,
    code: ActiveVaultOtpCode?,
    boundPassword: ActiveVaultContentIndexRow?,
) {
    val context = LocalContext.current
    val data = ActiveVaultOtpProjection.totpData(entry)
    var showQr by remember(entry.uuid) { mutableStateOf(false) }
    var hotpCounter by remember(entry.uuid) { mutableStateOf(data?.counter ?: 0L) }
    var hotpCode by remember(entry.uuid) { mutableStateOf<String?>(null) }
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    fun copyCode(value: String) {
        if (value.isBlank()) return
        clipboard.setPrimaryClip(ClipData.newPlainText("TOTP Code", value.replace(" ", "")))
        Toast.makeText(context, context.getString(R.string.verification_code_copied), Toast.LENGTH_SHORT)
            .show()
    }

    if (showQr && data != null) {
        TotpQrCodeDialog(
            data = data,
            title = entry.title.ifBlank { stringResource(R.string.kdx08a_otp_code) },
            onDismiss = { showQr = false },
        )
    }

    DetailCardSurface {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            InfoField(
                label = stringResource(R.string.kdx08a_account),
                value = data?.accountName?.ifBlank { entry.userName } ?: entry.userName.ifBlank { "-" },
            )
            InfoField(
                label = stringResource(R.string.kdx08a_issuer),
                value = data?.issuer?.ifBlank { entry.title } ?: entry.title.ifBlank { "-" },
            )
            if (boundPassword != null) {
                InfoField(
                    label = stringResource(R.string.kdx08a_bound_password),
                    value = boundPassword.title.ifBlank { "-" },
                )
            }

            when (code) {
                is ActiveVaultOtpCode.Available -> {
                    val period = code.periodSeconds.coerceAtLeast(1)
                    val remainingRatio = (code.remainingSeconds.toFloat() / period).coerceIn(0f, 1f)
                    val primaryColor = MaterialTheme.colorScheme.primary
                    val trackColor = MaterialTheme.colorScheme.surfaceVariant
                    Box(
                        modifier = Modifier
                            .size(176.dp)
                            .align(Alignment.CenterHorizontally),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(Modifier.fillMaxSize()) {
                            val strokeWidth = 10.dp.toPx()
                            val inset = strokeWidth / 2f
                            val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
                            drawArc(
                                color = trackColor,
                                startAngle = -90f,
                                sweepAngle = 360f,
                                useCenter = false,
                                topLeft = Offset(inset, inset),
                                size = arcSize,
                                style = Stroke(width = strokeWidth),
                            )
                            drawArc(
                                color = primaryColor,
                                startAngle = -90f,
                                sweepAngle = 360f * remainingRatio,
                                useCenter = false,
                                topLeft = Offset(inset, inset),
                                size = arcSize,
                                style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
                            )
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = formatOtpCode(code.code, data?.otpType ?: OtpType.TOTP),
                                modifier = Modifier.testTag(TAG_OTP_CODE),
                                style = MaterialTheme.typography.headlineMedium,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stringResource(
                                    R.string.kdx08a_otp_remaining,
                                    code.remainingSeconds,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IconButton(onClick = { copyCode(code.code) }) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = stringResource(R.string.copy),
                            )
                        }
                        if (data != null) {
                            IconButton(onClick = { showQr = true }) {
                                Icon(
                                    imageVector = Icons.Default.QrCode2,
                                    contentDescription = stringResource(R.string.legacy_ui_qr_code),
                                )
                            }
                        }
                    }
                }

                ActiveVaultOtpCode.Hotp -> {
                    if (hotpCode != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = formatOtpCode(hotpCode.orEmpty(), OtpType.HOTP),
                                modifier = Modifier.weight(1f).testTag(TAG_OTP_CODE),
                                style = MaterialTheme.typography.headlineMedium,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                            )
                            IconButton(onClick = { copyCode(hotpCode.orEmpty()) }) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = stringResource(R.string.copy),
                                )
                            }
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.kdx08a_hotp_unavailable),
                            modifier = Modifier.testTag(TAG_OTP_UNAVAILABLE),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (data != null) {
                        Row(
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    hotpCounter += 1L
                                    hotpCode = runCatching {
                                        TotpGenerator.generateOtp(
                                            data.copy(counter = hotpCounter),
                                            currentCounter = hotpCounter,
                                        )
                                    }.getOrNull()
                                },
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.kdx08a_hotp_generate))
                            }
                            IconButton(onClick = { showQr = true }) {
                                Icon(
                                    imageVector = Icons.Default.QrCode2,
                                    contentDescription = stringResource(R.string.legacy_ui_qr_code),
                                )
                            }
                        }
                    }
                }

                ActiveVaultOtpCode.Unavailable, null -> {
                    Text(
                        text = stringResource(R.string.kdx08a_otp_unavailable),
                        modifier = Modifier.testTag(TAG_OTP_UNAVAILABLE),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (data != null) {
                        TextButton(onClick = { showQr = true }) {
                            Icon(Icons.Default.QrCode2, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.legacy_ui_qr_code))
                        }
                    }
                }
            }

            if (entry.notes.isNotBlank()) {
                SelectionContainer {
                    Text(
                        text = entry.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun ActiveVaultContentEditorDraft.toOtpDraft(): ActiveVaultOtpDraft =
    ActiveVaultOtpDraft(
        secret = secret,
        issuer = issuer,
        accountName = userName,
        period = period.toIntOrNull() ?: 30,
        digits = digits.toIntOrNull() ?: 6,
        algorithm = algorithm,
        otpType = otpType,
        counter = counter.toLongOrNull() ?: 0L,
        pin = pin,
        associatedApp = associatedApp,
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActiveVaultGroupPicker(
    groupPath: String,
    groupPaths: List<String>,
    enabled: Boolean,
    onGroupPathChange: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val options = remember(groupPaths) { listOf("") + groupPaths }
    val ungroupedLabel = stringResource(R.string.kdx06b_ungrouped)
    ExposedDropdownMenuBox(
        expanded = expanded && enabled,
        onExpandedChange = { if (enabled) expanded = it },
    ) {
        OutlinedTextField(
            value = groupPath.ifBlank { ungroupedLabel },
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = { Text(stringResource(R.string.kdx08a_group)) },
            leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded && enabled) },
            singleLine = true,
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth()
                .testTag(TAG_EDITOR_GROUP),
        )
        ExposedDropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false },
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.ifBlank { ungroupedLabel }) },
                    onClick = {
                        expanded = false
                        onGroupPathChange(option)
                    },
                )
            }
        }
    }
}

private fun formatOtpCode(code: String, otpType: OtpType): String {
    val compact = code.replace(" ", "")
    if (compact.length <= 4) return compact
    if (otpType == OtpType.STEAM && compact.length == 5) {
        return "${compact.substring(0, 2)} ${compact.substring(2)}"
    }
    return if (compact.length % 2 == 0) {
        compact.chunked(compact.length / 2).joinToString(" ")
    } else {
        compact.chunked(3).joinToString(" ")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActiveVaultContentEditor(
    draft: ActiveVaultContentEditorDraft,
    saving: Boolean,
    groupPaths: List<String>,
    onDraftChange: (ActiveVaultContentEditorDraft) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onScanOtpQr: (() -> Unit)? = null,
    pendingQrResult: String? = null,
    onConsumePendingQrResult: () -> Unit = {},
) {
    val context = LocalContext.current
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    var secretVisible by remember { mutableStateOf(false) }

    fun applyOtpUri(raw: String): Boolean {
        val parsed = when (val scan = TotpUriParser.parseScannedContent(raw)) {
            is TotpScanParseResult.Single -> scan.item
            is TotpScanParseResult.Multiple -> scan.items.firstOrNull()
            else -> null
        } ?: return false
        val data = parsed.totpData
        onDraftChange(
            draft.copy(
                title = draft.title.ifBlank { parsed.suggestedTitle },
                userName = draft.userName.ifBlank { data.accountName },
                issuer = data.issuer,
                secret = data.secret,
                period = data.period.toString(),
                digits = data.digits.toString(),
                algorithm = data.algorithm,
                otpType = data.otpType,
                counter = data.counter.toString(),
                pin = data.pin,
                associatedApp = data.associatedApp,
            )
        )
        return true
    }

    LaunchedEffect(pendingQrResult) {
        val value = pendingQrResult ?: return@LaunchedEffect
        applyOtpUri(value)
        onConsumePendingQrResult()
    }

    val previewData = remember(
        draft.secret,
        draft.period,
        draft.digits,
        draft.algorithm,
        draft.otpType,
        draft.counter,
        draft.pin,
    ) {
        if (draft.kind != ActiveVaultWritableKind.TOTP || draft.secret.isBlank()) {
            null
        } else {
            draft.toOtpDraft().toTotpData(draft.title)
        }
    }
    val previewCode = remember(previewData) {
        previewData?.let { data ->
            runCatching {
                TotpGenerator.generateOtp(
                    data,
                    currentSeconds = System.currentTimeMillis() / 1000L,
                )
            }.getOrNull()
        }
    }
    Column(Modifier.fillMaxSize().testTag(TAG_EDITOR)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    when {
                        draft.kind == ActiveVaultWritableKind.TOTP &&
                            draft.editorKind == ActiveVaultContentEditorKind.CREATE ->
                            R.string.kdx08a_new_otp
                        draft.kind == ActiveVaultWritableKind.TOTP -> R.string.kdx08a_edit_otp
                        draft.kind == ActiveVaultWritableKind.NOTE &&
                            draft.editorKind == ActiveVaultContentEditorKind.CREATE ->
                            R.string.kdx08a_new_note
                        draft.kind == ActiveVaultWritableKind.NOTE -> R.string.kdx08a_edit_note
                        draft.editorKind == ActiveVaultContentEditorKind.CREATE ->
                            walletCreateLabelRes(draft.kind)
                        else -> walletEditLabelRes(draft.kind)
                    }
                ),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onCancel,
                enabled = !saving,
                modifier = Modifier.testTag(TAG_CANCEL),
            ) {
                Icon(
                    imageVector = MonicaIcons.Action.close,
                    contentDescription = stringResource(R.string.cancel),
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = draft.title,
                onValueChange = { onDraftChange(draft.copy(title = it)) },
                modifier = Modifier.fillMaxWidth().testTag(TAG_EDITOR_TITLE),
                label = { Text(stringResource(R.string.kdx06b_title)) },
                singleLine = true,
                enabled = !saving,
            )
            ActiveVaultGroupPicker(
                groupPath = draft.groupPath,
                groupPaths = groupPaths,
                enabled = !saving,
                onGroupPathChange = { onDraftChange(draft.copy(groupPath = it)) },
            )
            FilterChip(
                selected = draft.favorite,
                onClick = { onDraftChange(draft.copy(favorite = !draft.favorite)) },
                enabled = !saving,
                label = { Text(stringResource(R.string.favorite)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Star,
                        contentDescription = null,
                    )
                },
                modifier = Modifier.testTag(TAG_EDITOR_FAVORITE),
            )
            if (draft.kind == ActiveVaultWritableKind.TOTP) {
                OutlinedTextField(
                    value = draft.userName,
                    onValueChange = { onDraftChange(draft.copy(userName = it)) },
                    modifier = Modifier.fillMaxWidth().testTag(TAG_EDITOR_ACCOUNT),
                    label = { Text(stringResource(R.string.kdx08a_account)) },
                    singleLine = true,
                    enabled = !saving,
                )
                OutlinedTextField(
                    value = draft.issuer,
                    onValueChange = { onDraftChange(draft.copy(issuer = it)) },
                    modifier = Modifier.fillMaxWidth().testTag(TAG_EDITOR_ISSUER),
                    label = { Text(stringResource(R.string.kdx08a_issuer)) },
                    singleLine = true,
                    enabled = !saving,
                )
                OutlinedTextField(
                    value = draft.secret,
                    onValueChange = { onDraftChange(draft.copy(secret = it)) },
                    modifier = Modifier.fillMaxWidth().testTag(TAG_EDITOR_SECRET),
                    label = { Text(stringResource(R.string.kdx08a_secret)) },
                    singleLine = true,
                    enabled = !saving,
                    visualTransformation = if (secretVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = {
                                val pasted = clipboard.primaryClip
                                    ?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)
                                    ?.coerceToText(context)
                                    ?.toString()
                                    .orEmpty()
                                if (pasted.isNotBlank() && !applyOtpUri(pasted)) {
                                    onDraftChange(draft.copy(secret = pasted.trim()))
                                }
                            }) {
                                Icon(
                                    imageVector = Icons.Default.ContentPaste,
                                    contentDescription = stringResource(
                                        R.string.kdx08a_import_from_clipboard
                                    ),
                                )
                            }
                            if (onScanOtpQr != null) {
                                IconButton(onClick = onScanOtpQr) {
                                    Icon(
                                        imageVector = Icons.Default.QrCode2,
                                        contentDescription = stringResource(
                                            R.string.quick_action_scan_qr
                                        ),
                                    )
                                }
                            }
                            IconButton(onClick = { secretVisible = !secretVisible }) {
                                Icon(
                                    imageVector = if (secretVisible) {
                                        MonicaIcons.Security.visibilityOff
                                    } else {
                                        MonicaIcons.Security.visibility
                                    },
                                    contentDescription = stringResource(
                                        if (secretVisible) R.string.hide else R.string.show
                                    ),
                                )
                            }
                        }
                    },
                )
                OtpTypeSelector(
                    type = draft.otpType,
                    onChange = { type ->
                        val params = OtpParametersDraft(
                            period = draft.period,
                            digits = draft.digits,
                            algorithm = draft.algorithm,
                            counter = draft.counter,
                            pin = draft.pin,
                        ).selectType(type)
                        onDraftChange(
                            draft.copy(
                                otpType = type,
                                period = params.period,
                                digits = params.digits,
                                algorithm = params.algorithm,
                            )
                        )
                    },
                )
                OtpParameterFields(
                    type = draft.otpType,
                    draft = OtpParametersDraft(
                        period = draft.period,
                        digits = draft.digits,
                        algorithm = draft.algorithm,
                        counter = draft.counter,
                        pin = draft.pin,
                    ),
                    onChange = { params ->
                        onDraftChange(
                            draft.copy(
                                period = params.period,
                                digits = params.digits,
                                algorithm = params.algorithm,
                                counter = params.counter,
                                pin = params.pin,
                            )
                        )
                    },
                )
                OutlinedTextField(
                    value = draft.associatedApp,
                    onValueChange = { onDraftChange(draft.copy(associatedApp = it)) },
                    modifier = Modifier.fillMaxWidth().testTag(TAG_EDITOR_ASSOCIATED_APP),
                    label = { Text(stringResource(R.string.associated_app)) },
                    singleLine = true,
                    enabled = !saving,
                )
                OutlinedTextField(
                    value = draft.notes,
                    onValueChange = { onDraftChange(draft.copy(notes = it)) },
                    modifier = Modifier.fillMaxWidth().testTag(TAG_EDITOR_NOTES),
                    label = { Text(stringResource(R.string.notes)) },
                    minLines = 2,
                    maxLines = 6,
                    enabled = !saving,
                )
                Text(
                    text = previewCode?.let { code ->
                        formatOtpCode(code, draft.otpType)
                    } ?: stringResource(R.string.kdx08a_otp_preview_invalid),
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = if (previewCode != null) FontFamily.Monospace else null,
                    color = if (previewCode != null) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    modifier = Modifier.testTag(TAG_EDITOR_PREVIEW),
                )
            } else if (draft.kind == ActiveVaultWritableKind.NOTE) {
                OutlinedTextField(
                    value = draft.body,
                    onValueChange = { onDraftChange(draft.copy(body = it)) },
                    modifier = Modifier.fillMaxWidth().testTag(TAG_EDITOR_BODY),
                    label = { Text(stringResource(R.string.kdx08a_note_body)) },
                    minLines = 8,
                    maxLines = 20,
                    enabled = !saving,
                )
            } else {
                draft.walletFields.forEachIndexed { index, field ->
                    var visible by remember(field.value) { mutableStateOf(false) }
                    OutlinedTextField(
                        value = field.value,
                        onValueChange = { value ->
                            val updated = draft.walletFields.toMutableList()
                            updated[index] = field.copy(value = value)
                            onDraftChange(draft.copy(walletFields = updated))
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("$TAG_WALLET_FIELD_PREFIX$index"),
                        label = { Text(walletFieldLabel(field.label)) },
                        singleLine = true,
                        enabled = !saving,
                        visualTransformation = if (field.secret && !visible) {
                            PasswordVisualTransformation()
                        } else {
                            VisualTransformation.None
                        },
                        trailingIcon = if (field.secret) {
                            {
                                IconButton(onClick = { visible = !visible }) {
                                    Icon(
                                        imageVector = if (visible) {
                                            MonicaIcons.Security.visibilityOff
                                        } else {
                                            MonicaIcons.Security.visibility
                                        },
                                        contentDescription = stringResource(
                                            if (visible) R.string.hide else R.string.show
                                        ),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
                OutlinedTextField(
                    value = draft.notes,
                    onValueChange = { onDraftChange(draft.copy(notes = it)) },
                    modifier = Modifier.fillMaxWidth().testTag(TAG_EDITOR_NOTES),
                    label = { Text(stringResource(R.string.notes)) },
                    minLines = 2,
                    maxLines = 6,
                    enabled = !saving,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    enabled = !saving,
                    modifier = Modifier.weight(1f).testTag(TAG_CANCEL),
                ) {
                    Text(stringResource(R.string.cancel))
                }
                Button(
                    onClick = onSave,
                    enabled = !saving && draft.title.isNotBlank(),
                    modifier = Modifier.weight(1f).testTag(TAG_SAVE),
                ) {
                    if (saving) {
                        ActiveVaultButtonProgress(stringResource(R.string.save))
                    } else {
                        Text(stringResource(R.string.save))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ContentDeleteConfirmDialog(
    state: ActiveVaultContentWriteUiState.DeleteConfirm,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!state.saving) onDismiss() },
        title = { Text(stringResource(R.string.delete)) },
        text = { Text(stringResource(R.string.kdx06b_delete_confirm_body, state.title)) },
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
private fun ContentWriteFeedbackDialog(
    state: ActiveVaultContentWriteUiState.Feedback,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.kdx06b_save_failed)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(writeFailureMessageRes(state.failure)),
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
                Button(onClick = onRetry, modifier = Modifier.testTag(TAG_RETRY)) {
                    Text(stringResource(R.string.retry))
                }
            } else {
                Button(onClick = onDismiss, modifier = Modifier.testTag(TAG_DISMISS)) {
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

private fun addActionLabelRes(surface: ActiveVaultContentSurface): Int = when (surface) {
    ActiveVaultContentSurface.OTP -> R.string.kdx08a_add_otp
    ActiveVaultContentSurface.NOTE -> R.string.kdx08a_add_note
    ActiveVaultContentSurface.BANK_CARD -> R.string.kdx08b_add_bank_card
    ActiveVaultContentSurface.DOCUMENT -> R.string.kdx08b_add_document
    ActiveVaultContentSurface.BILLING_ADDRESS -> R.string.kdx08b_add_address
    ActiveVaultContentSurface.PAYMENT_ACCOUNT -> R.string.kdx08b_add_payment_account
}

private fun editActionLabelRes(surface: ActiveVaultContentSurface): Int = when (surface) {
    ActiveVaultContentSurface.OTP -> R.string.kdx08a_edit_otp
    ActiveVaultContentSurface.NOTE -> R.string.kdx08a_edit_note
    ActiveVaultContentSurface.BANK_CARD -> R.string.kdx08b_edit_bank_card
    ActiveVaultContentSurface.DOCUMENT -> R.string.kdx08b_edit_document
    ActiveVaultContentSurface.BILLING_ADDRESS -> R.string.kdx08b_edit_address
    ActiveVaultContentSurface.PAYMENT_ACCOUNT -> R.string.kdx08b_edit_payment_account
}

private fun deleteActionLabelRes(surface: ActiveVaultContentSurface): Int = when (surface) {
    ActiveVaultContentSurface.OTP -> R.string.kdx08a_delete_otp
    ActiveVaultContentSurface.NOTE -> R.string.kdx08a_delete_note
    ActiveVaultContentSurface.BANK_CARD -> R.string.kdx08b_delete_bank_card
    ActiveVaultContentSurface.DOCUMENT -> R.string.kdx08b_delete_document
    ActiveVaultContentSurface.BILLING_ADDRESS -> R.string.kdx08b_delete_address
    ActiveVaultContentSurface.PAYMENT_ACCOUNT -> R.string.kdx08b_delete_payment_account
}

private fun emptyLabelRes(surface: ActiveVaultContentSurface): Int = when (surface) {
    ActiveVaultContentSurface.OTP -> R.string.kdx08a_empty_otp
    ActiveVaultContentSurface.NOTE -> R.string.kdx08a_empty_notes
    ActiveVaultContentSurface.BANK_CARD -> R.string.kdx08b_empty_bank_cards
    ActiveVaultContentSurface.DOCUMENT -> R.string.kdx08b_empty_documents
    ActiveVaultContentSurface.BILLING_ADDRESS -> R.string.kdx08b_empty_addresses
    ActiveVaultContentSurface.PAYMENT_ACCOUNT -> R.string.kdx08b_empty_payment_accounts
}

private fun walletCreateLabelRes(kind: ActiveVaultWritableKind): Int = when (kind) {
    ActiveVaultWritableKind.BANK_CARD -> R.string.kdx08b_new_bank_card
    ActiveVaultWritableKind.DOCUMENT -> R.string.kdx08b_new_document
    ActiveVaultWritableKind.BILLING_ADDRESS -> R.string.kdx08b_new_address
    ActiveVaultWritableKind.PAYMENT_ACCOUNT -> R.string.kdx08b_new_payment_account
    else -> R.string.kdx08a_new_note
}

private fun walletEditLabelRes(kind: ActiveVaultWritableKind): Int = when (kind) {
    ActiveVaultWritableKind.BANK_CARD -> R.string.kdx08b_edit_bank_card
    ActiveVaultWritableKind.DOCUMENT -> R.string.kdx08b_edit_document
    ActiveVaultWritableKind.BILLING_ADDRESS -> R.string.kdx08b_edit_address
    ActiveVaultWritableKind.PAYMENT_ACCOUNT -> R.string.kdx08b_edit_payment_account
    else -> R.string.kdx08a_edit_note
}

/**
 * Canonical KDBX field labels are mapped to existing localized labels where
 * one exists; unknown custom-field labels are shown verbatim.
 */
@Composable
private fun walletFieldLabel(label: String): String {
    val res = walletLabelRes(label) ?: return label
    return stringResource(res)
}

private fun walletLabelRes(label: String): Int? = when (label) {
    "cardNumber", "Card Number" -> R.string.card_number
    "cardholderName", "Card Holder" -> R.string.card_holder
    "expiryMonth", "Expiry Month" -> R.string.kdx08b_expiry_month
    "expiryYear", "Expiry Year" -> R.string.kdx08b_expiry_year
    "cvv", "Card CVV" -> R.string.cvv
    "bankName", "Bank Name" -> R.string.bank_name
    "brand", "Brand" -> R.string.bank_card_brand_label
    "nickname", "Nickname" -> R.string.bank_card_nickname_label
    "billingAddress", "Billing Address" -> R.string.billing_address
    "documentType", "Document Type" -> R.string.document_type
    "documentNumber", "Document Number" -> R.string.document_number
    "fullName", "Full Name" -> R.string.full_name
    "issuedDate", "Issued Date" -> R.string.issued_date
    "expiryDate", "Expiry Date" -> R.string.expiry_date
    "issuedBy", "Issued By" -> R.string.issued_by
    "nationality", "Nationality" -> R.string.nationality
    "additionalInfo", "Additional Info" -> R.string.document_additional_info_label
    "streetAddress", "Street Address" -> R.string.street_address
    "apartment", "Apartment" -> R.string.apartment
    "city", "City" -> R.string.city
    "stateProvince", "State/Province" -> R.string.state_province
    "postalCode", "Postal Code" -> R.string.postal_code
    "country", "Country" -> R.string.country
    "phone", "Phone" -> R.string.phone
    "email", "Email" -> R.string.email
    "provider", "Provider" -> R.string.payment_account_provider
    "accountName", "Account Name" -> R.string.account_name
    "accountHolderName", "Account Holder" -> R.string.payment_account_holder
    "username", "Username" -> R.string.username
    "accountId", "Account ID" -> R.string.payment_account_id
    "maskedAccountNumber", "Account Number" -> R.string.payment_account_masked_number
    else -> null
}

private const val TAG_ROOT = "kdx08a_active_root"
private const val TAG_READ_ONLY = "kdx08a_read_only"
private const val TAG_LOCK = "kdx08a_lock"
private const val TAG_SEARCH = "kdx08a_search"
internal const val TAG_LIST = "kdx08a_list"
internal const val TAG_EMPTY = "kdx08a_empty"
internal const val TAG_ROW_PREFIX = "kdx08a_row_"
private const val TAG_DETAIL = "kdx08a_detail"
private const val TAG_DETAIL_FAILED = "kdx08a_detail_failed"
private const val TAG_OTP_CODE = "kdx08a_otp_code"
private const val TAG_OTP_UNAVAILABLE = "kdx08a_otp_unavailable"
private const val TAG_NOTE_BODY = "kdx08a_note_body"
private const val TAG_BACK = "kdx08a_back"
private const val TAG_SWITCH = "kdx08a_switch"
internal const val TAG_ADD = "kdx08a_add"
private const val TAG_EDIT = "kdx08a_edit"
private const val TAG_DELETE = "kdx08a_delete"
private const val TAG_EDITOR = "kdx08a_editor"
private const val TAG_EDITOR_TITLE = "kdx08a_editor_title"
private const val TAG_EDITOR_ACCOUNT = "kdx08a_editor_account"
private const val TAG_EDITOR_ISSUER = "kdx08a_editor_issuer"
private const val TAG_EDITOR_SECRET = "kdx08a_editor_secret"
private const val TAG_EDITOR_PERIOD = "kdx08a_editor_period"
private const val TAG_EDITOR_DIGITS = "kdx08a_editor_digits"
private const val TAG_EDITOR_ALGORITHM = "kdx08a_editor_algorithm"
private const val TAG_EDITOR_PREVIEW = "kdx08a_editor_preview"
private const val TAG_EDITOR_BODY = "kdx08a_editor_body"
private const val TAG_EDITOR_FAVORITE = "kdx08a_editor_favorite"
private const val TAG_EDITOR_GROUP = "kdx08a_editor_group"
private const val TAG_EDITOR_ASSOCIATED_APP = "kdx08a_editor_associated_app"
private val OTP_ALGORITHMS = listOf("SHA1", "SHA256", "SHA512")
private val OTP_DIGITS = listOf("6", "8")
private val OTP_PERIODS = listOf("30", "60")
private const val TAG_EDITOR_NOTES = "kdx08a_editor_notes"
private const val TAG_WALLET_SECRET = "kdx08b_wallet_secret"
private const val TAG_WALLET_SECRET_TOGGLE = "kdx08b_wallet_secret_toggle"
private const val TAG_WALLET_FIELD_PREFIX = "kdx08b_wallet_field_"
private const val TAG_WALLET_TABS = "kdx08b_wallet_tabs"
private const val TAG_WALLET_TAB_PREFIX = "kdx08b_wallet_tab_"
private const val TAG_SAVE = "kdx08a_save"
private const val TAG_CANCEL = "kdx08a_cancel"
private const val TAG_CONFIRM_DELETE = "kdx08a_confirm_delete"
private const val TAG_FEEDBACK = "kdx08a_feedback"
private const val TAG_RETRY = "kdx08a_retry"
private const val TAG_DISMISS = "kdx08a_dismiss"
private const val MASK = "••••••••"
