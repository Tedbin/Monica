package takagi.ru.monica.keepass

import android.util.Log
import app.keemobile.kotpass.database.CandidateEncodingLease
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import takagi.ru.monica.data.LocalKeePassDatabase

/**
 * The single writer-session seam for a KDBX database.
 *
 * Callers provide one mutation and receive a typed outcome. Base checks,
 * candidate encoding, commit-intent persistence, replacement, recovery,
 * projection and outbox work stay behind this interface. Source, ledger,
 * projection and outbox are injected as small adapters so tests can exercise
 * the commit lifecycle without a real database.
 */
internal class KdbxWriteTransaction(
    private val adapters: KdbxWriteAdapters,
    private val locks: KdbxWriteLocks,
) {
    private val outcomes = ConcurrentHashMap<String, KdbxWriteCommit<*>>()

    fun outcome(transactionId: String): KdbxWriteCommit<*>? = outcomes[transactionId]

    suspend fun <T> commit(
        request: KdbxWriteRequest,
        mutation: suspend (KdbxWriteSession) -> KdbxMutationPlan<T>,
    ): KdbxWriteCommit<T> {
        return try {
            val mutexWaitStart = System.nanoTime()
            locks.withDatabaseLock(request.databaseId) {
                request.traceAggregator?.recordSpan(
                    WriteSpan(
                        context = WriteTraceContext(
                            actionId = request.effectiveActionId,
                            transactionId = request.transactionId,
                            databaseId = request.databaseId,
                            intent = request.intentKind,
                        ),
                        phase = WritePhase.MUTEX_WAIT,
                        startedNanos = mutexWaitStart,
                        durationNanos = System.nanoTime() - mutexWaitStart,
                        outcome = SpanOutcome.SUCCESS,
                    )
                )
                commitLocked(request, mutation)
            }
        } catch (death: KdbxProcessTerminationSignal) {
            throw death
        } catch (cancelled: CancellationException) {
            rememberTerminalIfAbsent(
                KdbxWriteCommit(
                    transactionId = request.transactionId,
                    expectedBaseRevision = request.expectedBaseRevision ?: EMPTY_REVISION,
                    finalMutationResult = null,
                    outcome = KdbxWriteOutcome.NotCommitted(KdbxWriteStage.BASE_CHECK, cancelled),
                )
            )
            throw cancelled
        }
    }

    /**
     * Runs a commit while the caller already owns the database mutation lock.
     * This is reserved for cross-database workflows that must coordinate more
     * than one source before any replacement.
     */
    internal suspend fun <T> commitLocked(
        request: KdbxWriteRequest,
        mutation: suspend (KdbxWriteSession) -> KdbxMutationPlan<T>,
    ): KdbxWriteCommit<T> {
        val spanCollector = newSpanCollector(request)
        var stage = KdbxWriteStage.BASE_CHECK
        var session: KdbxLoadedSession? = null
        try {
            request.notifyBoundary(KdbxWriteBoundary.PREPARE, KdbxWriteBoundaryPhase.BEFORE)
            session = spanCollector.tracePhaseSuspend(WritePhase.BASE_CHECK) {
                adapters.source.openSession(request)
            }
            val baseRevision = session.sourceRevision
            if (baseRevisionConflicts(request, baseRevision)) {
                return remember(conflictCommit(request, baseRevision, baseRevision))
            }
            request.notifyBoundary(KdbxWriteBoundary.PREPARE, KdbxWriteBoundaryPhase.AFTER)

            stage = KdbxWriteStage.MUTATION
            val plan = spanCollector.tracePhaseSuspend(WritePhase.MUTATION) {
                mutation(
                    KdbxWriteSession(
                        transactionId = request.transactionId,
                        databaseId = request.databaseId,
                        expectedBaseRevision = baseRevision,
                        database = session.keePassDatabase,
                    )
                )
            }
            if (plan.updatedDatabase == session.keePassDatabase) {
                return remember(
                    KdbxWriteCommit(
                        transactionId = request.transactionId,
                        expectedBaseRevision = baseRevision,
                        finalMutationResult = plan.result,
                        outcome = KdbxWriteOutcome.NoChange,
                    )
                )
            }

            val beforeEncode = adapters.source.currentRevision(session)
            if (beforeEncode != baseRevision) {
                return remember(conflictCommit(request, baseRevision, beforeEncode))
            }

            stage = KdbxWriteStage.CONTENT_PROTOCOL
            val coordinated = try {
                KdbxContentCommitProtocol.coordinate(session, plan)
            } catch (violation: KdbxContentProtocolViolation) {
                return remember(
                    failureCommit(
                        request = request,
                        expectedBaseRevision = baseRevision,
                        stage = KdbxWriteStage.CONTENT_PROTOCOL,
                        error = violation,
                    )
                )
            }
            stage = KdbxWriteStage.ENCODE

            return commitPlanLocked(
                request = request,
                session = session,
                plan = coordinated,
                spanCollector = spanCollector,
            )
        } catch (death: KdbxProcessTerminationSignal) {
            throw death
        } catch (cancelled: CancellationException) {
            rememberTerminalIfAbsent(
                KdbxWriteCommit(
                    transactionId = request.transactionId,
                    expectedBaseRevision = request.expectedBaseRevision
                        ?: session?.sourceRevision
                        ?: EMPTY_REVISION,
                    finalMutationResult = null,
                    outcome = KdbxWriteOutcome.NotCommitted(stage, cancelled),
                )
            )
            throw cancelled
        } catch (error: Throwable) {
            adapters.source.invalidate(request.databaseId)
            return remember(
                failureCommit(
                    request = request,
                    expectedBaseRevision = request.expectedBaseRevision
                        ?: session?.sourceRevision
                        ?: EMPTY_REVISION,
                    stage = stage,
                    error = error,
                )
            )
        }
    }

    /**
     * Commits a mutation that will be encoded by the source adapter.
     * The caller owns the mutation lock.
     */
    internal suspend fun <T> commitPreparedLocked(
        request: KdbxWriteRequest,
        session: KdbxLoadedSession,
        plan: KdbxMutationPlan<T>,
    ): KdbxWriteCommit<T> {
        val spanCollector = newSpanCollector(request)
        try {
            val beforeEncode = adapters.source.currentRevision(session)
            val baseRevision = request.expectedBaseRevision ?: session.sourceRevision
            if (beforeEncode != baseRevision) {
                return remember(conflictCommit(request, baseRevision, beforeEncode))
            }
            val coordinated = try {
                KdbxContentCommitProtocol.coordinate(session, plan)
            } catch (violation: KdbxContentProtocolViolation) {
                return remember(
                    failureCommit(
                        request = request,
                        expectedBaseRevision = baseRevision,
                        stage = KdbxWriteStage.CONTENT_PROTOCOL,
                        error = violation,
                    )
                )
            }
            return commitPlanLocked(
                request = request,
                session = session,
                plan = coordinated,
                spanCollector = spanCollector,
            )
        } catch (death: KdbxProcessTerminationSignal) {
            throw death
        } catch (cancelled: CancellationException) {
            rememberTerminalIfAbsent(
                KdbxWriteCommit(
                    transactionId = request.transactionId,
                    expectedBaseRevision = request.expectedBaseRevision ?: session.sourceRevision,
                    finalMutationResult = null,
                    outcome = KdbxWriteOutcome.NotCommitted(KdbxWriteStage.BASE_CHECK, cancelled),
                )
            )
            throw cancelled
        } catch (error: Throwable) {
            adapters.source.invalidate(request.databaseId)
            return remember(
                failureCommit(
                    request = request,
                    expectedBaseRevision = request.expectedBaseRevision ?: session.sourceRevision,
                    stage = KdbxWriteStage.BASE_CHECK,
                    error = error,
                )
            )
        }
    }

    /**
     * Commits bytes or a file that the caller already encoded. The transaction
     * still verifies the artifact, persists the intent, replaces the source and
     * finalizes recovery/projection. Ownership of [artifact] transfers here.
     */
    internal suspend fun <T> commitArtifactLocked(
        request: KdbxWriteRequest,
        session: KdbxLoadedSession,
        artifact: KdbxEncodedArtifact,
        plan: KdbxMutationPlan<T>,
    ): KdbxWriteCommit<T> {
        val spanCollector = newSpanCollector(request)
        try {
            val beforeEncode = adapters.source.currentRevision(session)
            val baseRevision = request.expectedBaseRevision ?: session.sourceRevision
            if (beforeEncode != baseRevision) {
                return remember(conflictCommit(request, baseRevision, beforeEncode))
            }
            val coordinated = try {
                KdbxContentCommitProtocol.coordinate(session, plan)
            } catch (violation: KdbxContentProtocolViolation) {
                return remember(
                    failureCommit(
                        request = request,
                        expectedBaseRevision = baseRevision,
                        stage = KdbxWriteStage.CONTENT_PROTOCOL,
                        error = violation,
                    )
                )
            }
            try {
                request.notifyBoundary(
                    KdbxWriteBoundary.CANDIDATE_VERIFY,
                    KdbxWriteBoundaryPhase.BEFORE,
                )
                spanCollector.tracePhaseSuspend(WritePhase.CANDIDATE_VERIFY) {
                    adapters.source.verifyCandidate(
                        session = session,
                        request = request,
                        plan = coordinated,
                        artifact = artifact,
                        spanCollector = spanCollector,
                    )
                    coordinated.candidateVerifier?.invoke(coordinated.updatedDatabase, artifact)
                    adapters.source.afterCandidateVerification(request.databaseId)
                }
                request.notifyBoundary(
                    KdbxWriteBoundary.CANDIDATE_VERIFY,
                    KdbxWriteBoundaryPhase.AFTER,
                )
            } catch (death: KdbxProcessTerminationSignal) {
                throw death
            } catch (cancelled: CancellationException) {
                rememberTerminalIfAbsent(
                    KdbxWriteCommit(
                        transactionId = request.transactionId,
                        expectedBaseRevision = baseRevision,
                        finalMutationResult = null,
                        outcome = KdbxWriteOutcome.NotCommitted(KdbxWriteStage.CANDIDATE_VERIFY, cancelled),
                    )
                )
                throw cancelled
            } catch (error: Throwable) {
                return remember(
                    failureCommit(
                        request = request,
                        expectedBaseRevision = baseRevision,
                        stage = KdbxWriteStage.CANDIDATE_VERIFY,
                        error = error,
                    )
                )
            }
            currentCoroutineContext().ensureActive()
            return commitPreparedCandidateLocked(
                request = request,
                session = session,
                plan = coordinated,
                artifact = artifact,
                spanCollector = spanCollector,
            )
        } catch (death: KdbxProcessTerminationSignal) {
            throw death
        } catch (cancelled: CancellationException) {
            rememberTerminalIfAbsent(
                KdbxWriteCommit(
                    transactionId = request.transactionId,
                    expectedBaseRevision = request.expectedBaseRevision ?: session.sourceRevision,
                    finalMutationResult = null,
                    outcome = KdbxWriteOutcome.NotCommitted(KdbxWriteStage.BASE_CHECK, cancelled),
                )
            )
            throw cancelled
        } catch (error: Throwable) {
            adapters.source.invalidate(request.databaseId)
            return remember(
                failureCommit(
                    request = request,
                    expectedBaseRevision = request.expectedBaseRevision ?: session.sourceRevision,
                    stage = KdbxWriteStage.BASE_CHECK,
                    error = error,
                )
            )
        } finally {
            artifact.close()
        }
    }

    private suspend fun <T> commitPlanLocked(
        request: KdbxWriteRequest,
        session: KdbxLoadedSession,
        plan: KdbxMutationPlan<T>,
        spanCollector: TransactionSpanCollector,
    ): KdbxWriteCommit<T> {
        val baseRevision = request.expectedBaseRevision ?: session.sourceRevision
        var createdArtifact: KdbxEncodedArtifact? = null
        val artifact = try {
            request.notifyBoundary(KdbxWriteBoundary.CANDIDATE_CREATE, KdbxWriteBoundaryPhase.BEFORE)
            adapters.source.encodeCandidate(
                session = session,
                request = request,
                plan = plan,
                spanCollector = spanCollector,
            ).also { encoded ->
                createdArtifact = encoded
                request.notifyBoundary(
                    KdbxWriteBoundary.CANDIDATE_CREATE,
                    KdbxWriteBoundaryPhase.AFTER,
                )
            }
        } catch (death: KdbxProcessTerminationSignal) {
            // Simulated abrupt termination: leave candidate material for the
            // post-crash recovery classifier/cleanup, exactly like a real death.
            throw death
        } catch (cancelled: CancellationException) {
            createdArtifact?.close()
            rememberTerminalIfAbsent(
                KdbxWriteCommit(
                    transactionId = request.transactionId,
                    expectedBaseRevision = baseRevision,
                    finalMutationResult = null,
                    outcome = KdbxWriteOutcome.NotCommitted(KdbxWriteStage.ENCODE, cancelled),
                )
            )
            throw cancelled
        } catch (error: Throwable) {
            createdArtifact?.close()
            return remember(
                failureCommit(
                    request = request,
                    expectedBaseRevision = baseRevision,
                    stage = KdbxWriteStage.ENCODE,
                    error = error,
                )
            )
        }

        try {
            try {
                request.notifyBoundary(
                    KdbxWriteBoundary.CANDIDATE_VERIFY,
                    KdbxWriteBoundaryPhase.BEFORE,
                )
                spanCollector.tracePhaseSuspend(WritePhase.CANDIDATE_VERIFY) {
                    adapters.source.verifyCandidate(
                        session = session,
                        request = request,
                        plan = plan,
                        artifact = artifact,
                        spanCollector = spanCollector,
                    )
                    plan.candidateVerifier?.invoke(plan.updatedDatabase, artifact)
                    adapters.source.afterCandidateVerification(request.databaseId)
                }
                request.notifyBoundary(
                    KdbxWriteBoundary.CANDIDATE_VERIFY,
                    KdbxWriteBoundaryPhase.AFTER,
                )
            } catch (death: KdbxProcessTerminationSignal) {
                throw death
            } catch (cancelled: CancellationException) {
                rememberTerminalIfAbsent(
                    KdbxWriteCommit(
                        transactionId = request.transactionId,
                        expectedBaseRevision = baseRevision,
                        finalMutationResult = null,
                        outcome = KdbxWriteOutcome.NotCommitted(KdbxWriteStage.CANDIDATE_VERIFY, cancelled),
                    )
                )
                throw cancelled
            } catch (error: Throwable) {
                return remember(
                    failureCommit(
                        request = request,
                        expectedBaseRevision = baseRevision,
                        stage = KdbxWriteStage.CANDIDATE_VERIFY,
                        error = error,
                    )
                )
            }
            currentCoroutineContext().ensureActive()
            return commitPreparedCandidateLocked(
                request = request,
                session = session,
                plan = plan,
                artifact = artifact,
                spanCollector = spanCollector,
            )
        } finally {
            artifact.close()
        }
    }

    private suspend fun <T> commitPreparedCandidateLocked(
        request: KdbxWriteRequest,
        session: KdbxLoadedSession,
        plan: KdbxMutationPlan<T>,
        artifact: KdbxEncodedArtifact,
        spanCollector: TransactionSpanCollector,
    ): KdbxWriteCommit<T> {
        val baseRevision = request.expectedBaseRevision ?: session.sourceRevision
        var durableRevision: KeePassSourceRevision? = null
        var intentPersisted = false
        var stage = KdbxWriteStage.INTENT
        try {
            withContext(NonCancellable) {
                spanCollector.tracePhaseSuspend(WritePhase.INTENT) {
                    request.notifyBoundary(KdbxWriteBoundary.INTENT, KdbxWriteBoundaryPhase.BEFORE)
                    val remotePayload = adapters.outbox.preparePayload(
                        session = session,
                        plan = plan,
                        candidateRevision = artifact.revision,
                    )
                    adapters.ledger.beginIntent(
                        transactionId = request.transactionId,
                        databaseId = request.databaseId,
                        baseRevision = baseRevision,
                        candidateRevision = artifact.revision,
                        projectionKind = plan.projectionKind,
                        remotePayload = remotePayload,
                        recoveryDescriptor = plan.recoveryDescriptor,
                    )
                    intentPersisted = true
                    request.notifyBoundary(KdbxWriteBoundary.INTENT, KdbxWriteBoundaryPhase.AFTER)
                }
                stage = KdbxWriteStage.REPLACE
                spanCollector.tracePhaseSuspend(WritePhase.REPLACE) {
                    request.notifyBoundary(KdbxWriteBoundary.REPLACE, KdbxWriteBoundaryPhase.BEFORE)
                    adapters.source.beforeReplacement(request.databaseId)
                    adapters.source.replaceCandidate(
                        session = session,
                        request = request,
                        plan = plan,
                        artifact = artifact,
                        spanCollector = spanCollector,
                    )
                    durableRevision = artifact.revision
                    request.notifyBoundary(KdbxWriteBoundary.REPLACE, KdbxWriteBoundaryPhase.AFTER)
                }
            }
        } catch (death: KdbxProcessTerminationSignal) {
            throw death
        } catch (cancelled: CancellationException) {
            val recovered = recoverAfterFailureSafely(
                request = request,
                session = session,
                baseRevision = baseRevision,
                candidateRevision = artifact.revision,
                intentPersisted = intentPersisted,
                durableRevision = durableRevision,
            )
            val commit = recoveryCommit(
                request = request,
                expectedBaseRevision = baseRevision,
                finalMutationResult = null,
                durableRevision = recovered,
                stage = stage,
                error = cancelled,
            )
            remember(commit)
            throw cancelled
        } catch (error: Throwable) {
            val recovered = recoverAfterFailureSafely(
                request = request,
                session = session,
                baseRevision = baseRevision,
                candidateRevision = artifact.revision,
                intentPersisted = intentPersisted,
                durableRevision = durableRevision,
            )
            return remember(
                recoveryCommit(
                    request = request,
                    expectedBaseRevision = baseRevision,
                    finalMutationResult = null,
                    durableRevision = recovered,
                    stage = stage,
                    error = error,
                )
            )
        }

        val revision = durableRevision
            ?: throw IllegalStateException("KDBX candidate was not durable")
        val finalization = try {
            finalizeLocked(
                session = session,
                request = request,
                plan = plan,
                durableRevision = revision,
                spanCollector = spanCollector,
            )
        } catch (death: KdbxProcessTerminationSignal) {
            throw death
        } catch (error: Throwable) {
            KdbxFinalizationResult(
                projectionPending = true,
                remotePending = adapters.source.isRemoteSource(session),
                failure = error,
                stage = KdbxWriteStage.OUTBOX_FINALIZATION,
            )
        }
        if (finalization.failure != null || finalization.projectionPending) {
            val commit = KdbxWriteCommit(
                transactionId = request.transactionId,
                expectedBaseRevision = baseRevision,
                finalMutationResult = plan.result,
                outcome = KdbxWriteOutcome.DurableNeedsRecovery(
                    revision = revision,
                    stage = finalization.stage,
                    cause = finalization.failure
                        ?: KdbxProjectionPendingException(request.transactionId),
                ),
            )
            remember(commit)
            return commit
        }

        val spansSummary = spanCollector.getSpans().joinToString {
            "${it.phase}=${it.durationNanos / 1_000_000L}ms"
        }
        Log.i(
            TAG,
            "KDBX write commit: tx=${request.transactionId} action=${request.effectiveActionId} " +
                "db=${request.databaseId} intent=${request.intentKind} $spansSummary",
        )
        val commit = KdbxWriteCommit(
            transactionId = request.transactionId,
            expectedBaseRevision = baseRevision,
            finalMutationResult = plan.result,
            outcome = KdbxWriteOutcome.Committed(
                revision = revision,
                projectionPending = finalization.projectionPending,
                remotePending = finalization.remotePending,
            ),
        )
        remember(commit)
        return commit
    }

    private suspend fun finalizeLocked(
        session: KdbxLoadedSession,
        request: KdbxWriteRequest,
        plan: KdbxMutationPlan<*>,
        durableRevision: KeePassSourceRevision,
        spanCollector: TransactionSpanCollector,
    ): KdbxFinalizationResult {
        var finalizationPending = false
        var finalizationFailure: Throwable? = null
        try {
            withContext(NonCancellable) {
                spanCollector.tracePhaseSuspend(WritePhase.FINALIZE) {
                    adapters.ledger.markCandidateDurable(request.transactionId)
                    if (adapters.source.isRemoteSource(session)) {
                        adapters.outbox.markRemotePending(session, durableRevision)
                    }
                }
            }
        } catch (death: KdbxProcessTerminationSignal) {
            throw death
        } catch (error: Throwable) {
            finalizationPending = true
            finalizationFailure = error
            Log.e(
                TAG,
                "KDBX durable but outbox finalization failed tx=${request.transactionId} db=${request.databaseId}",
                error,
            )
        }

        if (!finalizationPending) {
            runCatching {
                adapters.source.triggerPrecomputation(session, plan)
            }.onFailure { error ->
                Log.w(
                    TAG,
                    "KDBX KDF precomputation refresh failed tx=${request.transactionId} db=${request.databaseId}",
                    error,
                )
            }
        }

        var projectionPending = plan.projectionKind != KeePassWriteProjectionKind.NONE
        var projectionFailure: Throwable? = null
        if (!finalizationPending) {
            try {
                withContext(NonCancellable) {
                    spanCollector.tracePhaseSuspend(WritePhase.PROJECTION) {
                        request.notifyBoundary(
                            KdbxWriteBoundary.PROJECTION,
                            KdbxWriteBoundaryPhase.BEFORE,
                        )
                        adapters.projection.apply(
                            transactionId = request.transactionId,
                            session = session,
                            plan = plan,
                        )
                        request.notifyBoundary(
                            KdbxWriteBoundary.PROJECTION,
                            KdbxWriteBoundaryPhase.AFTER,
                        )
                    }
                }
                projectionPending = false
            } catch (death: KdbxProcessTerminationSignal) {
                throw death
            } catch (error: Throwable) {
                projectionFailure = error
                Log.e(
                    TAG,
                    "KDBX durable but Room projection failed tx=${request.transactionId} db=${request.databaseId}",
                    error,
                )
            }
        }

        val remotePending = adapters.source.isRemoteSource(session)
        if (remotePending) {
            adapters.outbox.enqueue(request.databaseId)
        }
        return KdbxFinalizationResult(
            projectionPending = projectionPending || finalizationPending,
            remotePending = remotePending,
            failure = finalizationFailure ?: projectionFailure,
            stage = if (projectionFailure != null) {
                KdbxWriteStage.ROOM_CALLBACK
            } else {
                KdbxWriteStage.OUTBOX_FINALIZATION
            },
        )
    }

    private suspend fun recoverAfterFailureSafely(
        request: KdbxWriteRequest,
        session: KdbxLoadedSession,
        baseRevision: KeePassSourceRevision,
        candidateRevision: KeePassSourceRevision,
        intentPersisted: Boolean,
        durableRevision: KeePassSourceRevision?,
    ): KeePassSourceRevision? = withContext(NonCancellable) {
        if (durableRevision != null) return@withContext durableRevision
        if (!intentPersisted) return@withContext null
        val current = runCatching { adapters.source.currentRevision(session) }.getOrNull()
            ?: return@withContext null
        try {
            when (
                adapters.ledger.recoverAfterFailure(
                    transactionId = request.transactionId,
                    currentRevision = current,
                    baseRevision = baseRevision,
                    candidateRevision = candidateRevision,
                )
            ) {
                KdbxRecoveryResolution.DURABLE -> candidateRevision
                KdbxRecoveryResolution.ABORTED,
                KdbxRecoveryResolution.CONFLICT,
                KdbxRecoveryResolution.UNKNOWN -> null
            }
        } catch (error: Throwable) {
            Log.e(
                TAG,
                "KDBX recovery classification failed tx=${request.transactionId} db=${request.databaseId}",
                error,
            )
            null
        }
    }

    private fun <T> recoveryCommit(
        request: KdbxWriteRequest,
        expectedBaseRevision: KeePassSourceRevision,
        finalMutationResult: T?,
        durableRevision: KeePassSourceRevision?,
        stage: KdbxWriteStage,
        error: Throwable,
    ): KdbxWriteCommit<T> {
        val normalized = if (error is CancellationException) {
            error
        } else {
            adapters.source.normalizeFailure("executeWriteSession", request.databaseId, error)
        }
        val outcome = if (durableRevision != null) {
            Log.w(
                TAG,
                "KDBX candidate is durable despite commit-stage failure tx=${request.transactionId} db=${request.databaseId}",
                error,
            )
            KdbxWriteOutcome.DurableNeedsRecovery(
                revision = durableRevision,
                stage = stage,
                cause = normalized,
            )
        } else {
            KdbxWriteOutcome.NotCommitted(stage, normalized)
        }
        return KdbxWriteCommit(
            transactionId = request.transactionId,
            expectedBaseRevision = expectedBaseRevision,
            finalMutationResult = finalMutationResult,
            outcome = outcome,
        )
    }

    private fun <T> failureCommit(
        request: KdbxWriteRequest,
        expectedBaseRevision: KeePassSourceRevision,
        stage: KdbxWriteStage,
        error: Throwable,
    ): KdbxWriteCommit<T> = KdbxWriteCommit(
        transactionId = request.transactionId,
        expectedBaseRevision = expectedBaseRevision,
        finalMutationResult = null,
        outcome = KdbxWriteOutcome.NotCommitted(
            stage = stage,
            cause = if (error is CancellationException) {
                error
            } else {
                adapters.source.normalizeFailure("executeWriteSession", request.databaseId, error)
            },
        ),
    )

    private fun <T> conflictCommit(
        request: KdbxWriteRequest,
        expected: KeePassSourceRevision,
        actual: KeePassSourceRevision?,
    ): KdbxWriteCommit<T> = KdbxWriteCommit(
        transactionId = request.transactionId,
        expectedBaseRevision = expected,
        finalMutationResult = null,
        outcome = KdbxWriteOutcome.Conflict(expected = expected, actual = actual),
    )

    private suspend fun KdbxWriteRequest.notifyBoundary(
        boundary: KdbxWriteBoundary,
        phase: KdbxWriteBoundaryPhase,
    ) {
        boundaryHook?.onBoundary(boundary, phase)
    }

    private fun newSpanCollector(request: KdbxWriteRequest): TransactionSpanCollector {
        return TransactionSpanCollector(
            context = WriteTraceContext(
                actionId = request.effectiveActionId,
                transactionId = request.transactionId,
                databaseId = request.databaseId,
                intent = request.intentKind,
            ),
            aggregator = request.traceAggregator,
        )
    }

    private fun baseRevisionConflicts(
        request: KdbxWriteRequest,
        actual: KeePassSourceRevision,
    ): Boolean {
        val expected = request.expectedBaseRevision
        return (expected != null && expected != actual) ||
            (request.expectedRevisionToken != null && request.expectedRevisionToken != actual.sha256)
    }

    private fun <T> remember(commit: KdbxWriteCommit<T>): KdbxWriteCommit<T> {
        outcomes[commit.transactionId] = commit
        return commit
    }

    private fun rememberTerminalIfAbsent(commit: KdbxWriteCommit<*>) {
        outcomes.putIfAbsent(commit.transactionId, commit)
    }

    private companion object {
        const val TAG = "KdbxWriteTransaction"
        val EMPTY_REVISION = KeePassSourceRevision("", 0L)
    }
}

internal data class KdbxWriteAdapters(
    val source: KdbxWriteSourcePort,
    val ledger: KdbxWriteLedgerPort,
    val projection: KdbxWriteProjectionPort,
    val outbox: KdbxWriteOutboxPort,
)

internal data class KdbxWriteRequest(
    val databaseId: Long,
    val expectedBaseRevision: KeePassSourceRevision? = null,
    val expectedRevisionToken: String? = null,
    val transactionId: String = UUID.randomUUID().toString(),
    val forceSyncWrite: Boolean = false,
    val actionId: String? = null,
    val intentKind: WriteIntentKind = WriteIntentKind.GENERAL_MUTATION,
    val traceAggregator: ActionTraceAggregator? = null,
    /**
     * Optional stage-boundary observer used by credential changes to inject
     * deterministic failures at PREPARE/CANDIDATE_CREATE/CANDIDATE_VERIFY/
     * INTENT/REPLACE/PROJECTION. Production callers leave it null.
     */
    val boundaryHook: KdbxWriteBoundaryHook? = null,
    /**
     * Optional, non-secret prefix for the encoded candidate file. Credential
     * changes use it so post-crash recovery can remove only their own orphan
     * candidate without touching historical recovery copies or user files.
     */
    val artifactNamePrefix: String? = null,
    /**
     * KDX-07 single-vault mode: the credential supplied for the live session,
     * used only to decode the source for this write. It is never persisted and
     * never replaces the registration row's own credential.
     */
    val passwordOverride: String? = null,
    val keyFileBytesOverride: ByteArray? = null,
) {
    val effectiveActionId: String = actionId ?: UUID.randomUUID().toString()
}

internal data class KdbxWriteSession(
    val transactionId: String,
    val databaseId: Long,
    val expectedBaseRevision: KeePassSourceRevision,
    val database: KeePassDatabase,
)

internal data class KdbxLoadedSession(
    val database: LocalKeePassDatabase,
    val credentials: Credentials,
    val keePassDatabase: KeePassDatabase,
    val sourceEtag: String?,
    val sourceLastModified: String?,
    val sourceRevision: KeePassSourceRevision,
    val hostToken: Any? = null,
)

internal interface KdbxEncodedArtifact : AutoCloseable {
    val file: File
    val revision: KeePassSourceRevision
    val lease: CandidateEncodingLease?
    var verificationReceipt: CandidateVerificationReceipt?
}

internal data class KdbxMutationPlan<T>(
    val updatedDatabase: KeePassDatabase,
    val result: T,
    val remoteChangeSets: List<KeePassChangeSet> = emptyList(),
    val projectionKind: KeePassWriteProjectionKind = KeePassWriteProjectionKind.NONE,
    val candidateVerifier: (suspend (KeePassDatabase, KdbxEncodedArtifact) -> Unit)? = null,
    val recoveryDescriptor: WriteRecoveryDescriptor? = null,
    val verificationMode: CandidateVerificationMode = CandidateVerificationMode.SAME_ARTIFACT_REOPEN,
    /**
     * Optional content identity declared by a write bridge. The commit protocol
     * validates it against the actual KDBX delta and records a durable identity
     * for idempotent recovery. It must be a native KDBX UUID, never a Room id.
     */
    val contentCommit: KdbxContentCommitDescriptor? = null,
)

internal enum class KdbxWriteStage {
    BASE_CHECK,
    MUTATION,
    CONTENT_PROTOCOL,
    ENCODE,
    CANDIDATE_VERIFY,
    INTENT,
    REPLACE,
    OUTBOX_FINALIZATION,
    ROOM_CALLBACK,
}

/**
 * Credential-facing stage boundaries exposed by the generic write transaction.
 * They follow the KDX-16-B stage names so fault injection and production
 * classification share one vocabulary.
 */
internal enum class KdbxWriteBoundary {
    PREPARE,
    CANDIDATE_CREATE,
    CANDIDATE_VERIFY,
    INTENT,
    REPLACE,
    PROJECTION,
}

internal enum class KdbxWriteBoundaryPhase {
    BEFORE,
    AFTER,
}

internal fun interface KdbxWriteBoundaryHook {
    suspend fun onBoundary(boundary: KdbxWriteBoundary, phase: KdbxWriteBoundaryPhase)
}

/**
 * Abrupt termination used by simulated process-death tests. The transaction
 * must not run failure recovery or artifact cleanup for this signal: the
 * process is conceptually gone, so only durable on-disk state remains.
 */
internal open class KdbxProcessTerminationSignal(
    message: String,
) : Error(message)

internal sealed interface KdbxWriteOutcome {
    data object NoChange : KdbxWriteOutcome

    data class Committed(
        val revision: KeePassSourceRevision,
        val projectionPending: Boolean = false,
        val remotePending: Boolean = false,
    ) : KdbxWriteOutcome

    data class DurableNeedsRecovery(
        val revision: KeePassSourceRevision,
        val stage: KdbxWriteStage,
        val cause: Throwable,
    ) : KdbxWriteOutcome

    data class Conflict(
        val expected: KeePassSourceRevision,
        val actual: KeePassSourceRevision?,
    ) : KdbxWriteOutcome

    data class NotCommitted(
        val stage: KdbxWriteStage,
        val cause: Throwable,
    ) : KdbxWriteOutcome
}

internal fun KdbxWriteOutcome.mayHaveChangedSource(): Boolean = when (this) {
    is KdbxWriteOutcome.Committed,
    is KdbxWriteOutcome.DurableNeedsRecovery -> true
    is KdbxWriteOutcome.NotCommitted ->
        stage == KdbxWriteStage.REPLACE || stage == KdbxWriteStage.OUTBOX_FINALIZATION
    KdbxWriteOutcome.NoChange,
    is KdbxWriteOutcome.Conflict -> false
}

internal data class KdbxWriteCommit<T>(
    val transactionId: String,
    val expectedBaseRevision: KeePassSourceRevision,
    val finalMutationResult: T?,
    val outcome: KdbxWriteOutcome,
) {
    val kdbxDurable: Boolean
        get() = outcome is KdbxWriteOutcome.Committed ||
            outcome is KdbxWriteOutcome.DurableNeedsRecovery
}

internal interface KdbxWriteLocks {
    suspend fun <T> withDatabaseLock(databaseId: Long, block: suspend () -> T): T
}

internal interface KdbxWriteSourcePort {
    suspend fun openSession(request: KdbxWriteRequest): KdbxLoadedSession

    suspend fun currentRevision(session: KdbxLoadedSession): KeePassSourceRevision

    suspend fun <T> encodeCandidate(
        session: KdbxLoadedSession,
        request: KdbxWriteRequest,
        plan: KdbxMutationPlan<T>,
        spanCollector: TransactionSpanCollector,
    ): KdbxEncodedArtifact

    suspend fun <T> verifyCandidate(
        session: KdbxLoadedSession,
        request: KdbxWriteRequest,
        plan: KdbxMutationPlan<T>,
        artifact: KdbxEncodedArtifact,
        spanCollector: TransactionSpanCollector,
    )

    suspend fun <T> replaceCandidate(
        session: KdbxLoadedSession,
        request: KdbxWriteRequest,
        plan: KdbxMutationPlan<T>,
        artifact: KdbxEncodedArtifact,
        spanCollector: TransactionSpanCollector,
    )

    suspend fun triggerPrecomputation(
        session: KdbxLoadedSession,
        plan: KdbxMutationPlan<*>,
    )

    fun isRemoteSource(session: KdbxLoadedSession): Boolean

    suspend fun beforeReplacement(databaseId: Long)

    suspend fun afterCandidateVerification(databaseId: Long)

    fun normalizeFailure(operation: String, databaseId: Long, error: Throwable): Throwable

    fun invalidate(databaseId: Long)
}

internal interface KdbxWriteLedgerPort {
    suspend fun beginIntent(
        transactionId: String,
        databaseId: Long,
        baseRevision: KeePassSourceRevision,
        candidateRevision: KeePassSourceRevision,
        projectionKind: KeePassWriteProjectionKind,
        remotePayload: KeePassRemoteUploadPayload?,
        recoveryDescriptor: WriteRecoveryDescriptor?,
    )

    suspend fun markCandidateDurable(transactionId: String)

    suspend fun recoverAfterFailure(
        transactionId: String,
        currentRevision: KeePassSourceRevision,
        baseRevision: KeePassSourceRevision,
        candidateRevision: KeePassSourceRevision,
    ): KdbxRecoveryResolution
}

internal enum class KdbxRecoveryResolution {
    ABORTED,
    DURABLE,
    CONFLICT,
    UNKNOWN,
}

internal interface KdbxWriteProjectionPort {
    suspend fun apply(
        transactionId: String,
        session: KdbxLoadedSession,
        plan: KdbxMutationPlan<*>,
    )
}

internal interface KdbxWriteOutboxPort {
    suspend fun preparePayload(
        session: KdbxLoadedSession,
        plan: KdbxMutationPlan<*>,
        candidateRevision: KeePassSourceRevision,
    ): KeePassRemoteUploadPayload?

    suspend fun markRemotePending(
        session: KdbxLoadedSession,
        candidateRevision: KeePassSourceRevision,
    )

    suspend fun enqueue(databaseId: Long)
}

internal data class KdbxFinalizationResult(
    val projectionPending: Boolean,
    val remotePending: Boolean,
    val failure: Throwable? = null,
    val stage: KdbxWriteStage = KdbxWriteStage.OUTBOX_FINALIZATION,
)

/**
 * The KDBX candidate is durable but the derived projection has not been
 * applied. Callers must report [KdbxWriteOutcome.DurableNeedsRecovery] instead
 * of success and must not retry the content write blindly.
 */
internal class KdbxProjectionPendingException(
    transactionId: String,
) : IllegalStateException("KDBX projection pending for transaction $transactionId")
