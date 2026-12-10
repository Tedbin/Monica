package takagi.ru.monica.keepass

import kotlinx.coroutines.CancellationException

/**
 * Formal write-recovery executor for the single KDBX writer.
 *
 * It consumes the durable ledger created by [KdbxWriteTransaction] and makes
 * exactly three recovery decisions reproducible after process death:
 *
 * - `aborted`: the source is still at the base revision; projection is not
 *   replayed and pre-commit material may be discarded once.
 * - `durable`: the source already equals the candidate revision; only the
 *   projection is replayed. The source is never written by this executor.
 * - `conflict`: the source revision is unknown; neither the source nor the
 *   projection is changed.
 *
 * Explicit source restore is a separate, permissioned operation. It is never
 * invoked by [recover].
 */
internal enum class KdbxRecoveryState {
    ABORTED,
    DURABLE,
    PROJECTION_REPLAYED,
    ALREADY_APPLIED,
    CONFLICT,
    ROLLBACK_REFUSED,
    UNKNOWN,
}

internal data class KdbxRecoveryOutcome(
    val transactionId: String,
    val state: KdbxRecoveryState,
    val currentRevision: KeePassSourceRevision,
    val content: KdbxContentCommitDescriptor? = null,
    val projectionPending: Boolean = false,
    val cause: String? = null,
)

internal data class KdbxRecoveryReport(
    val databaseId: Long,
    val currentRevision: KeePassSourceRevision,
    val outcomes: List<KdbxRecoveryOutcome>,
) {
    val projectionPending: Boolean
        get() = outcomes.any { it.projectionPending }

    val hasConflict: Boolean
        get() = outcomes.any { it.state == KdbxRecoveryState.CONFLICT }
}

internal data class KdbxRecoveryRecord(
    val transactionId: String,
    val databaseId: Long,
    val baseRevision: KeePassSourceRevision,
    val candidateRevision: KeePassSourceRevision,
    val projectionKind: KeePassWriteProjectionKind,
    val commitState: KeePassWriteCommitState,
    val projectionState: KeePassProjectionState,
    val content: KdbxContentCommitDescriptor?,
    val idempotencyKey: String,
    /** Full non-secret recovery descriptor, including credential changes. */
    val descriptor: WriteRecoveryDescriptor? = null,
)

internal fun KeePassWriteIntent.toKdbxRecoveryRecord(): KdbxRecoveryRecord =
    KdbxRecoveryRecord(
        transactionId = transactionId,
        databaseId = databaseId,
        baseRevision = baseRevision,
        candidateRevision = candidateRevision,
        projectionKind = resolvedProjectionKind,
        commitState = enumValueOrDefault(commitState, KeePassWriteCommitState.INTENT),
        projectionState = enumValueOrDefault(
            projectionState,
            if (resolvedProjectionKind == KeePassWriteProjectionKind.NONE) {
                KeePassProjectionState.NONE
            } else {
                KeePassProjectionState.PENDING
            },
        ),
        content = recoveryDescriptor?.let(KdbxContentCommitDescriptor::fromRecoveryDescriptor),
        idempotencyKey = idempotencyKey,
        descriptor = recoveryDescriptor,
    )

internal data class KdbxProjectionReplayRequest(
    val transactionId: String,
    val databaseId: Long,
    val projectionKind: KeePassWriteProjectionKind,
    val content: KdbxContentCommitDescriptor?,
    val durableRevision: KeePassSourceRevision,
    val idempotencyKey: String,
) {
    /**
     * Stable across restarts for the same committed content. Implementations
     * must upsert by this key and never insert a second projection row.
     */
    val projectionKey: String
        get() = content?.projectionKey
            ?: "revision:$databaseId:${durableRevision.sha256}:${durableRevision.sizeBytes}"
}

internal interface KdbxRecoveryLedgerPort {
    suspend fun recoverable(databaseId: Long): List<KdbxRecoveryRecord>

    suspend fun get(transactionId: String): KdbxRecoveryRecord?

    suspend fun markDurable(transactionId: String)

    suspend fun markProjectionApplied(transactionId: String)

    suspend fun markAborted(transactionId: String)

    suspend fun markConflict(transactionId: String, currentRevision: KeePassSourceRevision)
}

internal fun interface KdbxRecoveryProjectionPort {
    suspend fun replay(request: KdbxProjectionReplayRequest)
}

internal fun interface KdbxRecoveryRollbackPort {
    suspend fun discard(record: KdbxRecoveryRecord)
}

internal interface KdbxExplicitSourceRestorePort {
    suspend fun currentRevision(databaseId: Long): KeePassSourceRevision?

    /** Replaces the source with the verified base copy and returns its revision. */
    suspend fun restoreBaseCopy(
        record: KdbxRecoveryRecord,
        expectedCurrentRevision: KeePassSourceRevision,
    ): KeePassSourceRevision
}

internal data class KdbxExplicitSourceRestoreRequest(
    val record: KdbxRecoveryRecord,
    val authorized: Boolean,
    val locked: Boolean,
)

internal sealed interface KdbxSourceRestoreResult {
    data object PermissionDenied : KdbxSourceRestoreResult

    data object Locked : KdbxSourceRestoreResult

    data object AlreadyRestored : KdbxSourceRestoreResult

    data class Restored(
        val revision: KeePassSourceRevision,
        val content: KdbxContentCommitDescriptor?,
    ) : KdbxSourceRestoreResult

    data class Conflict(val currentRevision: KeePassSourceRevision) : KdbxSourceRestoreResult

    data class Failed(val cause: String) : KdbxSourceRestoreResult
}

internal class KdbxWriteRecoveryExecutor(
    private val ledger: KdbxRecoveryLedgerPort,
    private val projection: KdbxRecoveryProjectionPort,
    private val rollback: KdbxRecoveryRollbackPort = KdbxRecoveryRollbackPort { },
    private val sourceRestore: KdbxExplicitSourceRestorePort? = null,
) {
    /**
     * Runs every recoverable intent for [databaseId] against one observed
     * revision. Recovery is idempotent: a second run returns
     * [KdbxRecoveryState.ALREADY_APPLIED] and performs no side effect.
     */
    suspend fun recover(
        databaseId: Long,
        currentRevision: KeePassSourceRevision,
    ): KdbxRecoveryReport {
        val records = ledger.recoverable(databaseId)
            .filter { it.databaseId == databaseId }
        val outcomes = records.map { recoverRecord(it, currentRevision) }
        return KdbxRecoveryReport(
            databaseId = databaseId,
            currentRevision = currentRevision,
            outcomes = outcomes,
        )
    }

    suspend fun recoverRecord(
        record: KdbxRecoveryRecord,
        currentRevision: KeePassSourceRevision,
    ): KdbxRecoveryOutcome = when (
        KeePassWriteRecoveryDecision.decide(
            currentRevision = currentRevision,
            baseRevision = record.baseRevision,
            candidateRevision = record.candidateRevision,
        )
    ) {
        KeePassWriteRecoveryDecision.ABORT_BASE ->
            recoverAborted(record, currentRevision)
        KeePassWriteRecoveryDecision.REPLAY_CANDIDATE ->
            recoverDurable(record, currentRevision)
        KeePassWriteRecoveryDecision.CONFLICT_UNKNOWN ->
            recoverConflict(record, currentRevision)
    }

    /**
     * Pre-commit write-failure rollback. It is only valid while the source is
     * still at the base revision. A durable candidate is never rolled back.
     */
    suspend fun rollbackPreCommit(
        record: KdbxRecoveryRecord,
        currentRevision: KeePassSourceRevision,
    ): KdbxRecoveryOutcome = when (
        KeePassWriteRecoveryDecision.decide(
            currentRevision = currentRevision,
            baseRevision = record.baseRevision,
            candidateRevision = record.candidateRevision,
        )
    ) {
        KeePassWriteRecoveryDecision.ABORT_BASE -> {
            if (record.commitState == KeePassWriteCommitState.ABORTED) {
                abortedOutcome(record, currentRevision)
            } else {
                discardOnce(record, currentRevision)
            }
        }
        KeePassWriteRecoveryDecision.REPLAY_CANDIDATE ->
            KdbxRecoveryOutcome(
                transactionId = record.transactionId,
                state = KdbxRecoveryState.ROLLBACK_REFUSED,
                currentRevision = currentRevision,
                content = record.content,
                cause = "durable-revision-is-never-rolled-back",
            )
        KeePassWriteRecoveryDecision.CONFLICT_UNKNOWN ->
            KdbxRecoveryOutcome(
                transactionId = record.transactionId,
                state = KdbxRecoveryState.ROLLBACK_REFUSED,
                currentRevision = currentRevision,
                content = record.content,
                cause = "unknown-revision-is-never-overwritten",
            )
    }

    /**
     * Explicit, authorized source restore. This is deliberately separate from
     * [recover] and from projection replay. Locked or unauthorized callers
     * perform no source write.
     */
    suspend fun restoreSource(
        request: KdbxExplicitSourceRestoreRequest,
    ): KdbxSourceRestoreResult {
        if (!request.authorized) return KdbxSourceRestoreResult.PermissionDenied
        if (request.locked) return KdbxSourceRestoreResult.Locked
        val port = sourceRestore ?: return KdbxSourceRestoreResult.Failed(
            "restore-port-unavailable",
        )
        val record = ledger.get(request.record.transactionId)
            ?: return KdbxSourceRestoreResult.Failed("intent-not-found")
        if (record.databaseId != request.record.databaseId) {
            return KdbxSourceRestoreResult.Failed("intent-database-mismatch")
        }
        val current = try {
            port.currentRevision(record.databaseId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return KdbxSourceRestoreResult.Failed(error.javaClass.simpleName)
        } ?: return KdbxSourceRestoreResult.Failed("revision-unavailable")

        return when (current) {
            record.baseRevision -> {
                ledger.markAborted(record.transactionId)
                KdbxSourceRestoreResult.AlreadyRestored
            }
            record.candidateRevision -> {
                val restored = try {
                    port.restoreBaseCopy(record, current)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    return KdbxSourceRestoreResult.Failed(error.javaClass.simpleName)
                }
                val after = try {
                    port.currentRevision(record.databaseId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    return KdbxSourceRestoreResult.Failed(error.javaClass.simpleName)
                } ?: return KdbxSourceRestoreResult.Failed("revision-unavailable")
                if (restored != record.baseRevision || after != record.baseRevision) {
                    return KdbxSourceRestoreResult.Failed("restore-revision-mismatch")
                }
                ledger.markAborted(record.transactionId)
                KdbxSourceRestoreResult.Restored(
                    revision = after,
                    content = record.content,
                )
            }
            else -> KdbxSourceRestoreResult.Conflict(current)
        }
    }

    private suspend fun recoverAborted(
        record: KdbxRecoveryRecord,
        currentRevision: KeePassSourceRevision,
    ): KdbxRecoveryOutcome {
        val alreadyClean =
            record.commitState == KeePassWriteCommitState.ABORTED &&
                record.projectionState in setOf(
                    KeePassProjectionState.NONE,
                    KeePassProjectionState.ABORTED,
                )
        return if (alreadyClean) {
            abortedOutcome(record, currentRevision)
        } else {
            discardOnce(record, currentRevision)
        }
    }

    private suspend fun discardOnce(
        record: KdbxRecoveryRecord,
        currentRevision: KeePassSourceRevision,
    ): KdbxRecoveryOutcome {
        try {
            rollback.discard(record)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return unknown(record, currentRevision, error.javaClass.simpleName)
        }
        ledger.markAborted(record.transactionId)
        return abortedOutcome(record, currentRevision)
    }

    private suspend fun recoverDurable(
        record: KdbxRecoveryRecord,
        currentRevision: KeePassSourceRevision,
    ): KdbxRecoveryOutcome {
        if (record.projectionState == KeePassProjectionState.APPLIED) {
            return appliedOutcome(record, currentRevision)
        }
        if (record.projectionState == KeePassProjectionState.ABORTED ||
            record.projectionState == KeePassProjectionState.CONFLICT ||
            record.commitState == KeePassWriteCommitState.ABORTED ||
            record.commitState == KeePassWriteCommitState.CONFLICT
        ) {
            // A terminal ledger state must not silently publish content that
            // was previously aborted or conflicted. Keep materials for review.
            return KdbxRecoveryOutcome(
                transactionId = record.transactionId,
                state = KdbxRecoveryState.CONFLICT,
                currentRevision = currentRevision,
                content = record.content,
                cause = "terminal-intent-requires-review",
            )
        }

        try {
            ledger.markDurable(record.transactionId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return unknown(record, currentRevision, error.javaClass.simpleName)
        }

        if (record.projectionKind == KeePassWriteProjectionKind.NONE) {
            ledger.markProjectionApplied(record.transactionId)
            return KdbxRecoveryOutcome(
                transactionId = record.transactionId,
                state = KdbxRecoveryState.DURABLE,
                currentRevision = currentRevision,
                content = record.content,
            )
        }

        val request = KdbxProjectionReplayRequest(
            transactionId = record.transactionId,
            databaseId = record.databaseId,
            projectionKind = record.projectionKind,
            content = record.content,
            durableRevision = record.candidateRevision,
            idempotencyKey = record.idempotencyKey,
        )
        try {
            projection.replay(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return KdbxRecoveryOutcome(
                transactionId = record.transactionId,
                state = KdbxRecoveryState.DURABLE,
                currentRevision = currentRevision,
                content = record.content,
                projectionPending = true,
                cause = error.message ?: error.javaClass.simpleName,
            )
        }
        ledger.markProjectionApplied(record.transactionId)
        return KdbxRecoveryOutcome(
            transactionId = record.transactionId,
            state = KdbxRecoveryState.PROJECTION_REPLAYED,
            currentRevision = currentRevision,
            content = record.content,
        )
    }

    private suspend fun recoverConflict(
        record: KdbxRecoveryRecord,
        currentRevision: KeePassSourceRevision,
    ): KdbxRecoveryOutcome {
        val alreadyConflicted =
            record.commitState == KeePassWriteCommitState.CONFLICT &&
                record.projectionState == KeePassProjectionState.CONFLICT
        if (!alreadyConflicted) {
            ledger.markConflict(record.transactionId, currentRevision)
        }
        return KdbxRecoveryOutcome(
            transactionId = record.transactionId,
            state = KdbxRecoveryState.CONFLICT,
            currentRevision = currentRevision,
            content = record.content,
        )
    }

    private fun abortedOutcome(
        record: KdbxRecoveryRecord,
        currentRevision: KeePassSourceRevision,
    ): KdbxRecoveryOutcome = KdbxRecoveryOutcome(
        transactionId = record.transactionId,
        state = KdbxRecoveryState.ABORTED,
        currentRevision = currentRevision,
        content = record.content,
    )

    private fun appliedOutcome(
        record: KdbxRecoveryRecord,
        currentRevision: KeePassSourceRevision,
    ): KdbxRecoveryOutcome = KdbxRecoveryOutcome(
        transactionId = record.transactionId,
        state = KdbxRecoveryState.ALREADY_APPLIED,
        currentRevision = currentRevision,
        content = record.content,
    )

    private fun unknown(
        record: KdbxRecoveryRecord,
        currentRevision: KeePassSourceRevision,
        cause: String,
    ): KdbxRecoveryOutcome = KdbxRecoveryOutcome(
        transactionId = record.transactionId,
        state = KdbxRecoveryState.UNKNOWN,
        currentRevision = currentRevision,
        content = record.content,
        projectionPending = record.projectionKind != KeePassWriteProjectionKind.NONE,
        cause = cause,
    )
}

/**
 * Production ledger adapter over the existing durable write-intent table.
 * No schema or DAO change is required.
 */
internal class KeePassRecoveryLedger(
    private val repository: KeePassWriteRecoveryRepository,
) : KdbxRecoveryLedgerPort {
    override suspend fun recoverable(databaseId: Long): List<KdbxRecoveryRecord> =
        repository.getRecoverableIntents(databaseId)
            .map { it.toKdbxRecoveryRecord() }

    override suspend fun get(transactionId: String): KdbxRecoveryRecord? =
        repository.getIntent(transactionId)?.toKdbxRecoveryRecord()

    override suspend fun markDurable(transactionId: String) {
        repository.markCandidateDurable(transactionId)
    }

    override suspend fun markProjectionApplied(transactionId: String) {
        repository.markProjectionApplied(transactionId)
    }

    override suspend fun markAborted(transactionId: String) {
        repository.markAborted(transactionId)
    }

    override suspend fun markConflict(
        transactionId: String,
        currentRevision: KeePassSourceRevision,
    ) {
        repository.markConflict(transactionId, currentRevision)
    }
}

private inline fun <reified T : Enum<T>> enumValueOrDefault(raw: String, fallback: T): T =
    runCatching { enumValueOf<T>(raw) }.getOrDefault(fallback)
