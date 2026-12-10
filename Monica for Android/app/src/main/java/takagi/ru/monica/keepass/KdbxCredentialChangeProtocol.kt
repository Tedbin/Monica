package takagi.ru.monica.keepass

import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import takagi.ru.monica.utils.KeePassCredentialSupport

/**
 * KDX-16-B formal credential-change protocol.
 *
 * It reuses [KdbxWriteTransaction] for the durable write and adds only the
 * credential-specific orchestration:
 *
 * 1. PREPARE: authenticate/re-read the current source and base revision.
 * 2. CANDIDATE_CREATE: re-encode the full database with the new composite
 *    credential.
 * 3. CANDIDATE_VERIFY: reopen the candidate with the new credential and prove
 *    the old credential is rejected when the credential actually changed.
 * 4. INTENT: persist a secret-free [WriteRecoveryDescriptor.CredentialChange].
 * 5. REPLACE: atomically replace the source (the commit point).
 * 6. PROJECTION: replay metadata projection, then re-open the durable source.
 *
 * Failures before REPLACE keep the old source and old credential. Failures
 * after REPLACE never roll the source back and are reported as durable
 * recovery. Historical recovery copies and user key files are never deleted
 * or re-encrypted by this protocol.
 */
internal enum class KdbxCredentialStage {
    PREPARE,
    CANDIDATE_CREATE,
    CANDIDATE_VERIFY,
    INTENT,
    REPLACE,
    PROJECTION,
}

internal enum class KdbxCredentialFaultMode {
    LOCK,
    CANCEL,
    PROCESS_DEATH,
    FAIL,
}

internal enum class KdbxCredentialBoundary {
    BEFORE,
    AFTER,
}

internal fun interface KdbxCredentialFaultInjector {
    suspend fun onStage(stage: KdbxCredentialStage, boundary: KdbxCredentialBoundary)

    companion object {
        val None = KdbxCredentialFaultInjector { _, _ -> }
    }
}

internal fun interface KdbxCredentialLockGate {
    fun isLocked(): Boolean

    companion object {
        val Unlocked = KdbxCredentialLockGate { false }
    }
}

/**
 * Deterministic stage failure used by the KDX-16-B fault matrix. It is a test
 * seam; production leaves the injector at [KdbxCredentialFaultInjector.None].
 */
internal class KdbxCredentialFaultPlan(
    private val stage: KdbxCredentialStage,
    private val mode: KdbxCredentialFaultMode,
    private val boundary: KdbxCredentialBoundary = KdbxCredentialBoundary.BEFORE,
) : KdbxCredentialFaultInjector {
    override suspend fun onStage(stage: KdbxCredentialStage, boundary: KdbxCredentialBoundary) {
        if (stage != this.stage || boundary != this.boundary) return
        throw signal(this.stage, mode)
    }

    private fun signal(stage: KdbxCredentialStage, mode: KdbxCredentialFaultMode): Throwable = when (mode) {
        KdbxCredentialFaultMode.LOCK -> KdbxCredentialLocked(stage)
        KdbxCredentialFaultMode.CANCEL -> KdbxCredentialCanceled(stage)
        KdbxCredentialFaultMode.PROCESS_DEATH -> KdbxCredentialProcessTermination(stage)
        KdbxCredentialFaultMode.FAIL -> KdbxCredentialInjectedFailure(stage)
    }
}

internal class KdbxCredentialLocked(
    val stage: KdbxCredentialStage,
) : IllegalStateException("credential-change-locked:${stage.name}")

internal class KdbxCredentialCanceled(
    val stage: KdbxCredentialStage,
) : CancellationException("credential-change-canceled:${stage.name}")

internal class KdbxCredentialProcessTermination(
    val stage: KdbxCredentialStage,
) : KdbxProcessTerminationSignal("credential-change-process-termination:${stage.name}")

internal class KdbxCredentialInjectedFailure(
    val stage: KdbxCredentialStage,
) : IllegalStateException("credential-change-injected-failure:${stage.name}")

/**
 * The source was already replaced with the new credential, but a later stage
 * could not finish. Callers must not retry with the old credential and must not
 * report plain failure; the user has to unlock with the new credential.
 */
internal class KeePassCredentialChangeDurableException(
    val revision: KeePassSourceRevision,
    val stage: KdbxCredentialStage,
    val reason: String,
) : IllegalStateException(
    "credential-change-durable:$reason; unlock with the new credential to complete recovery; " +
        "historical copies still require the old credential"
)

/**
 * In-memory composite credential. It is never persisted; [wipe] clears the
 * key-file copy after the attempt. Passwords are immutable JVM strings and are
 * only retained for the lifetime of this request object.
 */
internal class KdbxCredentialMaterial private constructor(
    val password: String?,
    private var keyFileBytes: ByteArray?,
) {
    val hasPassword: Boolean get() = !password.isNullOrEmpty()

    val hasKeyFile: Boolean get() = keyFileBytes?.isNotEmpty() == true

    fun credentials(): Credentials =
        KeePassCredentialSupport.buildExactCredentials(password.orEmpty(), keyFileBytes)

    fun wipe() {
        keyFileBytes?.fill(0)
        keyFileBytes = null
    }

    override fun toString(): String =
        "KdbxCredentialMaterial(password=$hasPassword, keyFile=$hasKeyFile)"

    companion object {
        fun of(password: String?, keyFileBytes: ByteArray?): KdbxCredentialMaterial {
            require(!password.isNullOrEmpty() || (keyFileBytes != null && keyFileBytes.isNotEmpty())) {
                "credential-required"
            }
            return KdbxCredentialMaterial(
                password = password?.takeIf { it.isNotEmpty() },
                keyFileBytes = keyFileBytes?.copyOf(),
            )
        }
    }
}

internal data class KdbxCredentialChangeRequest(
    val databaseId: Long,
    val expectedBaseRevision: KeePassSourceRevision,
    val newCredential: KdbxCredentialMaterial,
    val keyFileMode: KeePassKeyFileChangeMode = KeePassKeyFileChangeMode.KEEP_CURRENT,
    val replacementKeyFileUri: String? = null,
    val replacementKeyFileName: String? = null,
    val replacementKeyFileFingerprint: String? = null,
    val transactionId: String = UUID.randomUUID().toString(),
    val readOnly: Boolean = false,
) {
    val artifactNamePrefix: String
        get() = "keepass-credential-$databaseId-${transactionId.replace("-", "")}-"
}

internal class KdbxCredentialPrepared(
    val baseRevision: KeePassSourceRevision,
    val baseDatabase: KeePassDatabase,
    val baseCredentials: Credentials,
) {
    private val baseFingerprint: ByteArray = baseCredentials.computeIdentityFingerprint()

    fun sameCredentialAs(candidate: Credentials): Boolean {
        val candidateFingerprint = candidate.computeIdentityFingerprint()
        return try {
            baseFingerprint.contentEquals(candidateFingerprint)
        } finally {
            candidateFingerprint.fill(0)
        }
    }

    fun clear() {
        baseFingerprint.fill(0)
    }
}

internal sealed interface KdbxCredentialPrepareResult {
    data class Ready(val prepared: KdbxCredentialPrepared) : KdbxCredentialPrepareResult

    data class Conflict(val diskRevision: KeePassSourceRevision) : KdbxCredentialPrepareResult

    data class Rejected(val reason: String) : KdbxCredentialPrepareResult

    data class Failed(val reason: String) : KdbxCredentialPrepareResult
}

internal data class KdbxCredentialDurableVerification(
    val revision: KeePassSourceRevision,
    val newCredentialOpens: Boolean,
    val oldCredentialRejected: Boolean,
) {
    val isDurable: Boolean
        get() = newCredentialOpens && oldCredentialRejected
}

internal data class KdbxCredentialFinalization(
    val settings: KeePassDatabaseSettingsSnapshot,
    val retainedInternalKeyFile: Boolean,
)

internal interface KdbxCredentialChangeGateway {
    suspend fun prepare(request: KdbxCredentialChangeRequest): KdbxCredentialPrepareResult

    suspend fun commit(
        request: KdbxCredentialChangeRequest,
        prepared: KdbxCredentialPrepared,
        boundaryHook: KdbxWriteBoundaryHook,
    ): KdbxWriteCommit<Unit>

    suspend fun verifyDurable(
        request: KdbxCredentialChangeRequest,
        prepared: KdbxCredentialPrepared,
        durableRevision: KeePassSourceRevision,
    ): KdbxCredentialDurableVerification

    suspend fun finalize(
        request: KdbxCredentialChangeRequest,
        prepared: KdbxCredentialPrepared,
        durableRevision: KeePassSourceRevision,
    ): KdbxCredentialFinalization

    /** Reads the on-disk revision without opening the database. */
    suspend fun currentRevision(request: KdbxCredentialChangeRequest): KeePassSourceRevision?
}

internal data class KdbxCredentialBoundaryNotice(
    val historicalCopiesOpenWithOldCredential: Boolean = true,
    val userKeyFilesRetained: Boolean = true,
    val internalKeyFileCopyCreated: Boolean = false,
    val fallbackOpenMaterialPersisted: Boolean = false,
    val code: String = "historical-copies-require-old-credential",
)

internal sealed interface KdbxCredentialChangeResult {
    val transactionId: String

    data class Success(
        override val transactionId: String,
        val revision: KeePassSourceRevision,
        val finalization: KdbxCredentialFinalization,
        val boundary: KdbxCredentialBoundaryNotice = KdbxCredentialBoundaryNotice(),
    ) : KdbxCredentialChangeResult

    data class PreCommitAborted(
        override val transactionId: String,
        val stage: KdbxCredentialStage,
        val reason: String,
        val canRetry: Boolean = true,
        val locked: Boolean = false,
    ) : KdbxCredentialChangeResult

    data class PostCommitDurableRecoveryNeeded(
        override val transactionId: String,
        val revision: KeePassSourceRevision,
        val stage: KdbxCredentialStage,
        val reason: String,
        val boundary: KdbxCredentialBoundaryNotice = KdbxCredentialBoundaryNotice(),
    ) : KdbxCredentialChangeResult

    data class ConcurrentConflict(
        override val transactionId: String,
        val expectedRevision: KeePassSourceRevision,
        val diskRevision: KeePassSourceRevision?,
    ) : KdbxCredentialChangeResult

    data class ReadOnlyRejected(
        override val transactionId: String,
    ) : KdbxCredentialChangeResult

    data class Locked(
        override val transactionId: String,
        val stage: KdbxCredentialStage,
    ) : KdbxCredentialChangeResult

    data class Canceled(
        override val transactionId: String,
        val stage: KdbxCredentialStage,
    ) : KdbxCredentialChangeResult

    data class ProcessTerminated(
        override val transactionId: String,
        val stage: KdbxCredentialStage,
    ) : KdbxCredentialChangeResult
}

internal class KdbxCredentialChangeProtocol(
    private val faultInjector: KdbxCredentialFaultInjector = KdbxCredentialFaultInjector.None,
    private val lockGate: KdbxCredentialLockGate = KdbxCredentialLockGate.Unlocked,
) {
    private val outcomes = ConcurrentHashMap<String, KdbxCredentialChangeResult>()

    fun outcome(transactionId: String): KdbxCredentialChangeResult? = outcomes[transactionId]

    suspend fun change(
        request: KdbxCredentialChangeRequest,
        gateway: KdbxCredentialChangeGateway,
    ): KdbxCredentialChangeResult {
        if (request.readOnly) {
            return record(KdbxCredentialChangeResult.ReadOnlyRejected(request.transactionId))
        }
        var stage = KdbxCredentialStage.PREPARE
        var prepared: KdbxCredentialPrepared? = null
        try {
            runStage(stage, KdbxCredentialBoundary.BEFORE)
            when (val preparedResult = gateway.prepare(request)) {
                is KdbxCredentialPrepareResult.Ready -> prepared = preparedResult.prepared
                is KdbxCredentialPrepareResult.Conflict -> return record(
                    KdbxCredentialChangeResult.ConcurrentConflict(
                        transactionId = request.transactionId,
                        expectedRevision = request.expectedBaseRevision,
                        diskRevision = preparedResult.diskRevision,
                    )
                )
                is KdbxCredentialPrepareResult.Rejected -> return record(
                    aborted(request, stage, preparedResult.reason)
                )
                is KdbxCredentialPrepareResult.Failed -> return record(
                    aborted(request, stage, preparedResult.reason, canRetry = true)
                )
            }
            runStage(stage, KdbxCredentialBoundary.AFTER)

            val effectivePrepared = prepared
                ?: return record(aborted(request, stage, "prepare-lost"))
            stage = KdbxCredentialStage.CANDIDATE_CREATE
            val hook = KdbxWriteBoundaryHook { boundary, phase ->
                val mapped = boundary.toCredentialStage() ?: return@KdbxWriteBoundaryHook
                stage = mapped
                runStage(mapped, phase.toCredentialBoundary())
            }
            val commit = gateway.commit(request, effectivePrepared, hook)

            return when (val outcome = commit.outcome) {
                KdbxWriteOutcome.NoChange -> record(
                    aborted(request, KdbxCredentialStage.CANDIDATE_CREATE, "no-change")
                )
                is KdbxWriteOutcome.Conflict -> record(
                    KdbxCredentialChangeResult.ConcurrentConflict(
                        transactionId = request.transactionId,
                        expectedRevision = outcome.expected,
                        diskRevision = outcome.actual,
                    )
                )
                is KdbxWriteOutcome.NotCommitted -> record(
                    classifyFailure(request, outcome.stage.toCredentialStage(), outcome.cause)
                )
                is KdbxWriteOutcome.DurableNeedsRecovery -> record(
                    durable(
                        request = request,
                        revision = outcome.revision,
                        stage = outcome.stage.toCredentialStage(),
                        reason = outcome.cause.message ?: outcome.cause.javaClass.simpleName,
                    )
                )
                is KdbxWriteOutcome.Committed -> completeCommitted(
                    request = request,
                    prepared = effectivePrepared,
                    gateway = gateway,
                    revision = outcome.revision,
                )
            }
        } catch (death: KdbxProcessTerminationSignal) {
            val result = KdbxCredentialChangeResult.ProcessTerminated(
                transactionId = request.transactionId,
                stage = (death as? KdbxCredentialProcessTermination)?.stage ?: stage,
            )
            outcomes[request.transactionId] = result
            throw death
        } catch (cancelled: CancellationException) {
            val current = runCatching { gateway.currentRevision(request) }.getOrNull()
            val result = when {
                current == null || current == request.expectedBaseRevision ->
                    KdbxCredentialChangeResult.Canceled(request.transactionId, stage)
                stage == KdbxCredentialStage.REPLACE || stage == KdbxCredentialStage.PROJECTION ->
                    durable(request, current, stage, "canceled")
                else -> KdbxCredentialChangeResult.ConcurrentConflict(
                    transactionId = request.transactionId,
                    expectedRevision = request.expectedBaseRevision,
                    diskRevision = current,
                )
            }
            outcomes[request.transactionId] = result
            throw cancelled
        } catch (locked: KdbxCredentialLocked) {
            return record(
                if (locked.stage == KdbxCredentialStage.REPLACE ||
                    locked.stage == KdbxCredentialStage.PROJECTION
                ) {
                    KdbxCredentialChangeResult.PreCommitAborted(
                        transactionId = request.transactionId,
                        stage = locked.stage,
                        reason = "locked",
                        canRetry = true,
                        locked = true,
                    )
                } else {
                    KdbxCredentialChangeResult.Locked(request.transactionId, locked.stage)
                }
            )
        } catch (error: Throwable) {
            return record(
                aborted(
                    request = request,
                    stage = stage,
                    reason = error.message ?: error.javaClass.simpleName,
                )
            )
        } finally {
            prepared?.clear()
            request.newCredential.wipe()
        }
    }

    private suspend fun completeCommitted(
        request: KdbxCredentialChangeRequest,
        prepared: KdbxCredentialPrepared?,
        gateway: KdbxCredentialChangeGateway,
        revision: KeePassSourceRevision,
    ): KdbxCredentialChangeResult {
        val effectivePrepared = prepared
            ?: return record(durable(request, revision, KdbxCredentialStage.PROJECTION, "prepared-lost"))
        val verification = try {
            withContext(NonCancellable) {
                gateway.verifyDurable(request, effectivePrepared, revision)
            }
        } catch (death: KdbxCredentialProcessTermination) {
            throw death
        } catch (error: Throwable) {
            return record(
                durable(
                    request,
                    revision,
                    KdbxCredentialStage.PROJECTION,
                    "post-commit-verify-failed:${error.message ?: error.javaClass.simpleName}",
                )
            )
        }
        if (!verification.isDurable) {
            return record(
                durable(
                    request,
                    revision,
                    KdbxCredentialStage.PROJECTION,
                    if (!verification.newCredentialOpens) {
                        "durable-source-does-not-open-with-new-credential"
                    } else {
                        "durable-source-still-opens-with-old-credential"
                    },
                )
            )
        }
        val finalization = try {
            withContext(NonCancellable) {
                gateway.finalize(request, effectivePrepared, verification.revision)
            }
        } catch (death: KdbxCredentialProcessTermination) {
            throw death
        } catch (error: Throwable) {
            return record(
                durable(
                    request,
                    verification.revision,
                    KdbxCredentialStage.PROJECTION,
                    "post-commit-registration-failed:${error.message ?: error.javaClass.simpleName}",
                )
            )
        }
        return record(
            KdbxCredentialChangeResult.Success(
                transactionId = request.transactionId,
                revision = verification.revision,
                finalization = finalization,
            )
        )
    }

    private suspend fun runStage(stage: KdbxCredentialStage, boundary: KdbxCredentialBoundary) {
        if (boundary == KdbxCredentialBoundary.BEFORE && lockGate.isLocked()) {
            throw KdbxCredentialLocked(stage)
        }
        faultInjector.onStage(stage, boundary)
    }

    private fun classifyFailure(
        request: KdbxCredentialChangeRequest,
        stage: KdbxCredentialStage,
        cause: Throwable,
    ): KdbxCredentialChangeResult = when (cause) {
        is KdbxCredentialLocked -> KdbxCredentialChangeResult.Locked(request.transactionId, cause.stage)
        else -> aborted(
            request = request,
            stage = stage,
            reason = cause.message ?: cause.javaClass.simpleName,
        )
    }

    private fun aborted(
        request: KdbxCredentialChangeRequest,
        stage: KdbxCredentialStage,
        reason: String,
        canRetry: Boolean = true,
    ): KdbxCredentialChangeResult = KdbxCredentialChangeResult.PreCommitAborted(
        transactionId = request.transactionId,
        stage = stage,
        reason = reason,
        canRetry = canRetry,
    )

    private fun durable(
        request: KdbxCredentialChangeRequest,
        revision: KeePassSourceRevision,
        stage: KdbxCredentialStage,
        reason: String,
    ): KdbxCredentialChangeResult = KdbxCredentialChangeResult.PostCommitDurableRecoveryNeeded(
        transactionId = request.transactionId,
        revision = revision,
        stage = stage,
        reason = reason,
    )

    private fun record(result: KdbxCredentialChangeResult): KdbxCredentialChangeResult {
        outcomes[result.transactionId] = result
        return result
    }
}

internal fun KdbxWriteBoundary.toCredentialStage(): KdbxCredentialStage? = when (this) {
    KdbxWriteBoundary.PREPARE -> null
    KdbxWriteBoundary.CANDIDATE_CREATE -> KdbxCredentialStage.CANDIDATE_CREATE
    KdbxWriteBoundary.CANDIDATE_VERIFY -> KdbxCredentialStage.CANDIDATE_VERIFY
    KdbxWriteBoundary.INTENT -> KdbxCredentialStage.INTENT
    KdbxWriteBoundary.REPLACE -> KdbxCredentialStage.REPLACE
    KdbxWriteBoundary.PROJECTION -> KdbxCredentialStage.PROJECTION
}

internal fun KdbxWriteBoundaryPhase.toCredentialBoundary(): KdbxCredentialBoundary = when (this) {
    KdbxWriteBoundaryPhase.BEFORE -> KdbxCredentialBoundary.BEFORE
    KdbxWriteBoundaryPhase.AFTER -> KdbxCredentialBoundary.AFTER
}

internal fun KdbxWriteStage.toCredentialStage(): KdbxCredentialStage = when (this) {
    KdbxWriteStage.BASE_CHECK,
    KdbxWriteStage.MUTATION -> KdbxCredentialStage.PREPARE
    KdbxWriteStage.CONTENT_PROTOCOL,
    KdbxWriteStage.ENCODE -> KdbxCredentialStage.CANDIDATE_CREATE
    KdbxWriteStage.CANDIDATE_VERIFY -> KdbxCredentialStage.CANDIDATE_VERIFY
    KdbxWriteStage.INTENT -> KdbxCredentialStage.INTENT
    KdbxWriteStage.REPLACE -> KdbxCredentialStage.REPLACE
    KdbxWriteStage.OUTBOX_FINALIZATION,
    KdbxWriteStage.ROOM_CALLBACK -> KdbxCredentialStage.PROJECTION
}

internal enum class KdbxCredentialRecoveryDisposition {
    ABORTED,
    DURABLE,
    CONFLICT,
}

internal data class KdbxCredentialRecoveryNotice(
    val transactionId: String,
    val disposition: KdbxCredentialRecoveryDisposition,
    val revision: KeePassSourceRevision,
    val requiresNewCredentialReentry: Boolean,
    val projectionPending: Boolean = false,
    val historicalCopiesRetained: Boolean = true,
    val boundary: KdbxCredentialBoundaryNotice = KdbxCredentialBoundaryNotice(),
)

@Suppress("UNUSED_PARAMETER")
internal fun KdbxRecoveryOutcome.toCredentialRecoveryNotice(
    record: KdbxRecoveryRecord?,
): KdbxCredentialRecoveryNotice {
    val descriptor = record?.descriptor as? WriteRecoveryDescriptor.CredentialChange
    val boundary = KdbxCredentialBoundaryNotice(
        historicalCopiesOpenWithOldCredential =
            descriptor?.historicalCopiesRetained ?: true,
        internalKeyFileCopyCreated = false,
        fallbackOpenMaterialPersisted = false,
    )
    return when (state) {
        KdbxRecoveryState.ABORTED -> KdbxCredentialRecoveryNotice(
            transactionId = transactionId,
            disposition = KdbxCredentialRecoveryDisposition.ABORTED,
            revision = currentRevision,
            requiresNewCredentialReentry = false,
            historicalCopiesRetained = boundary.historicalCopiesOpenWithOldCredential,
            boundary = boundary,
        )
        KdbxRecoveryState.DURABLE,
        KdbxRecoveryState.PROJECTION_REPLAYED,
        KdbxRecoveryState.ALREADY_APPLIED -> KdbxCredentialRecoveryNotice(
            transactionId = transactionId,
            disposition = KdbxCredentialRecoveryDisposition.DURABLE,
            revision = currentRevision,
            requiresNewCredentialReentry =
                descriptor?.newCredentialReentryRequired ?: true,
            projectionPending = projectionPending,
            historicalCopiesRetained = boundary.historicalCopiesOpenWithOldCredential,
            boundary = boundary,
        )
        KdbxRecoveryState.CONFLICT,
        KdbxRecoveryState.ROLLBACK_REFUSED,
        KdbxRecoveryState.UNKNOWN -> KdbxCredentialRecoveryNotice(
            transactionId = transactionId,
            disposition = KdbxCredentialRecoveryDisposition.CONFLICT,
            revision = currentRevision,
            requiresNewCredentialReentry = true,
            projectionPending = projectionPending,
            historicalCopiesRetained = boundary.historicalCopiesOpenWithOldCredential,
            boundary = boundary,
        )
    }
}

internal fun interface KdbxCredentialArtifactCleaner {
    /** Removes only this transaction's orphan candidate files. Returns the count. */
    suspend fun clean(transactionId: String): Int

    companion object {
        val None = KdbxCredentialArtifactCleaner { 0 }
    }
}

internal data class KdbxCredentialRecoveryReport(
    val databaseId: Long,
    val currentRevision: KeePassSourceRevision,
    val notices: List<KdbxCredentialRecoveryNotice>,
) {
    val requiresNewCredentialReentry: Boolean
        get() = notices.any { it.requiresNewCredentialReentry }

    val hasConflict: Boolean
        get() = notices.any { it.disposition == KdbxCredentialRecoveryDisposition.CONFLICT }

    val historicalCopiesRetained: Boolean
        get() = notices.all { it.historicalCopiesRetained }
}

/**
 * Credential-change recovery classifier. It delegates the durable decision to
 * [KdbxWriteRecoveryExecutor] (source revision decides aborted/durable/conflict)
 * and only adds the credential boundary notice plus orphan-candidate cleanup.
 *
 * The executor never writes the source during recovery and never deletes
 * historical recovery copies or user key files.
 */
internal class KdbxCredentialChangeRecovery(
    private val executor: KdbxWriteRecoveryExecutor,
    private val ledger: KdbxRecoveryLedgerPort,
    private val artifactCleaner: KdbxCredentialArtifactCleaner = KdbxCredentialArtifactCleaner.None,
) {
    suspend fun recover(
        databaseId: Long,
        currentRevision: KeePassSourceRevision,
    ): KdbxCredentialRecoveryReport {
        val records = ledger.recoverable(databaseId)
            .filter { record ->
                record.databaseId == databaseId &&
                    record.descriptor is WriteRecoveryDescriptor.CredentialChange
            }
        val pairs = records.map { record ->
            record to executor.recoverRecord(record, currentRevision)
        }
        pairs.forEach { (record, outcome) ->
            if (shouldClean(outcome)) {
                artifactCleaner.clean(record.transactionId)
            }
        }
        return KdbxCredentialRecoveryReport(
            databaseId = databaseId,
            currentRevision = currentRevision,
            notices = pairs.map { (record, outcome) ->
                outcome.toCredentialRecoveryNotice(record)
            },
        )
    }

    private fun shouldClean(outcome: KdbxRecoveryOutcome): Boolean = when (outcome.state) {
        KdbxRecoveryState.ABORTED,
        KdbxRecoveryState.ALREADY_APPLIED,
        KdbxRecoveryState.PROJECTION_REPLAYED -> true
        KdbxRecoveryState.DURABLE -> !outcome.projectionPending
        KdbxRecoveryState.CONFLICT,
        KdbxRecoveryState.ROLLBACK_REFUSED,
        KdbxRecoveryState.UNKNOWN -> false
    }
}
