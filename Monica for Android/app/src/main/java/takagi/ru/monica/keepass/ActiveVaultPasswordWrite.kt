package takagi.ru.monica.keepass

import kotlinx.coroutines.CancellationException
import takagi.ru.monica.utils.KeePassCustomFieldData

/**
 * KDX-06-B password write contracts and service.
 *
 * This file deliberately has no Room, DAO, Context, preference, DataStore,
 * ContentResolver or file-writer dependency. A password draft never carries an
 * identity: create identities come from the committed KDBX artifact, and
 * update/delete targets are native `kdbx:<databaseId>:<uuid>` keys only.
 */

/**
 * Caller-supplied content fields. It has no id, native UUID or Room key.
 *
 * [kind] selects the canonical field shape. KDX-06-B used it for passwords;
 * KDX-08-A reuses the same service and mutation port for OTP and notes, and
 * KDX-08-B for bank cards, documents, billing addresses and payment accounts.
 */
internal data class ActiveVaultPasswordDraft(
    val kind: ActiveVaultWritableKind = ActiveVaultWritableKind.PASSWORD,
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
    val removedCustomFields: Set<String> = emptySet(),
    val otp: ActiveVaultOtpDraft? = null,
    val secureItem: ActiveVaultWalletDraft? = null,
    val clearOtp: Boolean = false,
    /** Null keeps the current favourite flag; used by the detail star toggle. */
    val favorite: Boolean? = null,
)

/** Freshly decoded state of the committed source, used for the read rebase. */
internal data class ActiveVaultCommittedSnapshot(
    val databaseId: Long,
    val sourceRevision: String,
    val entries: List<ActiveVaultEntry>,
) {
    fun entry(nativeUuid: String): ActiveVaultEntry? =
        entries.firstOrNull { entry -> entry.uuid.equals(nativeUuid, ignoreCase = true) }

    fun matching(nativeUuid: String): List<ActiveVaultEntry> =
        entries.filter { entry -> entry.uuid.equals(nativeUuid, ignoreCase = true) }
}

internal sealed interface ActiveVaultMutationCommit {
    data class Committed(
        val databaseId: Long,
        val sourceRevision: String,
        /** Committed native UUID, or null for a delete. */
        val nativeUuid: String?,
        val entries: List<ActiveVaultEntry>,
    ) : ActiveVaultMutationCommit

    /** The source may be durable, but verification/recovery is still pending. */
    data class DurableNeedsRecovery(
        val databaseId: Long,
        val sourceRevision: String?,
        val cause: String? = null,
    ) : ActiveVaultMutationCommit

    data class NotCommitted(
        val failure: ActiveVaultFailure,
        val cause: String? = null,
    ) : ActiveVaultMutationCommit
}

/**
 * Update/delete port over the existing KDX-03 KDBX writer.
 *
 * Implementations must commit only to the active KDBX source, return the
 * entries decoded back from the committed artifact, and never create a Room
 * business row or legacy projection. [committedSnapshot] is used after the
 * KDX-05-B create service publishes an identity.
 */
internal interface ActiveVaultKdbxMutationPort {
    suspend fun updateRoot(
        lease: ActiveVaultLease,
        nativeUuid: String,
        draft: ActiveVaultPasswordDraft,
    ): ActiveVaultMutationCommit

    suspend fun deleteRoot(
        lease: ActiveVaultLease,
        nativeUuid: String,
    ): ActiveVaultMutationCommit

    suspend fun commitOtpBindingTransition(
        lease: ActiveVaultLease,
        targetUuid: String?,
        targetDraft: ActiveVaultPasswordDraft,
        sourceUuid: String?,
        sourceClearDraft: ActiveVaultPasswordDraft?,
    ): ActiveVaultMutationCommit = ActiveVaultMutationCommit.NotCommitted(
        failure = ActiveVaultFailure.WriteUnavailable,
        cause = "otp-binding-transition-unsupported",
    )

    suspend fun committedSnapshot(
        databaseId: Long,
        sourceRevision: String,
    ): ActiveVaultCommittedSnapshot?
}

/**
 * Password create/update/delete over the active KDBX.
 *
 * Ordering is identical for every mutation:
 * 1. KDX-04 authority preflight (lock, expiry, read-only, revision);
 * 2. legacy pending transition/recovery gate;
 * 3. KDX-05-A index snapshot (ambiguous or missing entries fail closed);
 * 4. the injected KDBX mutation port commits and re-reads the artifact;
 * 5. the post-commit lease is rechecked;
 * 6. [onCommitted] rebases the exact live session.
 *
 * No failure path touches Room or returns an addressable identity. Create
 * reuses [ActiveVaultWriteIdentityService] unchanged.
 */
internal class ActiveVaultPasswordWriteService(
    private val authority: ActiveVaultAccessAuthority,
    private val legacyStateSource: ActiveVaultLegacyStateSource,
    createPort: ActiveVaultKdbxCreatePort,
    private val mutationPort: ActiveVaultKdbxMutationPort,
) : VaultEntryWritePort {
    private val identityService = ActiveVaultWriteIdentityService(
        authority = authority,
        legacyStateSource = legacyStateSource,
        createPort = createPort,
    )
    private val contentReader = ActiveVaultContentReader(authority)

    override suspend fun create(
        lease: ActiveVaultLease,
        draft: ActiveVaultPasswordDraft,
        onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
    ): VaultWriteOutcome {
        val title = draft.title.trim()
        if (!ActiveVaultContentFields.isValidDraft(draft.copy(title = title))) {
            return rejected(ActiveVaultWriteIdentityFailure.InvalidRequest)
        }
        val normalized = draft.copy(title = title)

        val identityResult = identityService.createRoot(
            lease = lease,
            draft = ActiveVaultCreateDraft(
                kind = normalized.kind,
                title = title,
                userName = normalized.userName,
                password = normalized.password,
                url = normalized.url,
                additionalUrls = normalized.additionalUrls,
                notes = normalized.notes,
                groupPath = normalized.groupPath,
                appName = normalized.appName,
                appPackageName = normalized.appPackageName,
                customIconUuid = normalized.customIconUuid,
                customFields = normalized.customFields,
                otp = normalized.otp,
                secureItem = normalized.secureItem,
                favorite = normalized.favorite ?: false,
            ),
        )
        val published = when (identityResult) {
            is ActiveVaultWriteIdentityResult.Rejected -> return rejectedIdentity(identityResult)
            is ActiveVaultWriteIdentityResult.Published -> identityResult
        }

        val snapshot = mutationPort.committedSnapshot(
            databaseId = lease.databaseId,
            sourceRevision = published.sourceRevision,
        ) ?: return rejected(
            ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
            detail = "committed-snapshot-unavailable",
        )

        val committed = snapshot.entry(published.identity.nativeUuid)
            ?: return rejected(
                ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
                detail = "committed-entry-missing",
            )
        if (!ActiveVaultContentFields.verify(committed, normalized)) {
            return rejected(
                ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
                detail = "committed-entry-mismatch",
            )
        }

        return finishCommittedMutation(
            change = VaultWriteChange.CREATED,
            kind = normalized.kind,
            identity = published.identity,
            sourceRevision = snapshot.sourceRevision,
            lease = lease,
            entries = snapshot.entries,
            legacyState = published.legacyState,
            onCommitted = onCommitted,
        )
    }

    override suspend fun update(
        lease: ActiveVaultLease,
        uiKey: String,
        draft: ActiveVaultPasswordDraft,
        onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
    ): VaultWriteOutcome {
        val identity = parseWritableRoot(lease, uiKey) ?: return invalidIdentity(lease, uiKey)
        val title = draft.title.trim()
        if (!ActiveVaultContentFields.isValidUpdateDraft(draft.copy(title = title))) {
            return rejected(ActiveVaultWriteIdentityFailure.InvalidRequest)
        }
        val normalized = draft.copy(title = title)

        preflightMutation(lease, ActiveVaultMutation.Update(identity.nativeUuid))?.let { return it }
        val legacyState = legacyState(lease) ?: return rejectedLegacy()
        val index = when (val snapshot = contentReader.snapshot(lease)) {
            is ActiveVaultReadResult.Failure -> return rejected(
                mapReadFailure(snapshot.failure),
                cause = snapshot.failure,
                legacyState = legacyState,
            )
            is ActiveVaultReadResult.Success -> snapshot.value
        }
        val row = index.row(identity.uiKey)
            ?: return rejected(
                ActiveVaultWriteIdentityFailure.EntryNotFound,
                legacyState = legacyState,
            )
        val effectiveDraft = if (row.kind == ActiveVaultContentKind.PASSWORD && normalized.kind == ActiveVaultWritableKind.TOTP) {
            val currentDetail = (contentReader.detail(index, lease, identity.uiKey) as? ActiveVaultReadResult.Success)?.value
                ?: return rejected(ActiveVaultWriteIdentityFailure.EntryNotFound, legacyState = legacyState)
            val allUrls = KeePassUrlCodec.extractUrls(currentDetail.url, currentDetail.customFields)
            ActiveVaultPasswordDraft(
                kind = ActiveVaultWritableKind.PASSWORD,
                title = currentDetail.title,
                userName = currentDetail.userName,
                password = currentDetail.password,
                url = allUrls.firstOrNull() ?: currentDetail.url,
                additionalUrls = allUrls.drop(1),
                notes = currentDetail.notes,
                groupPath = normalized.groupPath,
                appName = ActiveVaultContentFields.appName(currentDetail.customFields),
                appPackageName = ActiveVaultContentFields.appPackageName(currentDetail.customFields),
                otp = normalized.otp,
                favorite = normalized.favorite,
            )
        } else if (row.kind != normalized.kind.toContentKind()) {
            // The draft may not silently convert one content kind into another.
            return rejected(
                ActiveVaultWriteIdentityFailure.InvalidRequest,
                legacyState = legacyState,
            )
        } else {
            normalized
        }

        val commit = try {
            mutationPort.updateRoot(lease, identity.nativeUuid, effectiveDraft)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return rejected(
                ActiveVaultWriteIdentityFailure.WriteFailed,
                legacyState = legacyState,
                detail = error.javaClass.simpleName,
            )
        }

        return handleMutationCommit(
            commit = commit,
            lease = lease,
            identity = identity,
            draft = effectiveDraft,
            change = VaultWriteChange.UPDATED,
            kind = normalized.kind,
            deleted = false,
            legacyState = legacyState,
            onCommitted = onCommitted,
        )
    }

    override suspend fun delete(
        lease: ActiveVaultLease,
        uiKey: String,
        onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
        kind: ActiveVaultWritableKind,
    ): VaultWriteOutcome {
        val identity = parseWritableRoot(lease, uiKey) ?: return invalidIdentity(lease, uiKey)

        preflightMutation(lease, ActiveVaultMutation.Delete(identity.nativeUuid))?.let { return it }
        val legacyState = legacyState(lease) ?: return rejectedLegacy()
        val index = when (val snapshot = contentReader.snapshot(lease)) {
            is ActiveVaultReadResult.Failure -> return rejected(
                mapReadFailure(snapshot.failure),
                cause = snapshot.failure,
                legacyState = legacyState,
            )
            is ActiveVaultReadResult.Success -> snapshot.value
        }
        val row = index.row(identity.uiKey)
            ?: return rejected(
                ActiveVaultWriteIdentityFailure.EntryNotFound,
                legacyState = legacyState,
            )
        if (row.kind == ActiveVaultContentKind.PASSWORD && kind == ActiveVaultWritableKind.TOTP) {
            val currentDetail = (contentReader.detail(index, lease, identity.uiKey) as? ActiveVaultReadResult.Success)?.value
                ?: return rejected(ActiveVaultWriteIdentityFailure.EntryNotFound, legacyState = legacyState)
            val allUrls = KeePassUrlCodec.extractUrls(currentDetail.url, currentDetail.customFields)
            val clearedDraft = ActiveVaultPasswordDraft(
                kind = ActiveVaultWritableKind.PASSWORD,
                title = currentDetail.title,
                userName = currentDetail.userName,
                password = currentDetail.password,
                url = allUrls.firstOrNull() ?: currentDetail.url,
                additionalUrls = allUrls.drop(1),
                notes = currentDetail.notes,
                appName = ActiveVaultContentFields.appName(currentDetail.customFields),
                appPackageName = ActiveVaultContentFields.appPackageName(currentDetail.customFields),
                otp = null,
                clearOtp = true,
            )
            val commit = try {
                mutationPort.updateRoot(lease, identity.nativeUuid, clearedDraft)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                return rejected(
                    ActiveVaultWriteIdentityFailure.WriteFailed,
                    legacyState = legacyState,
                    detail = error.javaClass.simpleName,
                )
            }
            return handleMutationCommit(
                commit = commit,
                lease = lease,
                identity = identity,
                draft = clearedDraft,
                change = VaultWriteChange.UPDATED,
                kind = kind,
                deleted = false,
                legacyState = legacyState,
                onCommitted = onCommitted,
            )
        }
        if (row.kind != kind.toContentKind()) {
            return rejected(
                ActiveVaultWriteIdentityFailure.InvalidRequest,
                legacyState = legacyState,
            )
        }

        val commit = try {
            mutationPort.deleteRoot(lease, identity.nativeUuid)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return rejected(
                ActiveVaultWriteIdentityFailure.WriteFailed,
                legacyState = legacyState,
                detail = error.javaClass.simpleName,
            )
        }

        return handleMutationCommit(
            commit = commit,
            lease = lease,
            identity = identity,
            draft = null,
            change = VaultWriteChange.DELETED,
            kind = kind,
            deleted = true,
            legacyState = legacyState,
            onCommitted = onCommitted,
        )
    }

    override suspend fun commitOtpBinding(
        lease: ActiveVaultLease,
        targetUiKey: String?,
        draft: ActiveVaultPasswordDraft,
        sourceUiKey: String?,
        onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
    ): VaultWriteOutcome {
        val title = draft.title.trim()
        val normalized = draft.copy(title = title)
        if (normalized.kind != ActiveVaultWritableKind.TOTP || normalized.otp == null) {
            return rejected(ActiveVaultWriteIdentityFailure.InvalidRequest)
        }
        val targetIdentity = targetUiKey?.let { key ->
            parseWritableRoot(lease, key) ?: return invalidIdentity(lease, key)
        }
        val sourceIdentity = sourceUiKey?.let { key ->
            parseWritableRoot(lease, key) ?: return invalidIdentity(lease, key)
        }
        if (targetIdentity == null && sourceIdentity == null) {
            return rejected(ActiveVaultWriteIdentityFailure.InvalidRequest)
        }
        val validDraft = if (targetIdentity == null) {
            ActiveVaultContentFields.isValidDraft(normalized)
        } else {
            ActiveVaultContentFields.isValidUpdateDraft(normalized)
        }
        if (!validDraft) {
            return rejected(ActiveVaultWriteIdentityFailure.InvalidRequest)
        }

        val preflightUuid = targetIdentity?.nativeUuid ?: sourceIdentity!!.nativeUuid
        preflightMutation(lease, ActiveVaultMutation.Update(preflightUuid))?.let { return it }
        val legacyState = legacyState(lease) ?: return rejectedLegacy()
        val index = when (val snapshot = contentReader.snapshot(lease)) {
            is ActiveVaultReadResult.Failure -> return rejected(
                mapReadFailure(snapshot.failure),
                cause = snapshot.failure,
                legacyState = legacyState,
            )
            is ActiveVaultReadResult.Success -> snapshot.value
        }

        val effectiveTargetDraft = if (targetIdentity != null) {
            val targetRow = index.row(targetIdentity.uiKey)
                ?: return rejected(ActiveVaultWriteIdentityFailure.EntryNotFound, legacyState = legacyState)
            if (targetRow.kind != ActiveVaultContentKind.PASSWORD) {
                return rejected(ActiveVaultWriteIdentityFailure.InvalidRequest, legacyState = legacyState)
            }
            val currentDetail = (contentReader.detail(index, lease, targetIdentity.uiKey) as? ActiveVaultReadResult.Success)?.value
                ?: return rejected(ActiveVaultWriteIdentityFailure.EntryNotFound, legacyState = legacyState)
            val allUrls = KeePassUrlCodec.extractUrls(currentDetail.url, currentDetail.customFields)
            ActiveVaultPasswordDraft(
                kind = ActiveVaultWritableKind.PASSWORD,
                title = currentDetail.title,
                userName = currentDetail.userName,
                password = currentDetail.password,
                url = allUrls.firstOrNull() ?: currentDetail.url,
                additionalUrls = allUrls.drop(1),
                notes = currentDetail.notes,
                groupPath = normalized.groupPath,
                appName = ActiveVaultContentFields.appName(currentDetail.customFields),
                appPackageName = ActiveVaultContentFields.appPackageName(currentDetail.customFields),
                otp = normalized.otp,
                favorite = normalized.favorite,
            )
        } else {
            normalized
        }

        val sourceClearDraft = if (sourceIdentity != null &&
            sourceIdentity.nativeUuid != targetIdentity?.nativeUuid
        ) {
            val sourceRow = index.row(sourceIdentity.uiKey)
                ?: return rejected(ActiveVaultWriteIdentityFailure.EntryNotFound, legacyState = legacyState)
            when (sourceRow.kind) {
                ActiveVaultContentKind.PASSWORD -> {
                    val currentDetail = (contentReader.detail(index, lease, sourceIdentity.uiKey) as? ActiveVaultReadResult.Success)?.value
                        ?: return rejected(ActiveVaultWriteIdentityFailure.EntryNotFound, legacyState = legacyState)
                    val allUrls = KeePassUrlCodec.extractUrls(currentDetail.url, currentDetail.customFields)
                    ActiveVaultPasswordDraft(
                        kind = ActiveVaultWritableKind.PASSWORD,
                        title = currentDetail.title,
                        userName = currentDetail.userName,
                        password = currentDetail.password,
                        url = allUrls.firstOrNull() ?: currentDetail.url,
                        additionalUrls = allUrls.drop(1),
                        notes = currentDetail.notes,
                        appName = ActiveVaultContentFields.appName(currentDetail.customFields),
                        appPackageName = ActiveVaultContentFields.appPackageName(currentDetail.customFields),
                        otp = null,
                        clearOtp = true,
                    )
                }
                ActiveVaultContentKind.TOTP -> null
                else -> return rejected(ActiveVaultWriteIdentityFailure.InvalidRequest, legacyState = legacyState)
            }
        } else {
            null
        }

        val sourceUuidForCommit = sourceIdentity?.nativeUuid?.takeIf {
            it != targetIdentity?.nativeUuid
        }
        val commit = try {
            mutationPort.commitOtpBindingTransition(
                lease = lease,
                targetUuid = targetIdentity?.nativeUuid,
                targetDraft = effectiveTargetDraft,
                sourceUuid = sourceUuidForCommit,
                sourceClearDraft = sourceClearDraft,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return rejected(
                ActiveVaultWriteIdentityFailure.WriteFailed,
                legacyState = legacyState,
                detail = error.javaClass.simpleName,
            )
        }

        val committed = when (commit) {
            is ActiveVaultMutationCommit.NotCommitted -> return rejected(
                mapCommitFailure(commit.failure),
                cause = commit.failure,
                legacyState = legacyState,
                detail = commit.cause,
            )
            is ActiveVaultMutationCommit.DurableNeedsRecovery -> return rejected(
                ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
                legacyState = legacyState,
                detail = commit.cause,
            )
            is ActiveVaultMutationCommit.Committed -> commit
        }
        if (committed.databaseId != lease.databaseId) {
            return rejected(ActiveVaultWriteIdentityFailure.CrossVaultRejected, legacyState = legacyState)
        }
        if (committed.sourceRevision.isBlank() || committed.sourceRevision == lease.sourceRevision) {
            return rejected(
                ActiveVaultWriteIdentityFailure.VerificationFailed,
                legacyState = legacyState,
                detail = "revision-not-advanced",
            )
        }
        val committedTargetUuid = committed.nativeUuid
            ?: return rejected(
                ActiveVaultWriteIdentityFailure.VerificationFailed,
                legacyState = legacyState,
                detail = "target-identity-missing",
            )
        if (targetIdentity != null && !committedTargetUuid.equals(targetIdentity.nativeUuid, ignoreCase = true)) {
            return rejected(
                ActiveVaultWriteIdentityFailure.VerificationFailed,
                legacyState = legacyState,
                detail = "target-identity-mismatch",
            )
        }
        val targetMatches = committed.entries.filter { entry ->
            entry.uuid.equals(committedTargetUuid, ignoreCase = true)
        }
        if (targetMatches.size != 1 || !ActiveVaultContentFields.verify(targetMatches.single(), effectiveTargetDraft)) {
            return rejected(
                ActiveVaultWriteIdentityFailure.VerificationFailed,
                legacyState = legacyState,
                detail = "target-entry-mismatch",
            )
        }
        if (sourceUuidForCommit != null) {
            if (sourceClearDraft == null) {
                if (committed.entries.any { entry ->
                        entry.uuid.equals(sourceUuidForCommit, ignoreCase = true) && !entry.isInRecycleBin
                    }
                ) {
                    return rejected(
                        ActiveVaultWriteIdentityFailure.VerificationFailed,
                        legacyState = legacyState,
                        detail = "source-entry-still-present",
                    )
                }
            } else {
                val sourceMatches = committed.entries.filter { entry ->
                    entry.uuid.equals(sourceUuidForCommit, ignoreCase = true)
                }
                if (sourceMatches.size != 1 || !ActiveVaultContentFields.verify(sourceMatches.single(), sourceClearDraft)) {
                    return rejected(
                        ActiveVaultWriteIdentityFailure.VerificationFailed,
                        legacyState = legacyState,
                        detail = "source-clear-mismatch",
                    )
                }
            }
        }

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

        val publishedIdentity = targetIdentity ?: ActiveVaultContentId.of(
            databaseId = lease.databaseId,
            nativeUuid = committedTargetUuid,
        ) ?: return rejected(
            ActiveVaultWriteIdentityFailure.VerificationFailed,
            legacyState = legacyState,
            detail = "target-identity-invalid",
        )
        return finishCommittedMutation(
            change = if (targetIdentity == null) VaultWriteChange.CREATED else VaultWriteChange.UPDATED,
            kind = ActiveVaultWritableKind.TOTP,
            identity = publishedIdentity,
            sourceRevision = committed.sourceRevision,
            lease = lease,
            entries = committed.entries,
            legacyState = legacyState,
            onCommitted = onCommitted,
        )
    }

    private suspend fun handleMutationCommit(
        commit: ActiveVaultMutationCommit,
        lease: ActiveVaultLease,
        identity: ActiveVaultContentId,
        draft: ActiveVaultPasswordDraft?,
        change: VaultWriteChange,
        kind: ActiveVaultWritableKind,
        deleted: Boolean,
        legacyState: ActiveVaultLegacyStateReport,
        onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
    ): VaultWriteOutcome {
        when (commit) {
            is ActiveVaultMutationCommit.NotCommitted -> return rejected(
                mapCommitFailure(commit.failure),
                cause = commit.failure,
                legacyState = legacyState,
                detail = commit.cause,
            )

            is ActiveVaultMutationCommit.DurableNeedsRecovery -> return rejected(
                ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
                legacyState = legacyState,
                detail = commit.cause,
            )

            is ActiveVaultMutationCommit.Committed -> {
                if (commit.databaseId != lease.databaseId) {
                    return rejected(
                        ActiveVaultWriteIdentityFailure.CrossVaultRejected,
                        legacyState = legacyState,
                    )
                }
                if (commit.sourceRevision.isBlank() ||
                    commit.sourceRevision == lease.sourceRevision
                ) {
                    return rejected(
                        ActiveVaultWriteIdentityFailure.VerificationFailed,
                        legacyState = legacyState,
                        detail = "revision-not-advanced",
                    )
                }
                if (deleted) {
                    // Deleting into the KDBX recycle bin still counts as a
                    // delete: only an entry that remains active is a failure.
                    if (commit.nativeUuid != null ||
                        commit.entries.any { entry ->
                            entry.uuid.equals(identity.nativeUuid, ignoreCase = true) &&
                                !entry.isInRecycleBin
                        }
                    ) {
                        return rejected(
                            ActiveVaultWriteIdentityFailure.VerificationFailed,
                            legacyState = legacyState,
                            detail = "deleted-entry-still-present",
                        )
                    }
                } else {
                    val requiredDraft = draft
                        ?: return rejected(
                            ActiveVaultWriteIdentityFailure.VerificationFailed,
                            legacyState = legacyState,
                        )
                    if (commit.nativeUuid == null ||
                        !commit.nativeUuid.equals(identity.nativeUuid, ignoreCase = true)
                    ) {
                        return rejected(
                            ActiveVaultWriteIdentityFailure.VerificationFailed,
                            legacyState = legacyState,
                            detail = "updated-identity-mismatch",
                        )
                    }
                    val committed = commit.entries.filter { entry ->
                        entry.uuid.equals(identity.nativeUuid, ignoreCase = true)
                    }
                    if (committed.size != 1 ||
                        !ActiveVaultContentFields.verify(committed.single(), requiredDraft)
                    ) {
                        return rejected(
                            ActiveVaultWriteIdentityFailure.VerificationFailed,
                            legacyState = legacyState,
                            detail = "updated-entry-mismatch",
                        )
                    }
                }

                // A clean write changes the source revision, so SourceChanged is
                // the expected post-commit result. Lock/expiry/session
                // replacement must still suppress publication.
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

                return finishCommittedMutation(
                    change = change,
                    kind = kind,
                    identity = if (change == VaultWriteChange.DELETED) null else identity,
                    sourceRevision = commit.sourceRevision,
                    lease = lease,
                    entries = commit.entries,
                    legacyState = legacyState,
                    onCommitted = onCommitted,
                )
            }
        }
    }

    private suspend fun finishCommittedMutation(
        change: VaultWriteChange,
        kind: ActiveVaultWritableKind,
        identity: ActiveVaultContentId?,
        sourceRevision: String,
        lease: ActiveVaultLease,
        entries: List<ActiveVaultEntry>,
        legacyState: ActiveVaultLegacyStateReport?,
        onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
    ): VaultWriteOutcome {
        val rebaseFailure = onCommitted(sourceRevision, entries)
        if (rebaseFailure != null) {
            // The KDBX is already durable but the live session could not adopt
            // it. Never expose an identity or invite a blind retry.
            return VaultWriteOutcome.Rejected(
                failure = rebaseFailure,
                retryable = false,
                legacyState = legacyState,
                detail = "post-commit-rebase",
            )
        }
        return VaultWriteOutcome.Committed(
            change = change,
            kind = kind,
            contentId = identity,
            sourceRevision = sourceRevision,
        )
    }

    private fun preflightMutation(
        lease: ActiveVaultLease,
        mutation: ActiveVaultMutation,
    ): VaultWriteOutcome.Rejected? {
        val result = authority.write(lease, mutation)
        val failure = when (result) {
            is ActiveVaultWriteResult.Committed -> return rejected(
                ActiveVaultWriteIdentityFailure.VerificationFailed,
                detail = "authority-faked-commit",
            )
            is ActiveVaultWriteResult.Aborted -> result.failure
        }
        if (failure == ActiveVaultFailure.WriteUnavailable) {
            // The authority never writes in KDX-03; this sentinel means the
            // lease is writable, so the KDX-03 port owns the actual commit.
            return null
        }
        return rejected(
            mapAuthorizationFailure(failure),
            cause = failure,
        )
    }

    private suspend fun legacyState(lease: ActiveVaultLease): ActiveVaultLegacyStateReport? {
        val snapshot = try {
            legacyStateSource.snapshot(lease.databaseId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            return null
        }
        if (snapshot.databaseId != lease.databaseId) {
            return null
        }
        val report = ActiveVaultLegacyStateInspector.inspect(snapshot)
        return report.takeUnless { it.writeBlocked }
    }

    private fun rejectedLegacy(): VaultWriteOutcome.Rejected =
        rejected(
            ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
            detail = "legacy-state-unavailable-or-blocking",
        )

    private fun parseWritableRoot(
        lease: ActiveVaultLease,
        uiKey: String,
    ): ActiveVaultContentId? {
        val identity = ActiveVaultContentId.parse(uiKey) ?: return null
        if (identity.databaseId != lease.databaseId) return null
        if (identity.subKey != null) return null
        return identity
    }

    private fun invalidIdentity(
        lease: ActiveVaultLease,
        uiKey: String,
    ): VaultWriteOutcome.Rejected {
        val parsed = ActiveVaultContentId.parse(uiKey)
        val failure = when {
            parsed == null -> ActiveVaultWriteIdentityFailure.InvalidRequest
            parsed.databaseId != lease.databaseId ->
                ActiveVaultWriteIdentityFailure.CrossVaultRejected
            parsed.subKey != null -> ActiveVaultWriteIdentityFailure.InvalidRequest
            else -> ActiveVaultWriteIdentityFailure.InvalidRequest
        }
        // A numeric Room id, `room:` alias or `local:` alias never parses as a
        // kdbx key and is rejected explicitly instead of resolving to an old row.
        return rejected(failure, detail = "identity-rejected")
    }

    private fun rejectedIdentity(
        rejection: ActiveVaultWriteIdentityResult.Rejected,
    ): VaultWriteOutcome.Rejected =
        VaultWriteOutcome.Rejected(
            failure = rejection.failure,
            retryable = rejection.failure.retryable,
            cause = rejection.cause,
            legacyState = rejection.legacyState,
            detail = rejection.detail,
        )

    private fun rejected(
        failure: ActiveVaultWriteIdentityFailure,
        cause: ActiveVaultFailure? = null,
        legacyState: ActiveVaultLegacyStateReport? = null,
        detail: String? = null,
    ): VaultWriteOutcome.Rejected =
        VaultWriteOutcome.Rejected(
            failure = failure,
            retryable = failure.retryable,
            cause = cause,
            legacyState = legacyState,
            detail = detail,
        )

    private fun mapAuthorizationFailure(
        failure: ActiveVaultFailure,
    ): ActiveVaultWriteIdentityFailure = when (failure) {
        ActiveVaultFailure.Locked,
        ActiveVaultFailure.Expired,
        ActiveVaultFailure.UnknownLease,
        ActiveVaultFailure.RequestCompleted,
        ActiveVaultFailure.RequestCancelled -> ActiveVaultWriteIdentityFailure.Locked

        ActiveVaultFailure.SourceChanged -> ActiveVaultWriteIdentityFailure.SourceChanged
        ActiveVaultFailure.ReadOnly -> ActiveVaultWriteIdentityFailure.ReadOnly
        ActiveVaultFailure.CrossVaultRejected ->
            ActiveVaultWriteIdentityFailure.CrossVaultRejected
        ActiveVaultFailure.EntryNotFound -> ActiveVaultWriteIdentityFailure.EntryNotFound
        else -> ActiveVaultWriteIdentityFailure.Denied
    }

    private fun mapReadFailure(
        failure: ActiveVaultFailure,
    ): ActiveVaultWriteIdentityFailure = when (failure) {
        ActiveVaultFailure.Locked,
        ActiveVaultFailure.Expired,
        ActiveVaultFailure.UnknownLease,
        ActiveVaultFailure.RequestCompleted,
        ActiveVaultFailure.RequestCancelled -> ActiveVaultWriteIdentityFailure.Locked

        ActiveVaultFailure.SourceChanged -> ActiveVaultWriteIdentityFailure.SourceChanged
        ActiveVaultFailure.CrossVaultRejected ->
            ActiveVaultWriteIdentityFailure.CrossVaultRejected
        ActiveVaultFailure.CorruptedSource -> ActiveVaultWriteIdentityFailure.AmbiguousIdentity
        else -> ActiveVaultWriteIdentityFailure.Denied
    }

    private fun mapCommitFailure(
        failure: ActiveVaultFailure,
    ): ActiveVaultWriteIdentityFailure = when (failure) {
        ActiveVaultFailure.Locked,
        ActiveVaultFailure.Expired,
        ActiveVaultFailure.UnknownLease,
        ActiveVaultFailure.RequestCompleted,
        ActiveVaultFailure.RequestCancelled -> ActiveVaultWriteIdentityFailure.Locked

        ActiveVaultFailure.SourceChanged -> ActiveVaultWriteIdentityFailure.SourceChanged
        ActiveVaultFailure.ReadOnly -> ActiveVaultWriteIdentityFailure.ReadOnly
        ActiveVaultFailure.CrossVaultRejected ->
            ActiveVaultWriteIdentityFailure.CrossVaultRejected
        ActiveVaultFailure.EntryNotFound -> ActiveVaultWriteIdentityFailure.EntryNotFound
        ActiveVaultFailure.InvalidRequest -> ActiveVaultWriteIdentityFailure.Denied
        else -> ActiveVaultWriteIdentityFailure.WriteFailed
    }
}

private fun ActiveVaultWritableKind.toContentKind(): ActiveVaultContentKind = when (this) {
    ActiveVaultWritableKind.PASSWORD -> ActiveVaultContentKind.PASSWORD
    ActiveVaultWritableKind.TOTP -> ActiveVaultContentKind.TOTP
    ActiveVaultWritableKind.NOTE -> ActiveVaultContentKind.NOTE
    ActiveVaultWritableKind.BANK_CARD -> ActiveVaultContentKind.BANK_CARD
    ActiveVaultWritableKind.DOCUMENT -> ActiveVaultContentKind.DOCUMENT
    ActiveVaultWritableKind.BILLING_ADDRESS -> ActiveVaultContentKind.BILLING_ADDRESS
    ActiveVaultWritableKind.PAYMENT_ACCOUNT -> ActiveVaultContentKind.PAYMENT_ACCOUNT
}
