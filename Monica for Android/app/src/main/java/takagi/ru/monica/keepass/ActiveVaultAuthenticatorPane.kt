package takagi.ru.monica.keepass

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import takagi.ru.monica.R
import takagi.ru.monica.data.AppSettings
import takagi.ru.monica.data.AuthenticatorLayoutMode
import takagi.ru.monica.data.UnifiedProgressBarMode
import takagi.ru.monica.data.model.OtpType
import takagi.ru.monica.data.model.TotpData
import takagi.ru.monica.ui.common.pull.PullSearchDefaults
import takagi.ru.monica.ui.common.pull.PullSearchHint
import takagi.ru.monica.ui.common.pull.rememberPullToSearchState
import takagi.ru.monica.ui.components.MonicaTileGrid
import takagi.ru.monica.ui.components.TotpQrCodeDialog
import takagi.ru.monica.ui.components.UnifiedProgressBar
import takagi.ru.monica.ui.password.PasskeyScanTopActionsMenuItem
import takagi.ru.monica.ui.password.PasswordTopActionsDropdownMenu
import takagi.ru.monica.ui.password.TopActionsMenuItem
import takagi.ru.monica.ui.components.TotpCodeCard
import takagi.ru.monica.ui.components.TotpCodeDisplayState
import takagi.ru.monica.ui.components.UnifiedCategoryFilterChipMenuDropdown
import takagi.ru.monica.ui.icons.MonicaIcons
import takagi.ru.monica.ui.rememberTotpTickerMillis
import takagi.ru.monica.ui.totp.AuthenticatorToolbarSurface

/**
 * Dedicated Authenticator tab pane for the active KDBX vault.
 *
 * It projects all entries that carry OTP material (both standalone TOTP items
 * and login/password entries with associated OTP), providing real-time code
 * generation, countdown timers, smooth progress, Steam 5-character formatting,
 * and lease-protected copy/detail actions.
 */
/** One rendering state for the active-vault authenticator surface. */
internal class ActiveVaultAuthenticatorPaneState(
    val readState: ActiveVaultHomeReadState,
    val rows: List<ActiveVaultContentIndexRow>,
    val query: String,
    val detail: ActiveVaultContentDetailState,
    val otpCode: ActiveVaultOtpCode?,
    val writeState: ActiveVaultContentWriteUiState,
    val settings: AppSettings = AppSettings(),
    val pendingOtpQrResult: String? = null,
    val showStandaloneSettingsEntry: Boolean = false,
    val showCreateFab: Boolean = false,
    val activeDatabaseId: Long? = null,
    val passwordViewModel: takagi.ru.monica.viewmodel.PasswordViewModel? = null,
    val totpViewModel: takagi.ru.monica.viewmodel.TotpViewModel? = null,
    val localKeePassViewModel: takagi.ru.monica.viewmodel.LocalKeePassViewModel? = null,
    val activeVaultPasswords: List<takagi.ru.monica.data.PasswordEntry> = emptyList(),
)

/** User intents accepted by the active-vault authenticator surface. */
internal class ActiveVaultAuthenticatorPaneActions(
    val onQueryChange: (String) -> Unit,
    val onOpenDetail: (String) -> Unit,
    val onCloseDetail: () -> Unit,
    val onLock: () -> Unit,
    val onExit: () -> Unit,
    val onSwitchVault: () -> Unit,
    val onStartCreate: () -> Unit,
    val onStartCreateInGroup: ((String?) -> Unit)? = null,
    val onGroupSelectedForCreate: (String?) -> Unit = {},
    val onStartEdit: () -> Unit,
    val onDraftChange: (ActiveVaultContentEditorDraft) -> Unit,
    val onSave: () -> Unit,
    val onCancelEditor: () -> Unit,
    val onRequestDelete: () -> Unit,
    val onConfirmDelete: () -> Unit,
    val onCancelDelete: () -> Unit,
    val onRetry: () -> Unit,
    val onDismissFeedback: () -> Unit,
    val onAuthenticatorLayoutModeChange: (AuthenticatorLayoutMode) -> Unit = {},
    val onQuickScanTotp: (() -> Unit)? = null,
    val onConsumePendingOtpQrResult: () -> Unit = {},
    val onOpenStandaloneSettings: (() -> Unit)? = null,
    val onScanFidoQr: (() -> Unit)? = null,
    val onSaveFromOriginalEditor: ((
        ActiveVaultPasswordDraft,
        String?,
        Long?,
        (VaultWriteOutcome) -> Unit,
    ) -> Unit)? = null,
    val onImportFromOriginalEditor: ((
        List<takagi.ru.monica.util.TotpParseResult>,
        String,
        (takagi.ru.monica.viewmodel.TotpMigrationSaveResult) -> Unit,
    ) -> Unit)? = null,
    val onRequestDeleteRow: ((String, String) -> Unit)? = null,
    val onToggleFavoriteRow: ((String) -> Unit)? = null,
    val onLoadTotpData: (suspend (String) -> TotpData?)? = null,
)

@Composable
internal fun ActiveVaultAuthenticatorPane(
    paneState: ActiveVaultAuthenticatorPaneState,
    actions: ActiveVaultAuthenticatorPaneActions,
    read: ActiveVaultHomeReadCoordinator = VaultContentReads.active,
    modifier: Modifier = Modifier,
) {
    val state = paneState.readState
    val rows = paneState.rows
    val query = paneState.query
    val detail = paneState.detail
    val otpCode = paneState.otpCode
    val writeState = paneState.writeState
    val settings = paneState.settings
    val pendingOtpQrResult = paneState.pendingOtpQrResult
    val showStandaloneSettingsEntry = paneState.showStandaloneSettingsEntry
    val showCreateFab = paneState.showCreateFab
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
    val onAuthenticatorLayoutModeChange = actions.onAuthenticatorLayoutModeChange
    val onQuickScanTotp = actions.onQuickScanTotp
    val onConsumePendingOtpQrResult = actions.onConsumePendingOtpQrResult
    val onOpenStandaloneSettings = actions.onOpenStandaloneSettings
    val onScanFidoQr = actions.onScanFidoQr
    val onSaveFromOriginalEditor = actions.onSaveFromOriginalEditor
    val onImportFromOriginalEditor = actions.onImportFromOriginalEditor
    val onRequestDeleteRow = actions.onRequestDeleteRow
    val onToggleFavoriteRow = actions.onToggleFavoriteRow
    val onLoadTotpData = actions.onLoadTotpData
    ActiveVaultContentPane(
        paneState = ActiveVaultContentPaneState(
            surface = ActiveVaultContentSurface.OTP,
            readState = state,
            rows = rows,
            query = query,
            detail = detail,
            otpCode = otpCode,
            writeState = writeState,
            appSettings = settings,
            pendingOtpQrResult = pendingOtpQrResult,
            activeDatabaseId = activeDatabaseId,
            passwordViewModel = passwordViewModel,
            totpViewModel = totpViewModel,
            localKeePassViewModel = localKeePassViewModel,
            activeVaultPasswords = activeVaultPasswords,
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
            onScanOtpQr = onQuickScanTotp,
            onConsumePendingOtpQrResult = onConsumePendingOtpQrResult,
            onSaveFromOriginalEditor = onSaveFromOriginalEditor,
            onImportFromOriginalEditor = onImportFromOriginalEditor,
        ),
        read = read,
        modifier = modifier,
        listContent = if (state is ActiveVaultHomeReadState.Active) {
            {
                ActiveVaultAuthenticatorList(
                    databaseName = state.databaseName,
                    read = read,
                    rows = rows,
                    query = query,
                    readOnly = state.readOnly,
                    settings = settings,
                    onQueryChange = onQueryChange,
                    onOpenDetail = onOpenDetail,
                    onLock = onLock,
                    onAdd = if (!state.readOnly) onStartCreate else null,
                    onAddInGroup = if (!state.readOnly) onStartCreateInGroup else null,
                    onGroupSelectedForCreate = onGroupSelectedForCreate,
                    onAuthenticatorLayoutModeChange = onAuthenticatorLayoutModeChange,
                    onQuickScanTotp = onQuickScanTotp,
                    showStandaloneSettingsEntry = showStandaloneSettingsEntry,
                    onOpenStandaloneSettings = onOpenStandaloneSettings,
                    onScanFidoQr = onScanFidoQr,
                    showCreateFab = showCreateFab,
                    onRequestDeleteRow = onRequestDeleteRow,
                    onToggleFavoriteRow = onToggleFavoriteRow,
                    onLoadTotpData = onLoadTotpData,
                )
            }
        } else null,
    )
}

@Composable
private fun ActiveVaultAuthenticatorList(
    databaseName: String,
    rows: List<ActiveVaultContentIndexRow>,
    query: String,
    readOnly: Boolean,
    settings: AppSettings,
    onQueryChange: (String) -> Unit,
    onOpenDetail: (String) -> Unit,
    onLock: () -> Unit,
    onAdd: (() -> Unit)? = null,
    onAddInGroup: ((String?) -> Unit)? = null,
    onGroupSelectedForCreate: (String?) -> Unit = {},
    onAuthenticatorLayoutModeChange: (AuthenticatorLayoutMode) -> Unit = {},
    onQuickScanTotp: (() -> Unit)? = null,
    showStandaloneSettingsEntry: Boolean = false,
    onOpenStandaloneSettings: (() -> Unit)? = null,
    onScanFidoQr: (() -> Unit)? = null,
    showCreateFab: Boolean = false,
    onRequestDeleteRow: ((String, String) -> Unit)? = null,
    onToggleFavoriteRow: ((String) -> Unit)? = null,
    onLoadTotpData: (suspend (String) -> TotpData?)? = null,
    read: ActiveVaultHomeReadCoordinator,
) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()
    var qrDialogData by remember { mutableStateOf<Pair<TotpData, String>?>(null) }
    var isSearchExpanded by remember { mutableStateOf(query.isNotBlank()) }
    var selectedGroup by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(selectedGroup) {
        onGroupSelectedForCreate(selectedGroup)
    }
    var showCategoryMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }

    val distinctGroups = remember(rows) {
        rows.map { it.groupPath }.filter { it.isNotBlank() && it != "/" }.distinct().sorted()
    }
    val filteredRows = remember(rows, selectedGroup) {
        if (selectedGroup == null) rows else rows.filter { it.groupPath == selectedGroup }
    }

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

    val tickerMillis = rememberTotpTickerMillis(true)
    val nowSeconds = tickerMillis / 1000L
    val isTileLayout = settings.authenticatorLayoutMode == AuthenticatorLayoutMode.TILE

    var totpHeaderHeightPx by remember { mutableIntStateOf(0) }
    val totpHeaderHeight = with(density) { totpHeaderHeightPx.toDp() }

    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {

            PullSearchHint(
                currentOffset = pullSearch.currentOffset,
                triggerDistance = searchTriggerDistance,
                modifier = Modifier.padding(top = totpHeaderHeight),
            )
            if (filteredRows.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .offset { IntOffset(0, pullSearch.currentOffset.toInt()) }
                        .then(pullSearch.gestureModifier)
                        .testTag(TAG_EMPTY),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.kdx08a_empty_otp),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (isTileLayout) {
                MonicaTileGrid(
                    state = rememberLazyGridState(),
                    modifier = Modifier
                        .fillMaxSize()
                        .offset { IntOffset(0, pullSearch.currentOffset.toInt()) }
                        .then(pullSearch.gestureModifier)
                        .testTag(TAG_LIST),
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        top = totpHeaderHeight + 12.dp,
                        end = 12.dp,
                        bottom = 112.dp,
                    ),
                ) {
                    itemsIndexed(
                        items = filteredRows,
                        key = { _, row -> row.uiKey },
                    ) { index, row ->
                        RenderTotpCard(
                            row = row,
                            index = index,
                            nowSeconds = nowSeconds,
                            clipboard = clipboard,
                            context = context,
                            onOpenDetail = onOpenDetail,
                            readOnly = readOnly,
                            read = read,
                            compactTile = true,
                            settings = settings,
                            onRequestDeleteRow = onRequestDeleteRow,
                            onToggleFavoriteRow = onToggleFavoriteRow,
                            onShowQrCode = if (onLoadTotpData != null) {
                                { targetRow ->
                                    coroutineScope.launch {
                                        val data = onLoadTotpData(targetRow.uiKey)
                                        if (data != null) {
                                            qrDialogData = data to targetRow.title
                                        }
                                    }
                                }
                            } else null,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .offset { IntOffset(0, pullSearch.currentOffset.toInt()) }
                        .then(pullSearch.gestureModifier)
                        .testTag(TAG_LIST),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = totpHeaderHeight + 8.dp, bottom = 112.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(
                        items = filteredRows,
                        key = { _, row -> row.uiKey },
                    ) { index, row ->
                        RenderTotpCard(
                            row = row,
                            index = index,
                            nowSeconds = nowSeconds,
                            clipboard = clipboard,
                            context = context,
                            onOpenDetail = onOpenDetail,
                            readOnly = readOnly,
                            read = read,
                            compactTile = false,
                            settings = settings,
                            onRequestDeleteRow = onRequestDeleteRow,
                            onToggleFavoriteRow = onToggleFavoriteRow,
                            onShowQrCode = if (onLoadTotpData != null) {
                                { targetRow ->
                                    coroutineScope.launch {
                                        val data = onLoadTotpData(targetRow.uiKey)
                                        if (data != null) {
                                            qrDialogData = data to targetRow.title
                                        }
                                    }
                                }
                            } else null,
                        )
                    }
                }
            }

            if (onAdd != null && showCreateFab) {
                FloatingActionButton(
                    onClick = {
                        onAddInGroup?.invoke(selectedGroup) ?: onAdd()
                    },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp)
                        .testTag(TAG_ADD),
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(R.string.kdx08a_add_otp),
                    )
                }
            }
        }

            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .onSizeChanged { totpHeaderHeightPx = it.height }
            ) {
        AuthenticatorToolbarSurface(
            title = if (selectedGroup != null) selectedGroup!!.substringAfterLast('/') else stringResource(R.string.authenticator),
            searchQuery = query,
            onSearchQueryChange = onQueryChange,
            isSearchExpanded = isSearchExpanded,
            onSearchExpandedChange = { isSearchExpanded = it },
            readOnly = readOnly,
            onCategoryClick = { showCategoryMenu = true },
            onMoreClick = { showMoreMenu = true },
            categoryMenuContent = {
                UnifiedCategoryFilterChipMenuDropdown(
                    expanded = showCategoryMenu,
                    onDismissRequest = { showCategoryMenu = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.filter_all)) },
                        onClick = {
                            selectedGroup = null
                            showCategoryMenu = false
                        }
                    )
                    distinctGroups.forEach { group ->
                        DropdownMenuItem(
                            text = { Text(group.substringAfterLast('/')) },
                            onClick = {
                                selectedGroup = group
                                showCategoryMenu = false
                            }
                        )
                    }
                }
            },
            moreMenuContent = {
                PasswordTopActionsDropdownMenu(
                    expanded = showMoreMenu,
                    onDismissRequest = { showMoreMenu = false }
                ) {
                    if (onQuickScanTotp != null) {
                        TopActionsMenuItem(
                            text = { Text(stringResource(R.string.quick_action_scan_qr)) },
                            leadingIcon = { Icon(Icons.Default.QrCodeScanner, contentDescription = null) },
                            onClick = {
                                showMoreMenu = false
                                onQuickScanTotp()
                            }
                        )
                    }
                    if (onScanFidoQr != null) {
                        PasskeyScanTopActionsMenuItem(
                            onDismissMenu = { showMoreMenu = false },
                            onScanFidoQr = onScanFidoQr,
                        )
                    }
                    TopActionsMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (isTileLayout) {
                                        R.string.authenticator_layout_standard
                                    } else {
                                        R.string.authenticator_layout_tile
                                    }
                                )
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (isTileLayout) Icons.Default.ViewList else Icons.Default.GridView,
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            showMoreMenu = false
                            onAuthenticatorLayoutModeChange(
                                if (isTileLayout) AuthenticatorLayoutMode.STANDARD else AuthenticatorLayoutMode.TILE
                            )
                        }
                    )
                    if (showStandaloneSettingsEntry && onOpenStandaloneSettings != null) {
                        TopActionsMenuItem(
                            text = { Text(stringResource(R.string.nav_settings)) },
                            leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null) },
                            onClick = {
                                showMoreMenu = false
                                onOpenStandaloneSettings()
                            }
                        )
                    }
                    TopActionsMenuItem(
                        text = { Text(stringResource(R.string.kdx06a_lock_vault)) },
                        leadingIcon = { Icon(MonicaIcons.Security.lock, contentDescription = null) },
                        onClick = {
                            showMoreMenu = false
                            onLock()
                        }
                    )
                }
            },
            footer = if (settings.validatorUnifiedProgressBar == UnifiedProgressBarMode.ENABLED &&
                filteredRows.isNotEmpty()
            ) {
                {
                    UnifiedProgressBar(
                        style = settings.validatorProgressBarStyle,
                        currentSeconds = nowSeconds,
                        period = 30,
                        smoothProgress = settings.validatorSmoothProgress,
                        timeOffset = (settings.totpTimeOffset * 1000).toLong()
                    )
                }
            } else {
                null
            },
        )

            }
        }

        qrDialogData?.let { (totpData, title) ->
            TotpQrCodeDialog(
                data = totpData,
                title = title,
                onDismiss = { qrDialogData = null }
            )
        }
}

@Composable
private fun RenderTotpCard(
    row: ActiveVaultContentIndexRow,
    index: Int,
    nowSeconds: Long,
    clipboard: ClipboardManager,
    context: Context,
    onOpenDetail: (String) -> Unit,
    readOnly: Boolean,
    read: ActiveVaultHomeReadCoordinator,
    compactTile: Boolean,
    settings: AppSettings,
    onRequestDeleteRow: ((String, String) -> Unit)? = null,
    onToggleFavoriteRow: ((String) -> Unit)? = null,
    onShowQrCode: ((ActiveVaultContentIndexRow) -> Unit)? = null,
) {
    val otpCode = remember(row.uiKey, nowSeconds, settings.totpTimeOffset) {
        read.otpCode(row.uiKey, nowSeconds, settings.totpTimeOffset)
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
        nextCode = nextCode,
        isFavorite = row.isFavorite,
        website = row.url,
    )

    TotpCodeCard(
        displayState = displayState,
        compactTile = compactTile,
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
        onCardClick = null,
        onEdit = if (!readOnly) { { onOpenDetail(row.uiKey) } } else null,
        onDelete = if (!readOnly && onRequestDeleteRow != null) { { onRequestDeleteRow(row.uiKey, row.title) } } else null,
        onToggleFavorite = onToggleFavoriteRow?.let { toggle -> { toggle(row.uiKey) } },
        showContentDetails = true,
        onShowQrCode = onShowQrCode?.let { showQr -> { showQr(row) } },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("$TAG_ROW_PREFIX$index"),
    )
}
