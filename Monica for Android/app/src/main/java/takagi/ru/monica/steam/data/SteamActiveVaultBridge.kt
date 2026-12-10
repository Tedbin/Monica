package takagi.ru.monica.steam.data

import android.util.Log
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.modifiers.modifyParentGroup
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group
import java.io.FilterInputStream
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import takagi.ru.monica.data.FeatureFlags
import takagi.ru.monica.keepass.ActiveVaultAttachmentRevokedException
import takagi.ru.monica.keepass.ActiveVaultAttachmentReader
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultEntryMapper
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultReadMutationGate
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.KdbxMutationPlan
import takagi.ru.monica.keepass.KdbxWriteOutcome
import takagi.ru.monica.keepass.KdbxWriteSessionPort
import takagi.ru.monica.keepass.KeePassDatabaseReadOnlyException
import takagi.ru.monica.keepass.KeePassNativeDeleteMode
import takagi.ru.monica.keepass.KeePassNativeManagement
import takagi.ru.monica.keepass.KeePassSourceChangedException
import takagi.ru.monica.keepass.KeePassEntryGroupRelocator
import takagi.ru.monica.keepass.VaultContentWriteService
import takagi.ru.monica.keepass.VaultSession
import takagi.ru.monica.keepass.VaultSteamWritePort
import takagi.ru.monica.keepass.VaultWriteChange
import takagi.ru.monica.keepass.VaultWriteIntent
import takagi.ru.monica.keepass.VaultWriteOutcome
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.retryable
import takagi.ru.monica.steam.importer.SteamMaFileBackupCodec
import takagi.ru.monica.steam.importer.SteamMaFilePayload
import takagi.ru.monica.utils.KeePassErrorCode
import takagi.ru.monica.utils.KeePassOperationException
import takagi.ru.monica.utils.rootCause

/**
 * KDX-13 production binding for Steam account content.
 *
 * In single-vault mode the active KDBX session is the only source. Loading
 * reads marked entries and maFile attachments through lease-bound streams.
 * Saving and token refresh use the existing KDBX writer with the live lease
 * revision, then re-read the committed artifact and rebase the authority.
 *
 * There is deliberately no SteamDatabase, Room projection, preference cache or
 * device-compatible encrypted fallback on these paths.
 */
internal object SteamActiveVaultBridge {
    private val loader = SteamVaultAccountLoader()

    fun isSingleVaultMode(): Boolean = !FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE

    fun snapshot(vault: VaultSession = ActiveVaultRuntime): SteamVaultSessionState {
        val live = vault.hasActiveSession()
        val session = vault.currentSessionSnapshot()
        if (!live || session == null) return SteamVaultSessionState.Locked
        return SteamVaultSessionState(
            live = true,
            databaseId = session.databaseId,
            readOnly = session.readOnly || vault.activeSessionReadOnly(),
        )
    }

    fun hasLiveSession(vault: VaultSession = ActiveVaultRuntime): Boolean = snapshot(vault).live

    fun readOnly(vault: VaultSession = ActiveVaultRuntime): Boolean = snapshot(vault).readOnly

    fun currentDatabaseId(vault: VaultSession = ActiveVaultRuntime): Long? =
        snapshot(vault).databaseId

    suspend fun loadAccounts(
        expectedDatabaseId: Long? = null,
        vault: VaultSession = ActiveVaultRuntime,
    ): SteamVaultLoadResult {
        val state = snapshot(vault)
        Log.i(
            "SteamVaultDiag",
            "loadAccounts begin expected=$expectedDatabaseId live=${state.live} " +
                "db=${state.databaseId} readOnly=${state.readOnly}",
        )
        SteamVaultAccessPolicy.loadRejection(state, expectedDatabaseId)?.let { failure ->
            Log.i("SteamVaultDiag", "loadAccounts rejected=$failure")
            return SteamVaultLoadResult.Failure(failure)
        }
        val lease = when (val granted = vault.requestHomeLease()) {
            is ActiveVaultLeaseResult.Granted -> granted.lease
            is ActiveVaultLeaseResult.Failed -> {
                Log.i("SteamVaultDiag", "loadAccounts homeLease failed=${granted.failure}")
                return SteamVaultLoadResult.Failure(granted.failure.toSteamFailure())
            }
        }
        if (expectedDatabaseId != null && lease.databaseId != expectedDatabaseId) {
            Log.i("SteamVaultDiag", "loadAccounts crossVault leaseDb=${lease.databaseId}")
            return SteamVaultLoadResult.Failure(SteamVaultAccessFailure.CrossVaultRejected)
        }
        val entries = when (val listed = ActiveVaultRuntime.list(lease)) {
            is ActiveVaultReadResult.Failure -> {
                Log.i("SteamVaultDiag", "loadAccounts list failed=${listed.failure}")
                return SteamVaultLoadResult.Failure(listed.failure.toSteamFailure())
            }
            is ActiveVaultReadResult.Success -> listed.value
        }
        Log.i("SteamVaultDiag", "loadAccounts listed entries=${entries.size}")
        val reader = vault.attachmentReader()
            ?: return SteamVaultLoadResult.Failure(SteamVaultAccessFailure.Locked)
        val loaded = loader.load(
            databaseId = lease.databaseId,
            entries = entries,
            openAttachment = { entryUuid, attachmentId ->
                reader.openVaultBoundStream(lease, entryUuid, attachmentId)
            },
        )
        Log.i(
            "SteamVaultDiag",
            "loadAccounts loader result=" + when (loaded) {
                is SteamVaultLoadResult.Loaded -> "Loaded records=${loaded.records.size}"
                is SteamVaultLoadResult.Failure -> "Failure ${loaded.failure}"
            },
        )
        if (loaded is SteamVaultLoadResult.Failure) return loaded

        // Do not publish a list that a lock/switch/revision change invalidated
        // while attachments were being streamed.
        when (val status = vault.leaseStatus(lease)) {
            is ActiveVaultReadResult.Failure ->
                return SteamVaultLoadResult.Failure(status.failure.toSteamFailure())
            is ActiveVaultReadResult.Success -> Unit
        }
        val current = snapshot(vault)
        if (!current.live || current.databaseId != lease.databaseId) {
            return SteamVaultLoadResult.Failure(
                if (current.live) SteamVaultAccessFailure.CrossVaultRejected
                else SteamVaultAccessFailure.Locked
            )
        }
        val records = (loaded as SteamVaultLoadResult.Loaded).records
        return SteamVaultLoadResult.Loaded(
            databaseId = lease.databaseId,
            readOnly = current.readOnly,
            records = records,
        )
    }

    suspend fun upsert(
        databaseId: Long,
        existingEntryUuid: String?,
        groupPath: String?,
        account: SteamAccount,
        vault: VaultSession = ActiveVaultRuntime,
    ): VaultWriteOutcome {
        val payload = SteamVaultWritePayload(
            existingEntryUuid = existingEntryUuid,
            groupPath = groupPath,
            account = account,
        )
        val module = VaultContentWriteService(vault)
        return if (existingEntryUuid == null) {
            module.create(VaultWriteIntent.Create.SteamAccount(databaseId, payload))
        } else {
            module.update(VaultWriteIntent.Update.SteamAccount(databaseId, payload))
        }
    }

    suspend fun upsertPayload(
        databaseId: Long,
        payload: SteamMaFilePayload,
        existingEntryUuid: String? = null,
        existingAccount: SteamAccount? = null,
        groupPath: String? = null,
        vault: VaultSession = ActiveVaultRuntime,
    ): VaultWriteOutcome {
        val account = payload.toVaultAccount(
            id = existingAccount?.id ?: 0L,
            existing = existingAccount,
        )
        return upsert(
            databaseId = databaseId,
            existingEntryUuid = existingEntryUuid,
            groupPath = groupPath,
            account = account,
            vault = vault,
        )
    }

    suspend fun delete(
        databaseId: Long,
        entryUuid: String,
        groupPath: String?,
        vault: VaultSession = ActiveVaultRuntime,
    ): VaultWriteOutcome =
        VaultContentWriteService(vault).delete(
            VaultWriteIntent.Delete.SteamAccount(databaseId, entryUuid),
        )

}

private fun ActiveVaultAttachmentReader.openVaultBoundStream(
    lease: ActiveVaultLease,
    entryUuid: String,
    attachmentId: String,
): InputStream {
    val content = when (val opened = open(lease, entryUuid, attachmentId)) {
        is ActiveVaultReadResult.Failure ->
            throw SteamVaultAccessRevokedException(opened.failure.toSteamFailure())
        is ActiveVaultReadResult.Success -> opened.value
    }
    val stream = try {
        content.openStream()
    } catch (revoked: ActiveVaultAttachmentRevokedException) {
        throw SteamVaultAccessRevokedException(revoked.failure.toSteamFailure())
    }
    return VaultBoundInputStream(stream)
}

private class VaultBoundInputStream(
    delegate: InputStream,
) : FilterInputStream(delegate) {
    override fun read(): Int = convert { super.read() }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        convert { super.read(buffer, offset, length) }

    private inline fun convert(block: () -> Int): Int = try {
        block()
    } catch (revoked: ActiveVaultAttachmentRevokedException) {
        throw SteamVaultAccessRevokedException(revoked.failure.toSteamFailure())
    }
}

private object SteamActiveVaultKdbxWriter {
    suspend fun upsert(
        vault: VaultSession,
        lease: ActiveVaultLease,
        payload: SteamVaultWritePayload,
    ): SteamVaultWriteResult {
        val credential = vault.kdbxAccess()?.credentialForInFlightWrite()
            ?: return SteamVaultWriteResult.Rejected(SteamVaultAccessFailure.Locked)
        val service = service(vault) ?: return SteamVaultWriteResult.Rejected(
            SteamVaultAccessFailure.Unavailable
        )
        val uuid = payload.existingEntryUuid?.toUuid() ?: UUID.randomUUID()
        val fileName = SteamExternalMaFileContract.attachmentFileName(payload.account)
        val bytes = SteamMaFileBackupCodec.encode(payload.account).toByteArray(Charsets.UTF_8)
        if (!SteamExternalMaFileContract.isValidMaFileSize(bytes.size)) {
            bytes.fill(0)
            return SteamVaultWriteResult.Rejected(
                SteamVaultAccessFailure.WriteFailed,
                "mafile-size-rejected",
            )
        }
        val expectedAttachmentId = steamMaFileExpectedAttachmentId(bytes, fileName)

        // The read-back and rebase must observe the same protected window as
        // the commit; otherwise a concurrent read sees the new on-disk
        // revision while the live session still holds the old one.
        ActiveVaultReadMutationGate.begin()
        try {
            val commit = try {
                service.commit(
                    databaseId = lease.databaseId,
                    expectedRevisionToken = lease.sourceRevision,
                    passwordOverride = credential.password,
                    keyFileBytesOverride = credential.keyFileBytes,
                ) { session ->
                    val updated = applyAccount(
                        database = session.database,
                        entryUuid = uuid,
                        payload = payload,
                        fileName = fileName,
                        bytes = bytes,
                    )
                    KdbxMutationPlan(updatedDatabase = updated, result = uuid)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                return SteamVaultWriteResult.Rejected(error.toAccessFailure())
            } finally {
                bytes.fill(0)
            }

            return when (val outcome = commit.outcome) {
                is KdbxWriteOutcome.Committed ->
                    verifyUpsert(vault, lease, outcome.revision.sha256, uuid, expectedAttachmentId, payload)

                is KdbxWriteOutcome.DurableNeedsRecovery ->
                    SteamVaultWriteResult.DurableNeedsRecovery(
                        databaseId = lease.databaseId,
                        sourceRevision = outcome.revision.sha256,
                        cause = outcome.cause.javaClass.simpleName,
                    )

                is KdbxWriteOutcome.Conflict -> SteamVaultWriteResult.Rejected(
                    SteamVaultAccessFailure.SourceChanged,
                    "revision-conflict",
                )

                KdbxWriteOutcome.NoChange ->
                    verifyUpsert(vault, lease, lease.sourceRevision, uuid, expectedAttachmentId, payload)

                is KdbxWriteOutcome.NotCommitted -> SteamVaultWriteResult.Rejected(
                    outcome.cause.toAccessFailure(),
                    outcome.cause.javaClass.simpleName,
                )
            }
        } finally {
            ActiveVaultReadMutationGate.end()
        }
    }

    suspend fun delete(
        vault: VaultSession,
        lease: ActiveVaultLease,
        entryUuid: String,
    ): SteamVaultWriteResult {
        val credential = vault.kdbxAccess()?.credentialForInFlightWrite()
            ?: return SteamVaultWriteResult.Rejected(SteamVaultAccessFailure.Locked)
        val service = service(vault) ?: return SteamVaultWriteResult.Rejected(
            SteamVaultAccessFailure.Unavailable
        )
        val uuid = entryUuid.toUuid() ?: return SteamVaultWriteResult.Rejected(
            SteamVaultAccessFailure.WriteFailed,
            "invalid-entry-uuid",
        )
        ActiveVaultReadMutationGate.begin()
        try {
            val commit = try {
                service.commit(
                    databaseId = lease.databaseId,
                    expectedRevisionToken = lease.sourceRevision,
                    passwordOverride = credential.password,
                    keyFileBytesOverride = credential.keyFileBytes,
                ) { session ->
                    if (findEntry(session.database.content.group, uuid) == null) {
                        throw SteamEntryMissingException(uuid)
                    }
                    val updated = KeePassNativeManagement.deleteEntries(
                        database = session.database,
                        entryUuids = setOf(uuid),
                        mode = KeePassNativeDeleteMode.PERMANENT,
                    )
                    KdbxMutationPlan(updatedDatabase = updated, result = true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                return SteamVaultWriteResult.Rejected(error.toAccessFailure())
            }

            return when (val outcome = commit.outcome) {
                is KdbxWriteOutcome.Committed ->
                    verifyDelete(vault, lease, outcome.revision.sha256, uuid)

                is KdbxWriteOutcome.DurableNeedsRecovery ->
                    SteamVaultWriteResult.DurableNeedsRecovery(
                        databaseId = lease.databaseId,
                        sourceRevision = outcome.revision.sha256,
                        cause = outcome.cause.javaClass.simpleName,
                    )

                is KdbxWriteOutcome.Conflict -> SteamVaultWriteResult.Rejected(
                    SteamVaultAccessFailure.SourceChanged,
                    "revision-conflict",
                )

                KdbxWriteOutcome.NoChange -> verifyDelete(vault, lease, lease.sourceRevision, uuid)

                is KdbxWriteOutcome.NotCommitted -> SteamVaultWriteResult.Rejected(
                    outcome.cause.toAccessFailure(),
                    outcome.cause.javaClass.simpleName,
                )
            }
        } finally {
            ActiveVaultReadMutationGate.end()
        }
    }

    private suspend fun verifyUpsert(
        vault: VaultSession,
        lease: ActiveVaultLease,
        revision: String,
        uuid: UUID,
        expectedAttachmentId: String,
        payload: SteamVaultWritePayload,
    ): SteamVaultWriteResult {
        val entries = readBack(vault, lease, revision) ?: return SteamVaultWriteResult.DurableNeedsRecovery(
            databaseId = lease.databaseId,
            sourceRevision = revision,
            cause = "read-back-unavailable",
        )
        val matches = entries.filter { it.uuid.equals(uuid.toString(), ignoreCase = true) }
        if (matches.size != 1) {
            return SteamVaultWriteResult.DurableNeedsRecovery(
                databaseId = lease.databaseId,
                sourceRevision = revision,
                cause = "read-back-entry-missing-or-ambiguous",
            )
        }
        val entry = matches.single()
        val markerOk = SteamExternalMaFileContract.isMarked(
            entry.customFields.map { (name, value) -> name to value }
        )
        val attachmentOk = entry.attachments.any { it.attachmentId == expectedAttachmentId }
        if (!markerOk || !attachmentOk) {
            return SteamVaultWriteResult.DurableNeedsRecovery(
                databaseId = lease.databaseId,
                sourceRevision = revision,
                cause = "read-back-steam-content-mismatch",
            )
        }
        return rebaseAndSave(vault, lease, revision, entries, entry, payload)
    }

    private suspend fun verifyDelete(
        vault: VaultSession,
        lease: ActiveVaultLease,
        revision: String,
        uuid: UUID,
    ): SteamVaultWriteResult {
        val entries = readBack(vault, lease, revision) ?: return SteamVaultWriteResult.DurableNeedsRecovery(
            databaseId = lease.databaseId,
            sourceRevision = revision,
            cause = "read-back-unavailable",
        )
        if (entries.any { it.uuid.equals(uuid.toString(), ignoreCase = true) }) {
            return SteamVaultWriteResult.DurableNeedsRecovery(
                databaseId = lease.databaseId,
                sourceRevision = revision,
                cause = "deleted-entry-still-present",
            )
        }
        val rebaseFailure = vault.rebaseAfterCommittedWrite(lease, revision, entries)
        if (rebaseFailure != null) {
            return SteamVaultWriteResult.DurableNeedsRecovery(
                databaseId = lease.databaseId,
                sourceRevision = revision,
                cause = "rebase-${rebaseFailure.name}",
            )
        }
        return SteamVaultWriteResult.Deleted(
            entryUuid = uuid.toString(),
            sourceRevision = revision,
        )
    }

    private suspend fun rebaseAndSave(
        vault: VaultSession,
        lease: ActiveVaultLease,
        revision: String,
        entries: List<ActiveVaultEntry>,
        entry: ActiveVaultEntry,
        payload: SteamVaultWritePayload,
    ): SteamVaultWriteResult {
        val rebaseFailure = vault.rebaseAfterCommittedWrite(lease, revision, entries)
        if (rebaseFailure != null) {
            return SteamVaultWriteResult.DurableNeedsRecovery(
                databaseId = lease.databaseId,
                sourceRevision = revision,
                cause = "rebase-${rebaseFailure.name}",
            )
        }
        return SteamVaultWriteResult.Saved(
            record = SteamKeePassAccountRecord(
                account = payload.account.copy(
                    id = SteamKeePassAccountStore.runtimeAccountId(
                        lease.databaseId,
                        entry.uuid,
                    ),
                    updatedAt = System.currentTimeMillis(),
                    storageFolderId = entry.groupPath,
                ),
                entryUuid = entry.uuid,
                groupPath = entry.groupPath,
            ),
            sourceRevision = revision,
        )
    }

    private suspend fun readBack(
        vault: VaultSession,
        lease: ActiveVaultLease,
        revision: String,
    ): List<ActiveVaultEntry>? {
        val credential = vault.kdbxAccess()?.credentialForInFlightWrite() ?: return null
        val service = service(vault) ?: return null
        service.invalidateCache(lease.databaseId)
        val session = service.openNativeSession(
            databaseId = lease.databaseId,
            passwordOverride = credential.password,
            keyFileBytesOverride = credential.keyFileBytes,
        ).getOrNull() ?: return null
        if (session.sourceRevision.sha256 != revision) return null
        return ActiveVaultEntryMapper.flatten(session.database, lease.databaseId)
    }

    private fun applyAccount(
        database: KeePassDatabase,
        entryUuid: UUID,
        payload: SteamVaultWritePayload,
        fileName: String,
        bytes: ByteArray,
    ): KeePassDatabase {
        val account = payload.account
        val title = account.displayName
            .ifBlank { account.accountName }
            .ifBlank { account.visibleSteamId }
            .ifBlank { "Steam" }
        val fields = mapOf(
            "Title" to EntryValue.Plain(title),
            "UserName" to EntryValue.Plain(account.accountName),
            "URL" to EntryValue.Plain("https://steamcommunity.com"),
            "Notes" to EntryValue.Plain(""),
            SteamExternalMaFileContract.MARKER_FIELD to
                EntryValue.Plain(SteamExternalMaFileContract.MARKER_VALUE),
        )
        val existing = findEntry(database.content.group, entryUuid)
        var updated = if (existing == null) {
            KeePassNativeManagement.createEntry(
                database = database,
                targetGroupUuid = database.content.group.uuid,
                fields = fields.toList(),
                entryUuid = entryUuid,
            )
        } else {
            existing.binaries
                .filter { SteamExternalMaFileContract.isMaFile(it.name) }
                .fold(
                    KeePassNativeManagement.updateEntryFields(
                        database = database,
                        entryUuid = entryUuid,
                        fields = fields,
                    )
                ) { current, reference ->
                    KeePassNativeManagement.deleteAttachment(
                        database = current,
                        entryUuid = entryUuid,
                        hash = reference.hash,
                        currentName = reference.name,
                    )
                }
        }
        updated = KeePassNativeManagement.addAttachment(
            database = updated,
            entryUuid = entryUuid,
            fileName = fileName,
            bytes = bytes,
            memoryProtection = true,
            compressed = true,
        )
        val segments = KeePassEntryGroupRelocator.normalizeTargetSegments(
            rootGroup = updated.content.group,
            groupPath = payload.groupPath,
        )
        if (segments.isNotEmpty()) {
            updated = updated.modifyParentGroup {
                val relocated = KeePassEntryGroupRelocator.updateOrMove(
                    rootGroup = this,
                    entryUuid = entryUuid,
                    targetGroupSegments = segments,
                    createMissingGroups = false,
                    update = { it },
                )
                check(relocated.found) { "Steam entry missing during group relocation" }
                check(relocated.targetFound) {
                    "Steam target group is missing: ${payload.groupPath}"
                }
                relocated.rootGroup
            }
        }
        return updated
    }

    private fun findEntry(group: Group, uuid: UUID): Entry? {
        group.entries.firstOrNull { it.uuid == uuid }?.let { return it }
        group.groups.forEach { child ->
            findEntry(child, uuid)?.let { return it }
        }
        return null
    }

    private fun String.toUuid(): UUID? =
        runCatching { UUID.fromString(trim()) }.getOrNull()

    private fun service(vault: VaultSession): KdbxWriteSessionPort? =
        vault.kdbxAccess()?.steamService()
}

private class SteamEntryMissingException(uuid: UUID) : IllegalStateException(
    "Steam entry is missing from the active KDBX: $uuid"
)

internal fun ActiveVaultFailure.toSteamFailure(): SteamVaultAccessFailure = when (this) {
    ActiveVaultFailure.Locked,
    ActiveVaultFailure.Expired,
    ActiveVaultFailure.UnknownLease,
    ActiveVaultFailure.RequestCompleted,
    ActiveVaultFailure.RequestCancelled -> SteamVaultAccessFailure.Locked

    ActiveVaultFailure.ReadOnly -> SteamVaultAccessFailure.ReadOnly
    ActiveVaultFailure.SourceChanged -> SteamVaultAccessFailure.SourceChanged
    ActiveVaultFailure.CrossVaultRejected -> SteamVaultAccessFailure.CrossVaultRejected

    ActiveVaultFailure.WrongPurpose,
    ActiveVaultFailure.WrongPanel,
    ActiveVaultFailure.CallerRejected,
    ActiveVaultFailure.InvalidRequest,
    ActiveVaultFailure.RequestIdReused,
    ActiveVaultFailure.EntryNotFound,
    ActiveVaultFailure.WriteUnavailable,
    ActiveVaultFailure.InvalidCredential,
    ActiveVaultFailure.CredentialSourceUnavailable,
    ActiveVaultFailure.SourceUnavailable,
    ActiveVaultFailure.CorruptedSource,
    ActiveVaultFailure.Cancelled,
    ActiveVaultFailure.LifecycleUnavailable,
    ActiveVaultFailure.TooManyRequests,
    ActiveVaultFailure.UnlockDenied,
    ActiveVaultFailure.UnlockTimeout,
    ActiveVaultFailure.UnlockCancelled,
    ActiveVaultFailure.OtpUnavailable -> SteamVaultAccessFailure.Unavailable
}

private fun Throwable.toAccessFailure(): SteamVaultAccessFailure {
    val root = rootCause()
    if (this is SteamEntryMissingException || root is SteamEntryMissingException) {
        return SteamVaultAccessFailure.WriteFailed
    }
    if (root is KeePassDatabaseReadOnlyException) return SteamVaultAccessFailure.ReadOnly
    if (root is KeePassSourceChangedException) return SteamVaultAccessFailure.SourceChanged
    if (root is KeePassOperationException) {
        return when (root.code) {
            KeePassErrorCode.DATABASE_READ_ONLY -> SteamVaultAccessFailure.ReadOnly
            KeePassErrorCode.INVALID_CREDENTIAL,
            KeePassErrorCode.KEY_FILE_UNAVAILABLE,
            KeePassErrorCode.URI_PERMISSION_DENIED -> SteamVaultAccessFailure.Unavailable
            else -> SteamVaultAccessFailure.WriteFailed
        }
    }
    val message = (root.message ?: message ?: "").lowercase()
    if (message.contains("read-only") || message.contains("read only")) {
        return SteamVaultAccessFailure.ReadOnly
    }
    if (message.contains("source changed") || message.contains("conflict")) {
        return SteamVaultAccessFailure.SourceChanged
    }
    return SteamVaultAccessFailure.WriteFailed
}

/** Adapter between the Steam writer's domain result and the vault write seam. */
internal class VaultSteamWriteAdapter(
    private val vault: VaultSession,
) : VaultSteamWritePort {

    override suspend fun upsert(
        lease: ActiveVaultLease,
        payload: SteamVaultWritePayload,
        change: VaultWriteChange,
    ): VaultWriteOutcome =
        SteamActiveVaultKdbxWriter.upsert(vault, lease, payload).toVaultWriteOutcome(change)

    override suspend fun delete(
        lease: ActiveVaultLease,
        entryUuid: String,
    ): VaultWriteOutcome =
        SteamActiveVaultKdbxWriter.delete(vault, lease, entryUuid)
            .toVaultWriteOutcome(VaultWriteChange.DELETED)
}

private fun SteamVaultWriteResult.toVaultWriteOutcome(change: VaultWriteChange): VaultWriteOutcome =
    when (this) {
        is SteamVaultWriteResult.Saved -> VaultWriteOutcome.Committed(
            change = change,
            kind = null,
            contentId = null,
            sourceRevision = sourceRevision,
            steamRecord = record,
        )
        is SteamVaultWriteResult.Deleted -> VaultWriteOutcome.Committed(
            change = VaultWriteChange.DELETED,
            kind = null,
            contentId = null,
            sourceRevision = sourceRevision,
        )
        is SteamVaultWriteResult.DurableNeedsRecovery -> VaultWriteOutcome.Rejected(
            failure = ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
            retryable = false,
            detail = cause,
        )
        is SteamVaultWriteResult.Rejected -> {
            val failure = failure.toWriteIdentityFailure()
            VaultWriteOutcome.Rejected(
                failure = failure,
                retryable = failure.retryable,
                detail = cause,
            )
        }
    }

private fun SteamVaultAccessFailure.toWriteIdentityFailure(): ActiveVaultWriteIdentityFailure =
    when (this) {
        SteamVaultAccessFailure.Locked -> ActiveVaultWriteIdentityFailure.Locked
        SteamVaultAccessFailure.ReadOnly -> ActiveVaultWriteIdentityFailure.ReadOnly
        SteamVaultAccessFailure.SourceChanged -> ActiveVaultWriteIdentityFailure.SourceChanged
        SteamVaultAccessFailure.CrossVaultRejected ->
            ActiveVaultWriteIdentityFailure.CrossVaultRejected
        SteamVaultAccessFailure.Unavailable -> ActiveVaultWriteIdentityFailure.Denied
        SteamVaultAccessFailure.WriteFailed -> ActiveVaultWriteIdentityFailure.WriteFailed
        SteamVaultAccessFailure.DurableNeedsRecovery ->
            ActiveVaultWriteIdentityFailure.DurableNeedsRecovery
    }
