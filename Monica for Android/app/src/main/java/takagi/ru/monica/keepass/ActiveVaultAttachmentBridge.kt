package takagi.ru.monica.keepass

import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.modifiers.binaries
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.Group
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import okio.ByteString
import okio.ByteString.Companion.toByteString
import takagi.ru.monica.utils.KeePassErrorCode
import takagi.ru.monica.utils.KeePassOperationException
import takagi.ru.monica.utils.rootCause

/**
 * KDX-12-A production binding.
 *
 * The only attachment writer is the existing KDBX write transaction path. This
 * adapter supplies the binary pool mutation and
 * re-reads the committed artifact; it never opens a parallel writer, never
 * writes a Room business row, and never creates a local ciphertext or
 * plaintext cache.
 */
internal class KeePassKdbxActiveVaultAttachmentPort(
    private val writer: KdbxWriteSessionPort,
    private val credentialProvider: () -> ActiveVaultCredentialOverride?,
) : ActiveVaultAttachmentMutationPort {

    private fun credentialOverride(): ActiveVaultCredentialOverride? =
        credentialProvider()

    override suspend fun add(
        lease: ActiveVaultLease,
        entryUuid: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean,
    ): ActiveVaultAttachmentCommit {
        val uuid = entryUuid.toNativeUuid()
            ?: return ActiveVaultAttachmentCommit.NotCommitted(
                ActiveVaultFailure.EntryNotFound,
                "entry-not-found",
            )
        val addedAttachmentId = expectedAttachmentId(bytes, fileName)
        val commit = try {
            val override = credentialOverride()
            writer.commit(
                databaseId = lease.databaseId,
                expectedRevisionToken = lease.sourceRevision,
                passwordOverride = override?.password,
                keyFileBytesOverride = override?.keyFileBytes,
            ) { session ->
                if (findEntry(session.database.content.group, uuid) == null) {
                    throw ActiveVaultAttachmentEntryMissing(uuid)
                }
                val updated = KeePassNativeManagement.addAttachment(
                    database = session.database,
                    entryUuid = uuid,
                    fileName = fileName,
                    bytes = bytes,
                    memoryProtection = memoryProtection,
                    compressed = true,
                )
                KdbxMutationPlan(
                    updatedDatabase = updated,
                    result = Unit,
                    contentCommit = attachmentCommit(
                        databaseId = lease.databaseId,
                        entryUuid = uuid,
                        attachmentIds = listOf(addedAttachmentId),
                    ),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return error.toAttachmentCommit(lease.databaseId)
        }

        return verifyCommit(
            commit = commit,
            lease = lease,
            entryUuid = uuid.toString(),
            expectation = Expectation.Add(
                attachmentId = addedAttachmentId,
            ),
        )
    }

    override suspend fun replace(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean,
    ): ActiveVaultAttachmentCommit {
        val uuid = entryUuid.toNativeUuid()
            ?: return ActiveVaultAttachmentCommit.NotCommitted(
                ActiveVaultFailure.EntryNotFound,
                "entry-not-found",
            )
        val oldReference = ActiveVaultAttachmentIds.decode(attachmentId)
            ?: return ActiveVaultAttachmentCommit.NotCommitted(
                ActiveVaultFailure.EntryNotFound,
                "attachment-reference-invalid",
            )
        val replacementAttachmentId = expectedAttachmentId(bytes, fileName)
        val commit = try {
            val override = credentialOverride()
            writer.commit(
                databaseId = lease.databaseId,
                expectedRevisionToken = lease.sourceRevision,
                passwordOverride = override?.password,
                keyFileBytesOverride = override?.keyFileBytes,
            ) { session ->
                if (findEntry(session.database.content.group, uuid) == null) {
                    throw ActiveVaultAttachmentEntryMissing(uuid)
                }
                val removed = KeePassNativeManagement.deleteAttachment(
                    database = session.database,
                    entryUuid = uuid,
                    hash = oldReference.hashHex.hexToByteString(),
                    currentName = oldReference.fileName,
                )
                val updated = KeePassNativeManagement.addAttachment(
                    database = removed,
                    entryUuid = uuid,
                    fileName = fileName,
                    bytes = bytes,
                    memoryProtection = memoryProtection,
                    compressed = true,
                )
                KdbxMutationPlan(
                    updatedDatabase = updated,
                    result = Unit,
                    contentCommit = attachmentCommit(
                        databaseId = lease.databaseId,
                        entryUuid = uuid,
                        attachmentIds = listOf(replacementAttachmentId, attachmentId),
                    ),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return error.toAttachmentCommit(lease.databaseId)
        }

        return verifyCommit(
            commit = commit,
            lease = lease,
            entryUuid = uuid.toString(),
            expectation = Expectation.Replace(
                previousId = attachmentId,
                attachmentId = replacementAttachmentId,
            ),
        )
    }

    override suspend fun remove(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
    ): ActiveVaultAttachmentCommit {
        val uuid = entryUuid.toNativeUuid()
            ?: return ActiveVaultAttachmentCommit.NotCommitted(
                ActiveVaultFailure.EntryNotFound,
                "entry-not-found",
            )
        val reference = ActiveVaultAttachmentIds.decode(attachmentId)
            ?: return ActiveVaultAttachmentCommit.NotCommitted(
                ActiveVaultFailure.EntryNotFound,
                "attachment-reference-invalid",
            )
        val commit = try {
            val override = credentialOverride()
            writer.commit(
                databaseId = lease.databaseId,
                expectedRevisionToken = lease.sourceRevision,
                passwordOverride = override?.password,
                keyFileBytesOverride = override?.keyFileBytes,
            ) { session ->
                if (findEntry(session.database.content.group, uuid) == null) {
                    throw ActiveVaultAttachmentEntryMissing(uuid)
                }
                val updated = KeePassNativeManagement.deleteAttachment(
                    database = session.database,
                    entryUuid = uuid,
                    hash = reference.hashHex.hexToByteString(),
                    currentName = reference.fileName,
                )
                KdbxMutationPlan(
                    updatedDatabase = updated,
                    result = Unit,
                    contentCommit = attachmentCommit(
                        databaseId = lease.databaseId,
                        entryUuid = uuid,
                        attachmentIds = listOf(attachmentId),
                    ),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return error.toAttachmentCommit(lease.databaseId)
        }

        return verifyCommit(
            commit = commit,
            lease = lease,
            entryUuid = uuid.toString(),
            expectation = Expectation.Remove(attachmentId),
        )
    }

    private sealed interface Expectation {
        val attachmentId: String?

        data class Add(override val attachmentId: String) : Expectation
        data class Replace(
            val previousId: String,
            override val attachmentId: String,
        ) : Expectation
        data class Remove(override val attachmentId: String) : Expectation
    }

    private suspend fun verifyCommit(
        commit: KdbxWriteCommit<Unit>,
        lease: ActiveVaultLease,
        entryUuid: String,
        expectation: Expectation,
    ): ActiveVaultAttachmentCommit {
        val revision = when (val outcome = commit.outcome) {
            is KdbxWriteOutcome.Committed -> outcome.revision.sha256
            is KdbxWriteOutcome.DurableNeedsRecovery ->
                return ActiveVaultAttachmentCommit.DurableNeedsRecovery(
                    databaseId = lease.databaseId,
                    sourceRevision = outcome.revision.sha256,
                    cause = outcome.cause.javaClass.simpleName,
                )
            is KdbxWriteOutcome.Conflict -> return ActiveVaultAttachmentCommit.NotCommitted(
                ActiveVaultFailure.SourceChanged,
                "revision-conflict",
            )
            KdbxWriteOutcome.NoChange -> return ActiveVaultAttachmentCommit.NotCommitted(
                ActiveVaultFailure.WriteUnavailable,
                "no-change",
            )
            is KdbxWriteOutcome.NotCommitted -> {
                val (failure, cause) = outcome.cause.toAttachmentFailure()
                return ActiveVaultAttachmentCommit.NotCommitted(failure, cause)
            }
        }

        val snapshot = readBack(lease.databaseId, revision)
            ?: return ActiveVaultAttachmentCommit.DurableNeedsRecovery(
                databaseId = lease.databaseId,
                sourceRevision = revision,
                cause = "read-back-unavailable",
            )
        val matches = snapshot.matching(entryUuid)
        if (matches.size != 1) {
            return ActiveVaultAttachmentCommit.DurableNeedsRecovery(
                databaseId = lease.databaseId,
                sourceRevision = revision,
                cause = "read-back-entry-missing-or-ambiguous",
            )
        }
        val attachments = matches.single().attachments
        val attachment = when (expectation) {
            is Expectation.Add -> attachments.firstOrNull {
                it.attachmentId == expectation.attachmentId
            }
            is Expectation.Replace -> attachments.firstOrNull {
                it.attachmentId == expectation.attachmentId
            }?.also { _ ->
                if (expectation.previousId != expectation.attachmentId &&
                    attachments.any { it.attachmentId == expectation.previousId }
                ) {
                    return ActiveVaultAttachmentCommit.DurableNeedsRecovery(
                        databaseId = lease.databaseId,
                        sourceRevision = revision,
                        cause = "replaced-attachment-still-present",
                    )
                }
            }
            is Expectation.Remove -> {
                if (attachments.any { it.attachmentId == expectation.attachmentId }) {
                    return ActiveVaultAttachmentCommit.DurableNeedsRecovery(
                        databaseId = lease.databaseId,
                        sourceRevision = revision,
                        cause = "deleted-attachment-still-present",
                    )
                }
                null
            }
        }
        if (expectation !is Expectation.Remove && attachment == null) {
            return ActiveVaultAttachmentCommit.DurableNeedsRecovery(
                databaseId = lease.databaseId,
                sourceRevision = revision,
                cause = "read-back-attachment-missing",
            )
        }
        return ActiveVaultAttachmentCommit.Committed(
            databaseId = lease.databaseId,
            sourceRevision = revision,
            snapshot = snapshot,
            entryUuid = entryUuid,
            attachment = attachment,
        )
    }

    private suspend fun readBack(
        databaseId: Long,
        sourceRevision: String,
    ): ActiveVaultAttachmentSnapshot? {
        // Reopen the persisted artifact; never trust the in-memory candidate.
        writer.invalidateCache(databaseId)
        val override = credentialOverride()
        val session = writer.openNativeSession(
            databaseId = databaseId,
            passwordOverride = override?.password,
            keyFileBytesOverride = override?.keyFileBytes,
        ).getOrNull() ?: return null
        if (session.sourceRevision.sha256 != sourceRevision) return null
        return ActiveVaultAttachmentSnapshot(
            databaseId = databaseId,
            sourceRevision = sourceRevision,
            entries = ActiveVaultEntryMapper.flatten(session.database, databaseId),
            binaryPool = session.database.binaries,
        )
    }

    private fun attachmentCommit(
        databaseId: Long,
        entryUuid: UUID,
        attachmentIds: List<String>,
    ): KdbxContentCommitDescriptor = KdbxContentCommitDescriptor.update(
        kind = KdbxContentKind.ATTACHMENT,
        databaseId = databaseId,
        nativeUuid = entryUuid.toString(),
        binding = KdbxContentBinding.Attachment(attachmentIds.distinct()),
    )

    private fun expectedAttachmentId(bytes: ByteArray, fileName: String): String =
        ActiveVaultAttachmentIds.encode(
            hashHex = MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) },
            fileName = fileName,
        )

    private fun findEntry(group: Group, uuid: UUID): Entry? {
        group.entries.firstOrNull { entry -> entry.uuid == uuid }?.let { return it }
        group.groups.forEach { child ->
            findEntry(child, uuid)?.let { return it }
        }
        return null
    }

    private fun String.toNativeUuid(): UUID? =
        runCatching { UUID.fromString(trim()) }.getOrNull()

    private fun String.hexToByteString(): ByteString {
        val normalized = trim()
        require(normalized.length % 2 == 0) { "Invalid attachment hash length" }
        val bytes = ByteArray(normalized.length / 2) { index ->
            normalized.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        return bytes.toByteString()
    }

    private fun Throwable.toAttachmentCommit(databaseId: Long): ActiveVaultAttachmentCommit {
        val (failure, cause) = toAttachmentFailure()
        return ActiveVaultAttachmentCommit.NotCommitted(failure, cause ?: javaClass.simpleName)
    }

    private fun Throwable.toAttachmentFailure(): Pair<ActiveVaultFailure, String?> {
        val root = rootCause()
        if (this is ActiveVaultAttachmentEntryMissing ||
            root is ActiveVaultAttachmentEntryMissing
        ) {
            return ActiveVaultFailure.EntryNotFound to "entry-not-found"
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
        if (message.contains("attachment not found")) {
            return ActiveVaultFailure.EntryNotFound to "attachment-not-found"
        }
        return ActiveVaultFailure.WriteUnavailable to root.javaClass.simpleName
    }
}

private class ActiveVaultAttachmentEntryMissing(val uuid: UUID) : IllegalStateException(
    "KeePass entry is missing from the committed attachment source"
)

/**
 * Main-process bridge for KDX-12-A.
 *
 * Every call reacquires a request-scoped [ActiveVaultPurpose.ATTACHMENT] lease
 * unless one is supplied. Reads stream from the live session; writes use the
 * KDBX port, verify the commit, then rebase the authority.
 */
internal object ActiveVaultAttachmentBridge {

    fun requestLease(
        ttlMillis: Long = 5 * 60 * 1000L,
        vault: VaultSession = ActiveVaultRuntime,
    ): ActiveVaultLeaseResult =
        vault.requestAttachmentLease(
            requestId = vault.newRequestId(),
            ttlMillis = ttlMillis,
        )

    fun list(
        lease: ActiveVaultLease,
        entryUuid: String,
        vault: VaultSession = ActiveVaultRuntime,
    ): ActiveVaultReadResult<List<ActiveVaultAttachmentMetadata>> =
        vault.attachmentReader()?.list(lease, entryUuid)
            ?: ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)

    fun open(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        vault: VaultSession = ActiveVaultRuntime,
    ): ActiveVaultReadResult<ActiveVaultAttachmentContent> =
        vault.attachmentReader()?.open(lease, entryUuid, attachmentId)
            ?: ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)

    suspend fun copyTo(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        output: OutputStream,
        vault: VaultSession = ActiveVaultRuntime,
    ): ActiveVaultReadResult<Long> =
        vault.attachmentReader()?.copyTo(lease, entryUuid, attachmentId, output)
            ?: ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)

    suspend fun upload(
        entryUuid: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean = true,
        vault: VaultSession = ActiveVaultRuntime,
        read: ActiveVaultHomeReadCoordinator = VaultContentReads.active,
    ): VaultWriteOutcome =
        module(vault, read).create(
            VaultWriteIntent.Create.Attachment(
                entryUuid = entryUuid,
                fileName = fileName,
                bytes = bytes,
                memoryProtection = memoryProtection,
            ),
        )

    suspend fun uploadForLease(
        lease: ActiveVaultLease,
        entryUuid: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean = true,
        vault: VaultSession = ActiveVaultRuntime,
        read: ActiveVaultHomeReadCoordinator = VaultContentReads.active,
    ): VaultWriteOutcome =
        module(vault, read).create(
            VaultWriteIntent.Create.Attachment(
                entryUuid = entryUuid,
                fileName = fileName,
                bytes = bytes,
                memoryProtection = memoryProtection,
                access = VaultWriteAccess.Scoped(lease),
            ),
        )

    suspend fun replace(
        entryUuid: String,
        attachmentId: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean = true,
        vault: VaultSession = ActiveVaultRuntime,
        read: ActiveVaultHomeReadCoordinator = VaultContentReads.active,
    ): VaultWriteOutcome =
        module(vault, read).update(
            VaultWriteIntent.Update.Attachment(
                entryUuid = entryUuid,
                attachmentId = attachmentId,
                fileName = fileName,
                bytes = bytes,
                memoryProtection = memoryProtection,
            ),
        )

    suspend fun replaceForLease(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean = true,
        vault: VaultSession = ActiveVaultRuntime,
        read: ActiveVaultHomeReadCoordinator = VaultContentReads.active,
    ): VaultWriteOutcome =
        module(vault, read).update(
            VaultWriteIntent.Update.Attachment(
                entryUuid = entryUuid,
                attachmentId = attachmentId,
                fileName = fileName,
                bytes = bytes,
                memoryProtection = memoryProtection,
                access = VaultWriteAccess.Scoped(lease),
            ),
        )

    suspend fun delete(
        entryUuid: String,
        attachmentId: String,
        vault: VaultSession = ActiveVaultRuntime,
        read: ActiveVaultHomeReadCoordinator = VaultContentReads.active,
    ): VaultWriteOutcome =
        module(vault, read).delete(
            VaultWriteIntent.Delete.Attachment(
                entryUuid = entryUuid,
                attachmentId = attachmentId,
            ),
        )

    suspend fun deleteForLease(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        vault: VaultSession = ActiveVaultRuntime,
        read: ActiveVaultHomeReadCoordinator = VaultContentReads.active,
    ): VaultWriteOutcome =
        module(vault, read).delete(
            VaultWriteIntent.Delete.Attachment(
                entryUuid = entryUuid,
                attachmentId = attachmentId,
                access = VaultWriteAccess.Scoped(lease),
            ),
        )

    private fun module(
        vault: VaultSession,
        read: ActiveVaultHomeReadCoordinator,
    ): VaultContentWrite = VaultContentWriteService(
        vault = vault,
        onCommittedWrite = { read.afterCommittedWrite() },
        onRejectedWrite = { read.syncAfterWrite() },
    )
}

/** Adapter between the attachment writer's domain result and the vault write seam. */
internal class VaultAttachmentWriteAdapter(
    private val service: ActiveVaultAttachmentWriteService,
) : VaultAttachmentWritePort {

    override suspend fun upload(
        lease: ActiveVaultLease,
        entryUuid: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean,
        onCommitted: suspend (ActiveVaultAttachmentSnapshot) -> ActiveVaultAttachmentWriteFailure?,
    ): VaultWriteOutcome =
        service.upload(lease, entryUuid, fileName, bytes, memoryProtection, onCommitted)
            .toVaultWriteOutcome()

    override suspend fun replace(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean,
        onCommitted: suspend (ActiveVaultAttachmentSnapshot) -> ActiveVaultAttachmentWriteFailure?,
    ): VaultWriteOutcome =
        service.replace(
            lease,
            entryUuid,
            attachmentId,
            fileName,
            bytes,
            memoryProtection,
            onCommitted,
        ).toVaultWriteOutcome()

    override suspend fun delete(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        onCommitted: suspend (ActiveVaultAttachmentSnapshot) -> ActiveVaultAttachmentWriteFailure?,
    ): VaultWriteOutcome =
        service.delete(lease, entryUuid, attachmentId, onCommitted).toVaultWriteOutcome()
}

private fun ActiveVaultAttachmentWriteResult.toVaultWriteOutcome(): VaultWriteOutcome =
    when (this) {
        is ActiveVaultAttachmentWriteResult.Saved -> VaultWriteOutcome.Committed(
            change = when (outcome) {
                ActiveVaultAttachmentWriteOutcome.UPLOADED -> VaultWriteChange.CREATED
                ActiveVaultAttachmentWriteOutcome.REPLACED -> VaultWriteChange.UPDATED
                ActiveVaultAttachmentWriteOutcome.DELETED -> VaultWriteChange.DELETED
            },
            kind = null,
            contentId = null,
            sourceRevision = sourceRevision,
            attachment = attachment,
        )
        is ActiveVaultAttachmentWriteResult.Rejected -> VaultWriteOutcome.Rejected(
            failure = failure.toWriteIdentityFailure(),
            retryable = retryable,
            cause = cause,
            detail = detail,
        )
    }

private fun ActiveVaultAttachmentWriteFailure.toWriteIdentityFailure(): ActiveVaultWriteIdentityFailure =
    when (this) {
        ActiveVaultAttachmentWriteFailure.Locked -> ActiveVaultWriteIdentityFailure.Locked
        ActiveVaultAttachmentWriteFailure.SourceChanged ->
            ActiveVaultWriteIdentityFailure.SourceChanged
        ActiveVaultAttachmentWriteFailure.ReadOnly -> ActiveVaultWriteIdentityFailure.ReadOnly
        ActiveVaultAttachmentWriteFailure.CrossVaultRejected ->
            ActiveVaultWriteIdentityFailure.CrossVaultRejected
        ActiveVaultAttachmentWriteFailure.EntryNotFound ->
            ActiveVaultWriteIdentityFailure.EntryNotFound
        ActiveVaultAttachmentWriteFailure.AttachmentNotFound ->
            ActiveVaultWriteIdentityFailure.AttachmentNotFound
        ActiveVaultAttachmentWriteFailure.InvalidRequest ->
            ActiveVaultWriteIdentityFailure.InvalidRequest
        ActiveVaultAttachmentWriteFailure.WriteFailed ->
            ActiveVaultWriteIdentityFailure.WriteFailed
        ActiveVaultAttachmentWriteFailure.VerificationFailed ->
            ActiveVaultWriteIdentityFailure.VerificationFailed
        ActiveVaultAttachmentWriteFailure.DurableNeedsRecovery ->
            ActiveVaultWriteIdentityFailure.DurableNeedsRecovery
        ActiveVaultAttachmentWriteFailure.Denied -> ActiveVaultWriteIdentityFailure.Denied
    }
