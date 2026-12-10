package takagi.ru.monica.keepass

import android.app.Application
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.Group
import java.util.UUID
import kotlinx.coroutines.CancellationException
import takagi.ru.monica.data.PasswordDatabase
import takagi.ru.monica.utils.KeePassCredentialTransitionStore
import takagi.ru.monica.utils.KeePassErrorCode
import takagi.ru.monica.utils.KeePassOperationException
import takagi.ru.monica.utils.rootCause

/**
 * KDX-06-B production binding.
 *
 * The only writer is the existing KDBX write transaction path. This adapter
 * supplies password fields and reads the committed artifact
 * back; it never opens a parallel writer, never creates a Room business row and
 * never falls back to a local-only save.
 */
internal class KeePassKdbxActiveVaultWritePort(
    private val writer: KdbxWriteSessionPort,
    /**
     * Credential of the live single-vault session. The registration row may
     * carry no stored password (KDX-07), so the writer must decode with the
     * material supplied for this session.
     */
    private val credentialProvider: () -> ActiveVaultCredentialOverride?,
    /**
     * The app recycle-bin switch. Deletes move the entry into the KDBX recycle
     * bin when enabled; when disabled they stay permanent.
     */
    private val trashEnabled: suspend () -> Boolean = { true },
) : ActiveVaultKdbxCreatePort, ActiveVaultKdbxMutationPort {

    private fun credentialOverride(): ActiveVaultCredentialOverride? =
        credentialProvider()

    override suspend fun createRoot(
        lease: ActiveVaultLease,
        draft: ActiveVaultCreateDraft,
    ): ActiveVaultCreateCommit {
        val uuid = UUID.randomUUID()
        val contentDraft = draft.toContentVerificationDraft()
        val commit = try {
            val override = credentialOverride()
            writer.commit(
                databaseId = lease.databaseId,
                expectedRevisionToken = lease.sourceRevision,
                passwordOverride = override?.password,
                keyFileBytesOverride = override?.keyFileBytes,
            ) { session ->
                val targetGroupUuid = resolveTargetGroupUuid(
                    root = session.database.content.group,
                    groupPath = draft.groupPath,
                )
                val updated = KeePassNativeManagement.createEntry(
                    database = session.database,
                    targetGroupUuid = targetGroupUuid,
                    fields = ActiveVaultContentFields.createFields(draft),
                    entryUuid = uuid,
                    customIconUuid = draft.customIconUuid?.toNativeUuid(),
                )
                KdbxMutationPlan(
                    updatedDatabase = updated,
                    result = uuid,
                    contentCommit = KdbxContentCommitDescriptor.create(
                        kind = draft.kind.toKdbxContentKind(),
                        databaseId = lease.databaseId,
                        nativeUuid = uuid.toString(),
                    ),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return error.toCreateCommit(lease.databaseId)
        }

        return when (val outcome = commit.outcome) {
            is KdbxWriteOutcome.Committed -> {
                val revision = outcome.revision.sha256
                val readBack = readBack(
                    databaseId = lease.databaseId,
                    sourceRevision = revision,
                    expectedUuid = uuid.toString(),
                    expectedDraft = contentDraft,
                    expectedCustomFields = null,
                    deleted = false,
                ) ?: return ActiveVaultCreateCommit.DurableNeedsRecovery(
                    databaseId = lease.databaseId,
                    nativeUuid = uuid.toString(),
                    sourceRevision = revision,
                    cause = "read-back-verification-failed",
                )
                ActiveVaultCreateCommit.Committed(
                    databaseId = lease.databaseId,
                    nativeUuid = readBack.nativeUuid ?: uuid.toString(),
                    sourceRevision = revision,
                )
            }

            is KdbxWriteOutcome.DurableNeedsRecovery ->
                ActiveVaultCreateCommit.DurableNeedsRecovery(
                    databaseId = lease.databaseId,
                    nativeUuid = uuid.toString(),
                    sourceRevision = outcome.revision.sha256,
                    cause = outcome.cause.javaClass.simpleName,
                )

            is KdbxWriteOutcome.Conflict ->
                ActiveVaultCreateCommit.NotCommitted(
                    failure = ActiveVaultFailure.SourceChanged,
                    cause = "revision-conflict",
                )

            KdbxWriteOutcome.NoChange ->
                ActiveVaultCreateCommit.NotCommitted(
                    failure = ActiveVaultFailure.WriteUnavailable,
                    cause = "no-change",
                )

            is KdbxWriteOutcome.NotCommitted -> outcome.cause.toMutationFailure()
                .let { (failure, cause) -> ActiveVaultCreateCommit.NotCommitted(failure, cause) }
        }
    }

    override suspend fun updateRoot(
        lease: ActiveVaultLease,
        nativeUuid: String,
        draft: ActiveVaultPasswordDraft,
    ): ActiveVaultMutationCommit {
        val uuid = nativeUuid.toNativeUuid() ?: return ActiveVaultMutationCommit.NotCommitted(
            ActiveVaultFailure.EntryNotFound,
            "entry-not-found",
        )
        var preservedCustomFields: Map<String, String>? = null

        val commit = try {
            val override = credentialOverride()
            writer.commit(
                databaseId = lease.databaseId,
                expectedRevisionToken = lease.sourceRevision,
                passwordOverride = override?.password,
                keyFileBytesOverride = override?.keyFileBytes,
            ) { session ->
                val current = findEntry(session.database.content.group, uuid)
                    ?: throw ActiveVaultEntryMissing(uuid)
                val removeFields = buildSet {
                    addAll(ActiveVaultContentFields.removeFieldsFor(draft))
                    if (draft.kind == ActiveVaultWritableKind.PASSWORD) {
                        val allUrls = if (draft.url.isNotBlank() || draft.additionalUrls.isNotEmpty()) {
                            listOf(draft.url) + draft.additionalUrls
                        } else {
                            emptyList()
                        }
                        val urlFields = KeePassUrlCodec.toKeePassFields(allUrls).toMap()
                        val oldAdditionalUrlKeys = current.customFieldValues().keys.filter { KeePassUrlCodec.isAdditionalUrlField(it) }
                        addAll(oldAdditionalUrlKeys - urlFields.keys)
                    }
                }
                val fieldsToWrite = ActiveVaultContentFields.updateFields(draft)
                if (draft.kind == ActiveVaultWritableKind.PASSWORD) {
                    // Derive the expected result from this exact mutation plan:
                    // remove first, then putAll. Generated OTP and payload
                    // fields are therefore included instead of being missed.
                    val resultingFields = buildMap {
                        current.fields.forEach { (name, value) ->
                            if (name !in removeFields) put(name, value.content)
                        }
                        fieldsToWrite.forEach { (name, value) ->
                            put(name, value.content)
                        }
                    }
                    preservedCustomFields = resultingFields.filterKeys { it !in STANDARD_FIELD_NAMES }
                }
                val updated = KeePassNativeManagement.updateEntryFields(
                    database = session.database,
                    entryUuid = uuid,
                    fields = fieldsToWrite,
                    removeFields = removeFields,
                )
                // An explicit group target is honoured; a blank path keeps the
                // entry where it is. The current path is supplied by the
                // editor, so a plain edit is a no-op relocation.
                val targetGroupUuid = draft.groupPath?.let {
                    resolveTargetGroupUuid(session.database.content.group, it)
                }
                val relocated = if (targetGroupUuid != null) {
                    KeePassNativeManagement.moveEntries(
                        database = updated,
                        entryUuids = setOf(uuid),
                        targetGroupUuid = targetGroupUuid,
                    )
                } else {
                    updated
                }
                KdbxMutationPlan(
                    updatedDatabase = relocated,
                    result = uuid,
                    contentCommit = KdbxContentCommitDescriptor.update(
                        kind = draft.kind.toKdbxContentKind(),
                        databaseId = lease.databaseId,
                        nativeUuid = uuid.toString(),
                    ),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return error.toMutationCommit(lease.databaseId)
        }

        return when (val outcome = commit.outcome) {
            is KdbxWriteOutcome.Committed -> {
                readBack(
                    databaseId = lease.databaseId,
                    sourceRevision = outcome.revision.sha256,
                    expectedUuid = uuid.toString(),
                    expectedDraft = draft,
                    expectedCustomFields = preservedCustomFields,
                    deleted = false,
                ) ?: return ActiveVaultMutationCommit.DurableNeedsRecovery(
                    databaseId = lease.databaseId,
                    sourceRevision = outcome.revision.sha256,
                    cause = "read-back-verification-failed",
                )
            }

            is KdbxWriteOutcome.DurableNeedsRecovery ->
                ActiveVaultMutationCommit.DurableNeedsRecovery(
                    databaseId = lease.databaseId,
                    sourceRevision = outcome.revision.sha256,
                    cause = outcome.cause.javaClass.simpleName,
                )

            is KdbxWriteOutcome.Conflict -> ActiveVaultMutationCommit.NotCommitted(
                failure = ActiveVaultFailure.SourceChanged,
                cause = "revision-conflict",
            )

            KdbxWriteOutcome.NoChange -> ActiveVaultMutationCommit.NotCommitted(
                failure = ActiveVaultFailure.WriteUnavailable,
                cause = "no-change",
            )

            is KdbxWriteOutcome.NotCommitted -> outcome.cause.toMutationCommit(lease.databaseId)
        }
    }

    override suspend fun deleteRoot(
        lease: ActiveVaultLease,
        nativeUuid: String,
    ): ActiveVaultMutationCommit {
        val uuid = nativeUuid.toNativeUuid() ?: return ActiveVaultMutationCommit.NotCommitted(
            ActiveVaultFailure.EntryNotFound,
            "entry-not-found",
        )
        val deleteMode = if (runCatching { trashEnabled() }.getOrDefault(true)) {
            KeePassNativeDeleteMode.RECYCLE_BIN
        } else {
            KeePassNativeDeleteMode.PERMANENT
        }
        val commit = try {
            val override = credentialOverride()
            writer.commit(
                databaseId = lease.databaseId,
                expectedRevisionToken = lease.sourceRevision,
                passwordOverride = override?.password,
                keyFileBytesOverride = override?.keyFileBytes,
            ) { session ->
                if (findEntry(session.database.content.group, uuid) == null) {
                    throw ActiveVaultEntryMissing(uuid)
                }
                val updated = KeePassNativeManagement.deleteEntries(
                    database = session.database,
                    entryUuids = setOf(uuid),
                    mode = deleteMode,
                )
                KdbxMutationPlan(updatedDatabase = updated, result = true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return error.toMutationCommit(lease.databaseId)
        }

        return when (val outcome = commit.outcome) {
            is KdbxWriteOutcome.Committed -> {
                readBack(
                    databaseId = lease.databaseId,
                    sourceRevision = outcome.revision.sha256,
                    expectedUuid = uuid.toString(),
                    expectedDraft = null,
                    expectedCustomFields = null,
                    deleted = true,
                ) ?: return ActiveVaultMutationCommit.DurableNeedsRecovery(
                    databaseId = lease.databaseId,
                    sourceRevision = outcome.revision.sha256,
                    cause = "read-back-verification-failed",
                )
            }

            is KdbxWriteOutcome.DurableNeedsRecovery ->
                ActiveVaultMutationCommit.DurableNeedsRecovery(
                    databaseId = lease.databaseId,
                    sourceRevision = outcome.revision.sha256,
                    cause = outcome.cause.javaClass.simpleName,
                )

            is KdbxWriteOutcome.Conflict -> ActiveVaultMutationCommit.NotCommitted(
                failure = ActiveVaultFailure.SourceChanged,
                cause = "revision-conflict",
            )

            KdbxWriteOutcome.NoChange -> ActiveVaultMutationCommit.NotCommitted(
                failure = ActiveVaultFailure.WriteUnavailable,
                cause = "no-change",
            )

            is KdbxWriteOutcome.NotCommitted -> outcome.cause.toMutationCommit(lease.databaseId)
        }
    }

    override suspend fun commitOtpBindingTransition(
        lease: ActiveVaultLease,
        targetUuid: String?,
        targetDraft: ActiveVaultPasswordDraft,
        sourceUuid: String?,
        sourceClearDraft: ActiveVaultPasswordDraft?,
    ): ActiveVaultMutationCommit {
        val parsedTargetUuid = if (targetUuid != null) {
            targetUuid.toNativeUuid() ?: return ActiveVaultMutationCommit.NotCommitted(
                ActiveVaultFailure.EntryNotFound,
                "target-entry-not-found",
            )
        } else {
            UUID.randomUUID()
        }
        val parsedSourceUuid = if (sourceUuid != null) {
            sourceUuid.toNativeUuid() ?: return ActiveVaultMutationCommit.NotCommitted(
                ActiveVaultFailure.EntryNotFound,
                "source-entry-not-found",
            )
        } else {
            null
        }
        val deleteMode = if (runCatching { trashEnabled() }.getOrDefault(true)) {
            KeePassNativeDeleteMode.RECYCLE_BIN
        } else {
            KeePassNativeDeleteMode.PERMANENT
        }
        var preservedTargetCustomFields: Map<String, String>? = null
        var preservedSourceCustomFields: Map<String, String>? = null

        val commit = try {
            val override = credentialOverride()
            writer.commit(
                databaseId = lease.databaseId,
                expectedRevisionToken = lease.sourceRevision,
                passwordOverride = override?.password,
                keyFileBytesOverride = override?.keyFileBytes,
            ) { session ->
                var working = session.database
                // 1. Apply target mutation (update existing password with OTP, or create standalone TOTP).
                working = if (targetUuid != null) {
                    val current = findEntry(working.content.group, parsedTargetUuid)
                        ?: throw ActiveVaultEntryMissing(parsedTargetUuid)
                    val removeFields = buildRemoveFields(current, targetDraft)
                    val fieldsToWrite = ActiveVaultContentFields.updateFields(targetDraft)
                    if (targetDraft.kind == ActiveVaultWritableKind.PASSWORD) {
                        preservedTargetCustomFields = expectedCustomFields(current, removeFields, fieldsToWrite)
                    }
                    val updated = KeePassNativeManagement.updateEntryFields(
                        database = working,
                        entryUuid = parsedTargetUuid,
                        fields = fieldsToWrite,
                        removeFields = removeFields,
                    )
                    val targetGroupUuid = targetDraft.groupPath?.let {
                        resolveTargetGroupUuid(working.content.group, it)
                    }
                    if (targetGroupUuid != null) {
                        KeePassNativeManagement.moveEntries(
                            database = updated,
                            entryUuids = setOf(parsedTargetUuid),
                            targetGroupUuid = targetGroupUuid,
                        )
                    } else {
                        updated
                    }
                } else {
                    val createDraft = ActiveVaultCreateDraft(
                        kind = targetDraft.kind,
                        title = targetDraft.title,
                        userName = targetDraft.userName,
                        password = targetDraft.password,
                        url = targetDraft.url,
                        additionalUrls = targetDraft.additionalUrls,
                        notes = targetDraft.notes,
                        groupPath = targetDraft.groupPath,
                        appName = targetDraft.appName,
                        appPackageName = targetDraft.appPackageName,
                        customIconUuid = targetDraft.customIconUuid,
                        customFields = targetDraft.customFields,
                        otp = targetDraft.otp,
                        secureItem = targetDraft.secureItem,
                        favorite = targetDraft.favorite ?: false,
                    )
                    val targetGroupUuid = resolveTargetGroupUuid(
                        root = working.content.group,
                        groupPath = createDraft.groupPath,
                    )
                    KeePassNativeManagement.createEntry(
                        database = working,
                        targetGroupUuid = targetGroupUuid,
                        fields = ActiveVaultContentFields.createFields(createDraft),
                        entryUuid = parsedTargetUuid,
                        customIconUuid = createDraft.customIconUuid?.toNativeUuid(),
                    )
                }

                // 2. Apply source cleanup in the same KDBX transaction.
                if (parsedSourceUuid != null) {
                    val sourceEntry = findEntry(working.content.group, parsedSourceUuid)
                        ?: throw ActiveVaultEntryMissing(parsedSourceUuid)
                    working = if (sourceClearDraft != null) {
                        val removeFields = buildRemoveFields(sourceEntry, sourceClearDraft)
                        val fieldsToWrite = ActiveVaultContentFields.updateFields(sourceClearDraft)
                        if (sourceClearDraft.kind == ActiveVaultWritableKind.PASSWORD) {
                            preservedSourceCustomFields = expectedCustomFields(sourceEntry, removeFields, fieldsToWrite)
                        }
                        KeePassNativeManagement.updateEntryFields(
                            database = working,
                            entryUuid = parsedSourceUuid,
                            fields = fieldsToWrite,
                            removeFields = removeFields,
                        )
                    } else {
                        KeePassNativeManagement.deleteEntries(
                            database = working,
                            entryUuids = setOf(parsedSourceUuid),
                            mode = deleteMode,
                        )
                    }
                }

                KdbxMutationPlan(
                    updatedDatabase = working,
                    result = parsedTargetUuid,
                    contentCommit = if (targetUuid == null) {
                        KdbxContentCommitDescriptor.create(
                            kind = targetDraft.kind.toKdbxContentKind(),
                            databaseId = lease.databaseId,
                            nativeUuid = parsedTargetUuid.toString(),
                        )
                    } else {
                        KdbxContentCommitDescriptor.update(
                            kind = targetDraft.kind.toKdbxContentKind(),
                            databaseId = lease.databaseId,
                            nativeUuid = parsedTargetUuid.toString(),
                        )
                    },
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return error.toMutationCommit(lease.databaseId)
        }

        return when (val outcome = commit.outcome) {
            is KdbxWriteOutcome.Committed -> {
                val revision = outcome.revision.sha256
                val snapshot = readSnapshot(lease.databaseId, revision)
                    ?: return ActiveVaultMutationCommit.DurableNeedsRecovery(
                        databaseId = lease.databaseId,
                        sourceRevision = revision,
                        cause = "read-back-verification-failed",
                    )
                val targetMatches = snapshot.matching(parsedTargetUuid.toString())
                if (targetMatches.size != 1 ||
                    !ActiveVaultContentFields.verify(targetMatches.single(), targetDraft) ||
                    (preservedTargetCustomFields != null &&
                        targetMatches.single().customFields != preservedTargetCustomFields)
                ) {
                    return ActiveVaultMutationCommit.DurableNeedsRecovery(
                        databaseId = lease.databaseId,
                        sourceRevision = revision,
                        cause = "read-back-verification-failed",
                    )
                }
                if (parsedSourceUuid != null) {
                    val sourceId = parsedSourceUuid.toString()
                    if (sourceClearDraft == null) {
                        if (snapshot.matching(sourceId).any { entry -> !entry.isInRecycleBin }) {
                            return ActiveVaultMutationCommit.DurableNeedsRecovery(
                                databaseId = lease.databaseId,
                                sourceRevision = revision,
                                cause = "read-back-verification-failed",
                            )
                        }
                    } else {
                        val sourceMatches = snapshot.matching(sourceId)
                        if (sourceMatches.size != 1 ||
                            !ActiveVaultContentFields.verify(sourceMatches.single(), sourceClearDraft) ||
                            (preservedSourceCustomFields != null &&
                                sourceMatches.single().customFields != preservedSourceCustomFields)
                        ) {
                            return ActiveVaultMutationCommit.DurableNeedsRecovery(
                                databaseId = lease.databaseId,
                                sourceRevision = revision,
                                cause = "read-back-verification-failed",
                            )
                        }
                    }
                }
                ActiveVaultMutationCommit.Committed(
                    databaseId = lease.databaseId,
                    sourceRevision = revision,
                    nativeUuid = parsedTargetUuid.toString(),
                    entries = snapshot.entries,
                )
            }

            is KdbxWriteOutcome.DurableNeedsRecovery ->
                ActiveVaultMutationCommit.DurableNeedsRecovery(
                    databaseId = lease.databaseId,
                    sourceRevision = outcome.revision.sha256,
                    cause = outcome.cause.javaClass.simpleName,
                )

            is KdbxWriteOutcome.Conflict -> ActiveVaultMutationCommit.NotCommitted(
                failure = ActiveVaultFailure.SourceChanged,
                cause = "revision-conflict",
            )

            KdbxWriteOutcome.NoChange -> ActiveVaultMutationCommit.NotCommitted(
                failure = ActiveVaultFailure.WriteUnavailable,
                cause = "no-change",
            )

            is KdbxWriteOutcome.NotCommitted -> outcome.cause.toMutationCommit(lease.databaseId)
        }
    }

    private fun buildRemoveFields(
        current: Entry,
        draft: ActiveVaultPasswordDraft,
    ): Set<String> = buildSet {
        addAll(ActiveVaultContentFields.removeFieldsFor(draft))
        if (draft.kind == ActiveVaultWritableKind.PASSWORD) {
            val allUrls = if (draft.url.isNotBlank() || draft.additionalUrls.isNotEmpty()) {
                listOf(draft.url) + draft.additionalUrls
            } else {
                emptyList()
            }
            val urlFields = KeePassUrlCodec.toKeePassFields(allUrls).toMap()
            val oldAdditionalUrlKeys = current.customFieldValues().keys.filter {
                KeePassUrlCodec.isAdditionalUrlField(it)
            }
            addAll(oldAdditionalUrlKeys - urlFields.keys)
        }
    }

    private fun expectedCustomFields(
        current: Entry,
        removeFields: Set<String>,
        fieldsToWrite: Map<String, app.keemobile.kotpass.models.EntryValue>,
    ): Map<String, String> = buildMap {
        current.fields.forEach { (name, value) ->
            if (name !in removeFields) put(name, value.content)
        }
        fieldsToWrite.forEach { (name, value) ->
            put(name, value.content)
        }
    }.filterKeys { it !in STANDARD_FIELD_NAMES }

    override suspend fun committedSnapshot(
        databaseId: Long,
        sourceRevision: String,
    ): ActiveVaultCommittedSnapshot? {
        // Never retain a decoded snapshot past the write call: the authority
        // owns the live snapshot and drops it on lock.
        return readSnapshot(databaseId, sourceRevision)
    }

    private suspend fun readBack(
        databaseId: Long,
        sourceRevision: String,
        expectedUuid: String?,
        expectedDraft: ActiveVaultPasswordDraft?,
        expectedCustomFields: Map<String, String>?,
        deleted: Boolean,
    ): ActiveVaultMutationCommit.Committed? {
        val snapshot = readSnapshot(databaseId, sourceRevision) ?: return null
        if (deleted) {
            // A recycled entry is deleted from the active view even though it
            // still exists inside the KDBX recycle-bin group.
            if (expectedUuid != null &&
                snapshot.matching(expectedUuid).any { entry -> !entry.isInRecycleBin }
            ) {
                return null
            }
            return ActiveVaultMutationCommit.Committed(
                databaseId = databaseId,
                sourceRevision = sourceRevision,
                nativeUuid = null,
                entries = snapshot.entries,
            )
        }
        val uuid = expectedUuid ?: return null
        val matches = snapshot.matching(uuid)
        if (matches.size != 1) return null
        val entry = matches.single()
        if (expectedDraft != null && !ActiveVaultContentFields.verify(entry, expectedDraft)) return null
        if (expectedCustomFields != null && entry.customFields != expectedCustomFields) return null
        return ActiveVaultMutationCommit.Committed(
            databaseId = databaseId,
            sourceRevision = sourceRevision,
            nativeUuid = uuid,
            entries = snapshot.entries,
        )
    }

    private suspend fun readSnapshot(
        databaseId: Long,
        sourceRevision: String,
    ): ActiveVaultCommittedSnapshot? {
        // Prefer the post-commit verified session cached by writer.commit() so we do not
        // discard kdfPreparationManager or re-run a full KDF on every write. Only invalidate
        // and reopen from disk if the cached revision does not match the committed artifact.
        val override = credentialOverride()
        var session = writer.openNativeSession(
            databaseId = databaseId,
            passwordOverride = override?.password,
            keyFileBytesOverride = override?.keyFileBytes,
        ).getOrNull()
        if (session == null || session.sourceRevision.sha256 != sourceRevision) {
            writer.invalidateCache(databaseId)
            session = writer.openNativeSession(
                databaseId = databaseId,
                passwordOverride = override?.password,
                keyFileBytesOverride = override?.keyFileBytes,
            ).getOrNull() ?: return null
        }
        if (session.sourceRevision.sha256 != sourceRevision) return null
        val entries = ActiveVaultEntryMapper.flatten(session.database, databaseId)
        return ActiveVaultCommittedSnapshot(
            databaseId = databaseId,
            sourceRevision = session.sourceRevision.sha256,
            entries = entries,
        )
    }

    private fun Entry.customFieldValues(): Map<String, String> =
        fields.entries
            .filter { (name, _) -> name !in STANDARD_FIELD_NAMES }
            .associate { (name, value) -> name to value.content }

    private companion object {
        val STANDARD_FIELD_NAMES = setOf("Title", "UserName", "Password", "URL", "Notes")
    }

    private fun findEntry(group: Group, uuid: UUID): Entry? {
        group.entries.firstOrNull { entry -> entry.uuid == uuid }?.let { return it }
        group.groups.forEach { child ->
            findEntry(child, uuid)?.let { return it }
        }
        return null
    }

    /**
     * Resolves an entry-style group path (which includes the root group name)
     * to a native group UUID. A missing target fails the write instead of
     * silently placing the entry in the root group.
     */
    private fun resolveTargetGroupUuid(root: Group, groupPath: String?): UUID {
        val segments = groupPath
            ?.trim()
            ?.trim('/')
            ?.split('/')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: return root.uuid
        var current = root
        segments.forEachIndexed { index, segment ->
            if (index == 0 && segment == root.name) return@forEachIndexed
            current = current.groups.firstOrNull { it.name == segment }
                ?: throw IllegalArgumentException("KeePass target group not found: $groupPath")
        }
        return current.uuid
    }

    private fun String.toNativeUuid(): UUID? =
        runCatching { UUID.fromString(trim()) }.getOrNull()

    private fun Throwable.toCreateCommit(databaseId: Long): ActiveVaultCreateCommit {
        val mapped = toMutationCommit(databaseId)
        return when (mapped) {
            is ActiveVaultMutationCommit.NotCommitted ->
                ActiveVaultCreateCommit.NotCommitted(mapped.failure, mapped.cause)
            is ActiveVaultMutationCommit.DurableNeedsRecovery ->
                ActiveVaultCreateCommit.DurableNeedsRecovery(
                    databaseId = databaseId,
                    nativeUuid = null,
                    sourceRevision = mapped.sourceRevision.orEmpty(),
                    cause = mapped.cause,
                )
            is ActiveVaultMutationCommit.Committed -> ActiveVaultCreateCommit.NotCommitted(
                ActiveVaultFailure.WriteUnavailable,
                "unexpected-commit",
            )
        }
    }

    private fun Throwable.toMutationCommit(databaseId: Long): ActiveVaultMutationCommit {
        val failure = toMutationFailure()
        return ActiveVaultMutationCommit.NotCommitted(
            failure = failure.first,
            cause = failure.second ?: javaClass.simpleName,
        )
    }

    private fun Throwable.toMutationFailure(): Pair<ActiveVaultFailure, String?> {
        val root = rootCause()
        if (this is ActiveVaultEntryMissing || root is ActiveVaultEntryMissing) {
            return ActiveVaultFailure.EntryNotFound to "entry-not-found"
        }
        if (root is IllegalArgumentException) {
            return ActiveVaultFailure.InvalidRequest to "invalid-request"
        }
        if (root is KeePassDatabaseReadOnlyException) {
            return ActiveVaultFailure.ReadOnly to "read-only-policy"
        }
        if (root is KeePassSourceChangedException) {
            return ActiveVaultFailure.SourceChanged to "source-changed"
        }
        if (root is KeePassOperationException) {
            return when (root.code) {
                KeePassErrorCode.DATABASE_READ_ONLY ->
                    ActiveVaultFailure.ReadOnly to root.code.name
                KeePassErrorCode.INVALID_CREDENTIAL,
                KeePassErrorCode.KEY_FILE_UNAVAILABLE,
                KeePassErrorCode.URI_PERMISSION_DENIED ->
                    ActiveVaultFailure.InvalidRequest to root.code.name
                else -> ActiveVaultFailure.WriteUnavailable to root.code.name
            }
        }
        val message = (root.message ?: message ?: "").lowercase()
        if (message.contains("source changed") || message.contains("conflict")) {
            return ActiveVaultFailure.SourceChanged to "source-changed"
        }
        return ActiveVaultFailure.WriteUnavailable to root.javaClass.simpleName
    }
}

private class ActiveVaultEntryMissing(val uuid: UUID) : IllegalStateException(
    "KeePass entry is missing from the committed source"
)

/**
 * Metadata-only legacy state adapter for the active database.
 *
 * It reads the registration row, a preference key-presence flag and recoverable
 * write-intent metadata. It never decrypts a registration credential, reads a
 * business row, or replays/clears recovery material.
 */
internal class ActiveVaultProductionLegacyStateSource(
    private val application: Application,
) : ActiveVaultLegacyStateSource {
    override suspend fun snapshot(databaseId: Long): ActiveVaultLegacyStateSnapshot {
        val database = PasswordDatabase.getDatabase(application)
        val row = runCatching {
            database.localKeePassDatabaseDao().getDatabaseById(databaseId)
        }.getOrNull() ?: return ActiveVaultLegacyStateSnapshot(databaseId)

        val pendingTransition = runCatching {
            KeePassCredentialTransitionStore(application).hasPending(databaseId)
        }.getOrDefault(true)
        val incompleteRecovery = runCatching {
            database.keepassWriteRecoveryDao()
                .getRecoverableIntents(databaseId)
                .isNotEmpty()
        }.getOrDefault(true)

        return ActiveVaultLegacyStateSnapshot(
            databaseId = databaseId,
            legacyRoomBusinessRows = 0,
            legacyRoomCipherRows = 0,
            legacyLocalEntries = 0,
            legacyRegistrationCredential = !row.encryptedPassword.isNullOrBlank(),
            pendingCredentialTransition = pendingTransition,
            incompleteWriteRecovery = incompleteRecovery,
        )
    }
}

