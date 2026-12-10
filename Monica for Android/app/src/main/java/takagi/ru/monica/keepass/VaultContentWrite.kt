package takagi.ru.monica.keepass

import kotlinx.coroutines.CancellationException
import takagi.ru.monica.passkey.ActiveVaultPasskeyDraft
import takagi.ru.monica.steam.data.SteamKeePassAccountRecord
import takagi.ru.monica.steam.data.SteamVaultWritePayload

/**
 * Main-process contract for committing vault content to the active KDBX.
 *
 * Callers submit one typed intent and learn one outcome. Lease acquisition,
 * identity resolution, the KDBX transaction, read-back verification and the
 * session rebase stay behind this seam; no caller sees a lease, a revision
 * token or a write-intent ledger row.
 */
internal interface VaultContentWrite {
    suspend fun create(intent: VaultWriteIntent.Create): VaultWriteOutcome
    suspend fun update(intent: VaultWriteIntent.Update): VaultWriteOutcome
    suspend fun delete(intent: VaultWriteIntent.Delete): VaultWriteOutcome
}

/**
 * Where a write gets its authority to run.
 *
 * [Home] is a UI-initiated write: the seam acquires and bounds its own lease.
 * [Scoped] is a write that must not outlive a request that already holds a
 * lease, such as an autofill proposal; the caller owns that lease.
 */
internal sealed interface VaultWriteAccess {
    data object Home : VaultWriteAccess
    data class Scoped(val lease: ActiveVaultLease) : VaultWriteAccess
}

internal sealed interface VaultWriteIntent {
    val access: VaultWriteAccess

    sealed interface Create : VaultWriteIntent {
        data class Entry(
            val draft: ActiveVaultPasswordDraft,
            override val access: VaultWriteAccess = VaultWriteAccess.Home,
        ) : Create

        data class Attachment(
            val entryUuid: String,
            val fileName: String,
            val bytes: ByteArray,
            val memoryProtection: Boolean = true,
            override val access: VaultWriteAccess = VaultWriteAccess.Home,
        ) : Create

        data class Passkey(
            val draft: ActiveVaultPasskeyDraft,
            override val access: VaultWriteAccess = VaultWriteAccess.Home,
        ) : Create

        data class SteamAccount(
            val databaseId: Long,
            val payload: SteamVaultWritePayload,
            override val access: VaultWriteAccess = VaultWriteAccess.Home,
        ) : Create
    }

    sealed interface Update : VaultWriteIntent {
        data class Entry(
            val uiKey: String,
            val draft: ActiveVaultPasswordDraft,
            override val access: VaultWriteAccess = VaultWriteAccess.Home,
        ) : Update

        /**
         * Single-transaction OTP binding transition within the active KDBX:
         * bind/rebind updates [targetUiKey] and removes/clears [sourceUiKey];
         * unbind creates a standalone TOTP ([targetUiKey] == null) and clears [sourceUiKey].
         */
        data class OtpBinding(
            val targetUiKey: String?,
            val sourceUiKey: String?,
            val draft: ActiveVaultPasswordDraft,
            override val access: VaultWriteAccess = VaultWriteAccess.Home,
        ) : Update

        data class Attachment(
            val entryUuid: String,
            val attachmentId: String,
            val fileName: String,
            val bytes: ByteArray,
            val memoryProtection: Boolean = true,
            override val access: VaultWriteAccess = VaultWriteAccess.Home,
        ) : Update

        data class SteamAccount(
            val databaseId: Long,
            val payload: SteamVaultWritePayload,
            override val access: VaultWriteAccess = VaultWriteAccess.Home,
        ) : Update
    }

    sealed interface Delete : VaultWriteIntent {
        data class Entry(
            val uiKey: String,
            val kind: ActiveVaultWritableKind = ActiveVaultWritableKind.PASSWORD,
            override val access: VaultWriteAccess = VaultWriteAccess.Home,
        ) : Delete

        data class Attachment(
            val entryUuid: String,
            val attachmentId: String,
            override val access: VaultWriteAccess = VaultWriteAccess.Home,
        ) : Delete

        data class SteamAccount(
            val databaseId: Long,
            val entryUuid: String,
            override val access: VaultWriteAccess = VaultWriteAccess.Home,
        ) : Delete
    }
}

internal enum class VaultWriteChange {
    CREATED,
    UPDATED,
    DELETED,
}

/**
 * The single reported result of one vault content write.
 *
 * Conflict and recovery are not extra cases: they are failure reasons, so the
 * existing identity-failure vocabulary is not duplicated here.
 */
internal sealed interface VaultWriteOutcome {
    data class Committed(
        val change: VaultWriteChange,
        /** Entry kind; null for attachments, passkeys and Steam accounts. */
        val kind: ActiveVaultWritableKind?,
        /** Null for delete and for non-entry families. */
        val contentId: ActiveVaultContentId?,
        val sourceRevision: String,
        val attachment: ActiveVaultAttachmentMetadata? = null,
        val steamRecord: SteamKeePassAccountRecord? = null,
    ) : VaultWriteOutcome

    data class Rejected(
        val failure: ActiveVaultWriteIdentityFailure,
        val retryable: Boolean,
        val cause: ActiveVaultFailure? = null,
        val legacyState: ActiveVaultLegacyStateReport? = null,
        val detail: String? = null,
    ) : VaultWriteOutcome
}

internal val VaultWriteOutcome.needsRecovery: Boolean
    get() = this is VaultWriteOutcome.Rejected &&
        failure == ActiveVaultWriteIdentityFailure.DurableNeedsRecovery

/**
 * Internal seams over the commit engines. One adapter per family is the live
 * KDBX writer; tests supply a fake so the seam is driven without KDBX or Room.
 */
internal interface VaultEntryWritePort {
    suspend fun create(
        lease: ActiveVaultLease,
        draft: ActiveVaultPasswordDraft,
        onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
    ): VaultWriteOutcome

    suspend fun update(
        lease: ActiveVaultLease,
        uiKey: String,
        draft: ActiveVaultPasswordDraft,
        onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
    ): VaultWriteOutcome

    suspend fun delete(
        lease: ActiveVaultLease,
        uiKey: String,
        onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
        kind: ActiveVaultWritableKind = ActiveVaultWritableKind.PASSWORD,
    ): VaultWriteOutcome

    suspend fun commitOtpBinding(
        lease: ActiveVaultLease,
        targetUiKey: String?,
        draft: ActiveVaultPasswordDraft,
        sourceUiKey: String?,
        onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
    ): VaultWriteOutcome = VaultWriteOutcome.Rejected(
        failure = ActiveVaultWriteIdentityFailure.WriteFailed,
        retryable = false,
        detail = "otp-binding-unsupported",
    )
}

internal interface VaultAttachmentWritePort {
    suspend fun upload(
        lease: ActiveVaultLease,
        entryUuid: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean,
        onCommitted: suspend (ActiveVaultAttachmentSnapshot) -> ActiveVaultAttachmentWriteFailure?,
    ): VaultWriteOutcome

    suspend fun replace(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean,
        onCommitted: suspend (ActiveVaultAttachmentSnapshot) -> ActiveVaultAttachmentWriteFailure?,
    ): VaultWriteOutcome

    suspend fun delete(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        onCommitted: suspend (ActiveVaultAttachmentSnapshot) -> ActiveVaultAttachmentWriteFailure?,
    ): VaultWriteOutcome
}

internal interface VaultPasskeyWritePort {
    suspend fun create(
        lease: ActiveVaultLease,
        draft: ActiveVaultPasskeyDraft,
        onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
    ): VaultWriteOutcome
}

internal interface VaultSteamWritePort {
    suspend fun upsert(
        lease: ActiveVaultLease,
        payload: SteamVaultWritePayload,
        change: VaultWriteChange,
    ): VaultWriteOutcome

    suspend fun delete(
        lease: ActiveVaultLease,
        entryUuid: String,
    ): VaultWriteOutcome
}

internal class VaultContentWriteService(
    private val vault: VaultSession,
    private val entryPort: (VaultSession) -> VaultEntryWritePort? = {
        it.kdbxAccess()?.passwordWriteService()
    },
    private val attachmentPort: (VaultSession) -> VaultAttachmentWritePort? = {
        it.kdbxAccess()?.attachmentWritePort()
    },
    private val passkeyPort: (VaultSession) -> VaultPasskeyWritePort? = {
        it.kdbxAccess()?.passkeyWritePort()
    },
    private val steamPort: (VaultSession) -> VaultSteamWritePort? = {
        it.kdbxAccess()?.steamWritePort(it)
    },
    private val onCommittedWrite: () -> Unit = {},
    private val onRejectedWrite: () -> Unit = {},
) : VaultContentWrite {

    override suspend fun create(intent: VaultWriteIntent.Create): VaultWriteOutcome =
        when (intent) {
            is VaultWriteIntent.Create.Entry -> commit(intent.access) { lease ->
                val port = entryPort(vault) ?: return@commit denied()
                port.create(lease, intent.draft) { revision, entries ->
                    vault.rebaseAfterCommittedWrite(lease, revision, entries)
                }
            }

            is VaultWriteIntent.Create.Attachment -> commit(intent.access, ownsLease = true) { lease ->
                val port = attachmentPort(vault) ?: return@commit denied()
                port.upload(
                    lease = lease,
                    entryUuid = intent.entryUuid,
                    fileName = intent.fileName,
                    bytes = intent.bytes,
                    memoryProtection = intent.memoryProtection,
                ) { snapshot ->
                    vault.rebaseAfterCommittedAttachmentWrite(lease, snapshot)
                }
            }

            is VaultWriteIntent.Create.Passkey -> commit(intent.access) { lease ->
                val port = passkeyPort(vault) ?: return@commit denied()
                port.create(lease, intent.draft) { revision, entries ->
                    vault.rebaseAfterCommittedWrite(lease, revision, entries)
                }
            }

            is VaultWriteIntent.Create.SteamAccount -> commit(intent.access) { lease ->
                val port = steamPort(vault) ?: return@commit denied()
                if (lease.databaseId != intent.databaseId) {
                    return@commit rejected(
                        ActiveVaultWriteIdentityFailure.CrossVaultRejected,
                        "cross-vault",
                    )
                }
                port.upsert(lease, intent.payload, VaultWriteChange.CREATED)
            }
        }

    override suspend fun update(intent: VaultWriteIntent.Update): VaultWriteOutcome =
        when (intent) {
            is VaultWriteIntent.Update.Entry -> commit(intent.access) { lease ->
                val port = entryPort(vault) ?: return@commit denied()
                port.update(lease, intent.uiKey, intent.draft) { revision, entries ->
                    vault.rebaseAfterCommittedWrite(lease, revision, entries)
                }
            }

            is VaultWriteIntent.Update.OtpBinding -> commit(intent.access) { lease ->
                val port = entryPort(vault) ?: return@commit denied()
                port.commitOtpBinding(
                    lease = lease,
                    targetUiKey = intent.targetUiKey,
                    draft = intent.draft,
                    sourceUiKey = intent.sourceUiKey,
                ) { revision, entries ->
                    vault.rebaseAfterCommittedWrite(lease, revision, entries)
                }
            }

            is VaultWriteIntent.Update.Attachment -> commit(intent.access, ownsLease = true) { lease ->
                val port = attachmentPort(vault) ?: return@commit denied()
                port.replace(
                    lease = lease,
                    entryUuid = intent.entryUuid,
                    attachmentId = intent.attachmentId,
                    fileName = intent.fileName,
                    bytes = intent.bytes,
                    memoryProtection = intent.memoryProtection,
                ) { snapshot ->
                    vault.rebaseAfterCommittedAttachmentWrite(lease, snapshot)
                }
            }

            is VaultWriteIntent.Update.SteamAccount -> commit(intent.access) { lease ->
                val port = steamPort(vault) ?: return@commit denied()
                if (lease.databaseId != intent.databaseId) {
                    return@commit rejected(
                        ActiveVaultWriteIdentityFailure.CrossVaultRejected,
                        "cross-vault",
                    )
                }
                port.upsert(lease, intent.payload, VaultWriteChange.UPDATED)
            }
        }

    override suspend fun delete(intent: VaultWriteIntent.Delete): VaultWriteOutcome =
        when (intent) {
            is VaultWriteIntent.Delete.Entry -> commit(intent.access) { lease ->
                val port = entryPort(vault) ?: return@commit denied()
                port.delete(lease, intent.uiKey, { revision, entries ->
                    vault.rebaseAfterCommittedWrite(lease, revision, entries)
                }, intent.kind)
            }

            is VaultWriteIntent.Delete.Attachment -> commit(intent.access, ownsLease = true) { lease ->
                val port = attachmentPort(vault) ?: return@commit denied()
                port.delete(lease, intent.entryUuid, intent.attachmentId) { snapshot ->
                    vault.rebaseAfterCommittedAttachmentWrite(lease, snapshot)
                }
            }

            is VaultWriteIntent.Delete.SteamAccount -> commit(intent.access) { lease ->
                val port = steamPort(vault) ?: return@commit denied()
                if (lease.databaseId != intent.databaseId) {
                    return@commit rejected(
                        ActiveVaultWriteIdentityFailure.CrossVaultRejected,
                        "cross-vault",
                    )
                }
                port.delete(lease, intent.entryUuid)
            }
        }

    private suspend fun commit(
        access: VaultWriteAccess,
        ownsLease: Boolean = false,
        block: suspend (ActiveVaultLease) -> VaultWriteOutcome,
    ): VaultWriteOutcome {
        if (!vault.hasActiveSession()) {
            return rejected(ActiveVaultWriteIdentityFailure.Locked, "no-live-session")
        }
        val lease = when (access) {
            VaultWriteAccess.Home -> when (val result = vault.requestHomeLease()) {
                is ActiveVaultLeaseResult.Granted -> result.lease
                is ActiveVaultLeaseResult.Failed -> return rejected(
                    mapLeaseFailure(result.failure),
                    result.failure.name,
                    cause = result.failure,
                )
            }
            is VaultWriteAccess.Scoped -> access.lease
        }

        var outcome: VaultWriteOutcome? = null
        try {
            if (!vault.hasActiveSession()) {
                outcome = rejected(ActiveVaultWriteIdentityFailure.Locked, "no-live-session")
                return outcome
            }

            // The commit replaces the source before the authority is rebased. Read
            // revalidation must not observe that window and lock the vault.
            ActiveVaultReadMutationGate.begin()
            try {
                outcome = try {
                    block(lease)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    VaultWriteOutcome.Rejected(
                        failure = ActiveVaultWriteIdentityFailure.WriteFailed,
                        retryable = ActiveVaultWriteIdentityFailure.WriteFailed.retryable,
                        detail = error.javaClass.simpleName,
                    )
                }

                // Reconcile the read surface: a committed write rebuilds it from
                // the rebased authority; a lock/revision failure clears it.
                runCatching {
                    if (outcome is VaultWriteOutcome.Committed) {
                        onCommittedWrite()
                    } else {
                        onRejectedWrite()
                    }
                }
                return outcome
            } finally {
                ActiveVaultReadMutationGate.end()
            }
        } finally {
            if (ownsLease && access is VaultWriteAccess.Home) {
                // Attachment leases stay request-scoped even when the seam
                // acquires them; preserve that lifecycle for the caller.
                runCatching {
                    if (outcome is VaultWriteOutcome.Committed) {
                        vault.completeLease(lease)
                    } else {
                        vault.cancelLease(lease)
                    }
                }
            }
        }
    }

    private fun denied(): VaultWriteOutcome.Rejected =
        rejected(ActiveVaultWriteIdentityFailure.Denied, "write-bridge-unavailable")

    private fun mapLeaseFailure(failure: ActiveVaultFailure): ActiveVaultWriteIdentityFailure =
        when (failure) {
            ActiveVaultFailure.Locked,
            ActiveVaultFailure.Expired,
            ActiveVaultFailure.UnknownLease -> ActiveVaultWriteIdentityFailure.Locked
            ActiveVaultFailure.SourceChanged -> ActiveVaultWriteIdentityFailure.SourceChanged
            ActiveVaultFailure.ReadOnly -> ActiveVaultWriteIdentityFailure.ReadOnly
            ActiveVaultFailure.CrossVaultRejected ->
                ActiveVaultWriteIdentityFailure.CrossVaultRejected
            else -> ActiveVaultWriteIdentityFailure.Denied
        }

    private fun rejected(
        failure: ActiveVaultWriteIdentityFailure,
        detail: String?,
        cause: ActiveVaultFailure? = null,
    ): VaultWriteOutcome.Rejected = VaultWriteOutcome.Rejected(
        failure = failure,
        retryable = failure.retryable,
        cause = cause,
        detail = detail,
    )
}

/** Production composition. */
internal object VaultContentWrites {
    val active: VaultContentWrite by lazy {
        VaultContentWriteService(
            vault = ActiveVaultRuntime,
            onCommittedWrite = { VaultContentReads.active.afterCommittedWrite() },
            onRejectedWrite = { VaultContentReads.active.syncAfterWrite() },
        )
    }
}
