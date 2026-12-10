package takagi.ru.monica.keepass

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import takagi.ru.monica.data.model.OtpType
import takagi.ru.monica.util.TotpParseResult
import takagi.ru.monica.viewmodel.TotpMigrationSaveResult

/** Active-vault tabs implemented by this slice. */
internal enum class ActiveVaultContentSurface(
    val kind: ActiveVaultContentKind,
    val writableKind: ActiveVaultWritableKind,
    val wallet: Boolean = false,
) {
    OTP(ActiveVaultContentKind.TOTP, ActiveVaultWritableKind.TOTP),
    NOTE(ActiveVaultContentKind.NOTE, ActiveVaultWritableKind.NOTE),
    BANK_CARD(
        ActiveVaultContentKind.BANK_CARD,
        ActiveVaultWritableKind.BANK_CARD,
        wallet = true,
    ),
    DOCUMENT(
        ActiveVaultContentKind.DOCUMENT,
        ActiveVaultWritableKind.DOCUMENT,
        wallet = true,
    ),
    BILLING_ADDRESS(
        ActiveVaultContentKind.BILLING_ADDRESS,
        ActiveVaultWritableKind.BILLING_ADDRESS,
        wallet = true,
    ),
    PAYMENT_ACCOUNT(
        ActiveVaultContentKind.PAYMENT_ACCOUNT,
        ActiveVaultWritableKind.PAYMENT_ACCOUNT,
        wallet = true,
    ),
}

internal sealed interface ActiveVaultContentDetailState {
    data object None : ActiveVaultContentDetailState

    data class Loading(val uiKey: String) : ActiveVaultContentDetailState

    data class Ready(
        val uiKey: String,
        val entry: ActiveVaultEntry,
        val boundPassword: ActiveVaultContentIndexRow? = null,
    ) : ActiveVaultContentDetailState

    data class Failed(
        val uiKey: String,
        val failure: ActiveVaultFailure,
    ) : ActiveVaultContentDetailState
}

internal enum class ActiveVaultContentEditorKind {
    CREATE,
    EDIT,
}

/**
 * One editable wallet row. [label] is the canonical field key used by
 * [ActiveVaultContentFields.buildWalletJson]; the UI maps it to a localized
 * label. Values stay in memory only.
 */
internal data class ActiveVaultWalletFieldDraft(
    val label: String,
    val value: String,
    val secret: Boolean = false,
)

/**
 * In-memory editor draft. Secrets and note bodies are never placed in
 * SavedState, a database, preferences or logs.
 */
internal data class ActiveVaultContentEditorDraft(
    val kind: ActiveVaultWritableKind,
    val editorKind: ActiveVaultContentEditorKind,
    val uiKey: String? = null,
    val title: String = "",
    val userName: String = "",
    val issuer: String = "",
    val secret: String = "",
    val period: String = "30",
    val digits: String = "6",
    val algorithm: String = "SHA1",
    val otpType: OtpType = OtpType.TOTP,
    val counter: String = "0",
    val pin: String = "",
    val associatedApp: String = "",
    val groupPath: String = "",
    val favorite: Boolean = false,
    val body: String = "",
    /** Password notes / OTP remarks are round-tripped without an editor field. */
    val notes: String = "",
    /** KDX-08-B wallet editor rows, in canonical order. */
    val walletFields: List<ActiveVaultWalletFieldDraft> = emptyList(),
    /** Preserves unexposed members of a document/address/payment payload. */
    val walletBaseJson: String? = null,
    val boundPasswordId: Long? = null,
    /** Display title of the bound entry; active-vault handles are not in Room. */
    val boundPasswordTitle: String? = null,
)

internal sealed interface ActiveVaultContentWriteUiState {
    data object Idle : ActiveVaultContentWriteUiState

    data class Editing(
        val draft: ActiveVaultContentEditorDraft,
        val saving: Boolean = false,
    ) : ActiveVaultContentWriteUiState

    data class DeleteConfirm(
        val uiKey: String,
        val title: String,
        val saving: Boolean = false,
    ) : ActiveVaultContentWriteUiState

    data class Feedback(
        val failure: ActiveVaultWriteIdentityFailure,
        val retryable: Boolean,
        val detail: String? = null,
        val draft: ActiveVaultContentEditorDraft? = null,
        val deleteTitle: String? = null,
    ) : ActiveVaultContentWriteUiState
}

private sealed interface ActiveVaultPendingContentWrite {
    data class Create(val draft: ActiveVaultContentEditorDraft) : ActiveVaultPendingContentWrite
    data class Update(
        val uiKey: String,
        val draft: ActiveVaultContentEditorDraft,
    ) : ActiveVaultPendingContentWrite
    data class Delete(val uiKey: String, val title: String) : ActiveVaultPendingContentWrite
}

/**
 * KDX-08-A list/detail/editor for one active-vault content surface (OTP or
 * note).
 *
 * List rows come only from the metadata index. Detail and editor content stay
 * in this ViewModel, and the OTP code is regenerated on demand from the detail
 * entry. Lock, revision, vault switch or process restart clears every list,
 * detail, code and draft without falling back to Room or an old projection.
 */
internal class ActiveVaultContentReadViewModel(
    initialSurface: ActiveVaultContentSurface,
    private val read: ActiveVaultHomeReadCoordinator = VaultContentReads.active,
    /** Lets the host refresh the Room query projection right after a committed KDBX write. */
    private val onCommittedMutation: (databaseId: Long) -> Unit = {},
    private val write: VaultContentWrite = VaultContentWrites.active,
) : ViewModel() {

    private val _surface = MutableStateFlow(initialSurface)
    val surface: StateFlow<ActiveVaultContentSurface> = _surface.asStateFlow()

    private var activeSurface: ActiveVaultContentSurface = initialSurface

    private val _state = MutableStateFlow(read.state.value)
    val state: StateFlow<ActiveVaultHomeReadState> = _state.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _rows = MutableStateFlow<List<ActiveVaultContentIndexRow>>(emptyList())
    val rows: StateFlow<List<ActiveVaultContentIndexRow>> = _rows.asStateFlow()

    private val _detail = MutableStateFlow<ActiveVaultContentDetailState>(
        ActiveVaultContentDetailState.None
    )
    val detail: StateFlow<ActiveVaultContentDetailState> = _detail.asStateFlow()

    private val _otpCode = MutableStateFlow<ActiveVaultOtpCode?>(null)
    val otpCode: StateFlow<ActiveVaultOtpCode?> = _otpCode.asStateFlow()

    private val _writeState = MutableStateFlow<ActiveVaultContentWriteUiState>(
        ActiveVaultContentWriteUiState.Idle
    )
    val writeState: StateFlow<ActiveVaultContentWriteUiState> = _writeState.asStateFlow()

    private var queryJob: Job? = null
    private var pendingWrite: ActiveVaultPendingContentWrite? = null
    private var writeGeneration: Long = 0L
    private var editorAfterDetail: String? = null
    private var createGroupPath: String? = null

    /** Serialises post-commit rebase against revalidating reads. */
    private val bridgeLock = Mutex()

    init {
        viewModelScope.launch {
            read.state.collect { state ->
                _state.value = state
                when (state) {
                    is ActiveVaultHomeReadState.Active -> refreshRows()
                    ActiveVaultHomeReadState.Inactive,
                    is ActiveVaultHomeReadState.Locked -> {
                        _rows.value = emptyList()
                        clearSensitiveState()
                    }
                }
            }
        }
        viewModelScope.launch {
            bridgeLock.withLock { withContext(Dispatchers.IO) { read.sync() } }
        }
        viewModelScope.launch {
            while (isActive) {
                delay(REVALIDATE_INTERVAL_MILLIS)
                bridgeLock.withLock { withContext(Dispatchers.IO) { read.sync() } }
            }
        }
        if (activeSurface == ActiveVaultContentSurface.OTP) {
            viewModelScope.launch {
                while (isActive) {
                    delay(OTP_TICK_MILLIS)
                    refreshOtpCode()
                }
            }
        }
    }

    fun setQuery(value: String) {
        _query.value = value
        queryJob?.cancel()
        queryJob = viewModelScope.launch {
            delay(QUERY_DEBOUNCE_MILLIS)
            refreshRows()
        }
    }

    fun openDetail(uiKey: String) {
        val handle = ActiveVaultPresentationIdentity.handleFor(uiKey)
        _detail.value = ActiveVaultContentDetailState.Loading(uiKey)
        _otpCode.value = null
        viewModelScope.launch {
            val result = bridgeLock.withLock {
                withContext(Dispatchers.IO) { read.detailView(handle) }
            }
            val current = _detail.value
            if (current !is ActiveVaultContentDetailState.Loading ||
                current.uiKey != uiKey ||
                _state.value !is ActiveVaultHomeReadState.Active
            ) {
                return@launch
            }
            _detail.value = when (result) {
                is ActiveVaultReadResult.Failure ->
                    ActiveVaultContentDetailState.Failed(uiKey, result.failure)
                is ActiveVaultReadResult.Success ->
                    ActiveVaultContentDetailState.Ready(
                        uiKey = uiKey,
                        entry = result.value.entry,
                        boundPassword = if (_surface.value == ActiveVaultContentSurface.OTP) {
                            resolveBoundPassword(uiKey)
                        } else {
                            null
                        },
                    )
            }
            refreshOtpCode()
            if (editorAfterDetail == uiKey) {
                editorAfterDetail = null
                if (_detail.value is ActiveVaultContentDetailState.Ready) {
                    startEdit()
                }
            }
        }
    }

    /**
     * TOTP rows open the editor directly, matching the legacy authenticator
     * page where tapping a code card enters its editable configuration.
     */
    fun openDetailForEdit(uiKey: String) {
        editorAfterDetail = uiKey
        openDetail(uiKey)
    }

    fun closeDetail() {
        editorAfterDetail = null
        _detail.value = ActiveVaultContentDetailState.None
        _otpCode.value = null
    }

    private fun resolveBoundPassword(uiKey: String): ActiveVaultContentIndexRow? {
        val otpRow = _rows.value.firstOrNull { it.uiKey == uiKey } ?: return null
        val url = otpRow.url.trim()
        val title = otpRow.title.trim()
        return _rows.value.firstOrNull { candidate ->
            candidate.kind == ActiveVaultContentKind.PASSWORD &&
                candidate.uiKey != otpRow.uiKey &&
                (
                    (url.isNotBlank() && candidate.urls.any { it.equals(url, ignoreCase = true) }) ||
                        (
                            title.isNotBlank() &&
                                candidate.title.equals(title, ignoreCase = true) &&
                                candidate.groupPath == otpRow.groupPath
                            )
                    )
        }
    }

    fun lock() {
        _rows.value = emptyList()
        clearSensitiveState()
        read.lock()
    }

    fun exit() {
        _rows.value = emptyList()
        clearSensitiveState()
        read.exit()
    }

    /**
     * Switches the wallet tab within the same live session.
     *
     * List, detail, editor and OTP state are cleared before the new kind is
     * queried; a stale detail never remains visible across a type switch.
     */
    fun selectSurface(next: ActiveVaultContentSurface) {
        if (next == activeSurface) return
        activeSurface = next
        _surface.value = next
        _rows.value = emptyList()
        _query.value = ""
        clearSensitiveState()
        if (_state.value is ActiveVaultHomeReadState.Active) {
            viewModelScope.launch { refreshRows() }
        }
    }

    // --- write actions -----------------------------------------------------

    fun startCreate() {
        startCreateInternal(groupPath = createGroupPath.orEmpty())
    }

    /** Remembers the list's group filter so an external create button can honour it. */
    fun setCreateGroupPath(groupPath: String?) {
        createGroupPath = groupPath
    }

    /** Creates into the group currently selected in the list filter. */
    fun startCreateInGroup(groupPath: String?) {
        startCreateInternal(groupPath = groupPath.orEmpty())
    }

    private fun startCreateInternal(groupPath: String) {
        if (_state.value !is ActiveVaultHomeReadState.Active) return
        pendingWrite = null
        _writeState.value = ActiveVaultContentWriteUiState.Editing(
            draft = ActiveVaultContentEditorDraft(
                kind = activeSurface.writableKind,
                editorKind = ActiveVaultContentEditorKind.CREATE,
                groupPath = groupPath,
                walletFields = if (activeSurface.wallet) {
                    ActiveVaultWalletProjection
                        .editorFields(activeSurface.writableKind)
                        .map { field ->
                            ActiveVaultWalletFieldDraft(
                                label = field.label,
                                value = field.value,
                                secret = ActiveVaultWalletProjection.isSecretEditorField(
                                    field.label
                                ),
                            )
                        }
                } else {
                    emptyList()
                },
            )
        )
    }

    /**
     * A typed entry may only be edited through the surface that matches its
     * declared Monica type. Untyped legacy entries stay editable through the
     * type the list projection assigned them.
     */
    private fun entryMatchesSurface(entry: ActiveVaultEntry): Boolean {
        val declared = entry.customFields[ActiveVaultContentFields.FIELD_ITEM_TYPE]
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return true
        return when (activeSurface) {
            // A PASSWORD entry can legally host TOTP fields.
            ActiveVaultContentSurface.OTP ->
                declared.equals(ActiveVaultWritableKind.TOTP.name, ignoreCase = true) ||
                    declared.equals(ActiveVaultWritableKind.PASSWORD.name, ignoreCase = true)
            else -> declared.equals(activeSurface.writableKind.name, ignoreCase = true)
        }
    }

    fun startEdit() {
        val ready = _detail.value as? ActiveVaultContentDetailState.Ready ?: return
        // The editor must never rewrite an entry as a different content kind.
        // A typed KDBX entry opened through the wrong surface is rejected
        // before any payload is built.
        if (!entryMatchesSurface(ready.entry)) {
            closeDetail()
            return
        }
        if (activeSurface == ActiveVaultContentSurface.OTP) {
            val otp = ActiveVaultOtpProjection.totpData(ready.entry) ?: return
            pendingWrite = null
            val currentRow = _rows.value.firstOrNull { it.uiKey == ready.uiKey }
            val declaredItemType = ready.entry.customFields[ActiveVaultContentFields.FIELD_ITEM_TYPE]?.trim()
            val isPasswordOwnedOtp =
                currentRow?.kind == ActiveVaultContentKind.PASSWORD ||
                    declaredItemType.equals(ActiveVaultWritableKind.PASSWORD.name, ignoreCase = true) ||
                    (declaredItemType.isNullOrEmpty() && (ready.entry.password.isNotBlank() || ready.entry.url.isNotBlank()))
            val boundPasswordId = if (isPasswordOwnedOtp) {
                ActiveVaultPresentationIdentity.handleFor(ready.uiKey)
            } else {
                null
            }
            val boundPasswordTitle = if (isPasswordOwnedOtp) {
                ready.entry.title
            } else {
                null
            }
            _writeState.value = ActiveVaultContentWriteUiState.Editing(
                draft = ActiveVaultContentEditorDraft(
                    kind = activeSurface.writableKind,
                    editorKind = ActiveVaultContentEditorKind.EDIT,
                    uiKey = ready.uiKey,
                    title = ready.entry.title,
                    userName = otp.accountName,
                    issuer = otp.issuer,
                    secret = otp.secret,
                    period = otp.period.toString(),
                    digits = otp.digits.toString(),
                    algorithm = otp.algorithm,
                    otpType = otp.otpType,
                    counter = otp.counter.toString(),
                    pin = otp.pin,
                    associatedApp = otp.associatedApp,
                    groupPath = ready.entry.groupPath,
                    favorite = ActiveVaultContentFields.isFavorite(ready.entry),
                    notes = ready.entry.notes,
                    boundPasswordId = boundPasswordId,
                    boundPasswordTitle = boundPasswordTitle,
                )
            )
        } else if (activeSurface.wallet) {
            val kind = activeSurface.writableKind
            val values = ActiveVaultContentFields.walletFieldValues(kind, ready.entry)
            pendingWrite = null
            _writeState.value = ActiveVaultContentWriteUiState.Editing(
                draft = ActiveVaultContentEditorDraft(
                    kind = kind,
                    editorKind = ActiveVaultContentEditorKind.EDIT,
                    uiKey = ready.uiKey,
                    title = ready.entry.title,
                    notes = ready.entry.notes,
                    groupPath = ready.entry.groupPath,
                    favorite = ActiveVaultContentFields.isFavorite(ready.entry),
                    walletFields = ActiveVaultWalletProjection.editorFields(kind, values)
                        .map { field ->
                            ActiveVaultWalletFieldDraft(
                                label = field.label,
                                value = field.value,
                                secret = ActiveVaultWalletProjection.isSecretEditorField(
                                    field.label
                                ),
                            )
                        },
                    walletBaseJson = ActiveVaultContentFields.walletBaseJson(kind, ready.entry),
                )
            )
        } else {
            pendingWrite = null
            _writeState.value = ActiveVaultContentWriteUiState.Editing(
                draft = ActiveVaultContentEditorDraft(
                    kind = activeSurface.writableKind,
                    editorKind = ActiveVaultContentEditorKind.EDIT,
                    uiKey = ready.uiKey,
                    title = ready.entry.title,
                    groupPath = ready.entry.groupPath,
                    favorite = ActiveVaultContentFields.isFavorite(ready.entry),
                    body = ActiveVaultContentFields.noteBody(ready.entry),
                )
            )
        }
    }

    fun updateDraft(draft: ActiveVaultContentEditorDraft) {
        val current = _writeState.value as? ActiveVaultContentWriteUiState.Editing ?: return
        if (current.saving) return
        if (current.draft.kind != draft.kind || current.draft.uiKey != draft.uiKey) return
        _writeState.value = current.copy(draft = draft)
    }

    fun cancelEditor() {
        invalidateWriteGeneration()
        pendingWrite = null
        _writeState.value = ActiveVaultContentWriteUiState.Idle
        if (_surface.value == ActiveVaultContentSurface.OTP) {
            closeDetail()
        }
    }

    fun save() {
        val editing = _writeState.value as? ActiveVaultContentWriteUiState.Editing ?: return
        if (editing.saving) return
        val pending = when (editing.draft.editorKind) {
            ActiveVaultContentEditorKind.CREATE ->
                ActiveVaultPendingContentWrite.Create(editing.draft)
            ActiveVaultContentEditorKind.EDIT -> {
                val uiKey = editing.draft.uiKey ?: return
                ActiveVaultPendingContentWrite.Update(uiKey, editing.draft)
            }
        }
        performWrite(pending)
    }

    /**
     * Commits a draft produced by the original authenticator editor.
     *
     * The legacy screen owns the form and stays mounted until [onComplete]
     * reports the outcome, so a failed write can be retried without losing
     * the user's input.
     */
    fun saveFromOriginalEditor(
        draft: ActiveVaultPasswordDraft,
        uiKey: String?,
        boundPasswordId: Long? = null,
        onComplete: (VaultWriteOutcome) -> Unit,
    ) {
        if (_state.value !is ActiveVaultHomeReadState.Active) {
            clearSensitiveState()
            onComplete(
                VaultWriteOutcome.Rejected(
                    failure = ActiveVaultWriteIdentityFailure.Locked,
                    retryable = false,
                )
            )
            return
        }
        val current = _writeState.value as? ActiveVaultContentWriteUiState.Editing
        if (current == null || current.draft.kind != draft.kind) {
            onComplete(
                VaultWriteOutcome.Rejected(
                    failure = ActiveVaultWriteIdentityFailure.WriteFailed,
                    retryable = false,
                )
            )
            return
        }
        val originalIsBoundPassword =
            uiKey != null &&
                current.draft.boundPasswordId == ActiveVaultPresentationIdentity.handleFor(uiKey)
        val generation = invalidateWriteGeneration()
        pendingWrite = null
        _writeState.value = current.copy(saving = true)
        viewModelScope.launch {
            val result = bridgeLock.withLock {
                withContext(Dispatchers.IO) {
                    val targetPasswordRow = if (draft.kind == ActiveVaultWritableKind.TOTP && boundPasswordId != null) {
                        when (val allRows = read.allRows()) {
                            is ActiveVaultReadResult.Success -> allRows.value.firstOrNull { row ->
                                row.kind == ActiveVaultContentKind.PASSWORD &&
                                    ActiveVaultPresentationIdentity.handleFor(row.uiKey) == boundPasswordId
                            }
                            is ActiveVaultReadResult.Failure -> null
                        } ?: return@withContext VaultWriteOutcome.Rejected(
                            failure = ActiveVaultWriteIdentityFailure.EntryNotFound,
                            retryable = false,
                        )
                    } else {
                        null
                    }
                    when {
                        draft.kind == ActiveVaultWritableKind.TOTP && targetPasswordRow != null -> {
                            val bindDraft = if (targetPasswordRow.uiKey == uiKey) {
                                draft.copy(groupPath = targetPasswordRow.groupPath.ifBlank { null })
                            } else {
                                draft.copy(
                                    groupPath = targetPasswordRow.groupPath.ifBlank { null },
                                    favorite = targetPasswordRow.isFavorite,
                                )
                            }
                            if (uiKey != null && targetPasswordRow.uiKey != uiKey) {
                                write.update(
                                    VaultWriteIntent.Update.OtpBinding(
                                        targetUiKey = targetPasswordRow.uiKey,
                                        sourceUiKey = uiKey,
                                        draft = bindDraft,
                                    )
                                )
                            } else {
                                write.update(
                                    VaultWriteIntent.Update.Entry(targetPasswordRow.uiKey, bindDraft)
                                )
                            }
                        }
                        draft.kind == ActiveVaultWritableKind.TOTP &&
                            targetPasswordRow == null &&
                            originalIsBoundPassword &&
                            uiKey != null -> {
                            write.update(
                                VaultWriteIntent.Update.OtpBinding(
                                    targetUiKey = null,
                                    sourceUiKey = uiKey,
                                    draft = draft,
                                )
                            )
                        }
                        uiKey == null -> write.create(VaultWriteIntent.Create.Entry(draft))
                        else -> write.update(VaultWriteIntent.Update.Entry(uiKey, draft))
                    }
                }
            }
            if (generation != writeGeneration) return@launch
            if (read.state.value !is ActiveVaultHomeReadState.Active) {
                clearSensitiveState()
                onComplete(result)
                return@launch
            }
            if (result is VaultWriteOutcome.Committed) {
                // Report first: the screen marks the save as complete before it
                // leaves composition, so its cleanup keeps saved icon files.
                onComplete(result)
                _writeState.value = ActiveVaultContentWriteUiState.Idle
                closeDetail()
                refreshRows()
                notifyCommitted(result)
            } else {
                _writeState.value = current.copy(saving = false)
                onComplete(result)
            }
        }
    }

    /** Imports a batch from the original authenticator editor, one commit each. */
    fun importFromOriginalEditor(
        items: List<TotpParseResult>,
        groupPath: String,
        onComplete: (TotpMigrationSaveResult) -> Unit,
    ) {
        if (_state.value !is ActiveVaultHomeReadState.Active) {
            onComplete(TotpMigrationSaveResult(0, 0, items.size, validationRejected = true))
            return
        }
        viewModelScope.launch {
            var imported = 0
            var failed = 0
            for (item in items) {
                if (read.state.value !is ActiveVaultHomeReadState.Active) {
                    failed += items.size - imported - failed
                    break
                }
                val data = item.totpData
                val draft = ActiveVaultPasswordDraft(
                    kind = ActiveVaultWritableKind.TOTP,
                    title = item.suggestedTitle,
                    userName = data.accountName,
                    groupPath = groupPath.ifBlank { null },
                    otp = ActiveVaultOtpDraft.from(data),
                )
                val result = bridgeLock.withLock {
                    withContext(Dispatchers.IO) { write.create(VaultWriteIntent.Create.Entry(draft)) }
                }
                if (result is VaultWriteOutcome.Committed) {
                    imported += 1
                } else {
                    failed += 1
                }
            }
            refreshRows()
            if (imported > 0) {
                notifyBatchCommitted()
            }
            onComplete(
                TotpMigrationSaveResult(
                    importedCount = imported,
                    duplicateCount = 0,
                    failedCount = failed,
                    validationRejected = false,
                )
            )
        }
    }

    fun requestDelete() {
        val ready = _detail.value as? ActiveVaultContentDetailState.Ready ?: return
        pendingWrite = null
        _writeState.value = ActiveVaultContentWriteUiState.DeleteConfirm(
            uiKey = ready.uiKey,
            title = ready.entry.title,
        )
    }

    fun requestDelete(uiKey: String, title: String) {
        pendingWrite = null
        _writeState.value = ActiveVaultContentWriteUiState.DeleteConfirm(
            uiKey = uiKey,
            title = title,
        )
    }

    suspend fun loadTotpData(uiKey: String): takagi.ru.monica.data.model.TotpData? {
        val handle = ActiveVaultPresentationIdentity.handleFor(uiKey)
        val result = bridgeLock.withLock {
            withContext(Dispatchers.IO) { read.detailView(handle) }
        }
        val entry = (result as? ActiveVaultReadResult.Success)?.value?.entry ?: return null
        return ActiveVaultOtpProjection.totpData(entry)
    }

    fun toggleFavorite(uiKey: String) {
        if (_state.value !is ActiveVaultHomeReadState.Active) return
        if (_writeState.value !is ActiveVaultContentWriteUiState.Idle) return
        viewModelScope.launch {
            val handle = ActiveVaultPresentationIdentity.handleFor(uiKey)
            val result = bridgeLock.withLock {
                withContext(Dispatchers.IO) { read.detailView(handle) }
            }
            val entry = (result as? ActiveVaultReadResult.Success)?.value?.entry ?: return@launch
            val isFav = ActiveVaultContentFields.isFavorite(entry)
            val draft = if (_surface.value == ActiveVaultContentSurface.OTP) {
                val otp = ActiveVaultOtpProjection.totpData(entry)
                ActiveVaultContentEditorDraft(
                    kind = activeSurface.writableKind,
                    editorKind = ActiveVaultContentEditorKind.EDIT,
                    uiKey = uiKey,
                    title = entry.title,
                    userName = otp?.accountName ?: entry.userName,
                    issuer = otp?.issuer ?: "",
                    secret = otp?.secret ?: "",
                    period = (otp?.period ?: 30).toString(),
                    digits = (otp?.digits ?: 6).toString(),
                    algorithm = otp?.algorithm ?: "SHA1",
                    otpType = otp?.otpType ?: OtpType.TOTP,
                    counter = (otp?.counter ?: 0).toString(),
                    pin = otp?.pin ?: "",
                    associatedApp = otp?.associatedApp ?: "",
                    groupPath = entry.groupPath,
                    favorite = !isFav,
                    notes = entry.notes,
                )
            } else {
                ActiveVaultContentEditorDraft(
                    kind = activeSurface.writableKind,
                    editorKind = ActiveVaultContentEditorKind.EDIT,
                    uiKey = uiKey,
                    title = entry.title,
                    groupPath = entry.groupPath,
                    favorite = !isFav,
                    notes = entry.notes,
                )
            }
            bridgeLock.withLock {
                withContext(Dispatchers.IO) {
                    write.update(VaultWriteIntent.Update.Entry(uiKey, draft.toWriteDraft()))
                }
            }
            refreshRows()
        }
    }

    fun cancelDelete() {
        invalidateWriteGeneration()
        pendingWrite = null
        _writeState.value = ActiveVaultContentWriteUiState.Idle
    }

    fun confirmDelete() {
        val confirm = _writeState.value as? ActiveVaultContentWriteUiState.DeleteConfirm ?: return
        if (confirm.saving) return
        performWrite(ActiveVaultPendingContentWrite.Delete(confirm.uiKey, confirm.title))
    }

    fun retry() {
        val pending = pendingWrite ?: return
        if (_state.value !is ActiveVaultHomeReadState.Active) {
            clearSensitiveState()
            return
        }
        performWrite(pending)
    }

    fun dismissFeedback() {
        invalidateWriteGeneration()
        pendingWrite = null
        _writeState.value = ActiveVaultContentWriteUiState.Idle
    }

    private fun performWrite(pending: ActiveVaultPendingContentWrite) {
        pendingWrite = pending
        val generation = invalidateWriteGeneration()
        when (pending) {
            is ActiveVaultPendingContentWrite.Create ->
                _writeState.value = ActiveVaultContentWriteUiState.Editing(
                    draft = pending.draft,
                    saving = true,
                )
            is ActiveVaultPendingContentWrite.Update ->
                _writeState.value = ActiveVaultContentWriteUiState.Editing(
                    draft = pending.draft,
                    saving = true,
                )
            is ActiveVaultPendingContentWrite.Delete ->
                _writeState.value = ActiveVaultContentWriteUiState.DeleteConfirm(
                    uiKey = pending.uiKey,
                    title = pending.title,
                    saving = true,
                )
        }

        viewModelScope.launch {
            val result = bridgeLock.withLock {
                withContext(Dispatchers.IO) {
                    when (pending) {
                        is ActiveVaultPendingContentWrite.Create ->
                            write.create(
                                VaultWriteIntent.Create.Entry(pending.draft.toWriteDraft()),
                            )
                        is ActiveVaultPendingContentWrite.Update ->
                            write.update(
                                VaultWriteIntent.Update.Entry(
                                    pending.uiKey,
                                    pending.draft.toWriteDraft(),
                                ),
                            )
                        is ActiveVaultPendingContentWrite.Delete ->
                            write.delete(
                                VaultWriteIntent.Delete.Entry(
                                    pending.uiKey,
                                    activeSurface.writableKind,
                                ),
                            )
                    }
                }
            }
            if (generation != writeGeneration) return@launch
            if (read.state.value !is ActiveVaultHomeReadState.Active) {
                clearSensitiveState()
                return@launch
            }
            handleWriteResult(pending, result)
        }
    }

    private fun handleWriteResult(
        pending: ActiveVaultPendingContentWrite,
        result: VaultWriteOutcome,
    ) {
        when (result) {
            is VaultWriteOutcome.Committed -> {
                pendingWrite = null
                _writeState.value = ActiveVaultContentWriteUiState.Idle
                notifyCommitted(result)
                if (_surface.value == ActiveVaultContentSurface.OTP) {
                    closeDetail()
                } else {
                    when (pending) {
                        is ActiveVaultPendingContentWrite.Create -> {
                            val uiKey = result.contentId?.uiKey
                            if (uiKey != null) openDetail(uiKey) else closeDetail()
                        }
                        is ActiveVaultPendingContentWrite.Update -> openDetail(pending.uiKey)
                        is ActiveVaultPendingContentWrite.Delete -> closeDetail()
                    }
                }
            }

            is VaultWriteOutcome.Rejected -> {
                val canRetry = result.retryable &&
                    result.failure == ActiveVaultWriteIdentityFailure.WriteFailed
                val draft = (pending as? ActiveVaultPendingContentWrite.Create)?.draft
                    ?: (pending as? ActiveVaultPendingContentWrite.Update)?.draft
                val deleteTitle = (pending as? ActiveVaultPendingContentWrite.Delete)?.title
                if (!canRetry) {
                    pendingWrite = null
                    _detail.value = ActiveVaultContentDetailState.None
                    _otpCode.value = null
                    if (result.failure in SESSION_INVALIDATING_FAILURES) {
                        _rows.value = emptyList()
                    }
                }
                _writeState.value = ActiveVaultContentWriteUiState.Feedback(
                    failure = result.failure,
                    retryable = canRetry,
                    detail = result.detail,
                    draft = if (canRetry) draft else null,
                    deleteTitle = if (canRetry) deleteTitle else null,
                )
            }
        }
    }

    private fun notifyCommitted(result: VaultWriteOutcome.Committed) {
        val databaseId = result.contentId?.databaseId
            ?: (_state.value as? ActiveVaultHomeReadState.Active)?.databaseId
            ?: return
        onCommittedMutation(databaseId)
    }

    private fun notifyBatchCommitted() {
        val databaseId = (_state.value as? ActiveVaultHomeReadState.Active)?.databaseId
            ?: return
        onCommittedMutation(databaseId)
    }

    private fun refreshOtpCode() {
        if (activeSurface != ActiveVaultContentSurface.OTP) return
        val ready = _detail.value as? ActiveVaultContentDetailState.Ready
        if (ready == null || _state.value !is ActiveVaultHomeReadState.Active) {
            _otpCode.value = null
            return
        }
        _otpCode.value = ActiveVaultOtpProjection.resolve(ready.entry)
    }

    private fun invalidateWriteGeneration(): Long {
        writeGeneration += 1L
        return writeGeneration
    }

    private fun clearSensitiveState() {
        invalidateWriteGeneration()
        pendingWrite = null
        editorAfterDetail = null
        _writeState.value = ActiveVaultContentWriteUiState.Idle
        _detail.value = ActiveVaultContentDetailState.None
        _otpCode.value = null
    }

    override fun onCleared() {
        clearSensitiveState()
        super.onCleared()
    }

    private fun ActiveVaultContentEditorDraft.toWriteDraft(): ActiveVaultPasswordDraft =
        when (kind) {
            ActiveVaultWritableKind.TOTP -> ActiveVaultPasswordDraft(
                kind = ActiveVaultWritableKind.TOTP,
                title = title,
                userName = userName,
                notes = notes,
                groupPath = groupPath.ifBlank { null },
                favorite = favorite,
                otp = ActiveVaultOtpDraft(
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
                ),
            )

            ActiveVaultWritableKind.NOTE -> ActiveVaultPasswordDraft(
                kind = ActiveVaultWritableKind.NOTE,
                title = title,
                notes = body,
                groupPath = groupPath.ifBlank { null },
                favorite = favorite,
            )

            ActiveVaultWritableKind.BANK_CARD,
            ActiveVaultWritableKind.DOCUMENT,
            ActiveVaultWritableKind.BILLING_ADDRESS,
            ActiveVaultWritableKind.PAYMENT_ACCOUNT -> {
                val json = ActiveVaultContentFields.buildWalletJson(
                    kind = kind,
                    baseJson = walletBaseJson,
                    values = walletFields.associate { it.label to it.value },
                )
                ActiveVaultPasswordDraft(
                    kind = kind,
                    title = title,
                    notes = notes,
                    groupPath = groupPath.ifBlank { null },
                    favorite = favorite,
                    secureItem = ActiveVaultWalletDraft(
                        kind = kind,
                        data = json,
                        notes = notes,
                    ),
                )
            }

            ActiveVaultWritableKind.PASSWORD -> ActiveVaultPasswordDraft(
                kind = ActiveVaultWritableKind.PASSWORD,
                title = title,
                userName = userName,
                notes = notes,
                groupPath = groupPath.ifBlank { null },
                favorite = favorite,
            )
        }

    private suspend fun refreshRows() {
        val result = bridgeLock.withLock {
            withContext(Dispatchers.IO) {
                if (activeSurface == ActiveVaultContentSurface.OTP) {
                    read.authenticatorRows(_query.value)
                } else {
                    read.rows(activeSurface.kind, _query.value)
                }
            }
        }
        if (_state.value !is ActiveVaultHomeReadState.Active) {
            _rows.value = emptyList()
            return
        }
        _rows.value = when (result) {
            is ActiveVaultReadResult.Failure -> emptyList()
            is ActiveVaultReadResult.Success -> result.value
        }
    }

    private companion object {
        const val REVALIDATE_INTERVAL_MILLIS = 2_000L
        const val QUERY_DEBOUNCE_MILLIS = 250L
        const val OTP_TICK_MILLIS = 1_000L

        val SESSION_INVALIDATING_FAILURES = setOf(
            ActiveVaultWriteIdentityFailure.Locked,
            ActiveVaultWriteIdentityFailure.SourceChanged,
            ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
            ActiveVaultWriteIdentityFailure.VerificationFailed,
        )
    }
}
