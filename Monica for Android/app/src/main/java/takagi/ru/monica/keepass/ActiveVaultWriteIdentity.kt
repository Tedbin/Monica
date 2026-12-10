package takagi.ru.monica.keepass

import kotlinx.coroutines.CancellationException
import takagi.ru.monica.utils.KeePassCustomFieldData

/**
 * KDX-05-B write identity, parent/child relation mapping and legacy-state
 * isolation for the single active KDBX.
 *
 * The new write path never allocates a Room row id for business content and
 * never accepts a caller-supplied identity. A created entry is addressable only
 * after the injected KDBX create port reports a clean commit and the native
 * UUID returned by that commit passes the checks below. This file has no Room,
 * DAO, Context, preference, file-writer or ContentResolver dependency.
 */

/** Child content that is embedded in a parent KDBX entry. */
internal enum class ActiveVaultChildKind(val namespace: String) {
    EMBEDDED_NOTE("embedded-note"),
    EMBEDDED_WALLET("embedded-wallet");

    companion object {
        fun fromNamespace(namespace: String): ActiveVaultChildKind? =
            entries.firstOrNull { it.namespace == namespace }
    }
}

/**
 * One addressable relation inside the active vault.
 *
 * A root relation is a KDBX entry with its own native UUID. A child relation is
 * embedded content addressed by the parent's native UUID plus a deterministic,
 * non-secret subKey. There is no persisted relation table: every identity is
 * recomputed from the KDBX.
 */
internal sealed interface ActiveVaultRelation {
    val id: ActiveVaultContentId

    data class Root(override val id: ActiveVaultContentId) : ActiveVaultRelation

    data class Child(
        override val id: ActiveVaultContentId,
        val parent: ActiveVaultContentId,
        val childKind: ActiveVaultChildKind,
        val localKey: String,
    ) : ActiveVaultRelation
}

/**
 * Canonical mapping between KDBX content and the UI identity key.
 *
 * Rules:
 * - root identity = `kdbx:<databaseId>:<entry native UUID>`
 * - child identity = root identity + `#hex("<child namespace>:<local key>")`
 * - a child never has its own KDBX entry UUID and never falls back to the parent
 * - local keys are stable, non-secret tokens (wallet kind, embedded slot name)
 * - unknown namespaces, missing separators, nested children and malformed local
 *   keys are rejected instead of being guessed
 */
internal object ActiveVaultRelationMapping {
    private val localKeyPattern = Regex("[a-z0-9][a-z0-9._-]{0,63}")

    private val embeddedFieldRelations = mapOf(
        "monica.content.wallet.note" to (ActiveVaultChildKind.EMBEDDED_NOTE to "note"),
        "monica.content.wallet.bank_card" to (ActiveVaultChildKind.EMBEDDED_WALLET to "bank_card"),
        "monica.content.wallet.document" to (ActiveVaultChildKind.EMBEDDED_WALLET to "document"),
        "monica.content.wallet.address" to (ActiveVaultChildKind.EMBEDDED_WALLET to "address"),
    )

    fun root(databaseId: Long, nativeUuid: String): ActiveVaultRelation.Root? =
        ActiveVaultContentId.of(databaseId, nativeUuid)?.let { ActiveVaultRelation.Root(it) }

    fun child(
        databaseId: Long,
        parentUuid: String,
        childKind: ActiveVaultChildKind,
        localKey: String,
    ): ActiveVaultRelation.Child? {
        val parent = ActiveVaultContentId.of(databaseId, parentUuid) ?: return null
        if (!localKeyPattern.matches(localKey)) return null
        val subKey = "${childKind.namespace}:$localKey"
        val id = ActiveVaultContentId.of(databaseId, parent.nativeUuid, subKey) ?: return null
        return ActiveVaultRelation.Child(
            id = id,
            parent = parent,
            childKind = childKind,
            localKey = localKey,
        )
    }

    fun parse(uiKey: String): ActiveVaultRelation? {
        val id = ActiveVaultContentId.parse(uiKey) ?: return null
        val subKey = id.subKey ?: return ActiveVaultRelation.Root(id)
        val separator = subKey.indexOf(':')
        if (separator <= 0 || separator == subKey.lastIndex) return null
        val childKind = ActiveVaultChildKind.fromNamespace(subKey.substring(0, separator))
            ?: return null
        return child(
            databaseId = id.databaseId,
            parentUuid = id.nativeUuid,
            childKind = childKind,
            localKey = subKey.substring(separator + 1),
        )
    }

    /**
     * Child relations already present in one parent entry.
     *
     * Only the embedded slots supported by the current format are reported.
     * Other child material (attachments, TOTP sidecars, Passkey material) keeps
     * its own KDX-08/KDX-12 ownership and is not guessed here.
     */
    fun existingChildren(entry: ActiveVaultEntry): List<ActiveVaultRelation.Child> =
        embeddedFieldRelations.mapNotNull { (fieldName, relation) ->
            if (entry.customFields[fieldName].isNullOrBlank()) {
                null
            } else {
                child(
                    databaseId = entry.databaseId,
                    parentUuid = entry.uuid,
                    childKind = relation.first,
                    localKey = relation.second,
                )
            }
        }

    fun existingChildSubKeys(entry: ActiveVaultEntry): Set<String> =
        existingChildren(entry).mapNotNullTo(linkedSetOf()) { it.id.subKey }
}

internal data class ActiveVaultResolvedRelation(
    val relation: ActiveVaultRelation,
    val entry: ActiveVaultEntry,
    val childSubKey: String? = null,
)

/**
 * Resolves a UI identity key against the live active-vault index.
 *
 * A child key must name an existing parent entry whose KDBX fields actually
 * contain that embedded slot. A missing child never resolves to the parent and
 * a legacy `room:`/`local:`/numeric id never resolves at all.
 */
internal class ActiveVaultRelationResolver(
    private val authority: ActiveVaultAccessAuthority,
) {
    fun resolve(
        lease: ActiveVaultLease,
        uiKey: String,
    ): ActiveVaultReadResult<ActiveVaultResolvedRelation> {
        val relation = ActiveVaultRelationMapping.parse(uiKey)
            ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
        if (relation.id.databaseId != lease.databaseId) {
            return ActiveVaultReadResult.Failure(ActiveVaultFailure.CrossVaultRejected)
        }
        val entries = when (val listed = authority.list(lease)) {
            is ActiveVaultReadResult.Failure -> return listed
            is ActiveVaultReadResult.Success -> listed.value
        }
        // Reuse the KDX-05-A builder so duplicate or malformed native UUIDs fail
        // closed instead of offering an ambiguous target.
        when (val indexed = ActiveVaultContentIndexBuilder.build(lease, entries)) {
            is ActiveVaultReadResult.Failure -> return indexed
            is ActiveVaultReadResult.Success -> Unit
        }
        return when (relation) {
            is ActiveVaultRelation.Root -> {
                val entry = entries.firstOrNull { candidate ->
                    candidate.databaseId == lease.databaseId &&
                        candidate.uuid.equals(relation.id.nativeUuid, ignoreCase = true)
                } ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
                ActiveVaultReadResult.Success(ActiveVaultResolvedRelation(relation, entry))
            }

            is ActiveVaultRelation.Child -> {
                val parent = entries.firstOrNull { candidate ->
                    candidate.databaseId == lease.databaseId &&
                        candidate.uuid.equals(relation.parent.nativeUuid, ignoreCase = true)
                } ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
                val subKey = relation.id.subKey
                    ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
                if (subKey !in ActiveVaultRelationMapping.existingChildSubKeys(parent)) {
                    return ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
                }
                ActiveVaultReadResult.Success(
                    ActiveVaultResolvedRelation(relation, parent, subKey)
                )
            }
        }
    }
}

internal enum class ActiveVaultLegacyStateKind {
    LEGACY_ROOM_BUSINESS_ROWS,
    LEGACY_ROOM_CIPHER_ROWS,
    LEGACY_LOCAL_ENTRIES,
    LEGACY_REGISTRATION_CREDENTIAL,
    PENDING_CREDENTIAL_TRANSITION,
    INCOMPLETE_WRITE_RECOVERY,
}

internal enum class ActiveVaultLegacyHandling {
    /** Identified and deliberately unused by the new path. */
    IGNORED,

    /** A migration preview entry point may show types and counts; never editable. */
    PREVIEW_ONLY,

    /** New KDBX writes must wait until the pending transition/recovery is resolved. */
    BLOCKING,
}

internal data class ActiveVaultLegacyFinding(
    val kind: ActiveVaultLegacyStateKind,
    val handling: ActiveVaultLegacyHandling,
    val count: Int = 0,
)

/**
 * Metadata-only view of legacy state for the active database.
 *
 * It contains no row content, cipher text, credential material or recovery
 * payload. The implementation is read-only; this slice has no deletion, clear,
 * migration or key-overwrite capability by construction.
 */
internal data class ActiveVaultLegacyStateSnapshot(
    val databaseId: Long,
    val legacyRoomBusinessRows: Int = 0,
    val legacyRoomCipherRows: Int = 0,
    val legacyLocalEntries: Int = 0,
    val legacyRegistrationCredential: Boolean = false,
    val pendingCredentialTransition: Boolean = false,
    val incompleteWriteRecovery: Boolean = false,
)

/**
 * Read-only legacy-state source.
 *
 * A future production adapter may read Room metadata and preference flags, but
 * it must not decrypt old credentials or replay recovery here. Until that
 * adapter is reviewed and wired, the KDX-05-B slice takes this snapshot through
 * an injected boundary.
 */
internal interface ActiveVaultLegacyStateSource {
    suspend fun snapshot(databaseId: Long): ActiveVaultLegacyStateSnapshot
}

internal data class ActiveVaultLegacyStateReport(
    val databaseId: Long,
    val findings: List<ActiveVaultLegacyFinding>,
) {
    val blockedReasons: List<ActiveVaultLegacyStateKind>
        get() = findings
            .filter { it.handling == ActiveVaultLegacyHandling.BLOCKING }
            .map { it.kind }

    val writeBlocked: Boolean get() = blockedReasons.isNotEmpty()

    val previewAvailable: Boolean
        get() = findings.any { it.handling == ActiveVaultLegacyHandling.PREVIEW_ONLY }
}

internal object ActiveVaultLegacyStateInspector {
    fun inspect(snapshot: ActiveVaultLegacyStateSnapshot): ActiveVaultLegacyStateReport {
        val findings = buildList {
            if (snapshot.legacyRoomBusinessRows > 0) {
                add(
                    ActiveVaultLegacyFinding(
                        kind = ActiveVaultLegacyStateKind.LEGACY_ROOM_BUSINESS_ROWS,
                        handling = ActiveVaultLegacyHandling.PREVIEW_ONLY,
                        count = snapshot.legacyRoomBusinessRows,
                    )
                )
            }
            if (snapshot.legacyRoomCipherRows > 0) {
                add(
                    ActiveVaultLegacyFinding(
                        kind = ActiveVaultLegacyStateKind.LEGACY_ROOM_CIPHER_ROWS,
                        handling = ActiveVaultLegacyHandling.PREVIEW_ONLY,
                        count = snapshot.legacyRoomCipherRows,
                    )
                )
            }
            if (snapshot.legacyLocalEntries > 0) {
                add(
                    ActiveVaultLegacyFinding(
                        kind = ActiveVaultLegacyStateKind.LEGACY_LOCAL_ENTRIES,
                        handling = ActiveVaultLegacyHandling.PREVIEW_ONLY,
                        count = snapshot.legacyLocalEntries,
                    )
                )
            }
            if (snapshot.legacyRegistrationCredential) {
                add(
                    ActiveVaultLegacyFinding(
                        kind = ActiveVaultLegacyStateKind.LEGACY_REGISTRATION_CREDENTIAL,
                        handling = ActiveVaultLegacyHandling.IGNORED,
                    )
                )
            }
            if (snapshot.pendingCredentialTransition) {
                add(
                    ActiveVaultLegacyFinding(
                        kind = ActiveVaultLegacyStateKind.PENDING_CREDENTIAL_TRANSITION,
                        handling = ActiveVaultLegacyHandling.BLOCKING,
                    )
                )
            }
            if (snapshot.incompleteWriteRecovery) {
                add(
                    ActiveVaultLegacyFinding(
                        kind = ActiveVaultLegacyStateKind.INCOMPLETE_WRITE_RECOVERY,
                        handling = ActiveVaultLegacyHandling.BLOCKING,
                    )
                )
            }
        }
        return ActiveVaultLegacyStateReport(snapshot.databaseId, findings)
    }
}

/** Content kinds with a reviewed create shape in this branch. */
internal enum class ActiveVaultWritableKind {
    PASSWORD,
    TOTP,
    NOTE,
    BANK_CARD,
    DOCUMENT,
    BILLING_ADDRESS,
    PAYMENT_ACCOUNT,
}

/**
 * Typed secure-item payload for the KDX-08-B wallet kinds.
 *
 * [data] is the canonical JSON of the matching Monica data model
 * (`BankCardData`, `DocumentData`, `BillingAddressData`,
 * `PaymentAccountData`). It is not persisted as-is for bank cards: the KDBX
 * shape uses individual card fields. [notes] maps to the standard KDBX Notes
 * field. The draft has no id, Room key or attachment reference.
 */
internal data class ActiveVaultWalletDraft(
    val kind: ActiveVaultWritableKind,
    val data: String,
    val notes: String = "",
)

/**
 * Minimal root-entry create draft.
 *
 * It deliberately has no id field: callers cannot ask for a Room id, a native
 * UUID or a child identity. The KDBX writer assigns the native UUID.
 */
internal data class ActiveVaultCreateDraft(
    val kind: ActiveVaultWritableKind,
    val title: String,
    val userName: String = "",
    val password: String = "",
    val url: String = "",
    val additionalUrls: List<String> = emptyList(),
    val notes: String = "",
    val groupPath: String? = null,
    val appName: String = "",
    val appPackageName: String = "",
    val customIconUuid: String? = null,
    val customFields: List<KeePassCustomFieldData> = emptyList(),
    val otp: ActiveVaultOtpDraft? = null,
    val secureItem: ActiveVaultWalletDraft? = null,
    val favorite: Boolean = false,
)

/**
 * Projection used to verify a created entry after the KDBX commit. Every
 * writable payload must survive this mapping; dropping [secureItem] makes the
 * post-commit read-back reject a committed wallet entry.
 */
internal fun ActiveVaultCreateDraft.toContentVerificationDraft(): ActiveVaultPasswordDraft =
    ActiveVaultPasswordDraft(
        kind = kind,
        title = title,
        userName = userName,
        password = password,
        url = url,
        additionalUrls = additionalUrls,
        notes = notes,
        groupPath = groupPath,
        appName = appName,
        appPackageName = appPackageName,
        customIconUuid = customIconUuid,
        customFields = customFields,
        otp = otp,
        secureItem = secureItem,
        favorite = favorite,
    )

internal sealed interface ActiveVaultCreateCommit {
    /**
     * The KDBX source was cleanly committed and re-read. [nativeUuid] is the
     * UUID found in the committed artifact, not a value chosen by the caller.
     */
    data class Committed(
        val databaseId: Long,
        val nativeUuid: String,
        val sourceRevision: String,
    ) : ActiveVaultCreateCommit

    /** The source may be durable, but finalization/recovery is still pending. */
    data class DurableNeedsRecovery(
        val databaseId: Long,
        val nativeUuid: String?,
        val sourceRevision: String,
        val cause: String? = null,
    ) : ActiveVaultCreateCommit

    data class NotCommitted(
        val failure: ActiveVaultFailure,
        val cause: String? = null,
    ) : ActiveVaultCreateCommit
}

/**
 * KDBX create port owned by the write/recovery implementation (KDX-03).
 *
 * The port must commit only to the active KDBX source, return the UUID read back
 * from the committed artifact, and never write Room business rows, legacy
 * projections, preferences or recovery records on its own.
 */
internal interface ActiveVaultKdbxCreatePort {
    suspend fun createRoot(
        lease: ActiveVaultLease,
        draft: ActiveVaultCreateDraft,
    ): ActiveVaultCreateCommit
}

internal enum class ActiveVaultWriteIdentityFailure {
    Locked,
    SourceChanged,
    ReadOnly,
    CrossVaultRejected,
    Denied,
    InvalidRequest,
    EntryNotFound,
    AttachmentNotFound,
    AmbiguousIdentity,
    DuplicateIdentity,
    LegacyStateBlocked,
    WriteFailed,
    DurableNeedsRecovery,
    VerificationFailed,
}

/**
 * Whether a failed write may be attempted again after the caller re-acquires a
 * lease and rebuilds the active index.
 *
 * Post-commit failures must not be retried as if nothing was written: the KDBX
 * may already be durable and a blind retry could create a second entry. Those
 * outcomes are therefore classified as non-retryable and require an explicit
 * reopen/recovery.
 */
internal val ActiveVaultWriteIdentityFailure.retryable: Boolean
    get() = when (this) {
        ActiveVaultWriteIdentityFailure.Locked,
        ActiveVaultWriteIdentityFailure.SourceChanged,
        ActiveVaultWriteIdentityFailure.WriteFailed -> true

        ActiveVaultWriteIdentityFailure.ReadOnly,
        ActiveVaultWriteIdentityFailure.CrossVaultRejected,
        ActiveVaultWriteIdentityFailure.Denied,
        ActiveVaultWriteIdentityFailure.InvalidRequest,
        ActiveVaultWriteIdentityFailure.EntryNotFound,
        ActiveVaultWriteIdentityFailure.AttachmentNotFound,
        ActiveVaultWriteIdentityFailure.AmbiguousIdentity,
        ActiveVaultWriteIdentityFailure.DuplicateIdentity,
        ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
        ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
        ActiveVaultWriteIdentityFailure.VerificationFailed -> false
    }

internal sealed interface ActiveVaultWriteIdentityResult {
    data class Published(
        val identity: ActiveVaultContentId,
        val sourceRevision: String,
        val legacyState: ActiveVaultLegacyStateReport,
    ) : ActiveVaultWriteIdentityResult

    data class Rejected(
        val failure: ActiveVaultWriteIdentityFailure,
        val cause: ActiveVaultFailure? = null,
        val legacyState: ActiveVaultLegacyStateReport? = null,
        val detail: String? = null,
    ) : ActiveVaultWriteIdentityResult
}

/**
 * Minimal root-create identity service.
 *
 * Order matters:
 * 1. the KDX-04 authority validates the lease and writable state;
 * 2. legacy pending transition/recovery blocks the attempt;
 * 3. the KDX-05-A read model supplies the current index and fails on ambiguity;
 * 4. the KDBX create port commits;
 * 5. only a clean commit with a fresh revision publishes an identity.
 *
 * No failure path writes a Room row or returns an addressable identity.
 */
internal class ActiveVaultWriteIdentityService(
    private val authority: ActiveVaultAccessAuthority,
    private val legacyStateSource: ActiveVaultLegacyStateSource,
    private val createPort: ActiveVaultKdbxCreatePort,
) {
    private val contentReader = ActiveVaultContentReader(authority)

    suspend fun createRoot(
        lease: ActiveVaultLease,
        draft: ActiveVaultCreateDraft,
    ): ActiveVaultWriteIdentityResult {
        val title = draft.title.trim()
        if (title.isEmpty()) {
            return rejected(ActiveVaultWriteIdentityFailure.InvalidRequest)
        }

        // The authority rejects every write with WriteUnavailable because KDX-03
        // owns commit and recovery. That sentinel means the lease is writable;
        // ReadOnly/Locked/SourceChanged/CrossVault still reject here.
        val authorizationFailure = when (val preflight = authority.write(lease, ActiveVaultMutation.Add(title))) {
            is ActiveVaultWriteResult.Committed -> {
                return rejected(ActiveVaultWriteIdentityFailure.VerificationFailed)
            }
            is ActiveVaultWriteResult.Aborted -> preflight.failure
        }
        if (authorizationFailure != ActiveVaultFailure.WriteUnavailable) {
            return rejected(mapAuthorizationFailure(authorizationFailure), cause = authorizationFailure)
        }

        val legacySnapshot = try {
            legacyStateSource.snapshot(lease.databaseId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            // Unknown legacy state is not safe to write over.
            return rejected(
                ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
                detail = error.javaClass.simpleName,
            )
        }
        if (legacySnapshot.databaseId != lease.databaseId) {
            // A snapshot for another database cannot authorize or block writes in
            // this vault.
            return rejected(
                ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
                detail = "legacy-state-database-mismatch",
            )
        }
        val legacyState = ActiveVaultLegacyStateInspector.inspect(legacySnapshot)
        if (legacyState.writeBlocked) {
            return ActiveVaultWriteIdentityResult.Rejected(
                failure = ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
                legacyState = legacyState,
            )
        }

        val index = when (val snapshot = contentReader.snapshot(lease)) {
            is ActiveVaultReadResult.Failure -> return rejected(
                mapReadFailure(snapshot.failure),
                cause = snapshot.failure,
                legacyState = legacyState,
            )
            is ActiveVaultReadResult.Success -> snapshot.value
        }

        val commit = try {
            createPort.createRoot(lease, draft.copy(title = title))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return rejected(
                ActiveVaultWriteIdentityFailure.WriteFailed,
                legacyState = legacyState,
                detail = error.javaClass.simpleName,
            )
        }

        return when (commit) {
            is ActiveVaultCreateCommit.NotCommitted -> ActiveVaultWriteIdentityResult.Rejected(
                failure = mapCommitFailure(commit.failure),
                cause = commit.failure,
                legacyState = legacyState,
                detail = commit.cause,
            )
            is ActiveVaultCreateCommit.DurableNeedsRecovery -> ActiveVaultWriteIdentityResult.Rejected(
                failure = ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
                legacyState = legacyState,
                detail = commit.cause,
            )
            is ActiveVaultCreateCommit.Committed -> {
                // Revalidate the lease after the commit. A clean write changes the
                // source revision, so SourceChanged is the expected outcome here;
                // a lock, expiry, replacement session or request cancellation
                // during the commit must still suppress publication.
                val postCommit = authority.leaseStatus(lease)
                if (postCommit is ActiveVaultReadResult.Failure &&
                    postCommit.failure != ActiveVaultFailure.SourceChanged
                ) {
                    return rejected(
                        mapAuthorizationFailure(postCommit.failure),
                        cause = postCommit.failure,
                        legacyState = legacyState,
                    )
                }
                publish(
                    commit = commit,
                    lease = lease,
                    index = index,
                    legacyState = legacyState,
                )
            }
        }
    }

    private fun publish(
        commit: ActiveVaultCreateCommit.Committed,
        lease: ActiveVaultLease,
        index: ActiveVaultContentIndex,
        legacyState: ActiveVaultLegacyStateReport,
    ): ActiveVaultWriteIdentityResult {
        if (commit.databaseId != lease.databaseId) {
            return rejected(
                ActiveVaultWriteIdentityFailure.CrossVaultRejected,
                legacyState = legacyState,
            )
        }
        val identity = ActiveVaultContentId.of(lease.databaseId, commit.nativeUuid)
            ?: return rejected(
                ActiveVaultWriteIdentityFailure.VerificationFailed,
                legacyState = legacyState,
            )
        if (identity.subKey != null) {
            return rejected(
                ActiveVaultWriteIdentityFailure.AmbiguousIdentity,
                legacyState = legacyState,
            )
        }
        if (index.rows.any { it.id.nativeUuid == identity.nativeUuid }) {
            // The committed artifact claims an identity that already existed
            // before this write. Never publish a second addressable target.
            return rejected(
                ActiveVaultWriteIdentityFailure.DuplicateIdentity,
                legacyState = legacyState,
            )
        }
        if (commit.sourceRevision.isBlank() || commit.sourceRevision == lease.sourceRevision) {
            // A clean commit must be observable as a new source revision.
            return rejected(
                ActiveVaultWriteIdentityFailure.VerificationFailed,
                legacyState = legacyState,
            )
        }
        return ActiveVaultWriteIdentityResult.Published(
            identity = identity,
            sourceRevision = commit.sourceRevision,
            legacyState = legacyState,
        )
    }

    private fun mapAuthorizationFailure(failure: ActiveVaultFailure): ActiveVaultWriteIdentityFailure =
        when (failure) {
            ActiveVaultFailure.Locked,
            ActiveVaultFailure.Expired,
            ActiveVaultFailure.UnknownLease,
            ActiveVaultFailure.RequestCompleted,
            ActiveVaultFailure.RequestCancelled -> ActiveVaultWriteIdentityFailure.Locked

            ActiveVaultFailure.SourceChanged -> ActiveVaultWriteIdentityFailure.SourceChanged
            ActiveVaultFailure.ReadOnly -> ActiveVaultWriteIdentityFailure.ReadOnly
            ActiveVaultFailure.CrossVaultRejected -> ActiveVaultWriteIdentityFailure.CrossVaultRejected
            else -> ActiveVaultWriteIdentityFailure.Denied
        }

    private fun mapReadFailure(failure: ActiveVaultFailure): ActiveVaultWriteIdentityFailure =
        when (failure) {
            ActiveVaultFailure.Locked,
            ActiveVaultFailure.Expired,
            ActiveVaultFailure.UnknownLease,
            ActiveVaultFailure.RequestCompleted,
            ActiveVaultFailure.RequestCancelled -> ActiveVaultWriteIdentityFailure.Locked

            ActiveVaultFailure.SourceChanged -> ActiveVaultWriteIdentityFailure.SourceChanged
            ActiveVaultFailure.CrossVaultRejected -> ActiveVaultWriteIdentityFailure.CrossVaultRejected
            ActiveVaultFailure.CorruptedSource -> ActiveVaultWriteIdentityFailure.AmbiguousIdentity
            else -> ActiveVaultWriteIdentityFailure.Denied
        }

    private fun mapCommitFailure(failure: ActiveVaultFailure): ActiveVaultWriteIdentityFailure =
        when (failure) {
            ActiveVaultFailure.Locked,
            ActiveVaultFailure.Expired,
            ActiveVaultFailure.UnknownLease,
            ActiveVaultFailure.RequestCompleted,
            ActiveVaultFailure.RequestCancelled -> ActiveVaultWriteIdentityFailure.Locked

            ActiveVaultFailure.SourceChanged -> ActiveVaultWriteIdentityFailure.SourceChanged
            ActiveVaultFailure.ReadOnly -> ActiveVaultWriteIdentityFailure.ReadOnly
            ActiveVaultFailure.CrossVaultRejected -> ActiveVaultWriteIdentityFailure.CrossVaultRejected
            else -> ActiveVaultWriteIdentityFailure.WriteFailed
        }

    private fun rejected(
        failure: ActiveVaultWriteIdentityFailure,
        cause: ActiveVaultFailure? = null,
        legacyState: ActiveVaultLegacyStateReport? = null,
        detail: String? = null,
    ): ActiveVaultWriteIdentityResult.Rejected =
        ActiveVaultWriteIdentityResult.Rejected(
            failure = failure,
            cause = cause,
            legacyState = legacyState,
            detail = detail,
        )
}
