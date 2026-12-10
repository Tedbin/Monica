package takagi.ru.monica.keepass

import androidx.annotation.VisibleForTesting
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * UI-facing state of the KDX-06-A read-only active-vault surface.
 *
 * [Active] carries metadata rows only. Passwords, note bodies, OTP secrets and
 * wallet values never enter this state; detail content stays behind
 * [ActiveVaultHomeContentSession.detail] and a live lease.
 */
internal sealed interface ActiveVaultHomeReadState {
    data object Inactive : ActiveVaultHomeReadState

    data class Active(
        val databaseId: Long,
        val databaseName: String,
        val rows: List<ActiveVaultContentIndexRow>,
        /** External URI sources stay read-only; write entries are disabled. */
        val readOnly: Boolean = false,
    ) : ActiveVaultHomeReadState

    /** A session was in use (or an open was attempted) and is no longer usable. */
    data class Locked(
        val failure: ActiveVaultFailure,
        /** Kept so the locked surface can re-prove the same vault biometrically. */
        val databaseId: Long? = null,
        val databaseName: String = "",
    ) : ActiveVaultHomeReadState
}

/**
 * Negative, deterministic presentation handles for KDX-05-A UI keys.
 *
 * The handle is a convenience for list/detail callbacks only. It is never a
 * Room primary key and never persisted: a positive handle is a legacy Room id
 * and is rejected by the read path.
 */
internal object ActiveVaultPresentationIdentity {
    fun handleFor(uiKey: String): Long {
        val uuid = UUID.nameUUIDFromBytes(uiKey.toByteArray(Charsets.UTF_8))
        var value = uuid.mostSignificantBits
        if (value >= 0L) value = value or Long.MIN_VALUE
        return value
    }

    fun isActiveHandle(handle: Long): Boolean = handle < 0L
}

/**
 * One active KDBX content session for the read-only password surface.
 *
 * It owns the KDX-05-A index and the exact lease that produced it. Every list,
 * search and detail call goes back through [ActiveVaultContentReader], so lock,
 * expiry, session replacement and source revision changes fail closed instead
 * of serving a retained snapshot.
 */
internal class ActiveVaultHomeContentSession private constructor(
    private val reader: ActiveVaultContentReader,
    private val lease: ActiveVaultLease,
    private val index: ActiveVaultContentIndex,
    val databaseId: Long,
    val databaseName: String,
    private val uiKeyByHandle: Map<Long, String>,
) {
    val rows: List<ActiveVaultContentIndexRow> get() = index.rows

    /** Session this read snapshot and its lease belong to. */
    val sessionId: String get() = lease.sessionId

    fun rows(
        kind: ActiveVaultContentKind,
        query: String = "",
    ): ActiveVaultReadResult<List<ActiveVaultContentIndexRow>> =
        reader.list(index, lease, kind, query)

    fun passwordRows(query: String = ""): ActiveVaultReadResult<List<ActiveVaultContentIndexRow>> =
        rows(ActiveVaultContentKind.PASSWORD, query)

    fun allRows(query: String = ""): ActiveVaultReadResult<List<ActiveVaultContentIndexRow>> =
        reader.list(index, lease, null, query)

    fun authenticatorRows(query: String = ""): ActiveVaultReadResult<List<ActiveVaultContentIndexRow>> =
        reader.listAuthenticator(index, lease, query)

    /**
     * One lease-checked entry snapshot per tick. Every OTP card asks for its code
     * on the same ticker tick; re-listing the vault for each card was an O(n)
     * detail scan per row per second.
     */
    private var otpEntriesSecond: Long = Long.MIN_VALUE
    private var otpEntriesByUuid: Map<String, ActiveVaultEntry> = emptyMap()

    // A session is rebuilt for every content revision, so this cache cannot go stale.
    private var notePreviewCache: Map<Long, String>? = null

    fun otpCode(
        uiKey: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
        timeOffsetSeconds: Int = 0,
    ): ActiveVaultOtpCode {
        val id = ActiveVaultContentId.parse(uiKey)
            ?: return ActiveVaultOtpCode.Unavailable
        if (id.databaseId != lease.databaseId) return ActiveVaultOtpCode.Unavailable
        val row = index.row(id.uiKey) ?: return ActiveVaultOtpCode.Unavailable
        if (id.subKey != null || row.isInRecycleBin) return ActiveVaultOtpCode.Unavailable
        if (otpEntriesSecond != nowSeconds) {
            otpEntriesSecond = nowSeconds
            otpEntriesByUuid = when (val entries = reader.entries(index, lease)) {
                is ActiveVaultReadResult.Success -> entries.value.associateBy { it.uuid }
                is ActiveVaultReadResult.Failure -> emptyMap()
            }
        }
        val entry = otpEntriesByUuid[id.nativeUuid] ?: return ActiveVaultOtpCode.Unavailable
        return ActiveVaultOtpProjection.resolve(entry, nowSeconds + timeOffsetSeconds.toLong())
    }

    /**
     * First nonblank note line per password handle for card previews.
     *
     * Kept out of [ActiveVaultContentIndexRow]: the retained metadata index may
     * never expose note bodies, so the preview is derived on demand and exists
     * only in caller memory.
     */
    fun notePreviews(): ActiveVaultReadResult<Map<Long, String>> {
        notePreviewCache?.let { return ActiveVaultReadResult.Success(it) }
        val entries = when (val result = reader.entries(index, lease)) {
            is ActiveVaultReadResult.Failure -> return result
            is ActiveVaultReadResult.Success -> result.value
        }
        val byUuid = entries.associateBy { it.uuid }
        val previews = buildMap {
            index.rows.forEach { row ->
                if (row.isInRecycleBin) return@forEach
                if (row.kind != ActiveVaultContentKind.PASSWORD &&
                    row.kind != ActiveVaultContentKind.NOTE
                ) {
                    return@forEach
                }
                val entry = byUuid[row.id.nativeUuid] ?: return@forEach
                val preview = entry.notes.lineSequence()
                    .firstOrNull { it.isNotBlank() }
                    ?.trim()
                    .orEmpty()
                if (preview.isNotEmpty()) {
                    put(ActiveVaultPresentationIdentity.handleFor(row.uiKey), preview)
                }
            }
        }
        notePreviewCache = previews
        return ActiveVaultReadResult.Success(previews)
    }

    fun detailByHandle(handle: Long): ActiveVaultReadResult<ActiveVaultEntry> {
        // A positive handle is a legacy Room id (or any other invalid identity)
        // and must never resolve against the active index or an old projection.
        if (!ActiveVaultPresentationIdentity.isActiveHandle(handle)) {
            return ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
        }
        val uiKey = uiKeyByHandle[handle]
            ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
        return reader.detail(index, lease, uiKey)
    }

    fun detailView(handle: Long): ActiveVaultReadResult<ActiveVaultContentDetail> {
        val entry = when (val detail = detailByHandle(handle)) {
            is ActiveVaultReadResult.Failure -> return detail
            is ActiveVaultReadResult.Success -> detail.value
        }
        val embeddedNotes = when (val notes = reader.embeddedNotes(lease, entry)) {
            is ActiveVaultReadResult.Failure -> return notes
            is ActiveVaultReadResult.Success -> notes.value
        }
        val embeddedWallet = when (val wallet = reader.embeddedWallet(lease, entry)) {
            is ActiveVaultReadResult.Failure -> return wallet
            is ActiveVaultReadResult.Success -> wallet.value
        }
        return ActiveVaultReadResult.Success(
            ActiveVaultContentDetail(
                entry = entry,
                embeddedNotes = embeddedNotes,
                embeddedWallet = embeddedWallet,
            )
        )
    }

    fun revalidate(): ActiveVaultReadResult<Unit> =
        when (val result = reader.list(index, lease)) {
            is ActiveVaultReadResult.Failure -> result
            is ActiveVaultReadResult.Success -> ActiveVaultReadResult.Success(Unit)
        }

    companion object {
        fun create(
            reader: ActiveVaultContentReader,
            lease: ActiveVaultLease,
            databaseName: String,
        ): ActiveVaultReadResult<ActiveVaultHomeContentSession> {
            val index = when (val snapshot = reader.snapshot(lease)) {
                is ActiveVaultReadResult.Failure -> return snapshot
                is ActiveVaultReadResult.Success -> snapshot.value
            }
            val byHandle = HashMap<Long, String>(index.rows.size * 2)
            index.rows.forEach { row ->
                val handle = ActiveVaultPresentationIdentity.handleFor(row.uiKey)
                if (byHandle.put(handle, row.uiKey) != null) {
                    // Two native entries must never share one presentation
                    // handle; silently merging them would make detail reads
                    // address the wrong entry.
                    return ActiveVaultReadResult.Failure(ActiveVaultFailure.CorruptedSource)
                }
            }
            return ActiveVaultReadResult.Success(
                ActiveVaultHomeContentSession(
                    reader = reader,
                    lease = lease,
                    index = index,
                    databaseId = lease.databaseId,
                    databaseName = databaseName,
                    uiKeyByHandle = byHandle,
                )
            )
        }
    }
}

/**
 * Marks an in-flight self-mutation while the source has already been replaced
 * but the authority and read session are not rebased yet.
 *
 * A periodic revalidation inside that window would see the new file revision
 * against the old session and lock the vault. Such reads are skipped until the
 * write path has rebased and rebuilt the session; a genuine external change is
 * still detected by the writer and by the first revalidation after the gate.
 */
internal object ActiveVaultReadMutationGate {
    private val activeWrites = AtomicInteger(0)

    fun begin() {
        activeWrites.incrementAndGet()
    }

    fun end() {
        activeWrites.decrementAndGet()
    }

    fun isActive(): Boolean = activeWrites.get() > 0
}

/**
 * Fail-closed state machine shared by the production runtime bridge and tests.
 *
 * It never reads Room, a legacy projection or a cached plaintext source. On any
 * failure it drops the session, revokes the runtime authorization and publishes
 * [ActiveVaultHomeReadState.Locked] so the UI clears instead of falling back to
 * the old local vault.
 */
internal class ActiveVaultHomeReadCoordinator(
    private val hasLiveSession: () -> Boolean,
    private val requestLease: () -> ActiveVaultLeaseResult,
    private val createReader: () -> ActiveVaultContentReader?,
    private val databaseName: (Long) -> String = { "" },
    private val readOnly: (Long) -> Boolean = { false },
    private val lockRuntime: () -> Unit = {},
    private val liveSessionId: (() -> String?)? = null,
    private val openRegisteredDatabase: (Long, ActiveVaultCredential) -> ActiveVaultOpenResult =
        { _, _ -> ActiveVaultOpenResult.Failed(ActiveVaultFailure.Locked) },
) {
    private val _state = MutableStateFlow<ActiveVaultHomeReadState>(ActiveVaultHomeReadState.Inactive)
    val state: StateFlow<ActiveVaultHomeReadState> = _state.asStateFlow()

    private var session: ActiveVaultHomeContentSession? = null

    @Synchronized
    fun sync(): ActiveVaultHomeReadState {
        if (ActiveVaultReadMutationGate.isActive()) return _state.value
        return rebuild()
    }

    private fun rebuild(): ActiveVaultHomeReadState {
        val current = session
        if (!hasLiveSession()) {
            session = null
            val previous = _state.value
            if (previous is ActiveVaultHomeReadState.Active) {
                // The authority is already dead but nothing drove the app-wide
                // lock yet (for example a deadline enforced by a read). Route
                // it through the user-lock path so the main UI is blocked too.
                lockRuntime()
            }
            val next = when (previous) {
                is ActiveVaultHomeReadState.Active -> ActiveVaultHomeReadState.Locked(
                    failure = ActiveVaultFailure.Locked,
                    databaseId = previous.databaseId,
                    databaseName = previous.databaseName,
                )
                else -> previous
            }
            _state.value = next
            return next
        }

        if (current != null) {
            val liveSession = liveSessionId?.invoke()
            if (liveSessionId != null && liveSession != current.sessionId) {
                // The authority was locked and reopened since this read
                // snapshot was built (for example after the user exited with
                // Back). Its lease belongs to the previous lock generation, so
                // revalidating it would fail and revoke the newly opened
                // session. Drop the stale projection and rebuild from the
                // current session instead.
                session = null
            } else {
                when (val revalidated = current.revalidate()) {
                    is ActiveVaultReadResult.Success -> return publish(current)
                    is ActiveVaultReadResult.Failure -> {
                        if (revalidated.failure != ActiveVaultFailure.SourceChanged) {
                            return failClosed(revalidated.failure)
                        }
                        // A read that overlapped our own committed write still holds
                        // the pre-commit lease. Rebuild from the live authority (a
                        // KDX-06-B rebase may have advanced it); a genuinely external
                        // revision cannot obtain a fresh lease and locks below.
                        session = null
                    }
                }
            }
        }

        val lease = when (val result = requestLease()) {
            is ActiveVaultLeaseResult.Failed -> return failClosed(result.failure)
            is ActiveVaultLeaseResult.Granted -> result.lease
        }
        val reader = createReader()
            ?: return failClosed(ActiveVaultFailure.LifecycleUnavailable)
        return when (val built = ActiveVaultHomeContentSession.create(
            reader = reader,
            lease = lease,
            databaseName = databaseName(lease.databaseId),
        )) {
            is ActiveVaultReadResult.Failure -> failClosed(built.failure)
            is ActiveVaultReadResult.Success -> {
                session = built.value
                publish(built.value)
            }
        }
    }

    @Synchronized
    fun rows(
        kind: ActiveVaultContentKind,
        query: String = "",
    ): ActiveVaultReadResult<List<ActiveVaultContentIndexRow>> =
        readThrough { it.rows(kind, query) }

    @Synchronized
    fun passwordRows(query: String = ""): ActiveVaultReadResult<List<ActiveVaultContentIndexRow>> =
        readThrough { it.passwordRows(query) }

    @Synchronized
    fun allRows(query: String = ""): ActiveVaultReadResult<List<ActiveVaultContentIndexRow>> =
        readThrough { it.allRows(query) }

    @Synchronized
    fun authenticatorRows(query: String = ""): ActiveVaultReadResult<List<ActiveVaultContentIndexRow>> =
        readThrough { it.authenticatorRows(query) }

    @Synchronized
    fun otpCode(
        uiKey: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
        timeOffsetSeconds: Int = 0,
    ): ActiveVaultOtpCode {
        val current = session ?: return ActiveVaultOtpCode.Unavailable
        return current.otpCode(uiKey, nowSeconds, timeOffsetSeconds)
    }

    @Synchronized
    fun notePreviews(): ActiveVaultReadResult<Map<Long, String>> =
        readThrough { it.notePreviews() }

    @Synchronized
    fun detailView(handle: Long): ActiveVaultReadResult<ActiveVaultContentDetail> {
        if (!ActiveVaultPresentationIdentity.isActiveHandle(handle)) {
            return ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
        }
        return readThrough { it.detailView(handle) }
    }

    /**
     * A read captured before our own committed write can fail with
     * [ActiveVaultFailure.SourceChanged] after the authority was rebased. Rebuild
     * once from the live authority and retry; an external revision change finds
     * no fresh lease and still fails closed in [rebuild].
     */
    private inline fun <T> readThrough(
        block: (ActiveVaultHomeContentSession) -> ActiveVaultReadResult<T>,
    ): ActiveVaultReadResult<T> {
        val current = session ?: return ActiveVaultReadResult.Failure(stateFailure())
        val result = block(current)
        if (result !is ActiveVaultReadResult.Failure) return result
        if (result.failure != ActiveVaultFailure.SourceChanged) {
            failClosed(result.failure)
            return result
        }
        session = null
        rebuild()
        val rebuilt = session ?: return ActiveVaultReadResult.Failure(stateFailure())
        val retried = block(rebuilt)
        if (retried is ActiveVaultReadResult.Failure) {
            failClosed(retried.failure)
        }
        return retried
    }

    /**
     * Rebuilds the read session after a KDX-06-B write rebased the authority to
     * the committed source revision. The old session and its lease are never
     * reused; [sync] requests a fresh lease and index.
     */
    @Synchronized
    fun afterCommittedWrite(): ActiveVaultHomeReadState {
        session = null
        return rebuild()
    }

    /** Reconciles the read surface after a write that did not commit. */
    @Synchronized
    fun syncAfterWrite(): ActiveVaultHomeReadState = rebuild()

    /** Records a failed explicit open without attempting to serve anything. */
    @Synchronized
    fun failOpen(failure: ActiveVaultFailure): ActiveVaultHomeReadState =
        failClosed(failure, revoke = false)

    /**
     * Opens an already-registered database with the complete composite
     * credential and publishes its content. A failed open records the failure;
     * it never invents a session or falls back to another store.
     */
    @Synchronized
    fun openForHome(
        databaseId: Long,
        credential: ActiveVaultCredential,
    ): ActiveVaultOpenResult {
        val result = openRegisteredDatabase(databaseId, credential)
        when (result) {
            is ActiveVaultOpenResult.Opened -> sync()
            is ActiveVaultOpenResult.Failed -> failOpen(result.failure)
        }
        return result
    }

    @Synchronized
    fun lock(): ActiveVaultHomeReadState {
        val previous = _state.value as? ActiveVaultHomeReadState.Active
        val databaseId = session?.databaseId ?: previous?.databaseId
        val databaseName = session?.databaseName ?: previous?.databaseName.orEmpty()
        lockRuntime()
        session = null
        val next = ActiveVaultHomeReadState.Locked(
            failure = ActiveVaultFailure.Locked,
            databaseId = databaseId,
            databaseName = databaseName,
        )
        _state.value = next
        return next
    }

    /** Explicit user acknowledgement: revoke the session and leave active mode. */
    @Synchronized
    fun exit(): ActiveVaultHomeReadState {
        lockRuntime()
        session = null
        _state.value = ActiveVaultHomeReadState.Inactive
        return _state.value
    }

    @Synchronized
    @VisibleForTesting
    fun resetForTesting(): ActiveVaultHomeReadState {
        session = null
        _state.value = ActiveVaultHomeReadState.Inactive
        return _state.value
    }

    private fun publish(current: ActiveVaultHomeContentSession): ActiveVaultHomeReadState {
        val next = ActiveVaultHomeReadState.Active(
            databaseId = current.databaseId,
            databaseName = current.databaseName,
            rows = current.rows,
            readOnly = readOnly(current.databaseId),
        )
        _state.value = next
        return next
    }

    private fun stateFailure(): ActiveVaultFailure = when (val state = _state.value) {
        is ActiveVaultHomeReadState.Locked -> state.failure
        else -> ActiveVaultFailure.Locked
    }

    private fun failClosed(
        failure: ActiveVaultFailure,
        revoke: Boolean = true,
    ): ActiveVaultHomeReadState {
        val previous = _state.value as? ActiveVaultHomeReadState.Active
        val databaseId = session?.databaseId ?: previous?.databaseId
        val databaseName = session?.databaseName ?: previous?.databaseName.orEmpty()
        session = null
        if (revoke) lockRuntime()
        val next = ActiveVaultHomeReadState.Locked(
            failure = failure,
            databaseId = databaseId,
            databaseName = databaseName,
        )
        _state.value = next
        return next
    }
}

/**
 * Production binding of the main-process content reads to the live vault
 * session.
 *
 * Opening reuses the explicit-credential entry
 * ([VaultSession.openRegisteredDatabase]); there is no default allow,
 * device-key fallback or unlocked boolean. The coordinator only adopts a
 * session that the KDX-04 runtime already published.
 */
internal object VaultContentReads {
    val active: ActiveVaultHomeReadCoordinator = ActiveVaultHomeReadCoordinator(
        hasLiveSession = { ActiveVaultRuntime.hasActiveSession() },
        requestLease = { ActiveVaultRuntime.requestHomeLease() },
        createReader = { ActiveVaultRuntime.contentReader() },
        databaseName = { databaseId ->
            ActiveVaultRuntime.registeredDatabase(databaseId)?.name.orEmpty()
        },
        readOnly = { ActiveVaultRuntime.activeSessionReadOnly() },
        lockRuntime = { ActiveVaultRuntime.lockForUser() },
        liveSessionId = { ActiveVaultRuntime.currentSessionSnapshot()?.sessionId },
        openRegisteredDatabase = { databaseId, credential ->
            ActiveVaultRuntime.openRegisteredDatabase(databaseId, credential)
        },
    )
}
