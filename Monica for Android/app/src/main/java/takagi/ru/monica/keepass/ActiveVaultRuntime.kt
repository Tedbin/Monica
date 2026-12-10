package takagi.ru.monica.keepass

import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import takagi.ru.monica.attachments.storage.TransientPreviewAuthorization
import takagi.ru.monica.attachments.storage.TransientPreviewAuthorizationGate
import takagi.ru.monica.attachments.storage.TransientPreviewStore
import takagi.ru.monica.attachments.util.FileProviderTransientPreviewUriGateway
import takagi.ru.monica.security.SessionManager

/**
 * App-wide view of the single active vault session.
 *
 * [Idle] means no vault was opened in this process yet (cold start). [Locked]
 * is published only after a session that existed was revoked or expired, so the
 * main UI can show a blocking unlock surface instead of leaving ordinary pages
 * readable against a dead session.
 */
internal sealed interface ActiveVaultLockState {
    data object Idle : ActiveVaultLockState

    data class Unlocked(val databaseId: Long) : ActiveVaultLockState

    data class Locked(
        val reason: ActiveVaultFailure,
        val databaseId: Long?,
    ) : ActiveVaultLockState
}


/**
 * Main-process owner of the single active vault authorization.
 *
 * [MonicaApplication] calls [initialize] in every process. Only the process
 * whose name equals the package name creates an authority; `:ime` and any
 * future process must use [ActiveVaultReaderService] instead. The authority is
 * in-memory only: a process restart creates an empty owner and never restores a
 * session, grant or lease.
 */
internal object ActiveVaultRuntime : VaultSession {
    private const val TAG = "ActiveVaultRuntime"

    @Volatile
    var isInitialized: Boolean = false
        private set

    @Volatile
    override var isVaultOwnerProcess: Boolean = false
        private set

    @Volatile
    override var lifecycleReady: Boolean = false
        private set

    @Volatile
    private var authority: ActiveVaultAccessAuthority? = null
    private var coordinator: ActiveVaultLifecycleCoordinator? = null
    private var wiring: ActiveVaultAndroidLifecycleWiring? = null
    private var session: ActiveVaultSession? = null
    private var grants: ActiveVaultGrantStore? = null
    private var application: Application? = null
    private var transientPreviews: ActiveVaultAttachmentPreviewService? = null

    /**
     * The credential supplied for the live session, held only in main-process
     * memory so the existing KDBX writer can decode the source it is about to
     * replace. It is never persisted, never used to authorize a session and is
     * dropped on every lock/switch/restart path together with [session].
     */
    private var sessionCredential: ActiveVaultCredential? = null
    private var kdbx: ActiveVaultKdbxAccess? = null
    private val mainTasks = ActiveVaultMainTaskRegistry()

    private val _vaultLockState =
        MutableStateFlow<ActiveVaultLockState>(ActiveVaultLockState.Idle)
    val vaultLockState: StateFlow<ActiveVaultLockState> = _vaultLockState.asStateFlow()

    /**
     * Database of the last session opened in this process. It survives a lock
     * so the blocking unlock surface knows which KDBX to reopen; it is not a
     * credential and never authorizes a read.
     */
    @Volatile
    private var lastActiveDatabaseId: Long? = null

    /** Main-thread owner only; null in tests and non-owner processes. */
    private var mainHandler: Handler? = null
    private val deadlineLock = Any()
    private val deadlineRunnable = Runnable { runDeadlineCheck() }

    private val internalTransitions = AtomicInteger(0)
    private val pendingRevocation = AtomicReference<ActiveVaultFailure?>(null)


    private val clock: () -> Long = { SystemClock.elapsedRealtime() }
    private val secureRandom = SecureRandom()

    fun initialize(application: Application) {
        synchronized(this) {
            if (isInitialized) return
            isInitialized = true

            val processName = currentProcessName()
            isVaultOwnerProcess = ActiveVaultProcessIdentity.isMainProcess(
                processName = processName,
                packageName = application.packageName,
            )
            if (!isVaultOwnerProcess) {
                return
            }
            mainHandler = Handler(Looper.getMainLooper())

            val auth = ActiveVaultAccessAuthority(
                clock = clock,
                backgroundTimeoutProvider = { backgroundTimeoutMinutesAsMillis() },
            )
            val lifecycleCoordinator = ActiveVaultLifecycleCoordinator(auth, clock)
            val lifecycleWiring = ActiveVaultAndroidLifecycleWiring(
                coordinator = lifecycleCoordinator,
                isDeviceUnlocked = { deviceIsUnlocked(application) },
            )

            val previewStore = TransientPreviewStore(
                root = File(application.cacheDir, TransientPreviewStore.DIR_NAME),
                clock = clock,
            )
            val previewGateway = FileProviderTransientPreviewUriGateway(
                context = application.applicationContext,
                authority = "${application.packageName}.fileprovider",
            )
            val previews = ActiveVaultAttachmentPreviewService(
                authority = auth,
                store = previewStore,
                gateway = previewGateway,
                clock = clock,
            )
            purgeTransientPreviewArtifacts(application, previewStore, previewGateway)
            TransientPreviewAuthorizationGate.install {
                auth.liveSessionForPreview()?.let { live ->
                    TransientPreviewAuthorization(
                        sessionId = live.sessionId,
                        lockGeneration = live.lockGeneration,
                        sourceRevision = live.sourceRevision,
                        expiresAtMillis = live.expiresAtMillis,
                    )
                }
            }
            auth.addAuthorizationListener { reason ->
                Log.d(TAG, "Authorization invalidated ($reason); shredding transient previews")
                previews.revokeAll()
                // The authority notifies while holding its own monitor, so never
                // enter this runtime's monitor here (lock-order inversion).
                // Restore/replace paths park the revocation; everything else is
                // drained on the main thread, where the UI state lives.
                if (internalTransitions.get() > 0) {
                    pendingRevocation.set(reason)
                } else {
                    mainHandler?.post { drainAuthorityRevocation(reason) }
                }
            }
            lifecycleCoordinator.addBackgroundDeadlineListener { deadline ->
                if (deadline == null) {
                    previews.cancelSessionSweep()
                } else {
                    previews.scheduleSessionRevokeAt(deadline)
                }
                scheduleDeadlineLocked()
            }
            lifecycleCoordinator.addScreenLockListener { hadVaultSession ->
                val databaseId = synchronized(this) {
                    val id = session?.databaseId ?: lastActiveDatabaseId
                    session = null
                    sessionCredential = null
                    grants?.clear()
                    id
                }
                // Screen lock revokes the authority above; the shared app-wide
                // session flag and the blocking unlock surface must follow the
                // vault it was opened for.
                if (hadVaultSession) {
                    publishLocked(ActiveVaultFailure.Locked, databaseId)
                    SessionManager.markLocked()
                    Log.i(TAG, "Screen lock ended shared vault session")
                }
            }

            lifecycleCoordinator.onProcessRestarted()
            val registered = runCatching {
                lifecycleWiring.attach(application)
                lifecycleWiring.registerScreenStateReceiver(application)
            }.onFailure { error ->
                Log.w(TAG, "Lifecycle wiring failed; vault open will fail closed", error)
                runCatching { lifecycleWiring.unregisterScreenStateReceiver(application) }
                runCatching { lifecycleWiring.detach(application) }
                auth.lock()
            }.isSuccess

            authority = auth
            coordinator = lifecycleCoordinator
            wiring = lifecycleWiring
            grants = ActiveVaultGrantStore(clock)
            transientPreviews = previews
            kdbx = ActiveVaultKdbxAccess(
                application = application,
                authority = auth,
                credentialProvider = { sessionCredentialOverride() },
            )
            this@ActiveVaultRuntime.application = application
            lifecycleReady = registered
        }
    }

    /**
     * Resolves a registered local KDBX row. This proves only that the source is
     * registered and readable; it does not authorize a session.
     */
    override fun registeredDatabase(databaseId: Long): ActiveVaultRegisteredDatabase? {
        val app = synchronized(this) { application } ?: return null
        if (!isVaultOwnerProcess || !lifecycleReady) return null
        return ActiveVaultRegisteredDatabases.resolve(app, databaseId)
    }

    /**
     * The only formal production open entry. The credential must come from the
     * current user-presence attempt; failures never fall back to Room data.
     */
    override fun openRegisteredDatabase(
        databaseId: Long,
        credential: ActiveVaultCredential,
    ): ActiveVaultOpenResult {
        val registered = registeredDatabase(databaseId)
            ?: return ActiveVaultOpenResult.Failed(ActiveVaultFailure.InvalidRequest)
        return open(
            ActiveVaultOpenRequest(
                source = registered.source,
                credential = credential,
            )
        )
    }

    /**
     * Re-proves the active session's KDBX credential for one system request.
     *
     * This is the autofill user-presence check: it only succeeds while the
     * source is already open, never replaces the session and never creates a
     * main-app authorization. Callers still need their own scoped lease.
     */
    override fun verifyRegisteredCredential(
        databaseId: Long,
        credential: ActiveVaultCredential,
    ): ActiveVaultVerificationResult {
        val auth = authority ?: return ActiveVaultVerificationResult.Failed(
            ActiveVaultFailure.LifecycleUnavailable
        )
        if (!isVaultOwnerProcess || !lifecycleReady) {
            return ActiveVaultVerificationResult.Failed(ActiveVaultFailure.LifecycleUnavailable)
        }
        val current = synchronized(this) { session }
            ?: return ActiveVaultVerificationResult.Failed(ActiveVaultFailure.Locked)
        if (current.databaseId != databaseId) {
            return ActiveVaultVerificationResult.Failed(ActiveVaultFailure.CrossVaultRejected)
        }
        return auth.verifyCredential(current, credential)
    }

    override fun open(request: ActiveVaultOpenRequest): ActiveVaultOpenResult {
        val auth = authority ?: return ActiveVaultOpenResult.Failed(
            ActiveVaultFailure.LifecycleUnavailable
        )
        if (!lifecycleReady) {
            return ActiveVaultOpenResult.Failed(ActiveVaultFailure.LifecycleUnavailable)
        }
        synchronized(this) {
            session = null
            sessionCredential = null
            grants?.clear()
        }
        val result = auth.open(request)
        if (result is ActiveVaultOpenResult.Opened) {
            val adopted = synchronized(this) {
                // A lock that raced the open invalidates the returned session;
                // never adopt it or revive the app-wide unlocked state.
                if (!auth.hasLiveSession()) {
                    false
                } else {
                    session = result.session
                    sessionCredential = request.credential
                    lastActiveDatabaseId = result.session.databaseId
                    true
                }
            }
            if (adopted) {
                // The live KDBX session is the app-wide gate (KDX-07). The native
                // store and secure-item projections check the shared session flag,
                // so it must hold for exactly the lifetime of this vault session.
                SessionManager.markUnlocked()
                _vaultLockState.value = ActiveVaultLockState.Unlocked(result.session.databaseId)
                scheduleDeadlineLocked()
            }
        }
        return result
    }

    /**
     * Mints a one-time capability for an IPC client after user presence has been
     * verified in this process. There is deliberately no IPC method that calls
     * this function.
     */
    fun issueGrant(
        callerPid: Int,
        purpose: ActiveVaultPurpose,
        ttlMillis: Long = 60_000L,
    ): String? {
        val auth = authority ?: return null
        if (!isVaultOwnerProcess || !lifecycleReady) return null
        if (purpose == ActiveVaultPurpose.HOME || callerPid <= 0) return null
        if (synchronized(this) { session } == null || !auth.hasLiveSession()) return null
        return synchronized(this) {
            grants?.issue(
                uid = Process.myUid(),
                pid = callerPid,
                purpose = purpose,
                ttlMillis = ttlMillis,
            )
        }
    }

    fun consumeGrant(
        handle: String,
        uid: Int,
        pid: Int,
        purpose: ActiveVaultPurpose,
    ): Boolean = synchronized(this) {
        grants?.consume(handle, uid, pid, purpose) == true
    }

    /** Caller death invalidates any capability already delivered to that process. */
    fun revokeGrantsFor(uid: Int, pid: Int) {
        synchronized(this) {
            grants?.revokeFor(uid, pid)
        }
    }

    /**
     * Main-process HOME lease for the read-only password surface.
     *
     * This reuses the already-opened session and the authority's existing MAIN
     * lease rules. It does not open a vault, mint a grant or bypass a lock.
     */
    override fun requestHomeLease(ttlMillis: Long): ActiveVaultLeaseResult {
        val auth = authority ?: return ActiveVaultLeaseResult.Failed(
            ActiveVaultFailure.LifecycleUnavailable
        )
        if (!isVaultOwnerProcess || !lifecycleReady) {
            return ActiveVaultLeaseResult.Failed(ActiveVaultFailure.LifecycleUnavailable)
        }
        val currentSession = synchronized(this) { session }
            ?: return ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked)
        return auth.requestMainLease(
            session = currentSession,
            caller = ActiveVaultCaller(
                callerId = "main-home",
                processName = currentProcessName() ?: "main",
            ),
            ttlMillis = ttlMillis,
        )
    }

    /** KDX-05-A reader over the live authority; null when this process owns none. */
    override fun contentReader(): ActiveVaultContentReader? =
        authority?.let(::ActiveVaultContentReader)

    /** KDX-12 attachment reader over the same live authority. */
    override fun attachmentReader(): ActiveVaultAttachmentReader? =
        authority?.let(::ActiveVaultAttachmentReader)

    /**
     * Request-scoped attachment lease used by the KDX-12 bridge. The purpose is
     * [ActiveVaultPurpose.ATTACHMENT] so attachment reads/writes cannot inherit
     * an IME or PASSKEY request, and the request id cannot be replayed.
     */
    override fun requestAttachmentLease(
        requestId: String,
        ttlMillis: Long,
    ): ActiveVaultLeaseResult {
        val auth = authority ?: return ActiveVaultLeaseResult.Failed(
            ActiveVaultFailure.LifecycleUnavailable
        )
        if (!isVaultOwnerProcess || !lifecycleReady) {
            return ActiveVaultLeaseResult.Failed(ActiveVaultFailure.LifecycleUnavailable)
        }
        val currentSession = synchronized(this) { session }
            ?: return ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked)
        val result = auth.requestScopedLease(
            session = currentSession,
            requestId = requestId,
            purpose = ActiveVaultPurpose.ATTACHMENT,
            caller = ActiveVaultCaller(
                callerId = "main-attachments",
                processName = currentProcessName() ?: "main",
            ),
            ttlMillis = ttlMillis,
        )
        if (result is ActiveVaultLeaseResult.Failed &&
            result.failure in TERMINAL_SESSION_FAILURES
        ) {
            synchronized(this) {
                session = null
                sessionCredential = null
                grants?.clear()
            }
        }
        return result
    }

    /**
     * Request-scoped lease for manual encrypted backup and plaintext export.
     *
     * The purpose is [ActiveVaultPurpose.BACKUP_EXPORT] so these requests can
     * never inherit an IME, PASSKEY or attachment lease. Every read still uses
     * the authority's live lock generation and source revision checks.
     */
    override fun requestBackupExportLease(ttlMillis: Long): ActiveVaultLeaseResult {
        val auth = authority ?: return ActiveVaultLeaseResult.Failed(
            ActiveVaultFailure.LifecycleUnavailable
        )
        if (!isVaultOwnerProcess || !lifecycleReady) {
            return ActiveVaultLeaseResult.Failed(ActiveVaultFailure.LifecycleUnavailable)
        }
        val currentSession = synchronized(this) { session }
            ?: return ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked)
        val result = auth.requestScopedLease(
            session = currentSession,
            requestId = newRequestId(),
            purpose = ActiveVaultPurpose.BACKUP_EXPORT,
            caller = ActiveVaultCaller(
                callerId = "main-backup-export",
                processName = currentProcessName() ?: "main",
            ),
            ttlMillis = ttlMillis,
        )
        if (result is ActiveVaultLeaseResult.Failed &&
            result.failure in TERMINAL_SESSION_FAILURES
        ) {
            synchronized(this) {
                session = null
                sessionCredential = null
                grants?.clear()
            }
        }
        return result
    }

    /** KDX-12-B preview owner; null outside the vault-owner process. */
    internal fun attachmentPreviewService(): ActiveVaultAttachmentPreviewService? =
        synchronized(this) { transientPreviews }

    /**
     * Rebases the live session after a KDX-06-B write port has committed and
     * re-read the source. Failure revokes the authorization so no stale read,
     * edit or detail surface survives a revision mismatch.
     */
    override fun rebaseAfterCommittedWrite(
        lease: ActiveVaultLease,
        committedRevision: String,
        entries: List<ActiveVaultEntry>,
    ): ActiveVaultWriteIdentityFailure? {
        val auth = authority ?: return ActiveVaultWriteIdentityFailure.Denied
        if (!isVaultOwnerProcess || !lifecycleReady) {
            return ActiveVaultWriteIdentityFailure.Denied
        }
        return when (val result = auth.rebaseAfterCommittedWrite(lease, committedRevision, entries)) {
            is ActiveVaultOpenResult.Opened -> {
                synchronized(this) {
                    session = result.session
                    grants?.clear()
                }
                null
            }
            is ActiveVaultOpenResult.Failed -> {
                Log.d(TAG, "Post-commit rebase failed: ${result.failure}")
                auth.lock()
                synchronized(this) {
                    session = null
                    sessionCredential = null
                    grants?.clear()
                }
                mapRebaseFailure(result.failure)
            }
        }
    }

    /**
     * Refreshes the live session after this process rewrote the KDBX source
     * outside a scoped lease (legacy passkey deletion). Without this the home
     * read keeps the pre-delete snapshot and the next operation fails with
     * SourceChanged, leaving the deleted entry visible until a manual unlock.
     */
    internal fun rebaseAfterProcessOwnedWrite(databaseId: Long, entries: List<ActiveVaultEntry>): Boolean {
        val auth = authority ?: return false
        if (!isVaultOwnerProcess || !lifecycleReady) return false
        if (activeSessionDatabaseId() != databaseId) return false
        return when (val result = auth.rebaseAfterProcessOwnedWrite(databaseId, entries)) {
            is ActiveVaultOpenResult.Opened -> {
                synchronized(this) {
                    session = result.session
                    grants?.clear()
                }
                true
            }
            is ActiveVaultOpenResult.Failed -> {
                Log.d(TAG, "Post-write rebase failed: ${result.failure}")
                false
            }
        }
    }

    /**
     * Rebases the live session after a KDX-12 attachment write committed and
     * re-read the source. Failure revokes the authorization, so no stale
     * attachment metadata or stream survives a revision mismatch.
     */
    override fun rebaseAfterCommittedAttachmentWrite(
        lease: ActiveVaultLease,
        snapshot: ActiveVaultAttachmentSnapshot,
    ): ActiveVaultAttachmentWriteFailure? {
        val auth = authority ?: return ActiveVaultAttachmentWriteFailure.Denied
        if (!isVaultOwnerProcess || !lifecycleReady) {
            return ActiveVaultAttachmentWriteFailure.Denied
        }
        return when (
            val result = auth.rebaseAfterCommittedWrite(
                lease = lease,
                committedRevision = snapshot.sourceRevision,
                entries = snapshot.entries,
                attachments = snapshot,
            )
        ) {
            is ActiveVaultOpenResult.Opened -> {
                synchronized(this) {
                    session = result.session
                    grants?.clear()
                }
                null
            }
            is ActiveVaultOpenResult.Failed -> {
                Log.d(TAG, "Post-commit attachment rebase failed: ${result.failure}")
                auth.lock()
                synchronized(this) {
                    session = null
                    sessionCredential = null
                    grants?.clear()
                }
                mapAttachmentRebaseFailure(result.failure)
            }
        }
    }

    private fun mapAttachmentRebaseFailure(
        failure: ActiveVaultFailure,
    ): ActiveVaultAttachmentWriteFailure =
        when (failure) {
            ActiveVaultFailure.Locked,
            ActiveVaultFailure.Expired,
            ActiveVaultFailure.UnknownLease,
            ActiveVaultFailure.RequestCompleted,
            ActiveVaultFailure.RequestCancelled -> ActiveVaultAttachmentWriteFailure.Locked

            ActiveVaultFailure.SourceChanged -> ActiveVaultAttachmentWriteFailure.SourceChanged
            ActiveVaultFailure.ReadOnly -> ActiveVaultAttachmentWriteFailure.ReadOnly
            ActiveVaultFailure.CrossVaultRejected ->
                ActiveVaultAttachmentWriteFailure.CrossVaultRejected
            ActiveVaultFailure.SourceUnavailable,
            ActiveVaultFailure.CorruptedSource ->
                ActiveVaultAttachmentWriteFailure.VerificationFailed
            else -> ActiveVaultAttachmentWriteFailure.Denied
        }

    private fun mapRebaseFailure(failure: ActiveVaultFailure): ActiveVaultWriteIdentityFailure =
        when (failure) {
            ActiveVaultFailure.Locked,
            ActiveVaultFailure.Expired,
            ActiveVaultFailure.UnknownLease,
            ActiveVaultFailure.RequestCompleted,
            ActiveVaultFailure.RequestCancelled -> ActiveVaultWriteIdentityFailure.Locked

            ActiveVaultFailure.SourceChanged -> ActiveVaultWriteIdentityFailure.SourceChanged
            ActiveVaultFailure.ReadOnly -> ActiveVaultWriteIdentityFailure.ReadOnly
            ActiveVaultFailure.CrossVaultRejected ->
                ActiveVaultWriteIdentityFailure.CrossVaultRejected
            ActiveVaultFailure.SourceUnavailable,
            ActiveVaultFailure.CorruptedSource ->
                ActiveVaultWriteIdentityFailure.VerificationFailed
            else -> ActiveVaultWriteIdentityFailure.Denied
        }

    override fun requestScopedLease(
        requestId: String,
        purpose: ActiveVaultPurpose,
        caller: ActiveVaultCaller,
        ttlMillis: Long,
        panel: ActiveVaultPanel?,
    ): ActiveVaultLeaseResult {
        val auth = authority ?: return ActiveVaultLeaseResult.Failed(
            ActiveVaultFailure.LifecycleUnavailable
        )
        val currentSession = synchronized(this) { session }
            ?: return ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked)
        val result = auth.requestScopedLease(
            session = currentSession,
            requestId = requestId,
            purpose = purpose,
            caller = caller,
            ttlMillis = ttlMillis,
            panel = panel,
        )
        if (result is ActiveVaultLeaseResult.Failed &&
            result.failure in TERMINAL_SESSION_FAILURES
        ) {
            synchronized(this) {
                session = null
                sessionCredential = null
                grants?.clear()
            }
        }
        return result
    }

    fun list(lease: ActiveVaultLease): ActiveVaultReadResult<List<ActiveVaultEntry>> =
        authority?.list(lease) ?: ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)

    fun search(
        lease: ActiveVaultLease,
        term: String,
    ): ActiveVaultReadResult<List<ActiveVaultEntry>> =
        authority?.search(lease, term)
            ?: ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)

    fun detail(
        lease: ActiveVaultLease,
        entryUuid: String,
    ): ActiveVaultReadResult<ActiveVaultEntry> =
        authority?.detail(lease, entryUuid)
            ?: ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)

    fun panelList(
        lease: ActiveVaultLease,
        panel: ActiveVaultPanel,
        query: String,
    ): ActiveVaultReadResult<List<ActiveVaultPanelEntry>> =
        authority?.panelList(lease, panel, query)
            ?: ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)

    fun panelOtp(
        lease: ActiveVaultLease,
        panel: ActiveVaultPanel,
        panelId: String,
    ): ActiveVaultReadResult<ActiveVaultPanelOtp> =
        authority?.panelOtp(lease, panel, panelId)
            ?: ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)

    fun panelFields(
        lease: ActiveVaultLease,
        panel: ActiveVaultPanel,
        panelId: String,
        labels: List<String>,
    ): ActiveVaultReadResult<List<ActiveVaultPanelFieldValue>> =
        authority?.panelFields(lease, panel, panelId, labels)
            ?: ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)

    override fun leaseStatus(lease: ActiveVaultLease): ActiveVaultReadResult<Long> =
        authority?.leaseStatus(lease)
            ?: ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)

    override fun completeLease(lease: ActiveVaultLease): ActiveVaultRequestEndResult =
        authority?.completeRequest(lease)
            ?: ActiveVaultRequestEndResult.Failed(ActiveVaultFailure.Locked)

    override fun cancelLease(lease: ActiveVaultLease): ActiveVaultRequestEndResult =
        authority?.cancelRequest(lease)
            ?: ActiveVaultRequestEndResult.Failed(ActiveVaultFailure.Locked)

    override fun newRequestId(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    override fun lock() {
        authority?.lock()
        synchronized(this) {
            session = null
            sessionCredential = null
            grants?.clear()
        }
    }

    /**
     * Explicit user lock (lock button, vault switch, start-screen lock).
     *
     * Unlike [lock], which internal restore/replace flows use before reopening,
     * this also ends the shared app-wide session so the main UI cannot stay
     * unlocked after the vault it was opened for is gone.
     */
    fun lockForUser() {
        val hadSession = hasActiveSession() || authority?.hasSessionRecord() == true
        val databaseId = synchronized(this) { session?.databaseId } ?: lastActiveDatabaseId
        lock()
        if (hadSession) {
            // Publish before clearing the shared flag so MainActivity can hold
            // the navigation guard and show the blocking unlock surface.
            publishLocked(ActiveVaultFailure.Locked, databaseId)
            SessionManager.markLocked()
            Log.i(TAG, "User lock ended shared vault session")
        }
    }

    /**
     * Applies the authority's absolute and background deadlines right now.
     *
     * Called from the activity resume path and the main-thread timer so an idle
     * foreground session cannot outlive its deadline waiting for the next read.
     */
    fun enforceVaultDeadlineNow() {
        val auth = authority ?: return
        if (auth.enforceSessionDeadline()) {
            drainAuthorityRevocation(ActiveVaultFailure.Expired)
        }
        scheduleDeadlineLocked()
    }

    /**
     * Suppresses the app-lock side effect of an internal revoke + reopen cycle
     * (encrypted backup restore). Listeners park the revocation until
     * [endInternalTransition]; a successful reopen drops it.
     */
    fun beginInternalTransition() {
        internalTransitions.incrementAndGet()
    }

    fun endInternalTransition() {
        if (internalTransitions.decrementAndGet() > 0) return
        val pending = pendingRevocation.getAndSet(null) ?: return
        if (authority?.hasLiveSession() == true) return
        drainAuthorityRevocation(pending)
    }

    /**
     * Main-thread effect of an authority revocation. A live session means a
     * newer open already superseded this notification, so only the lock side is
     * acted on when the authority is genuinely dead.
     */
    private fun drainAuthorityRevocation(reason: ActiveVaultFailure) {
        if (internalTransitions.get() > 0) {
            pendingRevocation.set(reason)
            return
        }
        val auth = authority ?: return
        if (auth.hasLiveSession()) {
            scheduleDeadlineLocked()
            return
        }
        val databaseId = synchronized(this) {
            val id = session?.databaseId ?: lastActiveDatabaseId
            session = null
            sessionCredential = null
            grants?.clear()
            id
        }
        publishLocked(reason, databaseId)
        if (databaseId != null) {
            SessionManager.markLocked()
            Log.i(TAG, "Vault authorization ended ($reason)")
        }
    }

    private fun publishLocked(reason: ActiveVaultFailure, databaseId: Long?) {
        cancelDeadlineLocked()
        _vaultLockState.value = ActiveVaultLockState.Locked(
            reason = reason,
            databaseId = databaseId ?: lastActiveDatabaseId,
        )
    }

    private fun scheduleDeadlineLocked() {
        val handler = mainHandler ?: return
        synchronized(deadlineLock) {
            handler.removeCallbacks(deadlineRunnable)
            val deadline = authority?.nextSessionDeadlineMillis() ?: return
            val remaining = deadline - clock()
            if (remaining <= 0L) {
                handler.post(deadlineRunnable)
            } else {
                handler.postDelayed(deadlineRunnable, remaining)
            }
        }
    }

    private fun cancelDeadlineLocked() {
        synchronized(deadlineLock) {
            mainHandler?.removeCallbacks(deadlineRunnable)
        }
    }

    private fun runDeadlineCheck() {
        val auth = authority ?: return
        if (auth.enforceSessionDeadline()) {
            drainAuthorityRevocation(ActiveVaultFailure.Expired)
            return
        }
        // Handler delays follow uptime while deadlines use elapsedRealtime;
        // deep sleep or clock skew can fire early, so keep re-arming.
        scheduleDeadlineLocked()
    }

    /**
     * Registration for the MainActivity instance that most recently became
     * visible. A new task supersedes the previous instance, so its delayed
     * destroy must not revoke the session opened by the new task.
     */
    fun registerMainActivityInstance(): ActiveVaultMainTaskToken = mainTasks.register()

    fun onMainActivityDestroyed(token: ActiveVaultMainTaskToken?) {
        if (!mainTasks.consumeIfCurrent(token)) {
            Log.i(TAG, "Ignoring destroy of a superseded main task")
            return
        }
        onMainTaskRemoved()
    }

    /** Unconditional revocation for an authoritative main-task removal signal. */
    fun onMainTaskRemoved() {
        coordinator?.onMainTaskRemoved()
        synchronized(this) {
            session = null
            sessionCredential = null
            grants?.clear()
        }
        publishLocked(ActiveVaultFailure.Locked, lastActiveDatabaseId)
        SessionManager.markLocked()
    }

    override fun hasActiveSession(): Boolean = synchronized(this) {
        session != null && authority?.hasLiveSession() == true
    }

    /**
     * Immutable handle of the live session. Callers must still bind every read
     * or write to a lease; the handle is only used to detect a vault switch or
     * a restarted process between request creation and publication.
     */
    override fun currentSessionSnapshot(): ActiveVaultSession? = synchronized(this) {
        session?.takeIf { authority?.hasLiveSession() == true }
    }

    /** True when the live session was opened from a read-only source. */
    override fun activeSessionReadOnly(): Boolean = synchronized(this) {
        session?.readOnly == true && authority?.hasLiveSession() == true
    }

    /** The databaseId of the live session, or null if locked or inactive. */
    override fun activeSessionDatabaseId(): Long? = synchronized(this) {
        session?.takeIf { authority?.hasLiveSession() == true }?.databaseId
    }

    override fun kdbxAccess(): ActiveVaultKdbxAccess? = synchronized(this) { kdbx }

    /**
     * Credential material for the existing writer, valid only while the live
     * session is. Lock, switch, expiry and process restart all make it null.
     */
    internal fun sessionCredentialOverride(): ActiveVaultCredentialOverride? {
        if (!isVaultOwnerProcess || !lifecycleReady) return null
        // A committed write invalidates the authority's source revision before
        // the writer can read the artifact back, so liveness is not required
        // here. The handle must still exist: every lock/switch/restart path
        // clears it. The credential can only be used by an in-flight write that
        // already held a lease from the authority.
        if (synchronized(this) { session } == null) return null
        val credential = synchronized(this) { sessionCredential } ?: return null
        return when (credential) {
            is ActiveVaultCredential.Password ->
                ActiveVaultCredentialOverride(password = credential.password)
            is ActiveVaultCredential.KeyFileOnly ->
                ActiveVaultCredentialOverride(keyFileBytes = credential.keyFile.readKeyFileBytes())
            is ActiveVaultCredential.PasswordAndKeyFile ->
                ActiveVaultCredentialOverride(
                    password = credential.password,
                    keyFileBytes = credential.keyFile.readKeyFileBytes(),
                )
            ActiveVaultCredential.Cancelled -> null
        }
    }

    @VisibleForTesting
    fun resetForTesting() {
        mainTasks.clear()
        synchronized(deadlineLock) {
            mainHandler?.removeCallbacksAndMessages(null)
        }
        lock()
        pendingRevocation.set(null)
        internalTransitions.set(0)
        lastActiveDatabaseId = null
        _vaultLockState.value = ActiveVaultLockState.Idle
    }

    @VisibleForTesting
    fun isLifecycleRegisteredForTesting(): Boolean = wiring != null && lifecycleReady

    /**
     * Process-start purge: a dead process cannot have a live preview lease, so
     * every file in the transient directory is stale. Revoke the historical
     * URI grants first, then overwrite and delete the files. The legacy
     * `attachment_preview` directory from older builds is shredded as well.
     */
    private fun purgeTransientPreviewArtifacts(
        application: Application,
        store: TransientPreviewStore,
        gateway: FileProviderTransientPreviewUriGateway,
    ) {
        runCatching {
            val stale = store.listFiles()
            gateway.revokeAll(stale)
            store.purgeStaleOnStartup()
        }.onFailure { error ->
            Log.w(TAG, "Transient preview startup purge failed", error)
        }
        runCatching {
            val legacy = File(application.cacheDir, TransientPreviewStore.LEGACY_DIR_NAME)
            val legacyFiles = legacy.listFiles()?.filter { it.isFile } ?: emptyList()
            gateway.revokeLegacyDirectory(TransientPreviewStore.LEGACY_DIR_NAME, legacyFiles)
            TransientPreviewStore.purgeDirectory(legacy)
        }.onFailure { error ->
            Log.w(TAG, "Legacy attachment preview purge failed", error)
        }
    }

    private fun backgroundTimeoutMinutesAsMillis(): Long {
        val minutes = takagi.ru.monica.security.SessionManager.getAutoLockTimeout()
        return when {
            minutes < 0 -> -1L
            minutes == 0 -> 0L
            else -> minutes.toLong() * 60_000L
        }
    }

    private fun deviceIsUnlocked(application: Application): Boolean {
        val power = application.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return false
        val keyguard = application.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            ?: return false
        return power.isInteractive && !keyguard.isKeyguardLocked
    }

    private fun currentProcessName(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            runCatching {
                val bytes = File("/proc/self/cmdline").readBytes()
                String(bytes, Charsets.UTF_8).substringBefore('\u0000')
            }.getOrNull()
        }

    private val TERMINAL_SESSION_FAILURES = setOf(
        ActiveVaultFailure.Locked,
        ActiveVaultFailure.Expired,
        ActiveVaultFailure.SourceChanged,
        ActiveVaultFailure.CrossVaultRejected,
    )
}
