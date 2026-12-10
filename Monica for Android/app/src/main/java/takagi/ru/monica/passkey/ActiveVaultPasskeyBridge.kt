package takagi.ru.monica.passkey

import android.app.Application
import android.content.Context
import android.os.Looper
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import takagi.ru.monica.keepass.ActiveVaultCredentialOverride
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultEntryMapper
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultReadMutationGate
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.ActiveVaultStartBridge
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.KdbxMutationPlan
import takagi.ru.monica.keepass.KdbxWriteOutcome
import takagi.ru.monica.keepass.KdbxWriteSessionPort
import takagi.ru.monica.keepass.KeePassDatabaseReadOnlyException
import takagi.ru.monica.keepass.KeePassNativeManagement
import takagi.ru.monica.keepass.KeePassSourceChangedException
import takagi.ru.monica.keepass.ActiveVaultHomeReadCoordinator
import takagi.ru.monica.keepass.VaultContentReads
import takagi.ru.monica.keepass.VaultContentWriteService
import takagi.ru.monica.keepass.VaultPasskeyWritePort
import takagi.ru.monica.keepass.VaultSession
import takagi.ru.monica.keepass.VaultWriteChange
import takagi.ru.monica.keepass.VaultWriteIntent
import takagi.ru.monica.keepass.VaultWriteOutcome
import takagi.ru.monica.keepass.retryable
import takagi.ru.monica.utils.KeePassErrorCode
import takagi.ru.monica.utils.KeePassOperationException
import takagi.ru.monica.utils.rootCause

/**
 * KDX-11-A production binding for passkey discovery, creation and material reads.
 *
 * The active vault is the only content source. When at least one KDBX is
 * registered, an absent/locked session returns no candidates instead of falling
 * back to legacy Room passkeys or device-protected key material.
 */
internal object ActiveVaultPasskeyBridge {

    fun isActiveVaultConfigured(
        context: Context,
        vault: VaultSession = ActiveVaultRuntime,
    ): Boolean {
        if (vault.hasActiveSession()) return true
        val application = context.applicationContext as? Application ?: return false
        return runCatching {
            val check = { ActiveVaultStartBridge.hasRegisteredDatabases(application) }
            // Room rejects synchronous queries on the main thread, and system
            // passkey requests (create/discovery) start on the main looper. The
            // registration probe must still answer correctly there; otherwise a
            // cold start is misread as "no KDBX" and falls back to the legacy
            // writer, which has no vault session and fails.
            if (Looper.myLooper() == Looper.getMainLooper()) {
                runBlocking(Dispatchers.IO) { check() }
            } else {
                check()
            }
        }.getOrDefault(true)
    }

    fun hasLiveSession(vault: VaultSession = ActiveVaultRuntime): Boolean =
        vault.hasActiveSession()

    fun liveSessionDatabaseId(vault: VaultSession = ActiveVaultRuntime): Long? =
        if (vault.hasActiveSession()) vault.activeSessionDatabaseId() else null

    suspend fun discover(
        rpId: String,
        allowedCredentialIds: Set<String>,
        vault: VaultSession = ActiveVaultRuntime,
    ): ActiveVaultReadResult<List<ActiveVaultPasskeyDiscoveryCandidate>> {
        if (rpId.isBlank()) {
            return ActiveVaultReadResult.Success(emptyList())
        }
        if (!vault.hasActiveSession()) {
            return ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)
        }
        val lease = when (val result = vault.requestHomeLease()) {
            is ActiveVaultLeaseResult.Granted -> result.lease
            is ActiveVaultLeaseResult.Failed ->
                return ActiveVaultReadResult.Failure(result.failure)
        }
        val reader = vault.kdbxAccess()?.passkeyReader()
            ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.LifecycleUnavailable)
        return reader.discover(lease, rpId, allowedCredentialIds)
    }

    suspend fun readMaterial(
        uiKey: String,
        vault: VaultSession = ActiveVaultRuntime,
    ): ActiveVaultReadResult<ActiveVaultPasskeyMaterial> {
        if (!vault.hasActiveSession()) {
            return ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)
        }
        val lease = when (val result = vault.requestHomeLease()) {
            is ActiveVaultLeaseResult.Granted -> result.lease
            is ActiveVaultLeaseResult.Failed ->
                return ActiveVaultReadResult.Failure(result.failure)
        }
        val reader = vault.kdbxAccess()?.passkeyReader()
            ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.LifecycleUnavailable)
        return reader.material(lease, uiKey)
    }

    /**
     * Opens one request-scoped PASSKEY lease and reads metadata only.
     *
     * The lease ends with this system request (complete/cancel/timeout), on
     * lock, or when the vault is switched. A late signature then fails closed.
     */
    fun beginSigning(
        uiKey: String,
        ttlMillis: Long = SIGN_REQUEST_TTL_MILLIS,
        vault: VaultSession = ActiveVaultRuntime,
    ): ActiveVaultPasskeySignStartResult {
        if (!vault.hasActiveSession()) {
            return ActiveVaultPasskeySignStartResult.Failed(
                ActiveVaultPasskeySignFailure.Locked
            )
        }
        val signing = vault.kdbxAccess()?.passkeySigningService()
            ?: return ActiveVaultPasskeySignStartResult.Failed(
                ActiveVaultPasskeySignFailure.LifecycleUnavailable
            )
        val caller = ActiveVaultCaller(
            callerId = "main-passkey",
            processName = vault.kdbxAccess()?.processPackageName ?: "main",
        )
        val lease = when (
            val granted = vault.requestScopedLease(
                requestId = vault.newRequestId(),
                purpose = ActiveVaultPurpose.PASSKEY,
                caller = caller,
                ttlMillis = ttlMillis,
            )
        ) {
            is ActiveVaultLeaseResult.Granted -> granted.lease
            is ActiveVaultLeaseResult.Failed ->
                return ActiveVaultPasskeySignStartResult.Failed(
                    mapSignFailure(granted.failure)
                )
        }
        val context = when (val begun = signing.begin(lease, uiKey)) {
            is ActiveVaultReadResult.Failure -> {
                vault.cancelLease(lease)
                return ActiveVaultPasskeySignStartResult.Failed(
                    mapSignFailure(begun.failure)
                )
            }
            is ActiveVaultReadResult.Success -> begun.value
        }
        return ActiveVaultPasskeySignStartResult.Started(
            ActiveVaultPasskeySignSession(
                requestId = lease.requestId.orEmpty(),
                context = context,
            )
        )
    }

    fun sign(
        session: ActiveVaultPasskeySignSession,
        request: ActiveVaultPasskeySignRequest,
        vault: VaultSession = ActiveVaultRuntime,
    ): ActiveVaultPasskeySignResult {
        val signing = vault.kdbxAccess()?.passkeySigningService()
            ?: return ActiveVaultPasskeySignResult.Rejected(
                ActiveVaultPasskeySignFailure.LifecycleUnavailable
            )
        return signing.sign(session.context, request)
    }

    fun revalidateBeforePublish(
        session: ActiveVaultPasskeySignSession,
        expectedCredentialId: String,
        vault: VaultSession = ActiveVaultRuntime,
    ): ActiveVaultPasskeySignFailure? {
        val signing = vault.kdbxAccess()?.passkeySigningService()
            ?: return ActiveVaultPasskeySignFailure.LifecycleUnavailable
        return signing.revalidateBeforePublish(session.context, expectedCredentialId)
    }

    /** Delivers the system result only when the final authorization still holds. */
    fun publish(
        session: ActiveVaultPasskeySignSession,
        expectedCredentialId: String,
        vault: VaultSession = ActiveVaultRuntime,
        deliver: () -> Unit,
    ): ActiveVaultPasskeySignFailure? {
        val signing = vault.kdbxAccess()?.passkeySigningService()
            ?: return ActiveVaultPasskeySignFailure.LifecycleUnavailable
        return signing.publish(session.context, expectedCredentialId, deliver)
    }

    fun completeSigning(
        session: ActiveVaultPasskeySignSession,
        vault: VaultSession = ActiveVaultRuntime,
    ) {
        vault.completeLease(session.context.lease)
    }

    fun cancelSigning(
        session: ActiveVaultPasskeySignSession,
        vault: VaultSession = ActiveVaultRuntime,
    ) {
        vault.cancelLease(session.context.lease)
    }

    private fun mapSignFailure(failure: ActiveVaultFailure): ActiveVaultPasskeySignFailure =
        when (failure) {
            ActiveVaultFailure.Locked -> ActiveVaultPasskeySignFailure.Locked
            ActiveVaultFailure.Expired -> ActiveVaultPasskeySignFailure.Expired
            ActiveVaultFailure.UnknownLease -> ActiveVaultPasskeySignFailure.UnknownLease
            ActiveVaultFailure.RequestCompleted ->
                ActiveVaultPasskeySignFailure.RequestCompleted
            ActiveVaultFailure.RequestCancelled ->
                ActiveVaultPasskeySignFailure.RequestCancelled
            ActiveVaultFailure.SourceChanged -> ActiveVaultPasskeySignFailure.SourceChanged
            ActiveVaultFailure.CrossVaultRejected ->
                ActiveVaultPasskeySignFailure.CrossVaultRejected
            ActiveVaultFailure.EntryNotFound -> ActiveVaultPasskeySignFailure.EntryNotFound
            ActiveVaultFailure.CorruptedSource ->
                ActiveVaultPasskeySignFailure.CorruptedSource
            ActiveVaultFailure.WrongPurpose -> ActiveVaultPasskeySignFailure.WrongPurpose
            ActiveVaultFailure.LifecycleUnavailable ->
                ActiveVaultPasskeySignFailure.LifecycleUnavailable
            else -> ActiveVaultPasskeySignFailure.Locked
        }

    const val SIGN_REQUEST_TTL_MILLIS = 10 * 60 * 1000L

    suspend fun create(
        draft: ActiveVaultPasskeyDraft,
        vault: VaultSession = ActiveVaultRuntime,
        read: ActiveVaultHomeReadCoordinator = VaultContentReads.active,
    ): VaultWriteOutcome =
        VaultContentWriteService(
            vault = vault,
            onCommittedWrite = { read.afterCommittedWrite() },
            onRejectedWrite = { read.syncAfterWrite() },
        ).create(VaultWriteIntent.Create.Passkey(draft))
}

/** One live system passkey request bound to its PASSKEY lease. */
internal class ActiveVaultPasskeySignSession(
    val requestId: String,
    val context: ActiveVaultPasskeySignContext,
) {
    override fun toString(): String =
        "ActiveVaultPasskeySignSession(requestId=$requestId, uiKey=${context.descriptor.uiKey})"
}

internal sealed interface ActiveVaultPasskeySignStartResult {
    data class Started(val session: ActiveVaultPasskeySignSession) :
        ActiveVaultPasskeySignStartResult

    data class Failed(val failure: ActiveVaultPasskeySignFailure) :
        ActiveVaultPasskeySignStartResult
}

/**
 * Writes one passkey entry through the existing KDBX writer.
 *
 * The private key is already exportable PKCS#8 material and is written only to
 * encrypted KDBX fields. The adapter never creates a protected-preference cache,
 * a Room row or a legacy projection.
 */
internal class KeePassKdbxActiveVaultPasskeyPort(
    private val writer: KdbxWriteSessionPort,
    private val credentialProvider: () -> ActiveVaultCredentialOverride?,
) : ActiveVaultPasskeyCreatePort {

    override suspend fun createPasskey(
        lease: ActiveVaultLease,
        draft: ActiveVaultPasskeyDraft,
    ): ActiveVaultPasskeyCreateCommit {
        val uuid = UUID.randomUUID()
        val fields = ActiveVaultPasskeyFields.create(draft)
        val commit = try {
            val override = credentialOverride()
                ?: return ActiveVaultPasskeyCreateCommit.NotCommitted(
                    ActiveVaultFailure.Locked,
                    "no-live-credential",
                )
            writer.commit(
                databaseId = lease.databaseId,
                expectedRevisionToken = lease.sourceRevision,
                passwordOverride = override.password,
                keyFileBytesOverride = override.keyFileBytes,
            ) { session ->
                val created = KeePassNativeManagement.createEntry(
                    database = session.database,
                    targetGroupUuid = session.database.content.group.uuid,
                    fields = fields,
                    entryUuid = uuid,
                )
                // Create and bind are one mutation: a missing target aborts the
                // commit, so a passkey is never persisted without its binding.
                val updated = ActiveVaultPasskeyFields.bindToPasswordEntry(created, draft)
                KdbxMutationPlan(updatedDatabase = updated, result = uuid)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return error.toCreateCommit()
        }

        return when (val outcome = commit.outcome) {
            is KdbxWriteOutcome.Committed -> readBack(
                databaseId = lease.databaseId,
                sourceRevision = outcome.revision.sha256,
                nativeUuid = uuid.toString(),
                draft = draft,
            )

            is KdbxWriteOutcome.DurableNeedsRecovery ->
                ActiveVaultPasskeyCreateCommit.DurableNeedsRecovery(
                    databaseId = lease.databaseId,
                    nativeUuid = uuid.toString(),
                    sourceRevision = outcome.revision.sha256,
                    cause = outcome.cause.javaClass.simpleName,
                )

            is KdbxWriteOutcome.Conflict ->
                ActiveVaultPasskeyCreateCommit.NotCommitted(
                    failure = ActiveVaultFailure.SourceChanged,
                    cause = "revision-conflict",
                )

            KdbxWriteOutcome.NoChange ->
                ActiveVaultPasskeyCreateCommit.NotCommitted(
                    failure = ActiveVaultFailure.WriteUnavailable,
                    cause = "no-change",
                )

            is KdbxWriteOutcome.NotCommitted -> ActiveVaultPasskeyCreateCommit.NotCommitted(
                failure = outcome.cause.toFailure(),
                cause = outcome.cause.javaClass.simpleName,
            )
        }
    }

    private suspend fun readBack(
        databaseId: Long,
        sourceRevision: String,
        nativeUuid: String,
        draft: ActiveVaultPasskeyDraft,
    ): ActiveVaultPasskeyCreateCommit {
        // Reopen the persisted artifact rather than trusting the in-memory
        // candidate that produced it.
        writer.invalidateCache(databaseId)
        val override = credentialOverride()
            ?: return ActiveVaultPasskeyCreateCommit.DurableNeedsRecovery(
                databaseId = databaseId,
                nativeUuid = nativeUuid,
                sourceRevision = sourceRevision,
                cause = "credential-dropped-after-commit",
            )
        val session = writer.openNativeSession(
            databaseId = databaseId,
            passwordOverride = override.password,
            keyFileBytesOverride = override.keyFileBytes,
        ).getOrNull() ?: return ActiveVaultPasskeyCreateCommit.DurableNeedsRecovery(
            databaseId = databaseId,
            nativeUuid = nativeUuid,
            sourceRevision = sourceRevision,
            cause = "read-back-open-failed",
        )
        if (session.sourceRevision.sha256 != sourceRevision) {
            return ActiveVaultPasskeyCreateCommit.DurableNeedsRecovery(
                databaseId = databaseId,
                nativeUuid = nativeUuid,
                sourceRevision = sourceRevision,
                cause = "read-back-revision-mismatch",
            )
        }
        val entries = ActiveVaultEntryMapper.flatten(session.database, databaseId)
        val committed = entries.filter { entry ->
            entry.uuid.equals(nativeUuid, ignoreCase = true)
        }
        if (committed.size != 1 ||
            !ActiveVaultPasskeyFields.verify(committed.single(), draft)
        ) {
            return ActiveVaultPasskeyCreateCommit.DurableNeedsRecovery(
                databaseId = databaseId,
                nativeUuid = nativeUuid,
                sourceRevision = sourceRevision,
                cause = "read-back-verification-failed",
            )
        }
        if (draft.boundPasswordEntryUuid != null) {
            val bound = entries.firstOrNull { entry ->
                entry.uuid.equals(draft.boundPasswordEntryUuid, ignoreCase = true)
            }
            if (bound == null || !ActiveVaultPasskeyFields.verifyBinding(bound, draft)) {
                return ActiveVaultPasskeyCreateCommit.DurableNeedsRecovery(
                    databaseId = databaseId,
                    nativeUuid = nativeUuid,
                    sourceRevision = sourceRevision,
                    cause = "read-back-binding-verification-failed",
                )
            }
        }
        return ActiveVaultPasskeyCreateCommit.Committed(
            databaseId = databaseId,
            nativeUuid = nativeUuid,
            sourceRevision = sourceRevision,
            entries = entries,
        )
    }

    private fun credentialOverride(): ActiveVaultCredentialOverride? =
        credentialProvider()

    private fun Throwable.toCreateCommit(): ActiveVaultPasskeyCreateCommit =
        ActiveVaultPasskeyCreateCommit.NotCommitted(
            failure = toFailure(),
            cause = javaClass.simpleName,
        )

    private fun Throwable.toFailure(): ActiveVaultFailure {
        val root = rootCause()
        if (root is KeePassDatabaseReadOnlyException) return ActiveVaultFailure.ReadOnly
        if (root is KeePassSourceChangedException) return ActiveVaultFailure.SourceChanged
        if (root is KeePassOperationException) {
            return when (root.code) {
                KeePassErrorCode.DATABASE_READ_ONLY -> ActiveVaultFailure.ReadOnly
                KeePassErrorCode.INVALID_CREDENTIAL,
                KeePassErrorCode.KEY_FILE_UNAVAILABLE,
                KeePassErrorCode.URI_PERMISSION_DENIED -> ActiveVaultFailure.InvalidRequest
                else -> ActiveVaultFailure.WriteUnavailable
            }
        }
        val message = (root.message ?: message ?: "").lowercase()
        if (message.contains("source changed") || message.contains("conflict")) {
            return ActiveVaultFailure.SourceChanged
        }
        return ActiveVaultFailure.WriteUnavailable
    }
}

/** Adapter between the passkey writer's domain result and the vault write seam. */
internal class VaultPasskeyWriteAdapter(
    private val service: ActiveVaultPasskeyWriteService,
) : VaultPasskeyWritePort {

    override suspend fun create(
        lease: ActiveVaultLease,
        draft: ActiveVaultPasskeyDraft,
        onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
    ): VaultWriteOutcome =
        when (val result = service.create(lease, draft, onCommitted)) {
            is ActiveVaultPasskeyWriteResult.Created -> VaultWriteOutcome.Committed(
                change = VaultWriteChange.CREATED,
                kind = null,
                contentId = result.identity,
                sourceRevision = result.sourceRevision,
            )
            is ActiveVaultPasskeyWriteResult.Rejected -> VaultWriteOutcome.Rejected(
                failure = result.failure,
                retryable = result.retryable,
                cause = result.cause,
                detail = result.detail,
            )
        }
}
