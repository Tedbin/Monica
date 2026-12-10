package takagi.ru.monica.keepass

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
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
import takagi.ru.monica.utils.KeePassCustomFieldData
import takagi.ru.monica.ui.ManualStackDialogMode

internal sealed interface ActiveVaultPasswordDetailState {
    data object None : ActiveVaultPasswordDetailState

    data class Loading(val uiKey: String) : ActiveVaultPasswordDetailState

    data class Ready(
        val uiKey: String,
        val entry: ActiveVaultEntry,
        /** Read-only child content from KDX-05-B parent/child identities. */
        val embeddedNotes: List<ActiveVaultEmbeddedNoteView> = emptyList(),
        val embeddedWallet: List<ActiveVaultEmbeddedWalletView> = emptyList(),
    ) : ActiveVaultPasswordDetailState

    data class Failed(
        val uiKey: String,
        val failure: ActiveVaultFailure,
    ) : ActiveVaultPasswordDetailState
}

internal enum class ActiveVaultPasswordEditorKind {
    CREATE,
    EDIT,
}

/** In-memory editor draft. It is never placed in SavedState or a database. */
internal data class ActiveVaultPasswordEditorDraft(
    val kind: ActiveVaultPasswordEditorKind,
    val uiKey: String? = null,
    val title: String = "",
    val userName: String = "",
    val password: String = "",
    val url: String = "",
    val additionalUrls: List<String> = emptyList(),
    val notes: String = "",
    val groupPath: String = "",
    val favorite: Boolean = false,
    val appName: String = "",
    val appPackageName: String = "",
    val customIconUuid: String? = null,
    val customFields: List<KeePassCustomFieldData> = emptyList(),
    val removedCustomFields: Set<String> = emptySet(),
    val otp: ActiveVaultOtpDraft? = null,
    val clearOtp: Boolean = false,
)

internal sealed interface ActiveVaultPasswordWriteUiState {
    data object Idle : ActiveVaultPasswordWriteUiState

    data class Editing(
        val draft: ActiveVaultPasswordEditorDraft,
        val saving: Boolean = false,
    ) : ActiveVaultPasswordWriteUiState

    data class DeleteConfirm(
        val uiKey: String,
        val title: String,
        val saving: Boolean = false,
    ) : ActiveVaultPasswordWriteUiState

    data class Feedback(
        val failure: ActiveVaultWriteIdentityFailure,
        val retryable: Boolean,
        val detail: String? = null,
        val draft: ActiveVaultPasswordEditorDraft? = null,
        val deleteTitle: String? = null,
    ) : ActiveVaultPasswordWriteUiState
}

private sealed interface ActiveVaultPendingWrite {
    data class Create(val draft: ActiveVaultPasswordEditorDraft) : ActiveVaultPendingWrite
    data class Update(
        val uiKey: String,
        val draft: ActiveVaultPasswordEditorDraft,
    ) : ActiveVaultPendingWrite
    data class Delete(val uiKey: String, val title: String) : ActiveVaultPendingWrite

    /** Detail-star toggle: a silent update that does not open the editor. */
    data class Favorite(
        val uiKey: String,
        val draft: ActiveVaultPasswordEditorDraft,
        val favorite: Boolean,
    ) : ActiveVaultPendingWrite
}

/**
 * KDX-06 password list/detail and KDX-06-B write coordinator.
 *
 * The list still consumes metadata rows only and detail reads still require a
 * live lease. Editor drafts live only in this ViewModel and are discarded on
 * lock, revision change, read-only rejection, editor dismissal or a successful
 * save. A retry always re-acquires a lease and rebuilds the index through the
 * write bridge; no stale identity is reused.
 */
internal class ActiveVaultPasswordReadViewModel(
    private val read: ActiveVaultHomeReadCoordinator = VaultContentReads.active,
    /** Lets the host refresh the Room query projection right after a committed KDBX write. */
    private val onCommittedPasswordMutation: (databaseId: Long) -> Unit = {},
) : ViewModel() {
    private val write = VaultContentWrites.active

    private val _state = MutableStateFlow(read.state.value)
    val state: StateFlow<ActiveVaultHomeReadState> = _state.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _rows = MutableStateFlow<List<ActiveVaultContentIndexRow>>(emptyList())
    val rows: StateFlow<List<ActiveVaultContentIndexRow>> = _rows.asStateFlow()

    /**
     * Card note previews keyed by presentation handle. Derived on demand and
     * kept out of the metadata index, which must never retain note bodies.
     */
    private val _notePreviews = MutableStateFlow<Map<Long, String>>(emptyMap())
    val notePreviews: StateFlow<Map<Long, String>> = _notePreviews.asStateFlow()

    private val _detail =
        MutableStateFlow<ActiveVaultPasswordDetailState>(ActiveVaultPasswordDetailState.None)
    val detail: StateFlow<ActiveVaultPasswordDetailState> = _detail.asStateFlow()

    private val _writeState =
        MutableStateFlow<ActiveVaultPasswordWriteUiState>(ActiveVaultPasswordWriteUiState.Idle)
    val writeState: StateFlow<ActiveVaultPasswordWriteUiState> = _writeState.asStateFlow()

    private var queryJob: Job? = null
    private var pendingWrite: ActiveVaultPendingWrite? = null
    private var writeGeneration: Long = 0L
    private var createGroupPath: String? = null

    /**
     * A read revalidation that interleaves the commit and the post-commit
     * rebase observes the invalidated old lease and fails closed, discarding
     * the newly committed session. Reads and the commit therefore share one
     * session lock; a queued read runs against the rebuilt session.
     */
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
                        _notePreviews.value = emptyMap()
                        clearSensitiveState()
                    }
                }
            }
        }
        viewModelScope.launch {
            // The unlock path already published a freshly built index before
            // navigating here. Rebuilding it immediately would only repeat the
            // same lease checks and delay the first list frame.
            if (read.state.value !is ActiveVaultHomeReadState.Active) {
                bridgeLock.withLock { withContext(Dispatchers.IO) { read.sync() } }
            }
        }
        viewModelScope.launch {
            while (isActive) {
                delay(REVALIDATE_INTERVAL_MILLIS)
                bridgeLock.withLock { withContext(Dispatchers.IO) { read.sync() } }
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
        _detail.value = ActiveVaultPasswordDetailState.Loading(uiKey)
        viewModelScope.launch {
            val result = bridgeLock.withLock {
                withContext(Dispatchers.IO) { read.detailView(handle) }
            }
            val current = _detail.value
            if (current !is ActiveVaultPasswordDetailState.Loading ||
                current.uiKey != uiKey ||
                _state.value !is ActiveVaultHomeReadState.Active
            ) {
                // A lock, session replacement or newer request won the race;
                // never publish a late detail result.
                return@launch
            }
            _detail.value = when (result) {
                is ActiveVaultReadResult.Failure ->
                    ActiveVaultPasswordDetailState.Failed(uiKey, result.failure)
                is ActiveVaultReadResult.Success ->
                    ActiveVaultPasswordDetailState.Ready(
                        uiKey = uiKey,
                        entry = result.value.entry,
                        embeddedNotes = result.value.embeddedNotes,
                        embeddedWallet = result.value.embeddedWallet,
                    )
            }
        }
    }

    fun closeDetail() {
        _detail.value = ActiveVaultPasswordDetailState.None
    }

    fun lock() {
        _rows.value = emptyList()
        _notePreviews.value = emptyMap()
        clearSensitiveState()
        read.lock()
    }

    fun exit() {
        _rows.value = emptyList()
        _notePreviews.value = emptyMap()
        clearSensitiveState()
        read.exit()
    }

    // --- KDX-06-B write actions -------------------------------------------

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
        _writeState.value = ActiveVaultPasswordWriteUiState.Editing(
            ActiveVaultPasswordEditorDraft(
                kind = ActiveVaultPasswordEditorKind.CREATE,
                groupPath = groupPath,
            )
        )
    }

    fun startEdit() {
        val ready = _detail.value as? ActiveVaultPasswordDetailState.Ready ?: return
        val entry = ready.entry
        pendingWrite = null
        val allUrls = KeePassUrlCodec.extractUrls(entry.url, entry.customFields)
        val primaryUrl = allUrls.firstOrNull() ?: entry.url
        val additionalUrls = if (allUrls.size > 1) allUrls.drop(1) else emptyList()
        val visibleCustom = ActiveVaultPasswordProjection.visibleCustomFields(entry)
            .mapIndexed { index, (k, v) ->
                KeePassCustomFieldData(
                    title = k,
                    value = v,
                    isProtected = k in entry.protectedCustomFields,
                    sortOrder = index,
                )
            }
        val otpDraft = ActiveVaultOtpProjection.totpData(entry)?.let(ActiveVaultOtpDraft::from)
        _writeState.value = ActiveVaultPasswordWriteUiState.Editing(
            ActiveVaultPasswordEditorDraft(
                kind = ActiveVaultPasswordEditorKind.EDIT,
                uiKey = ready.uiKey,
                title = entry.title,
                userName = entry.userName,
                password = entry.password,
                url = primaryUrl,
                additionalUrls = additionalUrls,
                notes = entry.notes,
                groupPath = entry.groupPath,
                favorite = ActiveVaultContentFields.isFavorite(entry),
                customIconUuid = entry.customIconUuid,
                customFields = visibleCustom,
                otp = otpDraft,
            )
        )
    }

    fun updateDraft(draft: ActiveVaultPasswordEditorDraft) {
        val current = _writeState.value as? ActiveVaultPasswordWriteUiState.Editing ?: return
        if (current.saving) return
        if (current.draft.kind != draft.kind || current.draft.uiKey != draft.uiKey) return
        _writeState.value = current.copy(draft = draft)
    }

    fun cancelEditor() {
        invalidateWriteGeneration()
        pendingWrite = null
        _writeState.value = ActiveVaultPasswordWriteUiState.Idle
    }

    fun save() {
        val editing = _writeState.value as? ActiveVaultPasswordWriteUiState.Editing ?: return
        if (editing.saving) return
        val pending = when (editing.draft.kind) {
            ActiveVaultPasswordEditorKind.CREATE ->
                ActiveVaultPendingWrite.Create(editing.draft)
            ActiveVaultPasswordEditorKind.EDIT -> {
                val uiKey = editing.draft.uiKey ?: return
                ActiveVaultPendingWrite.Update(uiKey, editing.draft)
            }
        }
        performWrite(pending)
    }

    fun requestDelete() {
        val ready = _detail.value as? ActiveVaultPasswordDetailState.Ready ?: return
        pendingWrite = null
        _writeState.value = ActiveVaultPasswordWriteUiState.DeleteConfirm(
            uiKey = ready.uiKey,
            title = ready.entry.title,
        )
    }

    /** List swipe action: request deletion without opening the detail surface. */
    fun requestDelete(uiKey: String, title: String) {
        if (_state.value !is ActiveVaultHomeReadState.Active) return
        if (_writeState.value !is ActiveVaultPasswordWriteUiState.Idle) return
        pendingWrite = null
        _writeState.value = ActiveVaultPasswordWriteUiState.DeleteConfirm(
            uiKey = uiKey,
            title = title,
        )
    }

    /** Re-reads the open detail after an attachment mutation. */
    fun refreshDetail() {
        val ready = _detail.value as? ActiveVaultPasswordDetailState.Ready ?: return
        openDetail(ready.uiKey)
    }

    fun refresh() {
        if (_state.value !is ActiveVaultHomeReadState.Active) return
        viewModelScope.launch {
            bridgeLock.withLock {
                withContext(Dispatchers.IO) {
                    read.sync()
                }
            }
            refreshRows()
        }
    }

    /** List star action: carry the current fields through one verified write. */
    fun toggleFavorite(uiKey: String) {
        if (_state.value !is ActiveVaultHomeReadState.Active) return
        if (_writeState.value !is ActiveVaultPasswordWriteUiState.Idle) return
        viewModelScope.launch {
            val entry = loadListEntry(uiKey) ?: return@launch
            writeFavorite(
                uiKey = uiKey,
                entry = entry,
                favorite = !ActiveVaultContentFields.isFavorite(entry),
            )
        }
    }

    fun favoriteEntries(uiKeys: Collection<String>, favorite: Boolean) {
        if (_state.value !is ActiveVaultHomeReadState.Active) return
        if (uiKeys.isEmpty()) return
        viewModelScope.launch {
            var failure: VaultWriteOutcome.Rejected? = null
            for (uiKey in uiKeys) {
                val entry = loadListEntry(uiKey) ?: continue
                val result = writeFavoriteNow(uiKey, entry, favorite)
                if (result is VaultWriteOutcome.Rejected) {
                    failure = result
                    break
                }
            }
            refreshRows()
            if (failure != null) {
                _writeState.value = ActiveVaultPasswordWriteUiState.Feedback(
                    failure = failure.failure,
                    retryable = failure.retryable &&
                        failure.failure == ActiveVaultWriteIdentityFailure.WriteFailed,
                    detail = failure.detail,
                )
            }
        }
    }

    /**
     * Applies the batch stack choice to selected entries by writing the same
     * KDBX custom-field markers the legacy password page uses. Each entry is a
     * separate verified write so one stale identity cannot poison the rest.
     */
    fun applyStackMode(
        uiKeys: Collection<String>,
        mode: ManualStackDialogMode,
    ) {
        if (_state.value !is ActiveVaultHomeReadState.Active) return
        if (uiKeys.isEmpty()) return
        viewModelScope.launch {
            val stackGroupId = if (mode == ManualStackDialogMode.STACK) {
                UUID.randomUUID().toString()
            } else {
                null
            }
            var failure: VaultWriteOutcome.Rejected? = null
            for (uiKey in uiKeys) {
                val entry = loadListEntry(uiKey) ?: continue
                // Aggregated lists can also show OTP/note/wallet rows; stack
                // markers only apply to password-kind entries.
                val declaredKind = entry.customFields[ActiveVaultContentFields.FIELD_ITEM_TYPE]
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                if (declaredKind != null &&
                    !declaredKind.equals(ActiveVaultWritableKind.PASSWORD.name, ignoreCase = true)
                ) {
                    continue
                }
                val base = entry.toListEditorDraft(uiKey)
                val keptFields = base.customFields.filterNot {
                    it.title == ActiveVaultContentFields.FIELD_MANUAL_STACK_GROUP ||
                        it.title == ActiveVaultContentFields.FIELD_NEVER_STACK
                }
                val markerFields = when (mode) {
                    ManualStackDialogMode.STACK -> listOf(
                        KeePassCustomFieldData(
                            title = ActiveVaultContentFields.FIELD_MANUAL_STACK_GROUP,
                            value = requireNotNull(stackGroupId),
                            isProtected = false,
                            sortOrder = keptFields.size,
                        )
                    )
                    ManualStackDialogMode.NEVER_STACK -> listOf(
                        KeePassCustomFieldData(
                            title = ActiveVaultContentFields.FIELD_NEVER_STACK,
                            value = "1",
                            isProtected = false,
                            sortOrder = keptFields.size,
                        )
                    )
                    ManualStackDialogMode.AUTO_STACK -> emptyList()
                }
                // A marker that is re-written must not also be in the removal
                // set: the commit removes first and then writes, and the
                // post-write verification rejects any field it was told to
                // remove. Clearing the superseded marker is enough.
                val clearedMarkers = setOf(
                    ActiveVaultContentFields.FIELD_MANUAL_STACK_GROUP,
                    ActiveVaultContentFields.FIELD_NEVER_STACK,
                ) - markerFields.mapTo(hashSetOf()) { it.title }
                val draft = base.copy(
                    customFields = keptFields + markerFields,
                    removedCustomFields = clearedMarkers,
                )
                val result = bridgeLock.withLock {
                    withContext(Dispatchers.IO) {
                        write.update(VaultWriteIntent.Update.Entry(uiKey, draft.toWriteDraft()))
                    }
                }
                if (result is VaultWriteOutcome.Rejected) {
                    failure = result
                    break
                }
            }
            refreshRows()
            if (failure != null) {
                _writeState.value = ActiveVaultPasswordWriteUiState.Feedback(
                    failure = failure.failure,
                    retryable = failure.retryable &&
                        failure.failure == ActiveVaultWriteIdentityFailure.WriteFailed,
                    detail = failure.detail,
                )
            }
        }
    }

    fun deleteEntries(uiKeys: Collection<String>) {
        if (_state.value !is ActiveVaultHomeReadState.Active) return
        if (uiKeys.isEmpty()) return
        viewModelScope.launch {
            var failure: VaultWriteOutcome.Rejected? = null
            for (uiKey in uiKeys) {
                val result = bridgeLock.withLock {
                    withContext(Dispatchers.IO) {
                        write.delete(VaultWriteIntent.Delete.Entry(uiKey))
                    }
                }
                if (result is VaultWriteOutcome.Rejected) {
                    failure = result
                    break
                }
            }
            refreshRows()
            if (failure != null) {
                _writeState.value = ActiveVaultPasswordWriteUiState.Feedback(
                    failure = failure.failure,
                    retryable = failure.retryable &&
                        failure.failure == ActiveVaultWriteIdentityFailure.WriteFailed,
                    detail = failure.detail,
                )
            }
        }
    }

    fun cancelDelete() {
        invalidateWriteGeneration()
        pendingWrite = null
        _writeState.value = ActiveVaultPasswordWriteUiState.Idle
    }

    fun confirmDelete() {
        val confirm = _writeState.value as? ActiveVaultPasswordWriteUiState.DeleteConfirm
            ?: return
        if (confirm.saving) return
        performWrite(ActiveVaultPendingWrite.Delete(confirm.uiKey, confirm.title))
    }

    /**
     * Toggles the favourite flag through the same verified write path without
     * opening the editor. All other fields are carried over unchanged so the
     * post-commit read-back still matches the entry that is on disk.
     */
    fun toggleFavorite() {
        val ready = _detail.value as? ActiveVaultPasswordDetailState.Ready ?: return
        if (_writeState.value != ActiveVaultPasswordWriteUiState.Idle) return
        val entry = ready.entry
        val allUrls = KeePassUrlCodec.extractUrls(entry.url, entry.customFields)
        val customFields = ActiveVaultPasswordProjection.visibleCustomFields(entry)
            .mapIndexed { index, (key, value) ->
                KeePassCustomFieldData(
                    title = key,
                    value = value,
                    isProtected = key in entry.protectedCustomFields,
                    sortOrder = index,
                )
            }
        val draft = ActiveVaultPasswordEditorDraft(
            kind = ActiveVaultPasswordEditorKind.EDIT,
            uiKey = ready.uiKey,
            title = entry.title,
            userName = entry.userName,
            password = entry.password,
            url = allUrls.firstOrNull() ?: entry.url,
            additionalUrls = allUrls.drop(1),
            notes = entry.notes,
            groupPath = entry.groupPath,
            favorite = ActiveVaultContentFields.isFavorite(entry),
            customIconUuid = entry.customIconUuid,
            customFields = customFields,
        )
        performWrite(
            ActiveVaultPendingWrite.Favorite(
                uiKey = ready.uiKey,
                draft = draft,
                favorite = !ActiveVaultContentFields.isFavorite(entry),
            )
        )
    }

    /**
     * Retries only a transient write failure. The bridge acquires a fresh lease
     * and the write service rebuilds the index; a stale or removed identity is
     * rejected instead of being reused.
     */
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
        _writeState.value = ActiveVaultPasswordWriteUiState.Idle
    }

    private fun performWrite(pending: ActiveVaultPendingWrite) {
        pendingWrite = pending
        val generation = invalidateWriteGeneration()
        when (pending) {
            is ActiveVaultPendingWrite.Create ->
                _writeState.value = ActiveVaultPasswordWriteUiState.Editing(
                    draft = pending.draft,
                    saving = true,
                )
            is ActiveVaultPendingWrite.Update ->
                _writeState.value = ActiveVaultPasswordWriteUiState.Editing(
                    draft = pending.draft,
                    saving = true,
                )
            is ActiveVaultPendingWrite.Delete ->
                _writeState.value = ActiveVaultPasswordWriteUiState.DeleteConfirm(
                    uiKey = pending.uiKey,
                    title = pending.title,
                    saving = true,
                )
            is ActiveVaultPendingWrite.Favorite -> Unit
        }

        viewModelScope.launch {
            val result = bridgeLock.withLock {
                withContext(Dispatchers.IO) {
                    when (pending) {
                        is ActiveVaultPendingWrite.Create ->
                            write.create(VaultWriteIntent.Create.Entry(pending.draft.toWriteDraft()))
                        is ActiveVaultPendingWrite.Update ->
                            write.update(
                                VaultWriteIntent.Update.Entry(pending.uiKey, pending.draft.toWriteDraft()),
                            )
                        is ActiveVaultPendingWrite.Delete ->
                            write.delete(VaultWriteIntent.Delete.Entry(pending.uiKey))
                        is ActiveVaultPendingWrite.Favorite ->
                            write.update(
                                VaultWriteIntent.Update.Entry(
                                    pending.uiKey,
                                    pending.draft.toWriteDraft().copy(favorite = pending.favorite),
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

    /**
     * Create requested by the original password editor. The screen collects
     * the same fields as the legacy editor, but the draft is committed by the
     * active-vault write service so storage stays KDBX-only.
     */
    fun createFromOriginalEditor(
        draft: ActiveVaultPasswordDraft,
        onComplete: (VaultWriteOutcome) -> Unit,
    ) {
        viewModelScope.launch {
            val result = bridgeLock.withLock {
                withContext(Dispatchers.IO) { write.create(VaultWriteIntent.Create.Entry(draft)) }
            }
            if (read.state.value !is ActiveVaultHomeReadState.Active) {
                clearSensitiveState()
                onComplete(result)
                return@launch
            }
            if (result is VaultWriteOutcome.Committed) {
                _writeState.value = ActiveVaultPasswordWriteUiState.Idle
                val uiKey = result.contentId?.uiKey
                if (uiKey != null) openDetail(uiKey) else closeDetail()
                refreshRows()
                notifyCommitted(result)
            }
            onComplete(result)
        }
    }

    fun updateFromOriginalEditor(
        uiKey: String,
        draft: ActiveVaultPasswordDraft,
        onComplete: (VaultWriteOutcome) -> Unit,
    ) {
        viewModelScope.launch {
            val result = bridgeLock.withLock {
                withContext(Dispatchers.IO) {
                    write.update(VaultWriteIntent.Update.Entry(uiKey, draft))
                }
            }
            if (read.state.value !is ActiveVaultHomeReadState.Active) {
                clearSensitiveState()
                onComplete(result)
                return@launch
            }
            if (result is VaultWriteOutcome.Committed) {
                _writeState.value = ActiveVaultPasswordWriteUiState.Idle
                openDetail(uiKey)
                refreshRows()
                notifyCommitted(result)
            }
            onComplete(result)
        }
    }

    private fun notifyCommitted(result: VaultWriteOutcome.Committed) {
        val databaseId = result.contentId?.databaseId
            ?: (read.state.value as? ActiveVaultHomeReadState.Active)?.databaseId
            ?: return
        onCommittedPasswordMutation(databaseId)
    }

    private fun handleWriteResult(
        pending: ActiveVaultPendingWrite,
        result: VaultWriteOutcome,
    ) {
        when (result) {
            is VaultWriteOutcome.Committed -> {
                pendingWrite = null
                _writeState.value = ActiveVaultPasswordWriteUiState.Idle
                notifyCommitted(result)
                when (pending) {
                    is ActiveVaultPendingWrite.Create -> {
                        val uiKey = result.contentId?.uiKey
                        if (uiKey != null) openDetail(uiKey) else closeDetail()
                    }
                    is ActiveVaultPendingWrite.Update -> openDetail(pending.uiKey)
                    is ActiveVaultPendingWrite.Favorite -> openDetail(pending.uiKey)
                    is ActiveVaultPendingWrite.Delete -> closeDetail()
                }
                viewModelScope.launch { refreshRows() }
            }

            is VaultWriteOutcome.Rejected -> {
                // Only a pre-commit transient write failure keeps the draft for
                // an in-session retry. Lock, revision, read-only, legacy and
                // identity failures clear the edit/detail surface.
                val canRetry = result.retryable &&
                    result.failure == ActiveVaultWriteIdentityFailure.WriteFailed
                val draft = (pending as? ActiveVaultPendingWrite.Create)?.draft
                    ?: (pending as? ActiveVaultPendingWrite.Update)?.draft
                val deleteTitle = (pending as? ActiveVaultPendingWrite.Delete)?.title
                if (!canRetry) {
                    pendingWrite = null
                    _detail.value = ActiveVaultPasswordDetailState.None
                    if (result.failure in SESSION_INVALIDATING_FAILURES) {
                        _rows.value = emptyList()
                    }
                }
                _writeState.value = ActiveVaultPasswordWriteUiState.Feedback(
                    failure = result.failure,
                    retryable = canRetry,
                    detail = result.detail,
                    draft = if (canRetry) draft else null,
                    deleteTitle = if (canRetry) deleteTitle else null,
                )
            }
        }
    }

    private suspend fun loadListEntry(uiKey: String): ActiveVaultEntry? {
        val handle = ActiveVaultPresentationIdentity.handleFor(uiKey)
        val result = bridgeLock.withLock {
            withContext(Dispatchers.IO) { read.detailView(handle) }
        }
        return when (result) {
            is ActiveVaultReadResult.Success -> result.value.entry
            is ActiveVaultReadResult.Failure -> null
        }
    }

    private suspend fun writeFavoriteNow(
        uiKey: String,
        entry: ActiveVaultEntry,
        favorite: Boolean,
    ): VaultWriteOutcome {
        val draft = entry.toListEditorDraft(uiKey)
        return bridgeLock.withLock {
            withContext(Dispatchers.IO) {
                write.update(
                    VaultWriteIntent.Update.Entry(
                        uiKey,
                        draft.toWriteDraft().copy(favorite = favorite),
                    ),
                )
            }
        }
    }

    private suspend fun writeFavorite(
        uiKey: String,
        entry: ActiveVaultEntry,
        favorite: Boolean,
    ) {
        val result = writeFavoriteNow(uiKey, entry, favorite)
        refreshRows()
        if (result is VaultWriteOutcome.Rejected) {
            _writeState.value = ActiveVaultPasswordWriteUiState.Feedback(
                failure = result.failure,
                retryable = result.retryable &&
                    result.failure == ActiveVaultWriteIdentityFailure.WriteFailed,
                detail = result.detail,
            )
        }
    }

    private fun ActiveVaultEntry.toListEditorDraft(
        uiKey: String,
    ): ActiveVaultPasswordEditorDraft {
        val allUrls = KeePassUrlCodec.extractUrls(url, customFields)
        return ActiveVaultPasswordEditorDraft(
            kind = ActiveVaultPasswordEditorKind.EDIT,
            uiKey = uiKey,
            title = title,
            userName = userName,
            password = password,
            url = allUrls.firstOrNull() ?: url,
            additionalUrls = allUrls.drop(1),
            notes = notes,
            groupPath = groupPath,
            favorite = ActiveVaultContentFields.isFavorite(this),
            appName = ActiveVaultContentFields.appName(customFields),
            appPackageName = ActiveVaultContentFields.appPackageName(customFields),
            customIconUuid = customIconUuid,
            customFields = ActiveVaultPasswordProjection.visibleCustomFields(this)
                .mapIndexed { index, (key, value) ->
                    KeePassCustomFieldData(
                        title = key,
                        value = value,
                        isProtected = key in protectedCustomFields,
                        sortOrder = index,
                    )
                },
        )
    }

    private fun invalidateWriteGeneration(): Long {
        writeGeneration += 1L
        return writeGeneration
    }

    private fun clearSensitiveState() {
        invalidateWriteGeneration()
        pendingWrite = null
        _writeState.value = ActiveVaultPasswordWriteUiState.Idle
        _detail.value = ActiveVaultPasswordDetailState.None
    }

    override fun onCleared() {
        clearSensitiveState()
        super.onCleared()
    }

    private fun ActiveVaultPasswordEditorDraft.toWriteDraft(): ActiveVaultPasswordDraft =
        ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = title,
            userName = userName,
            password = password,
            url = url,
            additionalUrls = additionalUrls,
            notes = notes,
            groupPath = groupPath.ifBlank { null },
            appName = appName,
            appPackageName = appPackageName,
            customIconUuid = customIconUuid,
            customFields = customFields,
            removedCustomFields = removedCustomFields,
            otp = otp,
            clearOtp = clearOtp,
            favorite = favorite,
        )

    private var aggregateEnabled: Boolean = false
    private var visibleContentTypes: List<takagi.ru.monica.data.PasswordPageContentType> = emptyList()

    fun setAggregationConfig(
        aggregateEnabled: Boolean,
        visibleTypes: List<takagi.ru.monica.data.PasswordPageContentType>,
    ) {
        if (this.aggregateEnabled != aggregateEnabled || this.visibleContentTypes != visibleTypes) {
            this.aggregateEnabled = aggregateEnabled
            this.visibleContentTypes = visibleTypes
            viewModelScope.launch { refreshRows() }
        }
    }

    private suspend fun refreshRows() {
        val result = bridgeLock.withLock {
            withContext(Dispatchers.IO) {
                if (aggregateEnabled) {
                    read.allRows(_query.value)
                } else {
                    read.passwordRows(_query.value)
                }
            }
        }
        if (_state.value !is ActiveVaultHomeReadState.Active) {
            _rows.value = emptyList()
            _notePreviews.value = emptyMap()
            return
        }
        val previews = bridgeLock.withLock {
            withContext(Dispatchers.IO) { read.notePreviews() }
        }
        if (_state.value !is ActiveVaultHomeReadState.Active) {
            _rows.value = emptyList()
            _notePreviews.value = emptyMap()
            return
        }
        _notePreviews.value = when (previews) {
            is ActiveVaultReadResult.Failure -> emptyMap()
            is ActiveVaultReadResult.Success -> previews.value
        }
        val fetchedRows = when (result) {
            is ActiveVaultReadResult.Failure -> emptyList()
            is ActiveVaultReadResult.Success -> result.value
        }
        _rows.value = if (aggregateEnabled && visibleContentTypes.isNotEmpty()) {
            filterAggregatedRows(fetchedRows, visibleContentTypes)
        } else {
            fetchedRows
        }
    }

    private fun filterAggregatedRows(
        rows: List<ActiveVaultContentIndexRow>,
        visibleTypes: List<takagi.ru.monica.data.PasswordPageContentType>,
    ): List<ActiveVaultContentIndexRow> {
        val enabledKinds = HashSet<ActiveVaultContentKind>()
        var includeAuthenticator = false
        visibleTypes.forEach { type ->
            when (type) {
                takagi.ru.monica.data.PasswordPageContentType.PASSWORD -> enabledKinds.add(ActiveVaultContentKind.PASSWORD)
                takagi.ru.monica.data.PasswordPageContentType.NOTE -> enabledKinds.add(ActiveVaultContentKind.NOTE)
                takagi.ru.monica.data.PasswordPageContentType.PASSKEY -> enabledKinds.add(ActiveVaultContentKind.PASSKEY)
                takagi.ru.monica.data.PasswordPageContentType.AUTHENTICATOR -> includeAuthenticator = true
                takagi.ru.monica.data.PasswordPageContentType.CARD_WALLET -> {
                    enabledKinds.add(ActiveVaultContentKind.BANK_CARD)
                    enabledKinds.add(ActiveVaultContentKind.DOCUMENT)
                    enabledKinds.add(ActiveVaultContentKind.BILLING_ADDRESS)
                    enabledKinds.add(ActiveVaultContentKind.PAYMENT_ACCOUNT)
                }
                else -> Unit
            }
        }
        return rows.filter { row ->
            row.kind in enabledKinds || (includeAuthenticator && row.belongsToAuthenticatorList())
        }
    }

    private companion object {
        const val REVALIDATE_INTERVAL_MILLIS = 2_000L
        const val QUERY_DEBOUNCE_MILLIS = 250L

        val SESSION_INVALIDATING_FAILURES = setOf(
            ActiveVaultWriteIdentityFailure.Locked,
            ActiveVaultWriteIdentityFailure.SourceChanged,
            ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
            ActiveVaultWriteIdentityFailure.VerificationFailed,
        )
    }
}
