package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.modifiers.binaries
import app.keemobile.kotpass.errors.CryptoError
import app.keemobile.kotpass.errors.FormatError
import app.keemobile.kotpass.errors.KeyfileError
import app.keemobile.kotpass.models.BinaryData
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import okio.ByteString
import takagi.ru.monica.utils.KeePassCodecSupport

/**
 * Minimal formal seam for credential-constrained access to one active KDBX vault.
 *
 * The authority holds no reference to SessionManager, SecondarySessionManager,
 * DeveloperVerificationPolicy, encryptedPassword, internal key-file copies,
 * pending credential transitions or device-compatible keys. A session can only
 * be published from explicit credential material supplied to [open].
 *
 * Lifecycle signals (KDX-04-B) are explicit entry points: screen lock, main
 * task removal and process restart revoke the live authorization, while
 * application backgrounding only arms the configured background timeout.
 * Device unlock never restores a revoked or expired authorization.
 */
internal class ActiveVaultAccessAuthority(
    private val clock: () -> Long = System::currentTimeMillis,
    private val sessionTimeoutMillis: Long = 10 * 60 * 1000L,
    private val backgroundTimeoutMillis: Long = sessionTimeoutMillis,
    private val backgroundTimeoutProvider: (() -> Long)? = null,
) {
    private data class SessionRecord(
        val handle: ActiveVaultSession,
        val source: ActiveVaultSource,
        val entries: List<ActiveVaultEntry>,
        /** Decoded binary pool of the same live session; bytes never leave via metadata. */
        val binaryPool: Map<ByteString, BinaryData>,
    )

    private var lockGeneration: Long = 0L
    private var activeSession: SessionRecord? = null
    private var invalidatedFailure: ActiveVaultFailure? = null
    private var backgroundDeadlineMillis: Long? = null
    private val liveLeases = linkedMapOf<String, ActiveVaultLease>()
    private val terminalLeaseOutcomes = linkedMapOf<String, ActiveVaultFailure>()
    private val usedRequestIds = linkedSetOf<String>()
    private val liveAttachmentStreams =
        linkedMapOf<String, MutableSet<LeaseBoundAttachmentInputStream>>()
    private val authorizationListeners = mutableListOf<ActiveVaultAuthorizationListener>()

    fun open(
        request: ActiveVaultOpenRequest,
        beforePublish: () -> Unit = {},
    ): ActiveVaultOpenResult {
        val generationAtStart = synchronized(this) {
            revokeAllLocked()
            lockGeneration
        }

        val source = request.source
        if (source.databaseId <= 0L || source.sourceId.isBlank()) {
            return ActiveVaultOpenResult.Failed(ActiveVaultFailure.InvalidRequest)
        }
        if (request.credential is ActiveVaultCredential.Cancelled) {
            return ActiveVaultOpenResult.Failed(ActiveVaultFailure.Cancelled)
        }

        val revisionBefore = sourceRevision(source)
            ?: return ActiveVaultOpenResult.Failed(ActiveVaultFailure.SourceUnavailable)
        val database = when (val decoded = decodeWithCredential(source, request.credential)) {
            is DecodeOutcome.Decoded -> decoded.database
            is DecodeOutcome.Failed -> return ActiveVaultOpenResult.Failed(decoded.failure)
        }

        val entries = ActiveVaultEntryMapper.flatten(database, source.databaseId)
        val binaryPool = database.binaries
        // The decoded snapshot must still match the source on disk. This one
        // check bypasses the burst cache so a change during the KDF/decode is
        // never masked by an earlier, identical stat stamp.
        val revisionAfter = sourceRevision(source, forceRefresh = true)
            ?: return ActiveVaultOpenResult.Failed(ActiveVaultFailure.SourceUnavailable)
        if (revisionAfter != revisionBefore) {
            return ActiveVaultOpenResult.Failed(ActiveVaultFailure.SourceChanged)
        }

        val now = clock()
        val session = ActiveVaultSession(
            sessionId = UUID.randomUUID().toString(),
            databaseId = source.databaseId,
            sourceId = source.sourceId,
            sourceRevision = revisionAfter,
            readOnly = source.readOnly,
            lockGeneration = generationAtStart,
            openedAtMillis = now,
            expiresAtMillis = now + sessionTimeoutMillis.coerceAtLeast(1L),
        )

        beforePublish()

        return synchronized(this) {
            if (lockGeneration != generationAtStart) {
                ActiveVaultOpenResult.Failed(ActiveVaultFailure.Locked)
            } else {
                invalidatedFailure = null
                activeSession = SessionRecord(
                    handle = session,
                    source = source,
                    entries = entries,
                    binaryPool = binaryPool,
                )
                ActiveVaultOpenResult.Opened(session)
            }
        }
    }

    /**
     * Re-proves the credential of the live [session] for one scoped request.
     *
     * Used by autofill and other system entries that already hold a request
     * lease on the live session and only need to verify user presence. It
     * decodes the exact source revision again, but unlike [open] it never
     * revokes leases, replaces the session or publishes new content. A lock,
     * switch or source revision change during the decode fails closed.
     */
    fun verifyCredential(
        session: ActiveVaultSession,
        credential: ActiveVaultCredential,
    ): ActiveVaultVerificationResult {
        val source = synchronized(this) {
            validateSessionLocked(session)?.let {
                return ActiveVaultVerificationResult.Failed(it)
            }
            activeSession?.source
                ?: return ActiveVaultVerificationResult.Failed(ActiveVaultFailure.Locked)
        }
        when (val decoded = decodeWithCredential(source, credential)) {
            is DecodeOutcome.Failed ->
                return ActiveVaultVerificationResult.Failed(decoded.failure)
            is DecodeOutcome.Decoded -> Unit
        }
        return synchronized(this) {
            validateSessionLocked(session)?.let {
                return@synchronized ActiveVaultVerificationResult.Failed(it)
            }
            ActiveVaultVerificationResult.Verified(session)
        }
    }

    private sealed interface DecodeOutcome {
        data class Decoded(val database: KeePassDatabase) : DecodeOutcome
        data class Failed(val failure: ActiveVaultFailure) : DecodeOutcome
    }

    private fun decodeWithCredential(
        source: ActiveVaultSource,
        credential: ActiveVaultCredential,
    ): DecodeOutcome {
        if (credential is ActiveVaultCredential.Cancelled) {
            return DecodeOutcome.Failed(ActiveVaultFailure.Cancelled)
        }
        val sourceBytes = sourceBytes(source)
            ?: return DecodeOutcome.Failed(ActiveVaultFailure.SourceUnavailable)
        val keyFileBytes = try {
            when (credential) {
                is ActiveVaultCredential.Password -> null
                is ActiveVaultCredential.KeyFileOnly ->
                    credential.keyFile.readKeyFileBytes()
                        ?: return DecodeOutcome.Failed(
                            ActiveVaultFailure.CredentialSourceUnavailable
                        )
                is ActiveVaultCredential.PasswordAndKeyFile ->
                    credential.keyFile.readKeyFileBytes()
                        ?: return DecodeOutcome.Failed(
                            ActiveVaultFailure.CredentialSourceUnavailable
                        )
                ActiveVaultCredential.Cancelled ->
                    error("cancelled credentials were handled above")
            }
        } catch (_: Exception) {
            sourceBytes.fill(0)
            return DecodeOutcome.Failed(ActiveVaultFailure.CredentialSourceUnavailable)
        }

        val credentials = try {
            when (credential) {
                is ActiveVaultCredential.Password ->
                    Credentials.from(EncryptedValue.fromString(credential.password))
                is ActiveVaultCredential.KeyFileOnly ->
                    // kotpass may retain a 32-byte key file verbatim, so hand
                    // it a copy and wipe only this attempt's buffer below.
                    Credentials.from(requireNotNull(keyFileBytes).copyOf())
                is ActiveVaultCredential.PasswordAndKeyFile ->
                    Credentials.from(
                        EncryptedValue.fromString(credential.password),
                        requireNotNull(keyFileBytes).copyOf(),
                    )
                ActiveVaultCredential.Cancelled ->
                    error("cancelled credentials were handled above")
            }
        } catch (_: KeyfileError) {
            sourceBytes.fill(0)
            keyFileBytes?.fill(0)
            return DecodeOutcome.Failed(ActiveVaultFailure.InvalidCredential)
        } catch (_: IllegalArgumentException) {
            sourceBytes.fill(0)
            keyFileBytes?.fill(0)
            return DecodeOutcome.Failed(ActiveVaultFailure.InvalidCredential)
        }

        return try {
            DecodeOutcome.Decoded(
                KeePassDatabase.decode(
                    ByteArrayInputStream(sourceBytes),
                    credentials,
                    contentParser = KeePassCodecSupport.contentParser,
                    cipherProviders = KeePassCodecSupport.cipherProviders,
                ),
            )
        } catch (_: CryptoError.InvalidKey) {
            DecodeOutcome.Failed(ActiveVaultFailure.InvalidCredential)
        } catch (_: KeyfileError) {
            DecodeOutcome.Failed(ActiveVaultFailure.InvalidCredential)
        } catch (_: FormatError) {
            DecodeOutcome.Failed(ActiveVaultFailure.CorruptedSource)
        } catch (_: CryptoError) {
            DecodeOutcome.Failed(ActiveVaultFailure.CorruptedSource)
        } catch (_: IOException) {
            DecodeOutcome.Failed(ActiveVaultFailure.CorruptedSource)
        } catch (_: IllegalArgumentException) {
            DecodeOutcome.Failed(ActiveVaultFailure.CorruptedSource)
        } finally {
            sourceBytes.fill(0)
            keyFileBytes?.fill(0)
        }
    }

    fun requestMainLease(
        session: ActiveVaultSession,
        caller: ActiveVaultCaller,
        ttlMillis: Long = 60_000L,
    ): ActiveVaultLeaseResult = synchronized(this) {
        if (caller.callerId.isBlank() || caller.processName.isBlank()) {
            return@synchronized ActiveVaultLeaseResult.Failed(ActiveVaultFailure.InvalidRequest)
        }
        validateSessionLocked(session)?.let { failure ->
            return@synchronized ActiveVaultLeaseResult.Failed(failure)
        }
        val active = activeSession
            ?: return@synchronized ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked)

        ActiveVaultLeaseResult.Granted(
            issueLeaseLocked(
                active = active,
                kind = ActiveVaultLeaseKind.MAIN,
                requestId = null,
                purpose = ActiveVaultPurpose.HOME,
                caller = caller,
                ttlMillis = ttlMillis,
            )
        )
    }

    fun requestScopedLease(
        session: ActiveVaultSession,
        requestId: String,
        purpose: ActiveVaultPurpose,
        caller: ActiveVaultCaller,
        ttlMillis: Long = 60_000L,
        expectedRevision: String? = null,
        panel: ActiveVaultPanel? = null,
    ): ActiveVaultLeaseResult = synchronized(this) {
        if (requestId.isBlank() ||
            purpose == ActiveVaultPurpose.HOME ||
            caller.callerId.isBlank() ||
            caller.processName.isBlank()
        ) {
            return@synchronized ActiveVaultLeaseResult.Failed(ActiveVaultFailure.InvalidRequest)
        }
        validateSessionLocked(session)?.let { failure ->
            return@synchronized ActiveVaultLeaseResult.Failed(failure)
        }
        val active = activeSession
            ?: return@synchronized ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked)
        if (requestId in usedRequestIds) {
            return@synchronized ActiveVaultLeaseResult.Failed(ActiveVaultFailure.RequestIdReused)
        }
        if (expectedRevision != null && expectedRevision != active.handle.sourceRevision) {
            return@synchronized ActiveVaultLeaseResult.Failed(ActiveVaultFailure.SourceChanged)
        }

        usedRequestIds += requestId
        while (usedRequestIds.size > MAX_USED_REQUEST_IDS) {
            val eldest = usedRequestIds.firstOrNull() ?: break
            usedRequestIds.remove(eldest)
        }
        ActiveVaultLeaseResult.Granted(
            issueLeaseLocked(
                active = active,
                kind = ActiveVaultLeaseKind.SCOPED_REQUEST,
                requestId = requestId,
                purpose = purpose,
                caller = caller,
                ttlMillis = ttlMillis,
                panel = panel,
            )
        )
    }

    fun completeRequest(lease: ActiveVaultLease): ActiveVaultRequestEndResult =
        endScopedRequest(lease, ActiveVaultFailure.RequestCompleted)

    fun cancelRequest(lease: ActiveVaultLease): ActiveVaultRequestEndResult =
        endScopedRequest(lease, ActiveVaultFailure.RequestCancelled)

    fun list(
        lease: ActiveVaultLease,
        beforePublish: () -> Unit = {},
    ): ActiveVaultReadResult<List<ActiveVaultEntry>> =
        readWithLease(lease, beforePublish) { record ->
            if (lease.panel != null && lease.panel != ActiveVaultPanel.PASSWORDS) {
                return@readWithLease ActiveVaultReadResult.Failure(ActiveVaultFailure.WrongPanel)
            }
            ActiveVaultReadResult.Success(record.entries.sortedBy { it.title })
        }

    fun search(
        lease: ActiveVaultLease,
        term: String,
        beforePublish: () -> Unit = {},
    ): ActiveVaultReadResult<List<ActiveVaultEntry>> =
        readWithLease(lease, beforePublish) { record ->
            if (lease.panel != null && lease.panel != ActiveVaultPanel.PASSWORDS) {
                return@readWithLease ActiveVaultReadResult.Failure(ActiveVaultFailure.WrongPanel)
            }
            val needle = term.trim()
            val matches = if (needle.isEmpty()) {
                record.entries
            } else {
                record.entries.filter { entry ->
                    entry.searchText().contains(needle, ignoreCase = true)
                }
            }
            ActiveVaultReadResult.Success(matches.sortedBy { it.title })
        }

    fun detail(
        lease: ActiveVaultLease,
        entryUuid: String,
        beforePublish: () -> Unit = {},
    ): ActiveVaultReadResult<ActiveVaultEntry> =
        readWithLease(lease, beforePublish) { record ->
            if (lease.panel != null && lease.panel != ActiveVaultPanel.PASSWORDS) {
                return@readWithLease ActiveVaultReadResult.Failure(ActiveVaultFailure.WrongPanel)
            }
            val entry = record.entries.firstOrNull { it.uuid == entryUuid }
                ?: return@readWithLease ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
            ActiveVaultReadResult.Success(entry)
        }

    /**
     * Non-secret attachment metadata for one entry of the live session.
     *
     * The row never contains bytes. Content requires [attachmentContent] and a
     * lease whose purpose is [ActiveVaultPurpose.ATTACHMENT] (or HOME).
     */
    fun attachmentList(
        lease: ActiveVaultLease,
        entryUuid: String,
        beforePublish: () -> Unit = {},
    ): ActiveVaultReadResult<List<ActiveVaultAttachmentMetadata>> =
        readWithLease(lease, beforePublish) { record ->
            if (lease.panel != null) {
                return@readWithLease ActiveVaultReadResult.Failure(ActiveVaultFailure.WrongPanel)
            }
            val normalized = resolveActiveVaultEntryUuid(lease.databaseId, entryUuid)
                ?: return@readWithLease ActiveVaultReadResult.Failure(
                    ActiveVaultFailure.EntryNotFound
                )
            val entry = record.entries.firstOrNull {
                it.uuid.equals(normalized, ignoreCase = true)
            } ?: return@readWithLease ActiveVaultReadResult.Failure(
                ActiveVaultFailure.EntryNotFound
            )
            ActiveVaultReadResult.Success(entry.attachments)
        }

    /**
     * Opens one attachment for lease-bound streaming. The returned handle can
     * be retained, but every [ActiveVaultAttachmentContent.openStream] call and
     * every chunk read rechecks the live authorization.
     */
    fun attachmentContent(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        beforePublish: () -> Unit = {},
    ): ActiveVaultReadResult<ActiveVaultAttachmentContent> =
        readWithLease(lease, beforePublish) { record ->
            if (lease.panel != null) {
                return@readWithLease ActiveVaultReadResult.Failure(ActiveVaultFailure.WrongPanel)
            }
            if (lease.purpose != ActiveVaultPurpose.ATTACHMENT &&
                lease.purpose != ActiveVaultPurpose.HOME
            ) {
                return@readWithLease ActiveVaultReadResult.Failure(
                    ActiveVaultFailure.WrongPurpose
                )
            }
            val normalized = resolveActiveVaultEntryUuid(lease.databaseId, entryUuid)
                ?: return@readWithLease ActiveVaultReadResult.Failure(
                    ActiveVaultFailure.EntryNotFound
                )
            val entry = record.entries.firstOrNull {
                it.uuid.equals(normalized, ignoreCase = true)
            } ?: return@readWithLease ActiveVaultReadResult.Failure(
                ActiveVaultFailure.EntryNotFound
            )
            val metadata = entry.attachments.firstOrNull {
                it.attachmentId.equals(attachmentId, ignoreCase = true)
            } ?: return@readWithLease ActiveVaultReadResult.Failure(
                ActiveVaultFailure.EntryNotFound
            )
            val reference = ActiveVaultAttachmentIds.decode(metadata.attachmentId)
                ?: return@readWithLease ActiveVaultReadResult.Failure(
                    ActiveVaultFailure.CorruptedSource
                )
            val data = record.binaryPool.entries.firstOrNull { (hash, _) ->
                hash.hex().equals(reference.hashHex, ignoreCase = true)
            }?.value ?: return@readWithLease ActiveVaultReadResult.Failure(
                ActiveVaultFailure.CorruptedSource
            )
            ActiveVaultReadResult.Success(
                ActiveVaultAttachmentContent(metadata = metadata) {
                    openAttachmentStream(lease, data)
                }
            )
        }

    /**
     * Writable-lease preflight for KDX-12 attachment mutations. Returns null
     * only when the lease is live and the active session is writable.
     */
    fun verifyWritableAttachmentLease(lease: ActiveVaultLease): ActiveVaultFailure? =
        synchronized(this) {
            validateLeaseLocked(lease)?.let { return it }
            val active = activeSession ?: return ActiveVaultFailure.Locked
            if (active.handle.readOnly) ActiveVaultFailure.ReadOnly else null
        }

    /** Metadata-only list for one IME panel; the lease never spans panels. */
    fun panelList(
        lease: ActiveVaultLease,
        panel: ActiveVaultPanel,
        query: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
        beforePublish: () -> Unit = {},
    ): ActiveVaultReadResult<List<ActiveVaultPanelEntry>> =
        readWithLease(lease, beforePublish) { record ->
            if (lease.panel != panel || panel == ActiveVaultPanel.PASSWORDS) {
                return@readWithLease ActiveVaultReadResult.Failure(ActiveVaultFailure.WrongPanel)
            }
            ActiveVaultReadResult.Success(
                ActiveVaultPanelProjection.list(
                    entries = record.entries,
                    panel = panel,
                    query = query,
                    nowSeconds = nowSeconds,
                )
            )
        }

    /** Generates one current OTP code in the main process; the secret never crosses IPC. */
    fun panelOtp(
        lease: ActiveVaultLease,
        panel: ActiveVaultPanel,
        panelId: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
        beforePublish: () -> Unit = {},
    ): ActiveVaultReadResult<ActiveVaultPanelOtp> =
        readWithLease(lease, beforePublish) { record ->
            if (lease.panel != panel || panel != ActiveVaultPanel.AUTHENTICATORS) {
                return@readWithLease ActiveVaultReadResult.Failure(ActiveVaultFailure.WrongPanel)
            }
            val code = ActiveVaultPanelProjection.otp(
                entries = record.entries,
                panel = panel,
                panelId = panelId,
                nowSeconds = nowSeconds,
            ) ?: return@readWithLease ActiveVaultReadResult.Failure(
                ActiveVaultFailure.OtpUnavailable
            )
            ActiveVaultReadResult.Success(code)
        }

    /** Returns wallet values only for the labels explicitly requested by the user. */
    fun panelFields(
        lease: ActiveVaultLease,
        panel: ActiveVaultPanel,
        panelId: String,
        labels: List<String>,
        beforePublish: () -> Unit = {},
    ): ActiveVaultReadResult<List<ActiveVaultPanelFieldValue>> =
        readWithLease(lease, beforePublish) { record ->
            if (lease.panel != panel || panel != ActiveVaultPanel.DOCUMENTS) {
                return@readWithLease ActiveVaultReadResult.Failure(ActiveVaultFailure.WrongPanel)
            }
            val fields = ActiveVaultPanelProjection.fields(
                entries = record.entries,
                panel = panel,
                panelId = panelId,
                labels = labels,
            ) ?: return@readWithLease ActiveVaultReadResult.Failure(
                ActiveVaultFailure.EntryNotFound
            )
            ActiveVaultReadResult.Success(fields)
        }

    fun leaseStatus(
        lease: ActiveVaultLease,
    ): ActiveVaultReadResult<Long> = synchronized(this) {
        val failure = validateLeaseLocked(lease)
        if (failure != null) {
            ActiveVaultReadResult.Failure(failure)
        } else {
            ActiveVaultReadResult.Success(
                (lease.expiresAtMillis - clock()).coerceAtLeast(0L)
            )
        }
    }

    fun write(
        lease: ActiveVaultLease,
        mutation: ActiveVaultMutation,
    ): ActiveVaultWriteResult = synchronized(this) {
        validateLeaseLocked(lease)?.let { failure ->
            return@synchronized ActiveVaultWriteResult.Aborted(failure)
        }
        val active = activeSession
            ?: return@synchronized ActiveVaultWriteResult.Aborted(ActiveVaultFailure.Locked)
        if (active.handle.readOnly) {
            return@synchronized ActiveVaultWriteResult.Aborted(ActiveVaultFailure.ReadOnly)
        }

        // KDX-03 owns commit and recovery. This slice must not fake a commit.
        ActiveVaultWriteResult.Aborted(ActiveVaultFailure.WriteUnavailable)
    }

    /**
     * Rebases the exact live session after a KDX-06-B write port reported a
     * verified commit and re-read the source.
     *
     * This does not grant a new authorization and never accepts credentials. It
     * only accepts the currently issued lease for the currently active session,
     * verifies that the source on disk is exactly the committed revision, and
     * then replaces the in-memory entry snapshot. Every outstanding lease is
     * terminated as [ActiveVaultFailure.SourceChanged]; callers must request a
     * fresh lease. Lock generation, session expiry and read-only state are not
     * relaxed.
     */
    fun rebaseAfterCommittedWrite(
        lease: ActiveVaultLease,
        committedRevision: String,
        entries: List<ActiveVaultEntry>,
        attachments: ActiveVaultAttachmentSnapshot? = null,
    ): ActiveVaultOpenResult = synchronized(this) {
        val active = activeSession
            ?: return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.Locked)
        val issued = liveLeases[lease.leaseId]
            ?: return@synchronized ActiveVaultOpenResult.Failed(
                terminalLeaseOutcomes[lease.leaseId] ?: ActiveVaultFailure.UnknownLease
            )

        if (lease.sessionId != active.handle.sessionId ||
            issued.sessionId != active.handle.sessionId ||
            lease.lockGeneration != lockGeneration ||
            issued.lockGeneration != lockGeneration
        ) {
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.Locked)
        }
        if (lease.kind != issued.kind || lease.requestId != issued.requestId) {
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.UnknownLease)
        }
        if (lease.databaseId != active.handle.databaseId ||
            issued.databaseId != active.handle.databaseId ||
            lease.sourceId != active.handle.sourceId ||
            issued.sourceId != active.handle.sourceId
        ) {
            return@synchronized ActiveVaultOpenResult.Failed(
                ActiveVaultFailure.CrossVaultRejected
            )
        }
        if (lease.purpose != issued.purpose) {
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.WrongPurpose)
        }
        if (lease.panel != issued.panel) {
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.WrongPanel)
        }
        if (lease.caller != issued.caller) {
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.CallerRejected)
        }
        if (active.handle.readOnly) {
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.ReadOnly)
        }

        val now = clock()
        if (now >= lease.expiresAtMillis || now >= issued.expiresAtMillis) {
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.Expired)
        }
        if (now >= sessionDeadlineLocked(active.handle)) {
            expireSessionLocked()
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.Expired)
        }

        // The post-commit lease check records SourceChanged before this call.
        // Any other recorded invalidation must still fail closed.
        invalidatedFailure?.let { recorded ->
            if (recorded != ActiveVaultFailure.SourceChanged) {
                return@synchronized ActiveVaultOpenResult.Failed(recorded)
            }
        }

        if (committedRevision.isBlank() ||
            committedRevision == active.handle.sourceRevision
        ) {
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.CorruptedSource)
        }
        val currentRevision = sourceRevision(active.source, forceRefresh = true)
            ?: return@synchronized ActiveVaultOpenResult.Failed(
                ActiveVaultFailure.SourceUnavailable
            )
        if (currentRevision != committedRevision) {
            invalidatedFailure = ActiveVaultFailure.SourceChanged
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.SourceChanged)
        }
        if (attachments != null &&
            (attachments.databaseId != active.handle.databaseId ||
                attachments.sourceRevision != committedRevision)
        ) {
            return@synchronized ActiveVaultOpenResult.Failed(
                ActiveVaultFailure.CorruptedSource
            )
        }
        val resolvedEntries = attachments?.entries ?: entries
        if (resolvedEntries.any { entry -> entry.databaseId != active.handle.databaseId }) {
            return@synchronized ActiveVaultOpenResult.Failed(
                ActiveVaultFailure.CrossVaultRejected
            )
        }
        val seenUuids = HashSet<String>(resolvedEntries.size * 2)
        if (resolvedEntries.any { entry -> !seenUuids.add(entry.uuid.lowercase()) }) {
            // A committed source with duplicate native UUIDs is ambiguous and
            // must not be published as the new live snapshot.
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.CorruptedSource)
        }

        closeAttachmentStreamsLocked(ActiveVaultFailure.SourceChanged)
        liveLeases.keys.forEach { leaseId ->
            recordTerminalOutcome(leaseId, ActiveVaultFailure.SourceChanged)
        }
        liveLeases.clear()

        val rebased = active.handle.copy(sourceRevision = committedRevision)
        activeSession = SessionRecord(
            handle = rebased,
            source = active.source,
            entries = resolvedEntries.toList(),
            binaryPool = attachments?.binaryPool ?: active.binaryPool,
        )
        invalidatedFailure = null
        // A committed revision makes every previously materialized plaintext
        // preview stale; listeners shred them before the new snapshot is used.
        notifyAuthorizationListenersLocked(ActiveVaultFailure.SourceChanged)
        ActiveVaultOpenResult.Opened(rebased)
    }

    /**
     * Rebases the live session after this process committed a write outside a
     * scoped lease (for example the legacy passkey deletion bridge).
     *
     * The caller has already rewritten the source, so the revision is re-read
     * from disk and must have advanced. No new authorization is granted:
     * every outstanding lease is terminated as [ActiveVaultFailure.SourceChanged]
     * and callers must request a fresh one. When the source revision did not
     * change, the live snapshot is left untouched.
     */
    internal fun rebaseAfterProcessOwnedWrite(
        databaseId: Long,
        entries: List<ActiveVaultEntry>,
    ): ActiveVaultOpenResult = synchronized(this) {
        val active = activeSession
            ?: return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.Locked)
        if (active.handle.databaseId != databaseId) {
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.CrossVaultRejected)
        }
        if (active.handle.readOnly) {
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.ReadOnly)
        }
        invalidatedFailure?.let { recorded ->
            if (recorded != ActiveVaultFailure.SourceChanged) {
                return@synchronized ActiveVaultOpenResult.Failed(recorded)
            }
        }
        if (clock() >= sessionDeadlineLocked(active.handle)) {
            expireSessionLocked()
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.Expired)
        }
        if (entries.any { entry -> entry.databaseId != active.handle.databaseId }) {
            return@synchronized ActiveVaultOpenResult.Failed(
                ActiveVaultFailure.CrossVaultRejected
            )
        }
        val seenUuids = HashSet<String>(entries.size * 2)
        if (entries.any { entry -> !seenUuids.add(entry.uuid.lowercase()) }) {
            return@synchronized ActiveVaultOpenResult.Failed(ActiveVaultFailure.CorruptedSource)
        }
        val currentRevision = sourceRevision(active.source, forceRefresh = true)
            ?: return@synchronized ActiveVaultOpenResult.Failed(
                ActiveVaultFailure.SourceUnavailable
            )
        if (currentRevision == active.handle.sourceRevision) {
            return@synchronized ActiveVaultOpenResult.Opened(active.handle)
        }

        closeAttachmentStreamsLocked(ActiveVaultFailure.SourceChanged)
        liveLeases.keys.forEach { leaseId ->
            recordTerminalOutcome(leaseId, ActiveVaultFailure.SourceChanged)
        }
        liveLeases.clear()

        val rebased = active.handle.copy(sourceRevision = currentRevision)
        activeSession = SessionRecord(
            handle = rebased,
            source = active.source,
            entries = entries.toList(),
            binaryPool = active.binaryPool,
        )
        invalidatedFailure = null
        notifyAuthorizationListenersLocked(ActiveVaultFailure.SourceChanged)
        ActiveVaultOpenResult.Opened(rebased)
    }

    fun lock() {
        synchronized(this) {
            revokeAllLocked()
        }
    }

    /**
     * Registers a cleanup hook invoked after every revocation or session
     * invalidation. Listeners must be short and must not request new leases;
     * KDX-12-B uses it to revoke FileProvider grants and shred transient
     * previews.
     */
    internal fun addAuthorizationListener(listener: ActiveVaultAuthorizationListener) {
        synchronized(this) {
            if (listener !in authorizationListeners) {
                authorizationListeners += listener
            }
        }
    }

    internal fun removeAuthorizationListener(listener: ActiveVaultAuthorizationListener) {
        synchronized(this) {
            authorizationListeners.remove(listener)
        }
    }

    /**
     * Handle of the live session for preview authorization, or null when the
     * session is locked, expired or otherwise invalidated.
     */
    internal fun liveSessionForPreview(): ActiveVaultSession? = synchronized(this) {
        val active = activeSession ?: return@synchronized null
        if (invalidatedFailure != null) return@synchronized null
        if (clock() >= sessionDeadlineLocked(active.handle)) return@synchronized null
        active.handle
    }

    /** Armed background deadline, or null when no timeout is pending. */
    internal fun backgroundDeadlineAtMillis(): Long? = synchronized(this) {
        backgroundDeadlineMillis
    }

    /**
     * Cheap lease liveness probe used while streaming previews. Unlike
     * [validateLeaseLocked] it does not re-read the source revision, so it is
     * safe to call for every copied chunk.
     */
    internal fun isLeaseLiveWithoutSourceProbe(lease: ActiveVaultLease): Boolean =
        synchronized(this) {
            val active = activeSession ?: return@synchronized false
            val issued = liveLeases[lease.leaseId] ?: return@synchronized false
            if (invalidatedFailure != null) return@synchronized false
            if (lease.sessionId != active.handle.sessionId ||
                issued.sessionId != active.handle.sessionId
            ) {
                return@synchronized false
            }
            if (lease.lockGeneration != lockGeneration ||
                issued.lockGeneration != lockGeneration
            ) {
                return@synchronized false
            }
            if (lease.kind != issued.kind || lease.requestId != issued.requestId) {
                return@synchronized false
            }
            if (lease.databaseId != active.handle.databaseId ||
                issued.databaseId != active.handle.databaseId ||
                lease.sourceId != active.handle.sourceId ||
                issued.sourceId != active.handle.sourceId
            ) {
                return@synchronized false
            }
            if (lease.purpose != issued.purpose) return@synchronized false
            if (lease.sourceRevision != active.handle.sourceRevision ||
                issued.sourceRevision != active.handle.sourceRevision
            ) {
                return@synchronized false
            }
            val now = clock()
            now < lease.expiresAtMillis &&
                now < issued.expiresAtMillis &&
                now < sessionDeadlineLocked(active.handle)
        }

    /** Cheap liveness check for issuing a user-presence grant; it does not read the source. */
    fun hasLiveSession(): Boolean = synchronized(this) {
        val active = activeSession ?: return@synchronized false
        invalidatedFailure == null && clock() < sessionDeadlineLocked(active.handle)
    }

    /**
     * Whether a vault session record exists at all, including one that is past
     * its deadline but has not been revoked yet. Screen-lock listeners use this
     * so an expired-but-unrevoked vault still ends the shared app-wide session.
     */
    fun hasSessionRecord(): Boolean = synchronized(this) {
        activeSession != null
    }

    /**
     * Expires a session whose absolute or background deadline has passed.
     *
     * Passive deadline checks only run when a lease is validated; a foreground
     * session that is not being read would otherwise keep the app unlocked
     * until the next request. Returns true when this call performed the expiry
     * (and therefore notified [addAuthorizationListener] listeners exactly
     * once for it).
     */
    internal fun enforceSessionDeadline(now: Long = clock()): Boolean = synchronized(this) {
        val active = activeSession ?: return@synchronized false
        if (invalidatedFailure != null) return@synchronized false
        if (now < sessionDeadlineLocked(active.handle)) return@synchronized false
        expireSessionLocked()
        true
    }

    /** Earliest instant at which the live session stops being valid, if any. */
    internal fun nextSessionDeadlineMillis(): Long? = synchronized(this) {
        val active = activeSession ?: return@synchronized null
        if (invalidatedFailure != null) return@synchronized null
        sessionDeadlineLocked(active.handle)
    }

    /** Current revocation generation; a change means a lock/open cycle happened. */
    internal fun currentLockGeneration(): Long = synchronized(this) {
        lockGeneration
    }

    fun onMainTaskRemoved() {
        lock()
    }

    fun onProcessRestart() {
        lock()
    }

    /** Screen lock revokes the authorization itself, not only page state. */
    fun onScreenLocked() {
        lock()
    }

    /** Device unlock must never resurrect a revoked or expired authorization. */
    fun onScreenUnlocked() {
        // Intentionally empty.
    }

    /**
     * Arms the background deadline for the live session. Activities stopped by
     * a configuration change are filtered by the lifecycle wiring, not here.
     */
    fun onApplicationBackgrounded(
        atMillis: Long = clock(),
        fromVaultUnlockActivity: Boolean = false,
    ) {
        val timeoutMillis = backgroundTimeoutProvider?.invoke() ?: backgroundTimeoutMillis
        synchronized(this) {
            if (activeSession == null || backgroundDeadlineMillis != null) {
                return
            }
            if (timeoutMillis < 0L) {
                return
            }
            if (timeoutMillis == 0L) {
                // An IME unlock Activity is main-process UI over another app, so
                // finishing it must not revoke the lease the IME just received.
                // The hold applies only to that handoff: any other Activity going
                // background (for example MainActivity) still revokes at zero.
                val imeHold = if (fromVaultUnlockActivity) {
                    imeLeaseHoldDeadlineLocked(atMillis)
                } else {
                    null
                }
                if (imeHold != null) {
                    backgroundDeadlineMillis = minOf(
                        imeHold,
                        activeSession?.handle?.expiresAtMillis ?: imeHold,
                    )
                    return
                }
                revokeAllLocked()
                return
            }
            backgroundDeadlineMillis = atMillis + timeoutMillis.coerceAtLeast(1L)
        }
    }

    /**
     * Returning within the background window keeps the session valid; returning
     * after it expires the session and clears the deadline without restoring it.
     */
    fun onApplicationForegrounded(atMillis: Long = clock()) {
        synchronized(this) {
            val deadline = backgroundDeadlineMillis ?: return
            if (activeSession == null) {
                backgroundDeadlineMillis = null
                return
            }
            if (atMillis >= deadline) {
                expireSessionLocked()
            } else {
                backgroundDeadlineMillis = null
            }
        }
    }

    private fun endScopedRequest(
        lease: ActiveVaultLease,
        outcome: ActiveVaultFailure,
    ): ActiveVaultRequestEndResult = synchronized(this) {
        if (lease.kind != ActiveVaultLeaseKind.SCOPED_REQUEST || lease.requestId == null) {
            return@synchronized ActiveVaultRequestEndResult.Failed(
                ActiveVaultFailure.InvalidRequest
            )
        }
        validateLeaseLocked(lease)?.let { failure ->
            return@synchronized ActiveVaultRequestEndResult.Failed(failure)
        }

        liveLeases.remove(lease.leaseId)
        recordTerminalOutcome(lease.leaseId, outcome)
        ActiveVaultRequestEndResult.Ended
    }

    private fun <T> readWithLease(
        lease: ActiveVaultLease,
        beforePublish: () -> Unit,
        build: (SessionRecord) -> ActiveVaultReadResult<T>,
    ): ActiveVaultReadResult<T> {
        val first: ActiveVaultReadResult<T> = synchronized(this) {
            val failure = validateLeaseLocked(lease)
            if (failure != null) {
                ActiveVaultReadResult.Failure(failure)
            } else {
                build(activeSession ?: error("validated lease without a live session"))
            }
        }

        if (first is ActiveVaultReadResult.Failure) {
            return first
        }

        beforePublish()

        return synchronized(this) {
            val failure = validateLeaseLocked(lease)
            if (failure != null) {
                ActiveVaultReadResult.Failure(failure)
            } else {
                first
            }
        }
    }

    private fun validateSessionLocked(session: ActiveVaultSession): ActiveVaultFailure? {
        val active = activeSession ?: return ActiveVaultFailure.Locked
        if (session.sessionId != active.handle.sessionId ||
            session.lockGeneration != lockGeneration ||
            session.lockGeneration != active.handle.lockGeneration
        ) {
            return ActiveVaultFailure.Locked
        }
        if (session.databaseId != active.handle.databaseId ||
            session.sourceId != active.handle.sourceId
        ) {
            return ActiveVaultFailure.CrossVaultRejected
        }
        if (session.sourceRevision != active.handle.sourceRevision) {
            return ActiveVaultFailure.SourceChanged
        }
        invalidatedFailure?.let { return it }

        val now = clock()
        if (now >= minOf(session.expiresAtMillis, sessionDeadlineLocked(active.handle))) {
            expireSessionLocked()
            return ActiveVaultFailure.Expired
        }
        // A committed write replaces the source before the writer rebases the
        // session. The mutation gate keeps concurrent reads from mistaking that
        // window for an external source change and locking the vault.
        if (!ActiveVaultReadMutationGate.isActive()) {
            val currentRevision = sourceRevision(active.source)
                ?: return ActiveVaultFailure.SourceUnavailable
            if (currentRevision != active.handle.sourceRevision) {
                invalidatedFailure = ActiveVaultFailure.SourceChanged
                notifyAuthorizationListenersLocked(ActiveVaultFailure.SourceChanged)
                return ActiveVaultFailure.SourceChanged
            }
        }
        return null
    }

    private fun validateLeaseLocked(lease: ActiveVaultLease): ActiveVaultFailure? {
        val active = activeSession ?: return ActiveVaultFailure.Locked
        val issued = liveLeases[lease.leaseId]
            ?: return terminalLeaseOutcomes[lease.leaseId] ?: ActiveVaultFailure.UnknownLease

        if (lease.sessionId != active.handle.sessionId ||
            issued.sessionId != active.handle.sessionId ||
            lease.lockGeneration != lockGeneration ||
            issued.lockGeneration != lockGeneration
        ) {
            return ActiveVaultFailure.Locked
        }
        if (lease.kind != issued.kind || lease.requestId != issued.requestId) {
            return ActiveVaultFailure.UnknownLease
        }
        if (lease.databaseId != active.handle.databaseId ||
            issued.databaseId != active.handle.databaseId
        ) {
            return ActiveVaultFailure.CrossVaultRejected
        }
        if (lease.sourceId != active.handle.sourceId ||
            issued.sourceId != active.handle.sourceId
        ) {
            return ActiveVaultFailure.CrossVaultRejected
        }
        if (lease.purpose != issued.purpose) {
            return ActiveVaultFailure.WrongPurpose
        }
        if (lease.panel != issued.panel) {
            return ActiveVaultFailure.WrongPanel
        }
        if (lease.caller != issued.caller) {
            return ActiveVaultFailure.CallerRejected
        }
        invalidatedFailure?.let { return it }
        if (lease.sourceRevision != active.handle.sourceRevision ||
            issued.sourceRevision != active.handle.sourceRevision
        ) {
            return ActiveVaultFailure.SourceChanged
        }

        val now = clock()
        if (now >= lease.expiresAtMillis || now >= issued.expiresAtMillis) {
            return ActiveVaultFailure.Expired
        }
        if (now >= sessionDeadlineLocked(active.handle)) {
            expireSessionLocked()
            return ActiveVaultFailure.Expired
        }

        if (!ActiveVaultReadMutationGate.isActive()) {
            val currentRevision = sourceRevision(active.source)
                ?: return ActiveVaultFailure.SourceUnavailable
            if (currentRevision != active.handle.sourceRevision) {
                invalidatedFailure = ActiveVaultFailure.SourceChanged
                notifyAuthorizationListenersLocked(ActiveVaultFailure.SourceChanged)
                return ActiveVaultFailure.SourceChanged
            }
        }
        return null
    }

    private fun issueLeaseLocked(
        active: SessionRecord,
        kind: ActiveVaultLeaseKind,
        requestId: String?,
        purpose: ActiveVaultPurpose,
        caller: ActiveVaultCaller,
        ttlMillis: Long,
        panel: ActiveVaultPanel? = null,
    ): ActiveVaultLease {
        val now = clock()
        val lease = ActiveVaultLease(
            leaseId = UUID.randomUUID().toString(),
            kind = kind,
            requestId = requestId,
            sessionId = active.handle.sessionId,
            databaseId = active.handle.databaseId,
            sourceId = active.handle.sourceId,
            sourceRevision = active.handle.sourceRevision,
            purpose = purpose,
            caller = caller,
            lockGeneration = lockGeneration,
            expiresAtMillis = minOf(
                now + ttlMillis.coerceAtLeast(1L),
                active.handle.expiresAtMillis,
            ),
            panel = panel,
        )
        liveLeases[lease.leaseId] = lease
        return lease
    }

    private fun revokeAllLocked() {
        lockGeneration += 1L
        activeSession = null
        invalidatedFailure = null
        backgroundDeadlineMillis = null
        closeAttachmentStreamsLocked(ActiveVaultFailure.Locked)
        liveLeases.keys.forEach { leaseId ->
            recordTerminalOutcome(leaseId, ActiveVaultFailure.Locked)
        }
        liveLeases.clear()
        // Request ids stay consumed for the authority lifetime so an id issued
        // for one vault can never authorize a request against a later vault.
        notifyAuthorizationListenersLocked(ActiveVaultFailure.Locked)
    }

    private fun expireSessionLocked() {
        if (activeSession == null) return
        invalidatedFailure = ActiveVaultFailure.Expired
        backgroundDeadlineMillis = null
        closeAttachmentStreamsLocked(ActiveVaultFailure.Expired)
        liveLeases.keys.forEach { leaseId ->
            recordTerminalOutcome(leaseId, ActiveVaultFailure.Expired)
        }
        liveLeases.clear()
        notifyAuthorizationListenersLocked(ActiveVaultFailure.Expired)
    }

    private fun notifyAuthorizationListenersLocked(reason: ActiveVaultFailure) {
        authorizationListeners.toList().forEach { listener ->
            runCatching { listener.onAuthorizationInvalidated(reason) }
        }
    }

    private fun sessionDeadlineLocked(handle: ActiveVaultSession): Long =
        minOf(handle.expiresAtMillis, backgroundDeadlineMillis ?: Long.MAX_VALUE)

    /** Latest still-live IME scoped lease expiry, or null when none is active. */
    private fun imeLeaseHoldDeadlineLocked(now: Long): Long? =
        liveLeases.values
            .asSequence()
            .filter { it.purpose == ActiveVaultPurpose.IME && now < it.expiresAtMillis }
            .maxOfOrNull { it.expiresAtMillis }

    private fun recordTerminalOutcome(leaseId: String, failure: ActiveVaultFailure) {
        if (leaseId !in terminalLeaseOutcomes) {
            terminalLeaseOutcomes[leaseId] = failure
            while (terminalLeaseOutcomes.size > MAX_TERMINAL_LEASE_OUTCOMES) {
                val eldest = terminalLeaseOutcomes.keys.firstOrNull() ?: break
                terminalLeaseOutcomes.remove(eldest)
            }
        }
    }

    private fun openAttachmentStream(
        lease: ActiveVaultLease,
        data: BinaryData,
    ): InputStream {
        val delegate = try {
            data.inputStream()
        } catch (_: Exception) {
            throw ActiveVaultAttachmentRevokedException(ActiveVaultFailure.CorruptedSource)
        }
        val stream = LeaseBoundAttachmentInputStream(lease, delegate)
        synchronized(this) {
            val failure = validateLeaseLocked(lease)
            if (failure != null) {
                stream.closeFromAuthority(failure)
                throw ActiveVaultAttachmentRevokedException(failure)
            }
            liveAttachmentStreams.getOrPut(lease.leaseId) { linkedSetOf() }.add(stream)
        }
        return stream
    }

    private fun closeAttachmentStreamsLocked(reason: ActiveVaultFailure) {
        if (liveAttachmentStreams.isEmpty()) return
        val streams = liveAttachmentStreams.values.flatMap { it.toList() }
        liveAttachmentStreams.clear()
        streams.forEach { stream -> runCatching { stream.closeFromAuthority(reason) } }
    }

    private fun unregisterAttachmentStreamLocked(
        leaseId: String,
        stream: LeaseBoundAttachmentInputStream,
    ) {
        val streams = liveAttachmentStreams[leaseId] ?: return
        streams.remove(stream)
        if (streams.isEmpty()) liveAttachmentStreams.remove(leaseId)
    }

    /** Cheap in-memory invalidation check used before every read chunk. */
    private fun attachmentStreamFailureLocked(lease: ActiveVaultLease): ActiveVaultFailure? {
        val active = activeSession ?: return ActiveVaultFailure.Locked
        if (lease.lockGeneration != lockGeneration ||
            lease.sessionId != active.handle.sessionId
        ) {
            return ActiveVaultFailure.Locked
        }
        val issued = liveLeases[lease.leaseId]
            ?: return terminalLeaseOutcomes[lease.leaseId] ?: ActiveVaultFailure.UnknownLease
        if (issued.sessionId != active.handle.sessionId ||
            issued.lockGeneration != lockGeneration
        ) {
            return ActiveVaultFailure.Locked
        }
        if (issued.sourceRevision != active.handle.sourceRevision ||
            lease.sourceRevision != active.handle.sourceRevision
        ) {
            return ActiveVaultFailure.SourceChanged
        }
        invalidatedFailure?.let { return it }
        val now = clock()
        if (now >= lease.expiresAtMillis ||
            now >= issued.expiresAtMillis ||
            now >= sessionDeadlineLocked(active.handle)
        ) {
            return ActiveVaultFailure.Expired
        }
        return null
    }

    /**
     * A stream whose authorization is rechecked on every chunk. Lock, switch,
     * expiry and rebase close every registered stream; source revision changes
     * are additionally re-probed every [REVISION_CHECK_BYTES].
     */
    private inner class LeaseBoundAttachmentInputStream(
        private val lease: ActiveVaultLease,
        private val delegate: InputStream,
    ) : InputStream() {
        private var closed = false
        private var failure: ActiveVaultFailure? = null
        private var bytesSinceRevisionCheck = 0L

        override fun read(): Int {
            checkReadable()
            val value = try {
                delegate.read()
            } catch (error: IOException) {
                closeInternal()
                throw error
            }
            if (value < 0) {
                closeInternal()
            } else {
                afterRead(1)
            }
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            checkReadable()
            val count = try {
                delegate.read(buffer, offset, length)
            } catch (error: IOException) {
                closeInternal()
                throw error
            }
            if (count < 0) {
                closeInternal()
            } else if (count > 0) {
                afterRead(count)
            }
            return count
        }

        override fun available(): Int = if (closed) 0 else runCatching { delegate.available() }.getOrDefault(0)

        override fun close() {
            closeInternal()
        }

        fun closeFromAuthority(reason: ActiveVaultFailure) {
            closeInternal(reason)
        }

        private fun checkReadable() {
            val recorded = failure
            if (recorded != null) throw ActiveVaultAttachmentRevokedException(recorded)
            if (closed) throw IOException("Active vault attachment stream is closed")
            val invalid = synchronized(this@ActiveVaultAccessAuthority) {
                attachmentStreamFailureLocked(lease)
            }
            if (invalid != null) {
                closeInternal(invalid)
                throw ActiveVaultAttachmentRevokedException(invalid)
            }
        }

        private fun afterRead(count: Int) {
            bytesSinceRevisionCheck += count
            if (bytesSinceRevisionCheck < REVISION_CHECK_BYTES) return
            bytesSinceRevisionCheck = 0L
            val invalid = synchronized(this@ActiveVaultAccessAuthority) {
                validateLeaseLocked(lease)
            }
            if (invalid != null) {
                closeInternal(invalid)
                throw ActiveVaultAttachmentRevokedException(invalid)
            }
        }

        private fun closeInternal(reason: ActiveVaultFailure? = null) {
            synchronized(this@ActiveVaultAccessAuthority) {
                if (closed) return
                closed = true
                if (reason != null && failure == null) failure = reason
                unregisterAttachmentStreamLocked(lease.leaseId, this)
            }
            runCatching { delegate.close() }
        }
    }

    private fun sourceRevision(
        source: ActiveVaultSource,
        forceRefresh: Boolean = false,
    ): String? =
        try {
            source.currentRevision(forceRefresh = forceRefresh)
        } catch (_: Exception) {
            null
        }

    private fun sourceBytes(source: ActiveVaultSource): ByteArray? =
        try {
            source.readBytes()
        } catch (_: Exception) {
            null
        }

    private fun ActiveVaultEntry.searchText(): String = buildString {
        append(title)
        append('\n')
        append(userName)
        append('\n')
        append(url)
        append('\n')
        append(notes)
        append('\n')
        append(groupPath)
        customFields.toSortedMap().forEach { (key, value) ->
            append('\n')
            append(key)
            append('=')
            append(value)
        }
    }

    private companion object {
        const val MAX_TERMINAL_LEASE_OUTCOMES = 256
        const val MAX_USED_REQUEST_IDS = 4096
        const val REVISION_CHECK_BYTES = 64L * 1024L
    }
}

/**
 * Cleanup hook for every path that invalidates a live authorization or makes
 * its content revision stale. Implementations must not request a new lease.
 */
internal fun interface ActiveVaultAuthorizationListener {
    fun onAuthorizationInvalidated(reason: ActiveVaultFailure)
}
